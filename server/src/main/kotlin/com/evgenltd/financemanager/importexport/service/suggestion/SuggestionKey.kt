package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import java.text.Normalizer
import java.util.Locale

/**
 * Exact key of the category suggestion cascade (C-10): operation type and the normalized value
 * of `merchant`, or of `counterparty` when the merchant gives nothing, without noise tokens (C-16).
 *
 * The key does not tell which field the value came from (C-14): banks put the same party into
 * different fields, and the statistics are shared across accounts (C-05).
 */
data class SuggestionKey(
    val type: OperationType,
    val value: String,
)

/**
 * Key of an operation or an import entry; null when there is no type or nothing usable is left after
 * normalization. [noiseTokens] come from [noiseTokens] over the same history and import.
 */
fun suggestionKey(type: OperationType?, data: OperationData, noiseTokens: Set<String>): SuggestionKey? =
    suggestionKey(type, data.merchant, data.counterparty, noiseTokens)

/**
 * The value is the first non-empty of (C-14, C-16): the merchant without noise, the counterparty without
 * noise, then, when both are nothing but noise, the merchant and the counterparty as they are, so the key
 * does not disappear. A merchant that is only a card mask or a number is empty after normalization.
 */
fun suggestionKey(
    type: OperationType?,
    merchant: String?,
    counterparty: String?,
    noiseTokens: Set<String>,
): SuggestionKey? {
    type ?: return null
    val values = keyValues(merchant, counterparty)
    val value = values.firstNotNullOfOrNull { removeNoiseTokens(it, noiseTokens) }
        ?: values.firstOrNull()
        ?: return null
    return SuggestionKey(type, value)
}

/**
 * Normalized values a key can be built from, before noise removal: merchant first, then counterparty,
 * empty ones skipped. Both go into the noise samples ([NoiseTokenSample]), since either can become the key.
 */
fun keyValues(merchant: String?, counterparty: String?): List<String> =
    listOfNotNull(normalizeKeyValue(merchant), normalizeKeyValue(counterparty))

/**
 * Normalizes a merchant or counterparty string (C-10, C-15): lowercase, `ё → е`, no card masks,
 * digits or signs, single spaces. Null when nothing is left. Only universal rules, no word lists:
 * legal forms, cities and other noise are removed by data-driven noise tokens (C-16).
 */
fun normalizeKeyValue(text: String?): String? {
    if (text.isNullOrBlank()) {
        return null
    }

    // NFC, not NFKC: NFKC turns `№` into `No` and `™` into `TM`, which would add words to the key.
    return Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase(Locale.ROOT)
        .replace('ё', 'е')
        .replace(APOSTROPHES, "")
        .replace(CARD_MASK) { if (isCardMask(it.value)) " " else it.value }
        .replace(NOT_LETTER, " ")
        .trim()
        .ifEmpty { null }
}

/** `McDonald's` and `McDonalds` must give the same key, so apostrophes are dropped without a gap. */
private val APOSTROPHES = Regex("['’`ʼ]")

/**
 * A candidate card mask: groups of `x` (Latin or Cyrillic), digits, `*` and `•`, separated by a space
 * or a hyphen: `XXXX1234`, `220220xxxxxx1234`, `XXXX XXXX XXXX 1234`. It is a mask only when it has
 * two `x` in a row, so `X5` stays, and a digit or a star, so `XXX` stays. Masks of `*` and digits
 * only need no rule: digits and signs are removed anyway.
 */
private val CARD_MASK = Regex("(?<![\\p{L}\\p{N}])[\\p{N}xх*•]+(?:[ -][\\p{N}xх*•]+)*(?![\\p{L}\\p{N}])")

private fun isCardMask(text: String): Boolean = X_RUN.containsMatchIn(text) && DIGIT_OR_STAR.containsMatchIn(text)

private val X_RUN = Regex("[xх]{2}")

private val DIGIT_OR_STAR = Regex("[\\p{N}*•]")

/** Digits, punctuation, symbols and all kinds of whitespace become a single word break. */
private val NOT_LETTER = Regex("\\P{L}+")
