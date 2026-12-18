package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataSuggestion
import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataSuggestionRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRow
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggester
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggestion
import com.evgenltd.financemanager.importexport.service.suggestion.LabeledOperation
import com.evgenltd.financemanager.importexport.service.suggestion.ManualChange
import com.evgenltd.financemanager.importexport.service.suggestion.PropagationState
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionFacts
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionParameters
import com.evgenltd.financemanager.importexport.service.suggestion.autoAssignment
import com.evgenltd.financemanager.importexport.service.suggestion.suggestionFacts
import com.evgenltd.financemanager.operation.entity.OperationType
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID
import kotlin.collections.plus

/**
 * Stage `SUGGESTION` of an import (CATEGORY_SUGGESTION.md, stage 3): exact key and weak features over the history
 * of the last year, computed in memory per import (C-12) by [com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggester].
 *
 * Only expense and income entries get a category: the parser gives no other types, and the counter account of
 * a transfer or an exchange is an account of the user, not a category (limitation of stage 3, C-21).
 */
@Service
class ImportDataSuggestionService(
    private val importDataRepository: ImportDataRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val importDataSuggestionRepository: ImportDataSuggestionRepository,
    private val accountRepository: AccountRepository,
    private val suggestionHistoryRepository: SuggestionHistoryRepository,
) {

    private val log: Logger = LoggerFactory.getLogger(ImportDataSuggestionService::class.java)

    @Transactional
    fun suggestCategories(id: UUID) {
        suggestCategories(id, LocalDate.now(), SuggestionParameters())
    }

    /**
     * Replaces the suggestions of every unlinked, visible expense and income entry of the import and assigns the
     * counter account where a source of the cascade is confident (C-02, C-28). A counter account the entry already
     * has is kept.
     */
    @Transactional
    fun suggestCategories(id: UUID, asOf: LocalDate, parameters: SuggestionParameters) {
        importDataRepository.find(id)
        val importEntries = importDataEntryRepository.findEntriesByImportDataId(id)
        val entries = importEntries.filter { it.type in SUPPORTED_TYPES && it.operation == null && !it.hidden }
        if (entries.isEmpty()) {
            return
        }

        val history = loadHistory(asOf.minus(parameters.historyPeriod), asOf)
        val suggester = CategorySuggester(
            history = history,
            current = importEntries.map { suggestionFacts(it.type, it.operationData) },
            asOf = asOf,
            parameters = parameters,
        )
        val suggestions = entries.associateWith { suggester.suggest(suggestionFacts(it.type, it.operationData)) }

        val accounts = suggestions.values
            .flatMap { suggestion -> suggestion.candidates.map { it.category } + listOfNotNull(suggestion.autoAssigned?.category) }
            .distinct()
            .let { accountRepository.findAllById(it) }
            .filterNot { it.deleted }
            .associateBy { it.id!! }

        var assigned = 0
        suggestions.forEach { (entry, suggestion) ->
            replaceSuggestions(entry, suggestion, accounts)
            if (assign(entry, suggestion, accounts)) {
                assigned++
            }
        }
        log.info(
            "Category suggestion of import {}: {} history operations, {} entries, {} assigned, {} noise tokens",
            id,
            history.size,
            entries.size,
            assigned,
            suggester.noiseTokens.size,
        )
    }

    @Transactional
    fun propagateChoices(id: UUID, choices: List<CategoryChoice>) {
        propagateChoices(id, choices, LocalDate.now(), SuggestionParameters())
    }

    /**
     * Same-import propagation (C-30, C-31): the counter accounts the user changed in a batch go to the eligible
     * entries of the import with the same exact key and no category, marked [SuggestionSource.SAME_IMPORT]; entries
     * that followed a choice the user changed or removed follow the change. Called within the batch transaction after
     * the batch is applied; [choices] are the entries whose type or counter account the batch changed, with their state
     * before it. The keys use the noise tokens of the history and the import, as the suggestion does (C-16).
     */
    @Transactional
    fun propagateChoices(id: UUID, choices: List<CategoryChoice>, asOf: LocalDate, parameters: SuggestionParameters) {
        // without a manual choice before or after the batch there is nothing to propagate: no history is loaded
        val relevant = choices.filter { it.wasManualChoice() || it.entry.isEligible() && it.entry.counterAccount() != null }
        if (relevant.isEmpty()) {
            return
        }

        val importEntries = importDataEntryRepository.findEntriesByImportDataId(id)
        val suggester = CategorySuggester(
            history = loadHistory(asOf.minus(parameters.historyPeriod), asOf),
            current = importEntries.map { suggestionFacts(it.type, it.operationData) },
            asOf = asOf,
            parameters = parameters,
        )
        val states = importEntries.associateWith { entry ->
            PropagationState(
                key = suggester.keyOf(suggestionFacts(entry.type, entry.operationData)),
                category = entry.counterAccount()?.id,
                source = entry.autoAssignSource,
                eligible = entry.isEligible(),
            )
        }
        val changes = relevant.map { choice ->
            ManualChange(
                entry = choice.entry,
                before = PropagationState(
                    key = suggester.keyOf(suggestionFacts(choice.type, choice.entry.operationData)),
                    category = choice.counterAccount?.id,
                    source = choice.source,
                    eligible = choice.eligible,
                ),
            )
        }
        val accounts = (importEntries.mapNotNull { it.counterAccount() } + relevant.mapNotNull { it.counterAccount })
            .associateBy { it.id!! }

        val propagated = com.evgenltd.financemanager.importexport.service.suggestion.propagateChoices(states, changes)
        propagated.forEach { (entry, category) ->
            val account = category.category?.let { accounts.getValue(it) }
            when (entry.type) {
                OperationType.EXPENSE -> entry.accountTo = account
                OperationType.INCOME -> entry.accountFrom = account
                else -> return@forEach
            }
            entry.autoAssignSource = account?.let { SuggestionSource.SAME_IMPORT }
            entry.autoAssignReason = category.reason()
            entry.refreshValid()
        }
        if (propagated.isNotEmpty()) {
            log.info(
                "Same-import propagation in import {}: {} choices, {} entries assigned, {} cleared",
                id,
                relevant.size,
                propagated.values.count { it.category != null },
                propagated.values.count { it.category == null },
            )
        }
    }

    private fun loadHistory(from: LocalDate, to: LocalDate): List<LabeledOperation<UUID>> {
        val expenses = suggestionHistoryRepository.findByAccountTo(OperationType.EXPENSE, AccountType.EXPENSE, from, to)
        val incomes = suggestionHistoryRepository.findByAccountFrom(OperationType.INCOME, AccountType.INCOME, from, to)
        return (expenses + incomes).map { it.toLabeledOperation() }
    }

    private fun replaceSuggestions(
        entry: ImportDataEntry,
        suggestion: CategorySuggestion<UUID>,
        accounts: Map<UUID, Account>,
    ) {
        entry.suggestions.clear()
        val records = suggestion.candidates.mapNotNull { candidate ->
            accounts[candidate.category]?.let { account ->
                ImportDataSuggestion(
                    importDataEntry = entry,
                    account = account,
                    description = candidate.reason(),
                    score = candidate.confidence,
                )
            }
        }
        if (records.isNotEmpty()) {
            importDataSuggestionRepository.saveAll(records)
            entry.suggestions.addAll(records)
        }
    }

    private fun assign(entry: ImportDataEntry, suggestion: CategorySuggestion<UUID>, accounts: Map<UUID, Account>): Boolean {
        val candidate = autoAssignment(entry.counterAccount()?.id, suggestion) ?: return false
        val account = accounts[candidate.category] ?: return false
        when (entry.type) {
            OperationType.EXPENSE -> entry.accountTo = account
            OperationType.INCOME -> entry.accountFrom = account
            else -> return false
        }
        entry.autoAssignSource = candidate.source
        entry.autoAssignReason = candidate.reason()
        entry.refreshValid()
        return true
    }

    private fun SuggestionHistoryRow.toLabeledOperation(): LabeledOperation<UUID> = LabeledOperation(
        date = date,
        facts = SuggestionFacts(
            type = type,
            merchant = merchant,
            counterparty = counterparty,
            mcc = mcc,
            bankCategory = bankCategory,
        ),
        category = accountId,
    )

}

/** Types the suggestion and the propagation work for (C-21, C-30). */
private val SUPPORTED_TYPES = setOf(OperationType.EXPENSE, OperationType.INCOME)

/** The category of an expense or an income entry: its counter account. */
internal fun ImportDataEntry.counterAccount(): Account? = when (type) {
    OperationType.EXPENSE -> accountTo
    OperationType.INCOME -> accountFrom
    else -> null
}

/** An entry the suggestion and the propagation work on: an expense or an income, unlinked and visible (C-21). */
internal fun ImportDataEntry.isEligible(): Boolean = type in SUPPORTED_TYPES && operation == null && !hidden

/**
 * State of an entry before a batch changed its type or counter account (C-30): taken by [categoryChoice] before the
 * batch is applied, while [entry] itself already holds the state after it when the propagation runs.
 */
class CategoryChoice(
    val entry: ImportDataEntry,
    val type: OperationType?,
    val counterAccount: Account?,
    val source: SuggestionSource?,
    val eligible: Boolean,
) {
    internal fun wasManualChoice(): Boolean = eligible && counterAccount != null && source == null
}

/** The current state of the entry, to pass to [ImportDataSuggestionService.propagateChoices] after a batch changes it. */
fun ImportDataEntry.categoryChoice(): CategoryChoice = CategoryChoice(
    entry = this,
    type = type,
    counterAccount = counterAccount(),
    source = autoAssignSource,
    eligible = isEligible(),
)
