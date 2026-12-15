package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.operation.entity.OperationData
import java.util.UUID

/*
 * One-time backfill of structured facts for old history (CATEGORY_SUGGESTION.md, C-06, C-13, C-17).
 * The whole package, prompts/openai/history-backfill.txt and the queue table are removed at stage 2.1.
 */

const val DEFAULT_BATCH_SIZE = 50
const val MAX_BATCH_SIZE = 200

/** Column length of the structured fields in `operation_data` and of `embeddings.input`. */
internal const val MAX_FIELD_LENGTH = 255

/** A record sent to the model. */
data class HistoryBackfillItem(
    val id: UUID,
    val account: String?,
    val raw: String,
)

/** Facts returned by the model for one record; `id` is kept as text because the model may return garbage. */
data class HistoryFacts(
    val id: String,
    val transactionId: String? = null,
    val mcc: String? = null,
    val bankType: String? = null,
    val bankCategory: String? = null,
    val merchant: String? = null,
    val counterparty: String? = null,
    val purpose: String? = null,
)

data class HistoryFactsMatch(
    val matched: Map<UUID, HistoryFacts>,
    /** Ids from the answer that were not requested or are not UUIDs. */
    val unknown: List<String>,
    /** Requested ids answered more than once: ambiguous, skipped. */
    val duplicated: Set<UUID>,
    /** Requested ids without an answer. */
    val missing: Set<UUID>,
)

/** Matches the model answer to the requested records strictly by id. */
fun matchFacts(requested: Collection<UUID>, results: List<HistoryFacts>): HistoryFactsMatch {
    val requestedIds = requested.toSet()
    val unknown = mutableListOf<String>()
    val byId = mutableMapOf<UUID, MutableList<HistoryFacts>>()
    results.forEach { facts ->
        val id = runCatching { UUID.fromString(facts.id.trim()) }.getOrNull()
        if (id == null || id !in requestedIds) {
            unknown += facts.id
        } else {
            byId.getOrPut(id) { mutableListOf() } += facts
        }
    }
    val duplicated = byId.filterValues { it.size > 1 }.keys
    return HistoryFactsMatch(
        matched = byId.filterValues { it.size == 1 }.mapValues { it.value.single() },
        unknown = unknown,
        duplicated = duplicated,
        missing = requestedIds - byId.keys,
    )
}

/** Same set of fields as the queue selection in `V79__History-backfill-queue.sql`. */
fun OperationData.hasNoFacts(): Boolean = listOf(transactionId, mcc, bankType, bankCategory, merchant, counterparty, purpose)
    .all { it.isNullOrBlank() }

fun HistoryFacts.isEmpty(): Boolean = listOf(transactionId, mcc, bankType, bankCategory, merchant, counterparty, purpose)
    .all { it.isNullOrBlank() }

/** Writes the facts into the data: trimmed, blank as null, cut to the column length. */
fun OperationData.applyFacts(facts: HistoryFacts) {
    transactionId = facts.transactionId.normalizedFact()
    mcc = facts.mcc.normalizedFact()
    bankType = facts.bankType.normalizedFact()
    bankCategory = facts.bankCategory.normalizedFact()
    merchant = facts.merchant.normalizedFact()
    counterparty = facts.counterparty.normalizedFact()
    purpose = facts.purpose.normalizedFact()
}

private fun String?.normalizedFact(): String? = this?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_FIELD_LENGTH)

/** What to write for one record in a batch transaction. */
data class HistoryBackfillUpdate(
    val operationDataId: UUID,
    val facts: HistoryFacts,
    val hintInput: String,
    val hintVector: FloatArray,
)


data class HistoryBackfillApplyResult(
    val filled: Int,
    val empty: Int,
    /** Records that got facts after they were queued: left untouched. */
    val alreadyFilled: Int,
)

data class HistoryBackfillBatchOutcome(
    /** Records the model returned facts for. */
    val filled: Int = 0,
    /** Records the model returned with all facts null: hint is recomputed from raw, record leaves the queue. */
    val empty: Int = 0,
    /** Records with a duplicated or missing id in the answer: kept in the queue for the next start. */
    val skipped: Int = 0,
    /** Records that got facts or lost their operation after they were queued: leave the queue untouched. */
    val alreadyFilled: Int = 0,
)

data class HistoryBackfillSummary(
    val batches: Int = 0,
    val filled: Int = 0,
    val empty: Int = 0,
    val skipped: Int = 0,
    val alreadyFilled: Int = 0,
    val error: String? = null,
) {
    fun plus(outcome: HistoryBackfillBatchOutcome): HistoryBackfillSummary = copy(
        batches = batches + 1,
        filled = filled + outcome.filled,
        empty = empty + outcome.empty,
        skipped = skipped + outcome.skipped,
        alreadyFilled = alreadyFilled + outcome.alreadyFilled,
    )
}
