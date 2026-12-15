package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.ai.service.AiService
import com.evgenltd.financemanager.common.component.SkipLogging
import com.evgenltd.financemanager.importexport.service.ImportDataActionService
import com.evgenltd.financemanager.operation.entity.OperationData
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * One-time backfill of structured facts for the last year of history (C-06, C-13, C-17).
 *
 * Drains `history_backfill_queue` in batches: model call → embeddings → one transaction that writes the facts,
 * replaces the hints and removes the batch from the queue. A batch error stops the run; the next application
 * start continues with what is left. Not logged by `LoggerAspect`: arguments carry raw rows and embedding vectors.
 */
@Service
@SkipLogging
@Transactional(propagation = Propagation.NEVER)
class HistoryBackfillProcessService(
    private val historyBackfillActionService: HistoryBackfillActionService,
    private val historyBackfillOpenAiClient: HistoryBackfillOpenAiClient,
    private val aiService: AiService,
    private val importDataActionService: ImportDataActionService,
    @Value("\${history-backfill.batch-size:$DEFAULT_BATCH_SIZE}")
    private val batchSize: Int,
) {

    private val log: Logger = LoggerFactory.getLogger(HistoryBackfillProcessService::class.java)

    fun run(): HistoryBackfillSummary {
        var summary = HistoryBackfillSummary()
        try {
            require(batchSize in 1..MAX_BATCH_SIZE) { "history-backfill.batch-size must be between 1 and $MAX_BATCH_SIZE" }

            var after = QUEUE_START
            while (true) {
                val ids = historyBackfillActionService.findQueued(after, batchSize)
                if (ids.isEmpty()) {
                    break
                }
                after = ids.last()

                val outcome = runBatch(ids)
                summary = summary.plus(outcome)
                log.info("History backfill: batch {} done, {}", summary.batches, outcome)
            }
        } catch (e: Exception) {
            log.error("History backfill stopped, the next start continues with the rest of the queue", e)
            summary = summary.copy(error = e.message ?: e.javaClass.simpleName)
        }

        if (summary.batches == 0 && summary.error == null) {
            log.info("History backfill: queue is empty, nothing to do")
        } else {
            log.info("History backfill finished: {}", summary)
        }
        return summary
    }

    internal fun runBatch(ids: List<UUID>): HistoryBackfillBatchOutcome {
        val items = historyBackfillActionService.loadItems(ids)
        val notLoaded = ids - items.map { it.id }.toSet()
        if (items.isEmpty()) {
            historyBackfillActionService.applyBatch(emptyList(), dequeue = ids)
            return HistoryBackfillBatchOutcome(alreadyFilled = notLoaded.size)
        }

        val itemsById = items.associateBy { it.id }
        val match = matchFacts(itemsById.keys, historyBackfillOpenAiClient.extract(items))
        if (match.unknown.isNotEmpty()) {
            log.warn("History backfill: unknown ids in the answer, ignored: {}", match.unknown)
        }
        if (match.duplicated.isNotEmpty()) {
            log.warn("History backfill: ids answered more than once, skipped, kept in the queue: {}", match.duplicated)
        }
        if (match.missing.isNotEmpty()) {
            log.warn("History backfill: ids missing in the answer, skipped, kept in the queue: {}", match.missing)
        }

        val matched = match.matched.entries.toList()
        val hintInputs = matched.map { (id, facts) ->
            OperationData(raw = itemsById.getValue(id).raw)
                .apply { applyFacts(facts) }
                .let { importDataActionService.hintInput(it) }
        }
        val vectors = aiService.embedding(hintInputs)
        check(vectors.size == hintInputs.size) {
            "Expected ${hintInputs.size} embeddings, got ${vectors.size}"
        }

        val updates = matched.mapIndexed { index, (id, facts) ->
            HistoryBackfillUpdate(
                operationDataId = id,
                facts = facts,
                hintInput = hintInputs[index],
                hintVector = vectors[index].vector,
            )
        }
        val applied = historyBackfillActionService.applyBatch(updates, dequeue = notLoaded + match.matched.keys)

        return HistoryBackfillBatchOutcome(
            filled = applied.filled,
            empty = applied.empty,
            skipped = match.duplicated.size + match.missing.size,
            alreadyFilled = notLoaded.size + applied.alreadyFilled,
        )
    }

    private companion object {
        /** The smallest uuid: the keyset of the first queue page. */
        val QUEUE_START = UUID(0, 0)
    }

}
