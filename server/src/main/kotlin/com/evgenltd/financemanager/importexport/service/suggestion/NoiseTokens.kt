package com.evgenltd.financemanager.importexport.service.suggestion

/**
 * A unique key value before noise removal with the categories (counter accounts) it got in the history:
 * category → weight. Values of the current import have no categories yet.
 *
 * Every operation and entry gives a sample for each of its [keyValues], merchant and counterparty alike:
 * either can become the key (C-16), so noise must be counted on both, and a token plays the same role in
 * both fields (C-14). Legal forms, for one, live mostly in the counterparty.
 */
data class NoiseTokenSample<C>(
    val value: String,
    val categories: Map<C, Double> = emptyMap(),
)

/**
 * Starting thresholds of [noiseTokens] (C-16); final ones come from the retro test of stage 4, together with C-09.
 *
 * @param minValues a token is noise only if this many distinct values contain it
 * @param minCategorizedValues this many of them must have categories for the category rule to apply
 * @param maxLeaderShare with enough categorized values, a token is noise when its leading category
 * has a smaller share than this
 * @param minValuesWithoutCategories with too few categorized values, a token is noise when this many
 * distinct values contain it
 */
data class NoiseTokenThresholds(
    val minValues: Int = 3,
    val minCategorizedValues: Int = 2,
    val maxLeaderShare: Double = 0.8,
    val minValuesWithoutCategories: Int = 5,
)

/**
 * Tokens that say nothing about the category (C-16): legal forms, cities, countries, service words.
 * Such a token is shared by many distinct values, and those values go to different categories.
 *
 * Every distinct value is one vote, however many operations it has, so a frequent store does not
 * outweigh the rest. A value with several categories splits its vote by their weights.
 *
 * When the categorized values of a token are too few to judge (a new bank brings a new legal form in its
 * first import), the frequency alone decides, with a higher threshold: a brand rarely has that many
 * distinct values within one import, while a legal form or a city does.
 */
fun <C> noiseTokens(
    samples: Collection<NoiseTokenSample<C>>,
    thresholds: NoiseTokenThresholds = NoiseTokenThresholds(),
): Set<String> {
    val values = samples
        .groupBy { it.value }
        .mapValues { (_, sameValue) -> categoryShares(sameValue.map { it.categories }) }

    val tokenValues = mutableMapOf<String, MutableList<Map<C, Double>>>()
    values.forEach { (value, shares) ->
        keyTokens(value).toSet().forEach { token -> tokenValues.getOrPut(token) { mutableListOf() }.add(shares) }
    }

    return tokenValues
        .filter { (_, shares) -> isNoise(shares, thresholds) }
        .keys
}

/** Removes noise tokens from a normalized value; null when nothing is left. */
fun removeNoiseTokens(value: String, noiseTokens: Set<String>): String? =
    keyTokens(value)
        .filterNot { it in noiseTokens }
        .joinToString(" ")
        .ifEmpty { null }

internal fun keyTokens(value: String): List<String> = value.split(' ').filter { it.isNotEmpty() }

private fun <C> isNoise(valueShares: List<Map<C, Double>>, thresholds: NoiseTokenThresholds): Boolean {
    if (valueShares.size < thresholds.minValues) {
        return false
    }

    val categorized = valueShares.filter { it.isNotEmpty() }
    if (categorized.size < thresholds.minCategorizedValues) {
        return valueShares.size >= thresholds.minValuesWithoutCategories
    }

    val votes = mutableMapOf<C, Double>()
    categorized.forEach { shares -> shares.forEach { (category, share) -> votes.merge(category, share, Double::plus) } }
    val leaderShare = votes.values.max() / categorized.size
    return leaderShare < thresholds.maxLeaderShare
}

/** Category weights of one value, scaled to a vote of 1; empty when the value has no categories. */
private fun <C> categoryShares(distributions: List<Map<C, Double>>): Map<C, Double> {
    val weights = mutableMapOf<C, Double>()
    distributions.forEach { distribution ->
        distribution.forEach { (category, weight) -> if (weight > 0) weights.merge(category, weight, Double::plus) }
    }
    val total = weights.values.sum()
    return if (total > 0) weights.mapValues { (_, weight) -> weight / total } else emptyMap()
}
