package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import java.text.Normalizer
import java.time.LocalDate
import java.time.Period
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.pow

/**
 * Facts of an operation or an import entry the cascade looks at (CATEGORY_SUGGESTION.md, «Каскад источников»).
 * The account of the import is not among them: the statistics are shared across accounts (C-05).
 */
data class SuggestionFacts(
    val type: OperationType?,
    val merchant: String? = null,
    val counterparty: String? = null,
    val mcc: String? = null,
    val bankCategory: String? = null,
)

fun suggestionFacts(type: OperationType?, data: OperationData): SuggestionFacts = SuggestionFacts(
    type = type,
    merchant = data.merchant,
    counterparty = data.counterparty,
    mcc = data.mcc,
    bankCategory = data.bankCategory,
)

/** An operation of the history labeled by the user: its facts and its category (counter account). */
data class LabeledOperation<C>(
    val date: LocalDate,
    val facts: SuggestionFacts,
    val category: C,
)

/**
 * All thresholds and settings of the cascade in one place (C-09); final values come from the retro tests of
 * stage 4 and of CQ-08 (C-28), together with the noise thresholds (C-16).
 *
 * Auto-assignment goes down [AUTO_ASSIGN_ORDER]: the exact key, then the bank category, then the MCC; the leader of
 * the first source that passes the thresholds of its source assigns its category (C-28). A minimum of [NEVER]
 * operations turns a fallback source off ([withoutFallbacks]).
 *
 * @param historyPeriod operations older than this before the import date are not used (C-03)
 * @param halfLifeDays an operation this many days old weighs half as much as one of today (C-09)
 * @param minKeyOperations the exact key assigns a category only with at least this many operations
 * @param minLeaderShare ...and when the leading category has at least this share of the weight
 * @param minBankCategoryOperations where the exact key does not assign, the bank category does with at least this
 * many operations
 * @param minBankCategoryShare ...and when its leading category has at least this share of the weight
 * @param minMccOperations where neither the exact key nor the bank category assigns, the MCC does with at least this
 * many operations
 * @param minMccShare ...and when its leading category has at least this share of the weight
 * @param minCandidateShare a category with a smaller share of a source is not suggested
 * @param maxCandidates the most suggestions an entry gets
 */
data class SuggestionParameters(
    val historyPeriod: Period = Period.ofYears(1),
    val halfLifeDays: Double = 180.0,
    val minKeyOperations: Int = 1,
    val minLeaderShare: Double = 0.8,
    val minBankCategoryOperations: Int = 3,
    val minBankCategoryShare: Double = 0.9,
    val minMccOperations: Int = 5,
    val minMccShare: Double = 0.9,
    val minCandidateShare: Double = 0.1,
    val maxCandidates: Int = 5,
    val noise: NoiseTokenThresholds = NoiseTokenThresholds(),
) {
    /** Whether the leader of a source passes the thresholds of its source (C-02, C-19, C-28). */
    fun autoAssigns(leader: CategoryCandidate<*>): Boolean = when (leader.source) {
        SuggestionSource.EXACT_KEY -> leader.total >= minKeyOperations && leader.confidence >= minLeaderShare
        SuggestionSource.BANK_CATEGORY ->
            leader.total >= minBankCategoryOperations && leader.confidence >= minBankCategoryShare
        SuggestionSource.MCC -> leader.total >= minMccOperations && leader.confidence >= minMccShare
    }

    /**
     * The leader of the first source in [AUTO_ASSIGN_ORDER] that [autoAssigns], null when none does (C-28): a fallback
     * assigns wherever the sources before it did not, whether they had candidates or not.
     */
    fun <C> autoAssigned(bySource: Map<SuggestionSource, List<CategoryCandidate<C>>>): CategoryCandidate<C>? =
        AUTO_ASSIGN_ORDER.firstNotNullOfOrNull { source -> bySource[source]?.firstOrNull()?.takeIf { autoAssigns(it) } }

    /**
     * The suggestions of an entry (C-19): a category offered by several sources once, with the confidence of the
     * first source of [bySource] (priority order) that offers it; most confident first, at most [maxCandidates].
     */
    fun <C> merge(bySource: Map<SuggestionSource, List<CategoryCandidate<C>>>): List<CategoryCandidate<C>> =
        bySource.values.flatten()
            .distinctBy { it.category }
            .sortedWith(compareByDescending<CategoryCandidate<C>> { it.confidence }.thenByDescending { it.count })
            .take(maxCandidates)

    /** Only the exact key assigns, as before C-28. */
    fun withoutFallbacks(): SuggestionParameters = copy(minBankCategoryOperations = NEVER, minMccOperations = NEVER)

    companion object {
        /** Order of auto-assignment (C-28); the suggestions keep the priority of [SuggestionSource] (C-19). */
        val AUTO_ASSIGN_ORDER = listOf(SuggestionSource.EXACT_KEY, SuggestionSource.BANK_CATEGORY, SuggestionSource.MCC)

        /** A minimum of operations no feature reaches: turns a fallback source off. */
        const val NEVER = Int.MAX_VALUE
    }
}

/**
 * A suggested category: [confidence] is its share of the recency-weighted operations with the [feature]
 * of the [source] (0..1). [count] of [total] operations with the feature had this category (not weighted).
 */
data class CategoryCandidate<C>(
    val category: C,
    val confidence: Double,
    val source: SuggestionSource,
    val feature: String,
    val count: Int,
    val total: Int,
) {
    /**
     * Human-readable reason for the UI (C-18), without the category name: the UI shows the category next to it,
     * and the account can be renamed later. Example: `12 of 13 past operations with "pyaterochka"`.
     */
    fun reason(): String {
        val feature = feature.shorten()
        val subject = when (source) {
            SuggestionSource.EXACT_KEY -> "\"$feature\""
            SuggestionSource.MCC -> "MCC $feature"
            SuggestionSource.BANK_CATEGORY -> "bank category \"$feature\""
        }
        return "$count of $total past operations with $subject"
    }

    private fun String.shorten(): String = if (length > MAX_FEATURE_LENGTH) take(MAX_FEATURE_LENGTH - 1) + "…" else this

    private companion object {
        /** Keeps the reason within the `varchar(255)` columns. */
        const val MAX_FEATURE_LENGTH = 100
    }
}

/**
 * Suggestions for one entry, most confident first; [autoAssigned] is the leader of the source that assigns its
 * category by itself (C-02, C-28). Its category is among the [candidates] as a rule (maybe with the confidence of a
 * source of higher priority), but may fall behind [SuggestionParameters.maxCandidates] stronger ones.
 */
data class CategorySuggestion<C>(
    val candidates: List<CategoryCandidate<C>>,
    val autoAssigned: CategoryCandidate<C>?,
)

/** The category to set on an entry: a category the entry already has is never overwritten. */
fun <C> autoAssignment(current: C?, suggestion: CategorySuggestion<C>): CategoryCandidate<C>? =
    suggestion.autoAssigned.takeIf { current == null }

/** Weight of an operation by its age (C-09): `0.5 ^ (age in days / half-life)`; future dates weigh 1. */
fun recencyWeight(date: LocalDate, asOf: LocalDate, halfLifeDays: Double): Double {
    val age = ChronoUnit.DAYS.between(date, asOf).coerceAtLeast(0)
    return 0.5.pow(age / halfLifeDays)
}

/**
 * Category suggestion by the history (C-01, C-12): everything is computed in memory per import.
 *
 * - **Exact key** ([SuggestionKey]): distribution of categories of the operations with the same key; assigns
 *   the leader with at least [SuggestionParameters.minKeyOperations] operations and a share of at least
 *   [SuggestionParameters.minLeaderShare].
 * - **Weak features** `mcc` and `bankCategory`: P(category | feature, type); where the exact key does not assign,
 *   the leader of the bank category and then of the MCC assigns under its own thresholds (C-28).
 *
 * A transfer to a person goes through the same cascade, with no exclusion of its own (C-29).
 *
 * A category offered by several sources is suggested once, with the confidence of the source of the highest
 * priority (C-19). Noise tokens are computed over both key fields of the history and of the [current] import
 * (C-16). Operations outside `(asOf − historyPeriod, asOf]` are ignored, so a retro test can replay the past.
 *
 * Generic in the category, so the retro test (stage 4) can run it on plain ids.
 */
class CategorySuggester<C>(
    history: Collection<LabeledOperation<C>>,
    current: Collection<SuggestionFacts>,
    private val asOf: LocalDate,
    private val parameters: SuggestionParameters = SuggestionParameters(),
) {

    private val labeled: List<WeightedOperation<C>> = history
        .filter { !it.date.isAfter(asOf) && !it.date.isBefore(asOf.minus(parameters.historyPeriod)) }
        .map { WeightedOperation(it, recencyWeight(it.date, asOf, parameters.halfLifeDays)) }

    val noiseTokens: Set<String> = noiseTokens(noiseSamples(current), parameters.noise)

    private val byKey: Map<SuggestionKey, CategoryDistribution<C>> = distribution { keyOf(it.facts) }

    private val byMcc: Map<FeatureKey, CategoryDistribution<C>> = distribution { mccOf(it.facts) }

    private val byBankCategory: Map<FeatureKey, CategoryDistribution<C>> = distribution { bankCategoryOf(it.facts) }

    /** Exact key of the facts under the noise tokens of this history and import; null without type or value. */
    fun keyOf(facts: SuggestionFacts): SuggestionKey? =
        suggestionKey(facts.type, facts.merchant, facts.counterparty, noiseTokens)

    /** Suggestions and auto-assignment of an entry (C-19, C-28). */
    fun suggest(facts: SuggestionFacts): CategorySuggestion<C> {
        val bySource = candidatesBySource(facts)
        return CategorySuggestion(parameters.merge(bySource), parameters.autoAssigned(bySource))
    }

    /**
     * Candidates of every source on its own, in priority order (exact key, mcc, bank category), each list most
     * confident first and not merged with the others; the retro test (stage 4) measures the sources apart.
     */
    fun candidatesBySource(facts: SuggestionFacts): Map<SuggestionSource, List<CategoryCandidate<C>>> = linkedMapOf(
        SuggestionSource.EXACT_KEY to candidates(byKey, keyOf(facts), SuggestionSource.EXACT_KEY) { it.value },
        SuggestionSource.MCC to candidates(byMcc, mccOf(facts), SuggestionSource.MCC) { it.value },
        SuggestionSource.BANK_CATEGORY to
            candidates(byBankCategory, bankCategoryOf(facts), SuggestionSource.BANK_CATEGORY) { it.value },
    )

    private fun noiseSamples(current: Collection<SuggestionFacts>): List<NoiseTokenSample<C>> =
        labeled.flatMap { (operation, weight) ->
            keyValues(operation.facts.merchant, operation.facts.counterparty)
                .map { NoiseTokenSample(it, mapOf(operation.category to weight)) }
        } + current.flatMap { facts ->
            keyValues(facts.merchant, facts.counterparty).map { NoiseTokenSample<C>(it) }
        }

    private fun <K> distribution(feature: (LabeledOperation<C>) -> K?): Map<K, CategoryDistribution<C>> {
        val result = linkedMapOf<K, CategoryDistribution<C>>()
        labeled.forEach { (operation, weight) ->
            val key = feature(operation) ?: return@forEach
            result.getOrPut(key) { CategoryDistribution() }.add(operation.category, weight)
        }
        return result
    }

    private fun <K> candidates(
        distributions: Map<K, CategoryDistribution<C>>,
        key: K?,
        source: SuggestionSource,
        feature: (K) -> String,
    ): List<CategoryCandidate<C>> {
        key ?: return emptyList()
        val distribution = distributions[key] ?: return emptyList()
        return distribution.candidates(source, feature(key), parameters.minCandidateShare)
    }

    private data class WeightedOperation<C>(val operation: LabeledOperation<C>, val weight: Double)
}

/** A weak feature value together with the operation type: income and expense categories never mix. */
private data class FeatureKey(val type: OperationType, val value: String)

private fun mccOf(facts: SuggestionFacts): FeatureKey? {
    val type = facts.type ?: return null
    val mcc = facts.mcc?.trim()?.ifEmpty { null } ?: return null
    return FeatureKey(type, mcc)
}

private fun bankCategoryOf(facts: SuggestionFacts): FeatureKey? {
    val type = facts.type ?: return null
    val category = normalizeFeature(facts.bankCategory) ?: return null
    return FeatureKey(type, category)
}

/** Bank categories differ in case and spaces between banks and statements: `Супермаркеты` = `супермаркеты `. */
private fun normalizeFeature(text: String?): String? = text
    ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
    ?.lowercase(Locale.ROOT)
    ?.replace('ё', 'е')
    ?.replace(WHITESPACE, " ")
    ?.trim()
    ?.ifEmpty { null }

private val WHITESPACE = Regex("\\s+")

/** Recency-weighted categories of the operations with one feature value. */
private class CategoryDistribution<C> {
    private val weights = linkedMapOf<C, Double>()
    private val counts = linkedMapOf<C, Int>()

    fun add(category: C, weight: Double) {
        weights.merge(category, weight, Double::plus)
        counts.merge(category, 1, Int::plus)
    }

    fun candidates(source: SuggestionSource, feature: String, minShare: Double): List<CategoryCandidate<C>> {
        val totalWeight = weights.values.sum()
        if (totalWeight <= 0) {
            return emptyList()
        }
        val total = counts.values.sum()
        return weights
            .map { (category, weight) ->
                CategoryCandidate(
                    category = category,
                    confidence = weight / totalWeight,
                    source = source,
                    feature = feature,
                    count = counts.getValue(category),
                    total = total,
                )
            }
            .filter { it.confidence >= minShare }
            .sortedWith(compareByDescending<CategoryCandidate<C>> { it.confidence }.thenByDescending { it.count })
    }
}
