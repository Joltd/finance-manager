package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.operation.entity.Operation
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Database side of the history backfill (C-13, C-17): the queue, loading and the per-batch transaction. */
@Service
class HistoryBackfillActionService(
    private val historyBackfillRepository: HistoryBackfillRepository,
) {

    @Transactional(readOnly = true)
    fun findQueued(after: UUID, limit: Int): List<UUID> = historyBackfillRepository.findQueued(after, limit)

    /** Records for the model; data that got facts after it was queued (or lost its operation) is left out. */
    @Transactional(readOnly = true)
    fun loadItems(ids: List<UUID>): List<HistoryBackfillItem> {
        val operations = historyBackfillRepository.findOperations(ids)
            .associateBy { it.operationData!!.id!! }
        return ids.mapNotNull { id ->
            val operation = operations[id] ?: return@mapNotNull null
            val data = operation.operationData!!
            if (!data.hasNoFacts() || data.raw.isBlank()) {
                return@mapNotNull null
            }
            HistoryBackfillItem(id = id, account = operation.accountContext(), raw = data.raw)
        }
    }

    /**
     * One transaction per batch: writes the facts of every record and removes [dequeue] from the queue. Data that
     * got facts after it was queued is not touched.
     */
    @Transactional
    fun applyBatch(updates: List<HistoryBackfillUpdate>, dequeue: Collection<UUID>): HistoryBackfillApplyResult {
        if (dequeue.isNotEmpty()) {
            historyBackfillRepository.dequeue(dequeue)
        }
        if (updates.isEmpty()) {
            return HistoryBackfillApplyResult(filled = 0, empty = 0, alreadyFilled = 0)
        }

        val data = historyBackfillRepository.findOperationData(updates.map { it.operationDataId })
            .associateBy { it.id!! }
        var filled = 0
        var empty = 0
        var alreadyFilled = 0

        updates.forEach { update ->
            val operationData = data[update.operationDataId] ?: return@forEach
            if (!operationData.hasNoFacts()) {
                alreadyFilled++
                return@forEach
            }

            operationData.applyFacts(update.facts)

            if (update.facts.isEmpty()) empty++ else filled++
        }

        return HistoryBackfillApplyResult(filled = filled, empty = empty, alreadyFilled = alreadyFilled)
    }

    /** Bank context for the model: the bank account(s) of the operation with their parser. */
    private fun Operation.accountContext(): String? = listOf(accountFrom, accountTo)
        .filter { it.type == AccountType.ACCOUNT }
        .distinctBy { it.id }
        .sortedByDescending { it.parser != null }
        .joinToString(", ") { it.describe() }
        .ifBlank { null }

    private fun Account.describe(): String = parser?.let { "$name ($it)" } ?: name

}
