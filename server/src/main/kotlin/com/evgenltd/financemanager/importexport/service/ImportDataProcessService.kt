package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.record.BalanceCalculationCompleted
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataEntryBatchResult
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggestionService
import com.evgenltd.financemanager.operation.service.OperationProcessService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional(propagation = Propagation.NEVER)
class ImportDataProcessService(
    private val importDataActionService: ImportDataActionService,
    private val importDataEventService: ImportDataEventService,
    private val importDataRepository: ImportDataRepository,
    private val operationProcessService: OperationProcessService,
    private val categorySuggestionService: CategorySuggestionService,
) {

    private val log: Logger = LoggerFactory.getLogger(ImportDataProcessService::class.java)

    @Async
    fun beginNewImport(id: UUID, filename: String) {
        importDataActionService.withTryLock(id) {
            try {
                updateParsingStatus(id, ImportDataParsingStatus.PARSING)
                val parsedEntries = importDataActionService.parseImportData(id, filename)
                if (parsedEntries.isEmpty()) {
                    updateParsingStatus(id, ImportDataParsingStatus.FAILED, "No transaction entries were parsed")
                    return@withTryLock
                }

                updateParsingStatus(id, ImportDataParsingStatus.PREPARATION)
                importDataActionService.prepareImportData(id, parsedEntries)

                // runs once, before the suggestion, so the cascade skips linked entries (AUTO_LINKING.md, L-01, L-02)
                updateParsingStatus(id, ImportDataParsingStatus.LINKING)
                importDataActionService.linkEntries(id)

                // the exact key and weak features suggest the category; the hint embeddings were measured
                // and dropped (CATEGORY_SUGGESTION.md, C-33)
                updateParsingStatus(id, ImportDataParsingStatus.SUGGESTION)
                categorySuggestionService.suggestCategories(id)

                updateParsingStatus(id, ImportDataParsingStatus.CALCULATION)
                importDataActionService.calculateTotals(id)

                updateParsingStatus(id, ImportDataParsingStatus.DONE)
            } catch (e: Exception) {
                updateParsingStatus(id, ImportDataParsingStatus.FAILED, e.message ?: "Unknown import error")
                log.error("Unable to import data", e)
            }
        }
    }

    fun commit(id: UUID) {
        val changes = importDataActionService.withLock(id) {
            importDataActionService.commit(id)
        }
        operationProcessService.notifyChanges(changes)

        // the client reloads the entries itself after commit (D-59), only the import channel is notified (D-20)
        importDataEventService.importData(id)
    }

    /** Sends no SSE events: the client reloads the affected days itself (D-20). */
    fun updateEntries(id: UUID, records: List<ImportDataEntryRecord>): ImportDataEntryBatchResult =
        importDataActionService.withLock(id) {
            importDataActionService.updateEntries(id, records)
        }

    /** The client fetches the import itself after the request; other tabs learn it from the import channel. */
    fun saveActualBalance(id: UUID, balance: Amount) {
        importDataActionService.withLock(id) {
            importDataActionService.saveActualBalance(id, balance)
        }
        importDataEventService.importData(id)
    }

    fun delete(id: UUID) {
        importDataActionService.withLock(id) {
            importDataActionService.delete(id)
        }
    }

    @EventListener
    fun balanceCalculationCompleted(event: BalanceCalculationCompleted) {
        importDataRepository.findByAccountId(event.accountId)
            .forEach { importDataEventService.importData(it.id!!) }
    }

    private fun updateParsingStatus(id: UUID, status: ImportDataParsingStatus, message: String? = null) {
        importDataActionService.updateParsingStatus(id, status, message)
        importDataEventService.importData(id)
    }
}
