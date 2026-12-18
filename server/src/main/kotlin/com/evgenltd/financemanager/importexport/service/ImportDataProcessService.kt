package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.record.BalanceCalculationCompleted
import com.evgenltd.financemanager.common.service.LockService
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataEntryBatchResult
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.service.OperationProcessService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * The only place where the import processes are composed from the step services: the initial import runs every
 * step in its own transaction; the batch and the commit run their steps in one transaction of [transactionTemplate]
 * (the agreed exception to [Propagation.NEVER] of this class). Every process holds the lock of the import.
 */
@Service
@Transactional(propagation = Propagation.NEVER)
class ImportDataProcessService(
    private val importDataService: ImportDataService,
    private val importDataPreparationService: ImportDataPreparationService,
    private val importDataLinkingService: ImportDataLinkingService,
    private val importDataSuggestionService: ImportDataSuggestionService,
    private val importDataTotalsService: ImportDataTotalsService,
    private val importDataEditService: ImportDataEditService,
    private val importDataCommitService: ImportDataCommitService,
    private val importDataEventService: ImportDataEventService,
    private val importDataRepository: ImportDataRepository,
    private val operationProcessService: OperationProcessService,
    private val lockService: LockService,
    private val transactionTemplate: TransactionTemplate,
) {

    private val log: Logger = LoggerFactory.getLogger(ImportDataProcessService::class.java)

    @Async
    fun beginNewImport(id: UUID, filename: String) {
        withTryLock(id) {
            try {
                updateParsingStatus(id, ImportDataParsingStatus.PARSING)
                val parsedEntries = importDataPreparationService.parseImportData(id, filename)
                if (parsedEntries.isEmpty()) {
                    updateParsingStatus(id, ImportDataParsingStatus.FAILED, "No transaction entries were parsed")
                    return@withTryLock
                }

                updateParsingStatus(id, ImportDataParsingStatus.PREPARATION)
                importDataPreparationService.prepareImportData(id, parsedEntries)

                // runs once, before the suggestion, so the cascade skips linked entries (AUTO_LINKING.md, L-01, L-02)
                updateParsingStatus(id, ImportDataParsingStatus.LINKING)
                importDataLinkingService.linkEntries(id)

                // the exact key and weak features suggest the category; the hint embeddings were measured
                // and dropped (CATEGORY_SUGGESTION.md, C-33)
                updateParsingStatus(id, ImportDataParsingStatus.SUGGESTION)
                importDataSuggestionService.suggestCategories(id)

                updateParsingStatus(id, ImportDataParsingStatus.CALCULATION)
                importDataTotalsService.calculateTotals(id)

                updateParsingStatus(id, ImportDataParsingStatus.DONE)
            } catch (e: Exception) {
                updateParsingStatus(id, ImportDataParsingStatus.FAILED, e.message ?: "Unknown import error")
                log.error("Unable to import data", e)
            }
        }
    }

    fun commit(id: UUID) {
        val changes = withLock(id) {
            inTransaction {
                val changes = importDataCommitService.commit(id)
                if (changes.isNotEmpty()) {
                    importDataTotalsService.calculateTotals(id)
                }
                changes
            }
        }
        operationProcessService.notifyChanges(changes)

        // the client reloads the entries itself after commit (D-59), only the import channel is notified (D-20)
        importDataEventService.importData(id)
    }

    /**
     * Batch edit, then the same-import propagation of the changed categories (C-30) and the totals, in one
     * transaction. Sends no SSE events: the client reloads the affected days itself (D-20).
     */
    fun updateEntries(id: UUID, records: List<ImportDataEntryRecord>): ImportDataEntryBatchResult =
        withLock(id) {
            inTransaction {
                val edit = importDataEditService.updateEntries(id, records)
                if (edit.changed) {
                    importDataSuggestionService.propagateChoices(id, edit.choices)
                    importDataTotalsService.calculateTotals(id)
                }
                ImportDataEntryBatchResult(edit.errors)
            }
        }

    /** The client fetches the import itself after the request; other tabs learn it from the import channel. */
    fun saveActualBalance(id: UUID, balance: Amount) {
        withLock(id) {
            importDataService.saveActualBalance(id, balance)
        }
        importDataEventService.importData(id)
    }

    fun delete(id: UUID) {
        withLock(id) {
            importDataService.delete(id)
        }
    }

    @EventListener
    fun balanceCalculationCompleted(event: BalanceCalculationCompleted) {
        importDataRepository.findByAccountId(event.accountId)
            .forEach { importDataEventService.importData(it.id!!) }
    }

    private fun updateParsingStatus(id: UUID, status: ImportDataParsingStatus, message: String? = null) {
        importDataService.updateParsingStatus(id, status, message)
        importDataEventService.importData(id)
    }

    private fun withTryLock(id: UUID, block: () -> Unit): Boolean =
        lockService.withTryLockEntity(
            entityName = ImportData::class.simpleName!!,
            id = id,
            block = block,
        )

    private fun <T> withLock(id: UUID, block: () -> T): T =
        lockService.withLockEntity(
            entityName = ImportData::class.simpleName!!,
            id = id,
            block = block,
        )

    private fun <T : Any> inTransaction(block: () -> T): T = transactionTemplate.execute { block() }!!
}
