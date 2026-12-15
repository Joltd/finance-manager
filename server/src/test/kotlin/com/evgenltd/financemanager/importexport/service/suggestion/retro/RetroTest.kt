package com.evgenltd.financemanager.importexport.service.suggestion.retro

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.service.suggestion.CategoryCandidate
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggester
import com.evgenltd.financemanager.importexport.service.suggestion.LabeledOperation
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionFacts
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionParameters
import java.time.LocalDate
import kotlin.math.sqrt

/**
 * Retro test of the category suggestion (CATEGORY_SUGGESTION.md, stage 4): pure functions over [CategorySuggester],
 * generic in the category like the suggester itself. The database runner is [RetroTestApplication].
 */

/**
 * A labeled operation as the retro test sees it.
 *
 * @param tenant the history of one tenant never meets the history of another
 * @param batch the simulated import the operation would arrive in (own account and month): the values of the
 * whole batch join the noise samples of its suggestions, as the entries of a real import do (C-16, C-21)
 * @param testable false for an operation whose category the suggester itself assigned: testing on it is circular;
 * it stays in the history
 */
data class RetroOperation<C>(
    val tenant: String,
    val date: LocalDate,
    val facts: SuggestionFacts,
    val category: C,
    val batch: String,
    val testable: Boolean = true,
) {
    /** The operation has any fact the cascade looks at; without them it has no key, mcc or bank category. */
    val hasFacts: Boolean
        get() = listOf(facts.merchant, facts.counterparty, facts.mcc, facts.bankCategory).any { !it.isNullOrBlank() }
}

/**
 * What the cascade gave one test operation before the auto-assignment thresholds: the candidates of every source
 * apart ([bySource]) and merged as the UI gets them ([candidates]); [key] is the normalized exact key value.
 */
data class RetroObservation<C>(
    val operation: RetroOperation<C>,
    val key: String?,
    val bySource: Map<SuggestionSource, List<CategoryCandidate<C>>>,
    val candidates: List<CategoryCandidate<C>>,
) {
    val actual: C get() = operation.category

    fun leader(source: SuggestionSource): CategoryCandidate<C>? = bySource[source]?.firstOrNull()
}

/**
 * Time-split replay: every testable operation dated within `[testFrom, testTo]` gets a suggestion built only from
 * the operations of its tenant **strictly before its date**: `asOf` is the day before, so the history window is the
 * year before that date (C-21), and the noise tokens come from that past and the operation's batch.
 *
 * The thresholds of auto-assignment in [parameters] do not matter here: [sweepThresholds] applies them later to
 * the same observations. Operations of one tenant, date and batch share a suggester. Runs in parallel.
 */
fun <C> replay(
    operations: Collection<RetroOperation<C>>,
    testFrom: LocalDate,
    testTo: LocalDate,
    parameters: SuggestionParameters,
): List<RetroObservation<C>> {
    val points = operations.groupBy { it.tenant }.flatMap { (_, tenantOperations) ->
        val sorted = tenantOperations.sortedBy { it.date }
        val batches = sorted.groupBy { it.batch }
        sorted
            .filter { it.testable && !it.date.isBefore(testFrom) && !it.date.isAfter(testTo) }
            .groupBy { it.date to it.batch }
            .map { (dateBatch, tests) -> ReplayPoint(dateBatch.first, tests, sorted, batches.getValue(dateBatch.second)) }
    }

    return points.parallelStream()
        .map { it.observe(parameters) }
        .toList()
        .flatten()
        .sortedWith(compareBy<RetroObservation<C>> { it.operation.tenant }.thenBy { it.operation.date })
}

private class ReplayPoint<C>(
    val date: LocalDate,
    val tests: List<RetroOperation<C>>,
    val tenantHistory: List<RetroOperation<C>>,
    val batch: List<RetroOperation<C>>,
) {
    fun observe(parameters: SuggestionParameters): List<RetroObservation<C>> {
        val asOf = date.minusDays(1)
        val history = tenantHistory
            .takeWhile { it.date.isBefore(date) }
            .map { LabeledOperation(it.date, it.facts, it.category) }
        val suggester = CategorySuggester(history, batch.map { it.facts }, asOf, parameters)
        return tests.map { operation ->
            RetroObservation(
                operation = operation,
                key = suggester.keyOf(operation.facts)?.value,
                bySource = suggester.candidatesBySource(operation.facts),
                candidates = suggester.suggest(operation.facts).candidates,
            )
        }
    }
}

/** Auto-assignment over [total] test operations: [assigned] got a category by themselves, [correct] of them right. */
data class AutoAssignStats(val total: Int, val assigned: Int, val correct: Int) {
    val errors: Int get() = assigned - correct
    val coverage: Double get() = if (total == 0) 0.0 else assigned.toDouble() / total
    val precision: Double get() = if (assigned == 0) Double.NaN else correct.toDouble() / assigned

    /** Lower bound of the 95% Wilson interval of [precision]: how far a small sample lets it fall. */
    val precisionLowerBound: Double
        get() {
            if (assigned == 0) return Double.NaN
            val n = assigned.toDouble()
            val p = precision
            val z2 = WILSON_Z * WILSON_Z
            val center = p + z2 / (2 * n)
            val margin = WILSON_Z * sqrt(p * (1 - p) / n + z2 / (4 * n * n))
            return (center - margin) / (1 + z2 / n)
        }

    private companion object {
        const val WILSON_Z = 1.96
    }
}

/**
 * Auto-assignment if the leader of [source] assigned its category under the thresholds of [parameters], decided
 * by the production rule [SuggestionParameters.autoAssigns]. In production only [SuggestionSource.EXACT_KEY]
 * assigns (C-18); other sources here answer "what if".
 */
fun <C> autoAssignStats(
    observations: Collection<RetroObservation<C>>,
    parameters: SuggestionParameters,
    source: SuggestionSource = SuggestionSource.EXACT_KEY,
): AutoAssignStats {
    val assigned = observations.mapNotNull { observation ->
        observation.leader(source)?.takeIf { parameters.autoAssigns(it) }?.let { it.category == observation.actual }
    }
    return AutoAssignStats(observations.size, assigned.size, assigned.count { it })
}

/**
 * "What if" a weak [fallback] source assigned too, where the exact key under [exact] did not: the leader of the
 * fallback assigns under the thresholds of [fallbackParameters]. Production does not do it (C-18).
 */
fun <C> cascadeStats(
    observations: Collection<RetroObservation<C>>,
    exact: SuggestionParameters,
    fallback: SuggestionSource,
    fallbackParameters: SuggestionParameters,
): AutoAssignStats {
    val assigned = observations.mapNotNull { observation ->
        val leader = observation.leader(SuggestionSource.EXACT_KEY)?.takeIf { exact.autoAssigns(it) }
            ?: observation.leader(fallback)?.takeIf { fallbackParameters.autoAssigns(it) }
        leader?.let { it.category == observation.actual }
    }
    return AutoAssignStats(observations.size, assigned.size, assigned.count { it })
}

/**
 * Suggestions over [total] test operations: [covered] got any candidate, the right category was the first for
 * [top1] and among the first five for [top5].
 */
data class SuggestionStats(val total: Int, val covered: Int, val top1: Int, val top5: Int) {
    fun share(count: Int): Double = if (total == 0) 0.0 else count.toDouble() / total
}

/** Suggestions of one [source] on its own. */
fun <C> sourceStats(observations: Collection<RetroObservation<C>>, source: SuggestionSource): SuggestionStats =
    suggestionStats(observations) { it.bySource[source].orEmpty() }

/** Suggestions merged from all sources, as the entry gets them (C-19). */
fun <C> mergedStats(observations: Collection<RetroObservation<C>>): SuggestionStats =
    suggestionStats(observations) { it.candidates }

private fun <C> suggestionStats(
    observations: Collection<RetroObservation<C>>,
    candidates: (RetroObservation<C>) -> List<CategoryCandidate<C>>,
): SuggestionStats {
    var covered = 0
    var top1 = 0
    var top5 = 0
    observations.forEach { observation ->
        val categories = candidates(observation).map { it.category }
        if (categories.isNotEmpty()) covered++
        if (categories.firstOrNull() == observation.actual) top1++
        if (observation.actual in categories.take(TOP)) top5++
    }
    return SuggestionStats(observations.size, covered, top1, top5)
}

private const val TOP = 5

/** Leaders of a source with confidence in `[from, to)`: [count] of them, [correct] right. */
data class CalibrationBucket(val from: Double, val to: Double, val count: Int, val correct: Int) {
    val accuracy: Double get() = if (count == 0) Double.NaN else correct.toDouble() / count
}

/** How often the leader of [source] is right, by its confidence: are the confidences of the sources comparable (C-19)? */
fun <C> calibration(
    observations: Collection<RetroObservation<C>>,
    source: SuggestionSource,
    edges: List<Double> = listOf(0.0, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 1.0),
): List<CalibrationBucket> {
    val leaders = observations.mapNotNull { observation ->
        observation.leader(source)?.let { it.confidence to (it.category == observation.actual) }
    }
    return edges.indices.map { index ->
        val from = edges[index]
        val to = edges.getOrNull(index + 1) ?: Double.POSITIVE_INFINITY
        // the last bucket holds the leaders with confidence 1 exactly
        val inBucket = leaders.filter { (confidence, _) -> confidence >= from && confidence < to }
        CalibrationBucket(from, to, inBucket.size, inBucket.count { it.second })
    }
}

/** Auto-assignment under one pair of thresholds. */
data class ThresholdPoint(val minKeyOperations: Int, val minLeaderShare: Double, val stats: AutoAssignStats)

/** Every pair of [minKeyOperations] and [minLeaderShare] over the same observations. */
fun <C> sweepThresholds(
    observations: Collection<RetroObservation<C>>,
    minKeyOperations: List<Int>,
    minLeaderShare: List<Double>,
): List<ThresholdPoint> = minKeyOperations.flatMap { operations ->
    minLeaderShare.map { share ->
        val parameters = SuggestionParameters(minKeyOperations = operations, minLeaderShare = share)
        ThresholdPoint(operations, share, autoAssignStats(observations, parameters))
    }
}

/**
 * The point with the most coverage at a precision of at least [targetPrecision]: a wrong auto-assignment is worse
 * than none. Ties go to the higher precision, then to the stricter thresholds. Null when no point reaches it.
 * [precision] is the measure compared with the target: the point estimate or, stricter on a small sample,
 * [AutoAssignStats.precisionLowerBound].
 */
fun bestPoint(
    points: Collection<ThresholdPoint>,
    targetPrecision: Double,
    precision: (AutoAssignStats) -> Double = { it.precision },
): ThresholdPoint? = points
    .filter { it.stats.assigned > 0 && precision(it.stats) >= targetPrecision }
    .maxWithOrNull(
        compareBy<ThresholdPoint> { it.stats.assigned }
            .thenBy { it.stats.precision }
            .thenBy { it.minKeyOperations }
            .thenBy { it.minLeaderShare },
    )

/** One combination of the parameters that change the suggester itself (half-life, noise), swept over the thresholds. */
data class GridResult(
    val parameters: SuggestionParameters,
    val points: List<ThresholdPoint>,
    val best: ThresholdPoint?,
)

/**
 * Grid search: a replay for each of [constructions] (the thresholds in them are ignored), and over each replay every
 * pair of thresholds; [GridResult.best] is the [bestPoint] of the combination.
 */
fun <C> gridSearch(
    operations: Collection<RetroOperation<C>>,
    testFrom: LocalDate,
    testTo: LocalDate,
    constructions: List<SuggestionParameters>,
    minKeyOperations: List<Int>,
    minLeaderShare: List<Double>,
    targetPrecision: Double,
    precision: (AutoAssignStats) -> Double = { it.precision },
): List<GridResult> = constructions.map { parameters ->
    val observations = replay(operations, testFrom, testTo, parameters)
    val points = sweepThresholds(observations, minKeyOperations, minLeaderShare)
    GridResult(parameters, points, bestPoint(points, targetPrecision, precision))
}
