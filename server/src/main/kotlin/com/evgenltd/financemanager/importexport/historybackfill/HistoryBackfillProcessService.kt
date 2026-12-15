package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.ai.service.AiService
import com.evgenltd.financemanager.common.component.SkipLogging
import com.evgenltd.financemanager.common.util.badRequestException
import com.evgenltd.financemanager.importexport.service.ImportDataActionService
import com.evgenltd.financemanager.operation.entity.OperationData
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-time backfill of structured facts for the last year of history (C-06, C-13, C-17).
 *
 * Candidates are selected once per run and processed in batches; each batch is model call → embeddings →
 * one transaction. A batch error stops the run; a new run selects again and skips what is already filled.
 * Not logged by `LoggerAspect`: arguments carry raw rows and embedding vectors.
 */
@Service
@SkipLogging
@Transactional(propagation = Propagation.NEVER)
class HistoryBackfillProcessService(
    private val historyBackfillActionService: HistoryBackfillActionService,
    private val historyBackfillOpenAiClient: HistoryBackfillOpenAiClient,
    private val aiService: AiService,
    private val importDataActionService: ImportDataActionService,
    private val historyBackfillAsyncRunner: HistoryBackfillAsyncRunner,
) {

    private val log: Logger = LoggerFactory.getLogger(HistoryBackfillProcessService::class.java)

    private val running = AtomicBoolean(false)

    @Volatile
    private var status = HistoryBackfillStatusRecord()

    fun status(): HistoryBackfillStatusRecord = status

    /** Starts a run in the background unless one is already running. */
    fun start(batchSize: Int?, maxBatches: Int?): HistoryBackfillStartRecord {
        val size = batchSize ?: DEFAULT_BATCH_SIZE
        if (size !in 1..MAX_BATCH_SIZE) {
            throw badRequestException("Batch size must be between 1 and $MAX_BATCH_SIZE")
        }
        if (maxBatches != null && maxBatches < 1) {
            throw badRequestException("Max batches must be positive")
        }
        if (!running.compareAndSet(false, true)) {
            return HistoryBackfillStartRecord(started = false, status = status)
        }

        status = HistoryBackfillStatusRecord(
            running = true,
            startedAt = LocalDateTime.now(),
            batchSize = size,
            maxBatches = maxBatches,
        )
        try {
            historyBackfillAsyncRunner.run { run(size, maxBatches) }
        } catch (e: Exception) {
            finish(e)
            throw e
        }
        return HistoryBackfillStartRecord(started = true, status = status)
    }

    internal fun run(batchSize: Int, maxBatches: Int?) {
        try {
            val from = LocalDate.now().minusYears(1)
            val candidates = historyBackfillActionService.findCandidateIds(from)
            status = status.copy(candidates = candidates.size)
            log.info("History backfill: {} candidates since {}", candidates.size, from)

            candidates.chunked(batchSize)
                .let { if (maxBatches != null) it.take(maxBatches) else it }
                .forEach { ids ->
                    val outcome = runBatch(ids)
                    status = status.copy(
                        batches = status.batches + 1,
                        filled = status.filled + outcome.filled,
                        empty = status.empty + outcome.empty,
                        skipped = status.skipped + outcome.skipped,
                        alreadyFilled = status.alreadyFilled + outcome.alreadyFilled,
                    )
                    log.info("History backfill: batch {} done, {}", status.batches, outcome)
                }
            finish(null)
        } catch (e: Exception) {
            log.error("History backfill stopped", e)
            finish(e)
        }
    }

    internal fun runBatch(ids: List<UUID>): BatchOutcome {
        val items = historyBackfillActionService.loadItems(ids)
        val notLoaded = ids.size - items.size
        if (items.isEmpty()) {
            return BatchOutcome(alreadyFilled = notLoaded)
        }

        val itemsById = items.associateBy { it.id }
        val match = matchFacts(itemsById.keys, historyBackfillOpenAiClient.extract(items))
        if (match.unknown.isNotEmpty()) {
            log.warn("History backfill: unknown ids in the answer, ignored: {}", match.unknown)
        }
        if (match.duplicated.isNotEmpty()) {
            log.warn("History backfill: ids answered more than once, skipped: {}", match.duplicated)
        }
        if (match.missing.isNotEmpty()) {
            log.warn("History backfill: ids missing in the answer, skipped: {}", match.missing)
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
        val applied = historyBackfillActionService.applyBatch(updates)

        return BatchOutcome(
            filled = applied.filled,
            empty = applied.empty,
            skipped = match.duplicated.size + match.missing.size,
            alreadyFilled = notLoaded + applied.alreadyFilled,
        )
    }

    private fun finish(error: Exception?) {
        status = status.copy(
            running = false,
            finishedAt = LocalDateTime.now(),
            error = error?.let { it.message ?: it.javaClass.simpleName },
        )
        running.set(false)
        log.info("History backfill finished: {}", status)
    }

    internal data class BatchOutcome(
        val filled: Int = 0,
        val empty: Int = 0,
        val skipped: Int = 0,
        val alreadyFilled: Int = 0,
    )

}

/** Runs the backfill on the async executor, which carries the tenant of the request over. */
@Component
class HistoryBackfillAsyncRunner {

    @Async
    fun run(task: () -> Unit) {
        task()
    }

}
