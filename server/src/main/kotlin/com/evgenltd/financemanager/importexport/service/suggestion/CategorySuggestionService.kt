package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataSuggestion
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataSuggestionRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRow
import com.evgenltd.financemanager.operation.entity.OperationType
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * Stage `SUGGESTION` of an import (CATEGORY_SUGGESTION.md, stage 3): exact key and weak features over the history
 * of the last year, computed in memory per import (C-12) by [CategorySuggester].
 *
 * Only expense and income entries get a category: the parser gives no other types, and the counter account of
 * a transfer or an exchange is an account of the user, not a category (limitation of stage 3, C-21).
 */
@Service
class CategorySuggestionService(
    private val importDataRepository: ImportDataRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val importDataSuggestionRepository: ImportDataSuggestionRepository,
    private val accountRepository: AccountRepository,
    private val suggestionHistoryRepository: SuggestionHistoryRepository,
) {

    private val log: Logger = LoggerFactory.getLogger(CategorySuggestionService::class.java)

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

    private fun ImportDataEntry.counterAccount(): Account? = when (type) {
        OperationType.EXPENSE -> accountTo
        OperationType.INCOME -> accountFrom
        else -> null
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

    private companion object {
        val SUPPORTED_TYPES = setOf(OperationType.EXPENSE, OperationType.INCOME)
    }
}
