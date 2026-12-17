package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.record.TransactionDirection
import com.evgenltd.financemanager.common.repository.and
import com.evgenltd.financemanager.common.repository.contains
import com.evgenltd.financemanager.common.repository.eq
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.common.service.LockService
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.common.util.emptyAmount
import com.evgenltd.financemanager.common.util.badRequestException
import com.evgenltd.financemanager.common.util.fromFractionalString
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.entity.emptyTotal
import com.evgenltd.financemanager.importexport.record.ImportDataEntryBatchResult
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.record.ImportDataParsedEntry
import com.evgenltd.financemanager.importexport.repository.ImportDataDayRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggestionService
import com.evgenltd.financemanager.importexport.service.suggestion.categoryChoice
import com.evgenltd.financemanager.importexport.service.suggestion.keyValues
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.record.OperationChangeRecord
import com.evgenltd.financemanager.operation.repository.OperationDataRepository
import com.evgenltd.financemanager.operation.repository.OperationRepository
import com.evgenltd.financemanager.operation.service.OperationService
import com.evgenltd.financemanager.operation.service.amountsForAccount
import com.evgenltd.financemanager.operation.service.byAccount
import com.evgenltd.financemanager.operation.service.byCurrency
import org.hibernate.Hibernate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

@Service
class ImportDataActionService(
    private val importDataParserResolver: ImportDataParserResolver,
    private val importDataRepository: ImportDataRepository,
    private val importDataDayRepository: ImportDataDayRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val operationDataRepository: OperationDataRepository,
    private val operationRepository: OperationRepository,
    private val accountRepository: AccountRepository,
    private val lockService: LockService,
    private val importDataConverter: ImportDataConverter,
    private val operationService: OperationService,
    private val categorySuggestionService: CategorySuggestionService,
) {

    fun withTryLock(id: UUID?, block: () -> Unit): Boolean =
        lockService.withTryLockEntity(
            entityName = ImportData::class.simpleName!!,
            id = id!!,
            block = block,
        )

    fun <T> withLock(id: UUID?, block: () -> T): T =
        lockService.withLockEntity(
            entityName = ImportData::class.simpleName!!,
            id = id!!,
            block = block,
        )

    fun parseImportData(id: UUID, filename: String): List<ImportDataParsedEntry> {
        val importData = importDataRepository.find(id)
        return importDataParserResolver.resolve(importData.account.parser).parse(importData, filename)
    }

    @Transactional
    fun prepareImportData(id: UUID, parsedEntries: List<ImportDataParsedEntry>): List<UUID> {
        val importData = importDataRepository.find(id)
        val days = parsedEntries
            .map { it.date }
            .distinct()
            .map { date -> ImportDataDay(importData = importData, date = date) }
            .let { importDataDayRepository.saveAll(it) }
            .associateBy { it.date }

        return parsedEntries.map { parsed ->
            val operationData = OperationData(
                transactionId = parsed.transactionId,
                mcc = parsed.mcc,
                bankType = parsed.bankType,
                bankCategory = parsed.bankCategory,
                merchant = parsed.merchant,
                counterparty = parsed.counterparty,
                purpose = parsed.purpose,
                raw = parsed.raw,
            ).let { operationDataRepository.save(it) }

            val type = when (parsed.direction) {
                TransactionDirection.IN -> OperationType.INCOME
                TransactionDirection.OUT -> OperationType.EXPENSE
                null -> null
            }
            val amount = if (parsed.amount != null && parsed.currency != null) {
                runCatching { fromFractionalString(parsed.amount, parsed.currency).abs() }.getOrNull()
            } else {
                null
            }

            ImportDataEntry(
                importDataDay = days.getValue(parsed.date),
                operationData = operationData,
                date = parsed.date,
                type = type,
                amountFrom = amount,
                accountFrom = importData.account.takeIf { type == OperationType.EXPENSE },
                amountTo = amount,
                accountTo = importData.account.takeIf { type == OperationType.INCOME },
                description = parsed.description,
            )
                .also { it.refreshValid() }
                .let { importDataEntryRepository.save(it) }
        }.map { it.id!! }
    }

    @Transactional
    fun linkEntries(id: UUID) {
        val importData = importDataRepository.find(id)
        val account = importData.account
        val entries = importDataEntryRepository.findEntriesByImportDataId(id)
        val linkable = entries
            .filter { it.operation == null && !it.hidden }
            .mapNotNull { entry -> entry.linkKeyOrNull(account)?.let { entry to it } }
            .sortedWith(compareBy<Pair<ImportDataEntry, LinkKey>> { it.second.date }.thenBy { it.first.id })
        if (linkable.isEmpty()) {
            return
        }

        val linkedOperationIds = entries.mapNotNull { it.operation?.id }.toSet()
        val dates = linkable.map { it.second.date }.distinct()
        // an exchange within the import account moves money both ways, so it is indexed under both keys
        val operationIndex = ((Operation::date contains dates) and byAccount(account) and byCurrency(importData.currency))
            .let { operationRepository.findAll(it) }
            .filterNot { it.id in linkedOperationIds }
            .sortedWith(compareBy<Operation> { it.date }.thenBy { it.id })
            .flatMap { operation -> operation.linkKeys(account).map { it to operation } }
            .groupBy({ it.first }, { it.second })

        // the same entry and operation keys are reused by every tier, so they are computed once
        val entryMerchants = linkable.associate { (entry, _) -> entry to entry.operationData.merchantKey() }
        val operationMerchants = operationIndex.values.flatten().distinct()
            .associateWith { it.operationData?.merchantKey() }

        val taken = mutableSetOf<UUID>()
        val tiers: List<(ImportDataEntry, Operation) -> Boolean> = listOf(
            { entry, operation -> entry.operationData.transactionId.sameAs(operation.operationData?.transactionId) },
            { entry, operation -> entryMerchants[entry].sameAs(operationMerchants[operation]) },
            { _, _ -> true },
        )
        tiers.forEach { tier ->
            linkable.forEach { (entry, key) ->
                if (entry.operation != null) {
                    return@forEach
                }
                val operation = operationIndex[key].orEmpty().firstOrNull { operation ->
                    operation.id !in taken && entry.canLinkTo(operation) && tier(entry, operation)
                } ?: return@forEach
                entry.operation = operation
                taken.add(operation.id!!)
            }
        }
    }

    @Transactional
    fun calculateTotals(id: UUID) {
        val importData = importDataRepository.find(id)
        val entries = importDataEntryRepository.findEntriesByImportDataId(id)
        val entriesByDay = entries.groupBy { it.importDataDay.id }

        importData.days.forEach { day ->
            val parsedEntries = entriesByDay[day.id].orEmpty().filter { it.isParsed() }
            val parsed = parsedEntries
                .filter { it.operation == null && !it.hidden }
                .flatMap { it.amountsForAccount(importData.account) }
                .totalByCurrency()
            // currencies of linked and hidden entries are kept, so a fully linked or hidden currency still has
            // a (zero) total
            val currencies = parsedEntries
                .flatMap { it.amountsForAccount(importData.account) }
                .map { it.currency }
                .filter { importData.currency == null || it == importData.currency }
                .distinct()
                .sorted()

            day.totals.clear()
            day.totals.addAll(currencies.map { currency ->
                emptyTotal(currency).also { total ->
                    total.importDataDay = day
                    total.parsed = parsed[currency] ?: emptyAmount(currency)
                }
            })
        }

        // the actual balance is entered by the user, it survives the recalculation while its currency has a total (D-69)
        val actuals = importData.totals.associate { it.currency to it.actual }
        importData.totals.clear()
        importData.totals.addAll(
            importData.days
                .flatMap { it.totals }
                .groupBy { it.currency }
                .toSortedMap()
                .map { (currency, totals) ->
                    emptyTotal(currency).also { total ->
                        total.importData = importData
                        total.parsed = totals.map { it.parsed }.sum(currency)
                        total.actual = actuals[currency]
                    }
                },
        )
    }

    @Transactional
    fun commit(id: UUID): List<OperationChangeRecord> {
        val importData = importDataRepository.find(id)
        if (importData.parsingStatus != ImportDataParsingStatus.DONE) {
            throw badRequestException("Import is not ready for commit")
        }
        // commit takes every visible new entry or nothing: an entry to skip is hidden (D-68)
        if (importDataEntryRepository.existsNeedCategory(id)) {
            throw badRequestException("Some entries need a category")
        }

        // a linked entry gives its data to an operation that has none (entered by hand), so the history used by
        // the category suggestion grows; it is done at commit, since a link can still be undone (L-10)
        importDataEntryRepository.findLinkedWithoutOperationData(id)
            .forEach { entry -> entry.operation?.operationData = entry.operationData }

        val pairs = importDataEntryRepository.findForCommit(id)
            .map { entry -> entry to importDataConverter.toOperationRecord(entry) }
        if (pairs.isEmpty()) {
            return emptyList()
        }

        val changes = operationService.save(pairs.map { (_, operation) -> operation })
        pairs.forEach { (entry, operation) -> entry.operation = operation }

        val account = importData.account
        val lastDate = pairs.maxOf { (_, operation) -> operation.date }
        account.reviseDate = account.reviseDate
            ?.let { maxOf(it, lastDate) }
            ?: lastDate

        calculateTotals(id)
        return changes
    }

    @Transactional
    fun saveActualBalance(id: UUID, balance: Amount) {
        val importData = findEditableImportData(id)
        val total = importData.totals.firstOrNull { it.currency == balance.currency }
            ?: throw badRequestException("Import has no total in ${balance.currency}")
        total.actual = balance
    }

    @Transactional
    fun updateEntries(id: UUID, records: List<ImportDataEntryRecord>): ImportDataEntryBatchResult {
        if (records.size > MAX_BATCH_SIZE) {
            throw badRequestException("Batch must not contain more than $MAX_BATCH_SIZE entries")
        }
        if (records.distinctBy { it.id }.size != records.size) {
            throw badRequestException("Batch contains duplicate entries")
        }
        val importData = findEditableImportData(id)

        val errors = linkedMapOf<UUID, String>()
        val prepared = records.mapNotNull { record ->
            try {
                prepareBatchChange(importData, record)
            } catch (e: ResponseStatusException) {
                errors[record.id] = e.reason ?: "Invalid entry"
                null
            }
        }
        val changes = rejectTakenLinks(id, prepared, errors)
        if (changes.isNotEmpty()) {
            // states before the batch, for the same-import propagation (C-30)
            val before = changes.map { it.fields.entry.categoryChoice() }
            changes.filter { it.release }.forEach { it.fields.entry.operation = null }
            val choices = changes.zip(before)
                .mapNotNull { (change, choice) -> choice.takeIf { applyEntryChange(importData, change.fields) } }
            changes.forEach { change -> change.link?.let { change.fields.entry.operation = it } }
            categorySuggestionService.propagateChoices(id, choices)
            calculateTotals(id)
        }
        return ImportDataEntryBatchResult(errors)
    }

    private fun prepareBatchChange(importData: ImportData, record: ImportDataEntryRecord): BatchChange? {
        val entry = findImportEntry(importData, record.id)
        val date = record.date ?: throw badRequestException("Date is required")
        val type = record.type ?: throw badRequestException("Type is required")
        if (record.hidden && record.operationId != null) {
            throw badRequestException("Linked entry cannot be hidden")
        }
        val current = entry.operation
        if (current != null && record.operationId == current.id) {
            val unchanged = entry.date == date &&
                entry.type == type &&
                entry.amountFrom == record.amountFrom &&
                entry.accountFrom?.id == record.accountFrom?.id &&
                entry.amountTo == record.amountTo &&
                entry.accountTo?.id == record.accountTo?.id &&
                entry.description == record.description
            if (!unchanged) {
                throw badRequestException("Entry is already linked to an operation")
            }
            return null
        }

        val link = record.operationId?.let { findLinkableOperation(importData, it) }
        val fields = prepareEntryChange(
            importData = importData,
            entry = entry,
            date = date,
            type = type,
            amountFrom = record.amountFrom,
            accountFromId = record.accountFrom?.id,
            amountTo = record.amountTo,
            accountToId = record.accountTo?.id,
            description = record.description,
            hidden = record.hidden,
        )
        return BatchChange(fields = fields, release = current != null, link = link)
    }

    private fun findLinkableOperation(importData: ImportData, operationId: UUID): Operation {
        val operation = operationRepository.find(operationId)
        val account = importData.account
        if (operation.accountFrom.id != account.id && operation.accountTo.id != account.id) {
            throw badRequestException("Operation does not belong to the import account")
        }
        val currency = importData.currency
        if (currency != null && operation.amountFrom.currency != currency && operation.amountTo.currency != currency) {
            throw badRequestException("Operation currency does not match the import")
        }
        return operation
    }

    private fun rejectTakenLinks(
        id: UUID,
        changes: List<BatchChange>,
        errors: MutableMap<UUID, String>,
    ): List<BatchChange> {
        val linked = importDataEntryRepository.findLinkedOperationIds(id).toSet()
        var accepted = changes
        while (true) {
            val released = accepted.filter { it.release }
                .mapNotNull { it.fields.entry.operation?.id }
                .toSet()
            val taken = (linked - released).toMutableSet()
            val rejected = accepted.filter { change -> change.link != null && !taken.add(change.link.id!!) }
            if (rejected.isEmpty()) {
                return accepted
            }
            rejected.forEach { errors[it.fields.entry.id!!] = "Operation is already linked to another entry" }
            accepted = accepted - rejected.toSet()
        }
    }

    private fun findEditableImportData(id: UUID): ImportData {
        val importData = importDataRepository.find(id)
        if (importData.parsingStatus != ImportDataParsingStatus.DONE) {
            throw badRequestException("Import is not ready for editing")
        }
        return importData
    }

    private fun findImportEntry(importData: ImportData, entryId: UUID): ImportDataEntry {
        val entry = importDataEntryRepository.find(entryId)
        if (entry.importDataDay.importData.id != importData.id) {
            throw badRequestException("Entry does not belong to the import")
        }
        return entry
    }

    private fun prepareEntryChange(
        importData: ImportData,
        entry: ImportDataEntry,
        date: LocalDate,
        type: OperationType,
        amountFrom: Amount?,
        accountFromId: UUID?,
        amountTo: Amount?,
        accountToId: UUID?,
        description: String?,
        hidden: Boolean,
    ): EntryChange {
        val accountFrom = accountFromId?.let { accountRepository.find(it) }
        val accountTo = accountToId?.let { accountRepository.find(it) }
        validateEntryAccounts(importData.account, type, accountFrom, accountTo)
        return EntryChange(entry, date, type, amountFrom, accountFrom, amountTo, accountTo, description, hidden)
    }

    /** Returns whether the counter account (type, accountFrom or accountTo) changed (C-20, C-30). */
    private fun applyEntryChange(importData: ImportData, change: EntryChange): Boolean {
        val entry = change.entry
        if (entry.date != change.date) {
            moveToDay(importData, entry, change.date)
        }

        val counterpartChanged = entry.type != change.type ||
            entry.accountFrom?.id != change.accountFrom?.id ||
            entry.accountTo?.id != change.accountTo?.id
        if (counterpartChanged) {
            entry.autoAssignSource = null
            entry.autoAssignReason = null
        }

        entry.type = change.type
        entry.amountFrom = change.amountFrom
        entry.accountFrom = change.accountFrom
        entry.amountTo = change.amountTo
        entry.accountTo = change.accountTo
        entry.description = change.description
        entry.hidden = change.hidden
        entry.refreshValid()
        return counterpartChanged
    }

    // todo move to common place
    private fun validateEntryAccounts(
        importAccount: Account,
        type: OperationType,
        accountFrom: Account?,
        accountTo: Account?,
    ) {
        val counterpart = when (type) {
            OperationType.EXPENSE -> {
                if (accountFrom?.id != importAccount.id) {
                    throw badRequestException("Expense must be paid from the import account")
                }
                accountTo
            }
            OperationType.INCOME -> {
                if (accountTo?.id != importAccount.id) {
                    throw badRequestException("Income must be received to the import account")
                }
                accountFrom
            }
            OperationType.TRANSFER, OperationType.EXCHANGE -> when (importAccount.id) {
                accountFrom?.id -> accountTo
                accountTo?.id -> accountFrom
                else -> throw badRequestException("Import account must be one of the operation sides")
            }
        }

        val counterpartType = when (type) {
            OperationType.EXPENSE -> AccountType.EXPENSE
            OperationType.INCOME -> AccountType.INCOME
            OperationType.TRANSFER, OperationType.EXCHANGE -> AccountType.ACCOUNT
        }
        if (counterpart != null && counterpart.type != counterpartType) {
            throw badRequestException("Invalid counterpart account type for $type")
        }
        if (type == OperationType.TRANSFER && accountFrom != null && accountFrom.id == accountTo?.id) {
            throw badRequestException("Transfer accounts must differ")
        }
    }

    private fun moveToDay(importData: ImportData, entry: ImportDataEntry, date: LocalDate) {
        val oldDay = entry.importDataDay
        // calculateTotals iterates importData.days, so the collection is loaded up front and kept in
        // sync below instead of relying on queued changes of a lazy collection
        Hibernate.initialize(importData.days)
        val newDay = importDataDayRepository
            .findOne((ImportDataDay::importData eq importData) and (ImportDataDay::date eq date))
            .orElse(null)
            ?: importDataDayRepository.save(ImportDataDay(importData = importData, date = date))
                .also { importData.days.add(it) }

        // oldDay.entries is deliberately left untouched: it has orphanRemoval, so removing the entry
        // from that collection would delete the entry itself
        entry.importDataDay = newDay
        entry.date = date
        importDataEntryRepository.flush()

        // after the flush the old day's entries are read from the database, so deleting an emptied
        // day cascades to nothing but its totals
        if (!importDataEntryRepository.existsByImportDataDay(oldDay)) {
            importData.days.remove(oldDay)
        }
    }

    @Transactional
    fun updateParsingStatus(id: UUID, status: ImportDataParsingStatus, message: String? = null) {
        val importData = importDataRepository.find(id)
        importData.parsingStatus = status
        importData.message = message
    }

    fun delete(id: UUID) {
        importDataRepository.deleteById(id)
    }

    private class BatchChange(
        val fields: EntryChange,
        val release: Boolean,
        val link: Operation?,
    )

    private class EntryChange(
        val entry: ImportDataEntry,
        val date: LocalDate,
        val type: OperationType,
        val amountFrom: Amount?,
        val accountFrom: Account?,
        val amountTo: Amount?,
        val accountTo: Account?,
        val description: String?,
        val hidden: Boolean,
    )

    /** Key of auto-linking (L-03): date, direction over the import account and the amount on its side. */
    private data class LinkKey(
        val date: LocalDate,
        val direction: TransactionDirection,
        val amount: Amount,
    )

    private fun Operation.linkKeys(account: Account): List<LinkKey> = listOfNotNull(
        LinkKey(date, TransactionDirection.OUT, amountFrom).takeIf { accountFrom.id == account.id },
        LinkKey(date, TransactionDirection.IN, amountTo).takeIf { accountTo.id == account.id },
    )

    private fun ImportDataEntry.linkKeyOrNull(account: Account): LinkKey? {
        val date = date ?: return null
        return when {
            accountFrom?.id == account.id -> amountFrom?.let { LinkKey(date, TransactionDirection.OUT, it) }
            accountTo?.id == account.id -> amountTo?.let { LinkKey(date, TransactionDirection.IN, it) }
            else -> null
        }
    }

    /** Different transaction ids on both sides forbid the pair (L-06). */
    private fun ImportDataEntry.canLinkTo(operation: Operation): Boolean {
        val entryTransactionId = operationData.transactionId ?: return true
        val operationTransactionId = operation.operationData?.transactionId ?: return true
        return entryTransactionId == operationTransactionId
    }

    private fun OperationData.merchantKey(): String? = keyValues(merchant, counterparty).firstOrNull()

    private fun String?.sameAs(other: String?): Boolean = this != null && this == other

    private fun ImportDataEntry.isParsed(): Boolean =
        date != null && type != null && amountFrom != null && amountTo != null

    private fun ImportDataEntry.amountsForAccount(account: Account): List<Amount> = listOfNotNull(
        amountFrom?.takeIf { accountFrom == account }?.let { -it },
        amountTo?.takeIf { accountTo == account },
    )

    private fun List<Amount>.totalByCurrency(): Map<String, Amount> =
        groupBy { it.currency }.mapValues { (currency, amounts) -> amounts.sum(currency) }

    private fun List<Amount>.sum(currency: String): Amount =
        fold(emptyAmount(currency)) { total, amount -> total + amount }

    private companion object {
        const val MAX_BATCH_SIZE = 100
    }
}
