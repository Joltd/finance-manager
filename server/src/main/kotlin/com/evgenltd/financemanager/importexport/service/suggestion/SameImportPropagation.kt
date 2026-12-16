package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.importexport.entity.SuggestionSource

/**
 * State of an import entry as the same-import propagation sees it (CATEGORY_SUGGESTION.md, C-30).
 *
 * @param key exact key of the entry ([CategorySuggester.keyOf]: the noise tokens of the history and the import)
 * @param category the counter account of the entry
 * @param source [com.evgenltd.financemanager.importexport.entity.ImportDataEntry.autoAssignSource]
 * @param eligible an expense or an income, not linked to an operation and not hidden (as the suggestion, C-21)
 */
data class PropagationState<C>(
    val key: SuggestionKey?,
    val category: C?,
    val source: SuggestionSource?,
    val eligible: Boolean,
) {
    /** A category the user chose: the entries with the same key without a category follow it. */
    val isManualChoice: Boolean
        get() = eligible && key != null && category != null && source == null

    /** A category the entry got from a manual choice of another entry with its key. */
    val isPropagated: Boolean
        get() = eligible && key != null && source == SuggestionSource.SAME_IMPORT
}

/** The user changed the type or the counter account of [entry] in a batch; [before] is its state before the batch. */
data class ManualChange<E, C>(
    val entry: E,
    val before: PropagationState<C>,
)

/** A propagated [category] of an entry, null when the propagation clears it; [key] is the key it follows. */
data class PropagatedCategory<C>(
    val category: C?,
    val key: SuggestionKey,
) {
    /** Reason of the auto-assignment (C-18, C-30); null for a cleared category. */
    fun reason(): String? = category?.let { sameImportReason(key.value) }
}

/**
 * Same-import propagation of the manual category choices of a batch (C-30, C-31), in batch order.
 *
 * [entries] is the state of every entry of the import after the batch was applied; [changes] are the entries whose
 * type or counter account the user changed in the batch. For each change:
 *
 * - **release**: when the entry was a manual choice before and no longer is one with the same key and category,
 *   and no other entry is still that manual choice, the entries that followed it (propagated, same key, same
 *   category) take its new category when its key stayed the same, otherwise lose the category;
 * - **fill**: when the entry is a manual choice now, the eligible entries with its key without a category get it.
 *
 * The changed entries themselves are never touched: the user has just set them. A category of the cascade or of
 * a manual choice is never overwritten, a propagated category propagates nothing further.
 *
 * Returns the new category of every entry the propagation changed.
 */
fun <E, C> propagateChoices(
    entries: Map<E, PropagationState<C>>,
    changes: List<ManualChange<E, C>>,
): Map<E, PropagatedCategory<C>> {
    val state = entries.toMutableMap()
    val changed = changes.map { it.entry }.toSet()
    val result = linkedMapOf<E, PropagatedCategory<C>>()

    fun propagate(entry: E, category: C?, key: SuggestionKey) {
        state[entry] = state.getValue(entry).copy(
            category = category,
            source = category?.let { SuggestionSource.SAME_IMPORT },
        )
        result[entry] = PropagatedCategory(category, key)
    }

    fun targets(predicate: (PropagationState<C>) -> Boolean): List<E> =
        state.filter { (entry, entryState) -> entry !in changed && entryState.eligible && predicate(entryState) }
            .keys
            .toList()

    changes.forEach { change ->
        val before = change.before
        val after = state[change.entry] ?: return@forEach

        val beforeKey = before.key
        if (before.isManualChoice && beforeKey != null &&
            !(after.isManualChoice && after.key == beforeKey && after.category == before.category)
        ) {
            val stillChosen = state.values.any {
                it.isManualChoice && it.key == beforeKey && it.category == before.category
            }
            if (!stillChosen) {
                val replacement = after.category.takeIf { after.isManualChoice && after.key == beforeKey }
                targets { it.isPropagated && it.key == beforeKey && it.category == before.category }
                    .forEach { propagate(it, replacement, beforeKey) }
            }
        }

        val afterKey = after.key
        if (after.isManualChoice && afterKey != null) {
            targets { it.key == afterKey && it.category == null }
                .forEach { propagate(it, after.category, afterKey) }
        }
    }
    return result
}

/**
 * Reason of a propagated category (C-18, C-30), without the category name and without a count of entries: the count
 * would go stale with the next choice. Example: `chosen for another entry with "pyaterochka"`.
 */
fun sameImportReason(keyValue: String): String = "chosen for another entry with \"${shortenFeature(keyValue)}\""

/** Keeps a reason within the `varchar(255)` columns (C-18). */
internal fun shortenFeature(value: String): String =
    if (value.length > MAX_FEATURE_LENGTH) value.take(MAX_FEATURE_LENGTH - 1) + "…" else value

private const val MAX_FEATURE_LENGTH = 100
