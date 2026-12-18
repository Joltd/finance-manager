package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.repository.and
import com.evgenltd.financemanager.common.repository.eq
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.common.util.badRequestException
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.repository.ImportDataDayRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.repository.OperationRepository
import org.hibernate.Hibernate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

/**
 * Batch edit of import entries (IMPORT_BATCH_UPDATE.md): validates and applies the snapshots. The same-import
 * propagation and the totals run after it, in the same transaction, composed by [ImportDataProcessService].
 */
@Service
class ImportDataEditService(
    private val importDataRepository: ImportDataRepository,
    private val importDataDayRepository: ImportDataDayRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val operationRepository: OperationRepository,
    private val accountRepository: AccountRepository,
) {

    @Transactional
    fun updateEntries(id: UUID, records: List<ImportDataEntryRecord>): ImportDataEdit {
        if (records.size > MAX_BATCH_SIZE) {
            throw badRequestException("Batch must not contain more than $MAX_BATCH_SIZE entries")
        }
        if (records.distinctBy { it.id }.size != records.size) {
            throw badRequestException("Batch contains duplicate entries")
        }
        val importData = importDataRepository.findEditable(id)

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
        if (changes.isEmpty()) {
            return ImportDataEdit(errors = errors, changed = false, choices = emptyList())
        }

        // states before the batch, for the same-import propagation (C-30)
        val before = changes.map { it.fields.entry.categoryChoice() }
        changes.filter { it.release }.forEach { it.fields.entry.operation = null }
        val choices = changes.zip(before)
            .mapNotNull { (change, choice) -> choice.takeIf { applyEntryChange(importData, change.fields) } }
        changes.forEach { change -> change.link?.let { change.fields.entry.operation = it } }
        return ImportDataEdit(errors = errors, changed = true, choices = choices)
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
        // the totals recalculated after the batch (ImportDataTotalsService.calculateTotals) iterate importData.days,
        // so the collection is loaded up front and kept in sync below instead of relying on queued changes of a lazy
        // collection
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

    private companion object {
        const val MAX_BATCH_SIZE = 100
    }
}

/**
 * Result of [ImportDataEditService.updateEntries]: [errors] of the rejected entries; [changed] tells whether the batch
 * applied anything; [choices] are the entries whose type or counter account changed, with their state before the
 * batch, for the same-import propagation (C-30).
 */
class ImportDataEdit(
    val errors: Map<UUID, String>,
    val changed: Boolean,
    val choices: List<CategoryChoice>,
)

/** The import, rejected while its processing is not done. */
internal fun ImportDataRepository.findEditable(id: UUID): ImportData {
    val importData = find(id)
    if (importData.parsingStatus != ImportDataParsingStatus.DONE) {
        throw badRequestException("Import is not ready for editing")
    }
    return importData
}
