package com.evgenltd.financemanager.importexport.entity

/**
 * Source of the category suggestion cascade (CATEGORY_SUGGESTION.md, C-01), in priority order.
 * Auto-assignment tries [EXACT_KEY], then [BANK_CATEGORY], then [MCC], each under its own thresholds (C-28).
 */
enum class SuggestionSource {
    /** Operations of the last year with the same [com.evgenltd.financemanager.importexport.service.suggestion.SuggestionKey]. */
    EXACT_KEY,

    /** Operations of the last year with the same MCC. */
    MCC,

    /** Operations of the last year with the same bank category. */
    BANK_CATEGORY,

    /**
     * Not a source of the cascade: the category the user chose for another entry of the same import with the same
     * exact key (C-30).
     */
    SAME_IMPORT,
}
