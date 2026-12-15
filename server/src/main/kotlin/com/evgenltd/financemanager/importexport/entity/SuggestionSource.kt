package com.evgenltd.financemanager.importexport.entity

/**
 * Source of the category suggestion cascade (CATEGORY_SUGGESTION.md, C-01), in priority order.
 * Only [EXACT_KEY] assigns a category by itself (C-02); the weak features only suggest.
 */
enum class SuggestionSource {
    /** Operations of the last year with the same [com.evgenltd.financemanager.importexport.service.suggestion.SuggestionKey]. */
    EXACT_KEY,

    /** Operations of the last year with the same MCC. */
    MCC,

    /** Operations of the last year with the same bank category. */
    BANK_CATEGORY,
}
