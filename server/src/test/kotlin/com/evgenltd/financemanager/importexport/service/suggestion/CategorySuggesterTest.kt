package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.time.LocalDate

class CategorySuggesterTest {

    private val asOf = LocalDate.of(2026, 6, 30)

    @Test
    fun `recencyWeight - halves every half-life, future dates weigh one`() {
        assertThat(recencyWeight(asOf, asOf, 180.0)).isEqualTo(1.0)
        assertThat(recencyWeight(asOf.minusDays(180), asOf, 180.0)).isCloseTo(0.5, within(1e-9))
        assertThat(recencyWeight(asOf.minusDays(360), asOf, 180.0)).isCloseTo(0.25, within(1e-9))
        assertThat(recencyWeight(asOf.plusDays(3), asOf, 180.0)).isEqualTo(1.0)
    }

    @Test
    fun `exact key - confidence is the recency-weighted share, the reason counts operations`() {
        val suggester = suggester(
            op(asOf, "Food", merchant = "Pyaterochka"),
            op(asOf, "Food", merchant = "Pyaterochka"),
            op(asOf.minusDays(180), "Cafe", merchant = "Pyaterochka"),
        )

        val suggestion = suggester.suggest(expense(merchant = "PYATEROCHKA"))

        val food = suggestion.candidates.first()
        assertThat(food.category).isEqualTo("Food")
        assertThat(food.source).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(food.confidence).isCloseTo(0.8, within(1e-9))
        assertThat(food.count).isEqualTo(2)
        assertThat(food.total).isEqualTo(3)
        assertThat(food.reason()).isEqualTo("2 of 3 past operations with \"pyaterochka\"")
        assertThat(suggestion.candidates.map { it.category }).containsExactly("Food", "Cafe")
        assertThat(suggestion.candidates[1].confidence).isCloseTo(0.2, within(1e-9))
        assertThat(suggestion.autoAssigned).isEqualTo(food)
    }

    @Test
    fun `exact key - recent operations outweigh old ones`() {
        val recent = suggester(
            op(asOf, "Food", merchant = "Shop"),
            op(asOf.minusDays(360), "Cafe", merchant = "Shop"),
        )
        val same = suggester(
            op(asOf, "Food", merchant = "Shop"),
            op(asOf, "Cafe", merchant = "Shop"),
        )

        assertThat(recent.suggest(expense(merchant = "Shop")).autoAssigned?.category).isEqualTo("Food")
        assertThat(same.suggest(expense(merchant = "Shop")).autoAssigned).isNull()
    }

    @Test
    fun `exact key - one operation assigns by default, a higher minimum keeps it a suggestion (C-27)`() {
        val history = listOf(op(asOf, "Food", merchant = "Shop"))
        val suggestion = CategorySuggester(history, emptyList(), asOf).suggest(expense(merchant = "Shop"))
        val strict = CategorySuggester(history, emptyList(), asOf, SuggestionParameters(minKeyOperations = 2))
            .suggest(expense(merchant = "Shop"))

        assertThat(suggestion.candidates.single().confidence).isEqualTo(1.0)
        assertThat(suggestion.autoAssigned?.category).isEqualTo("Food")
        assertThat(strict.candidates.single().category).isEqualTo("Food")
        assertThat(strict.autoAssigned).isNull()
    }

    @Test
    fun `exact key - a leader below the share threshold is not assigned`() {
        val suggester = suggester(
            op(asOf, "Food", merchant = "Shop"),
            op(asOf, "Food", merchant = "Shop"),
            op(asOf, "Food", merchant = "Shop"),
            op(asOf, "Cafe", merchant = "Shop"),
        )

        val suggestion = suggester.suggest(expense(merchant = "Shop"))

        assertThat(suggestion.candidates.map { it.category to it.confidence })
            .containsExactly("Food" to 0.75, "Cafe" to 0.25)
        assertThat(suggestion.autoAssigned).isNull()
    }

    @Test
    fun `thresholds - come from the parameters`() {
        val history = listOf(op(asOf, "Food", merchant = "Shop"), op(asOf, "Food", merchant = "Shop"), op(asOf, "Cafe", merchant = "Shop"))
        val strict = CategorySuggester(history, emptyList(), asOf, SuggestionParameters(minKeyOperations = 4))
        val lenient = CategorySuggester(history, emptyList(), asOf, SuggestionParameters(minLeaderShare = 0.6))

        assertThat(CategorySuggester(history, emptyList(), asOf).suggest(expense(merchant = "Shop")).autoAssigned).isNull()
        assertThat(strict.suggest(expense(merchant = "Shop")).autoAssigned).isNull()
        assertThat(lenient.suggest(expense(merchant = "Shop")).autoAssigned?.category).isEqualTo("Food")
    }

    @Test
    fun `history - only operations of the last year up to the import date`() {
        val suggester = suggester(
            op(asOf.plusDays(1), "Food", merchant = "Shop"),
            op(asOf.minusYears(1).minusDays(1), "Food", merchant = "Shop"),
            op(asOf.minusYears(1), "Cafe", merchant = "Shop"),
        )

        assertThat(suggester.suggest(expense(merchant = "Shop")).candidates.map { it.category }).containsExactly("Cafe")
    }

    @Test
    fun `exact key - does not depend on the field and the operation type separates keys`() {
        val suggester = suggester(
            op(asOf, "Food", counterparty = "Pyaterochka"),
            op(asOf, "Food", merchant = "pyaterochka 1234"),
            op(asOf, "Salary", merchant = "Pyaterochka", type = OperationType.INCOME),
        )

        val expense = suggester.suggest(expense(merchant = "PYATEROCHKA"))
        val income = suggester.suggest(SuggestionFacts(OperationType.INCOME, counterparty = "Pyaterochka"))

        assertThat(expense.autoAssigned?.category).isEqualTo("Food")
        assertThat(expense.candidates.map { it.category }).containsExactly("Food")
        assertThat(income.candidates.map { it.category }).containsExactly("Salary")
    }

    @Test
    fun `noise - tokens shared by values of different categories do not split the key`() {
        val suggester = suggester(
            op(asOf, "Food", merchant = "Moscow Pyaterochka"),
            op(asOf, "Food", merchant = "Pyaterochka MOSCOW 77"),
            op(asOf, "Fun", merchant = "Moscow Cinema"),
            op(asOf, "Transport", merchant = "Moscow Taxi"),
        )

        val suggestion = suggester.suggest(expense(merchant = "PYATEROCHKA"))

        assertThat(suggester.noiseTokens).containsExactly("moscow")
        assertThat(suggester.keyOf(expense(merchant = "Moscow Pyaterochka"))?.value).isEqualTo("pyaterochka")
        assertThat(suggestion.autoAssigned?.category).isEqualTo("Food")
        assertThat(suggestion.autoAssigned?.count).isEqualTo(2)
    }

    @Test
    fun `noise - values of the current import count without categories`() {
        val current = listOf("Tashkent Shop", "Tashkent Cafe", "Tashkent Taxi", "Tashkent Bank", "Tashkent Cinema")
            .map { expense(merchant = it) }

        val suggester = CategorySuggester(emptyList<LabeledOperation<String>>(), current, asOf)

        assertThat(suggester.noiseTokens).containsExactly("tashkent")
        assertThat(suggester.keyOf(current.first())?.value).isEqualTo("shop")
    }

    @Test
    fun `weak features - mcc and bank category suggest but never assign`() {
        val suggester = suggester(
            op(asOf, "Food", merchant = "Shop A", mcc = "5411", bankCategory = "Супермаркеты"),
            op(asOf, "Food", merchant = "Shop B", mcc = "5411", bankCategory = "Супермаркеты"),
            op(asOf, "Food", merchant = "Shop C", mcc = "5411", bankCategory = "Супермаркеты"),
            op(asOf, "Cafe", merchant = "Shop D", mcc = "5812", bankCategory = "Рестораны"),
        )

        val byMcc = suggester.suggest(expense(merchant = "New shop", mcc = " 5411 "))
        val byBankCategory = suggester.suggest(expense(merchant = "New shop", bankCategory = "  супермаркеты "))

        assertThat(byMcc.candidates.single().category).isEqualTo("Food")
        assertThat(byMcc.candidates.single().source).isEqualTo(SuggestionSource.MCC)
        assertThat(byMcc.candidates.single().confidence).isEqualTo(1.0)
        assertThat(byMcc.candidates.single().reason()).isEqualTo("3 of 3 past operations with MCC 5411")
        assertThat(byMcc.autoAssigned).isNull()
        assertThat(byBankCategory.candidates.single().source).isEqualTo(SuggestionSource.BANK_CATEGORY)
        assertThat(byBankCategory.candidates.single().reason())
            .isEqualTo("3 of 3 past operations with bank category \"супермаркеты\"")
        assertThat(byBankCategory.autoAssigned).isNull()
        assertThat(suggester.suggest(SuggestionFacts(OperationType.INCOME, mcc = "5411")).candidates).isEmpty()
    }

    @Test
    fun `cascade - a category is suggested once, by the source of the highest priority`() {
        val suggester = suggester(
            op(asOf, "Food", merchant = "Shop", mcc = "5411"),
            op(asOf, "Food", merchant = "Shop", mcc = "5411"),
            op(asOf, "Food", merchant = "Shop", mcc = "5411"),
            op(asOf, "Household", merchant = "Shop", mcc = "5200"),
            op(asOf, "Household", merchant = "Other", mcc = "5411"),
        )

        val suggestion = suggester.suggest(expense(merchant = "Shop", mcc = "5411"))

        assertThat(suggestion.candidates.map { Triple(it.category, it.source, it.confidence) }).containsExactly(
            Triple("Food", SuggestionSource.EXACT_KEY, 0.75),
            Triple("Household", SuggestionSource.EXACT_KEY, 0.25),
        )
        assertThat(suggestion.autoAssigned).isNull()
    }

    @Test
    fun `candidates - small shares are dropped and the list is capped`() {
        val history = (1..10).map { op(asOf, "Food", merchant = "Shop") } +
            op(asOf, "Cafe", merchant = "Shop") +
            listOf("A", "B", "C").map { op(asOf, it, mcc = "1111") }

        val suggester = CategorySuggester(history, emptyList(), asOf, SuggestionParameters(maxCandidates = 2))
        val suggestion = suggester.suggest(expense(merchant = "Shop", mcc = "1111"))

        // Cafe has 1/11 < 0.1 of the key, the mcc gives A, B and C a third each, two candidates fit
        assertThat(suggestion.candidates.map { it.category }).containsExactly("Food", "A")
        assertThat(suggestion.autoAssigned?.category).isEqualTo("Food")
    }

    @Test
    fun `no type - no suggestion`() {
        val suggester = suggester(op(asOf, "Food", merchant = "Shop", mcc = "5411"), op(asOf, "Food", merchant = "Shop"))

        val suggestion = suggester.suggest(SuggestionFacts(type = null, merchant = "Shop", mcc = "5411"))

        assertThat(suggestion.candidates).isEmpty()
        assertThat(suggestion.autoAssigned).isNull()
    }

    @Test
    fun `autoAssignment - never overwrites a category the entry already has`() {
        val suggestion = suggester(op(asOf, "Food", merchant = "Shop"), op(asOf, "Food", merchant = "Shop"))
            .suggest(expense(merchant = "Shop"))

        assertThat(autoAssignment(null, suggestion)?.category).isEqualTo("Food")
        assertThat(autoAssignment("Cafe", suggestion)).isNull()
        assertThat(autoAssignment("Food", suggestion)).isNull()
    }

    @Test
    fun `candidatesBySource - every source on its own, a category may be in several`() {
        val bySource = suggester(
            op(asOf, "Food", merchant = "Shop", mcc = "5411", bankCategory = "Супермаркеты"),
            op(asOf, "Cafe", merchant = "Bar", mcc = "5411"),
        ).candidatesBySource(expense(merchant = "Shop", mcc = "5411", bankCategory = "супермаркеты"))

        assertThat(bySource.keys)
            .containsExactly(SuggestionSource.EXACT_KEY, SuggestionSource.MCC, SuggestionSource.BANK_CATEGORY)
        assertThat(bySource.getValue(SuggestionSource.EXACT_KEY).map { it.category }).containsExactly("Food")
        assertThat(bySource.getValue(SuggestionSource.MCC).map { it.category }).containsExactlyInAnyOrder("Food", "Cafe")
        assertThat(bySource.getValue(SuggestionSource.MCC).map { it.source }).containsOnly(SuggestionSource.MCC)
        assertThat(bySource.getValue(SuggestionSource.BANK_CATEGORY).map { it.category }).containsExactly("Food")
    }

    @Test
    fun `autoAssigns - at least the minimum operations and the minimum leader share, bounds included`() {
        val parameters = SuggestionParameters(minKeyOperations = 3, minLeaderShare = 0.8)
        fun leader(confidence: Double, total: Int) =
            CategoryCandidate("Food", confidence, SuggestionSource.EXACT_KEY, "shop", total, total)

        assertThat(parameters.autoAssigns(leader(0.8, 3))).isTrue()
        assertThat(parameters.autoAssigns(leader(0.79, 3))).isFalse()
        assertThat(parameters.autoAssigns(leader(1.0, 2))).isFalse()
    }

    @Test
    fun `reason - a long feature is shortened`() {
        val candidate = CategoryCandidate("Food", 1.0, SuggestionSource.EXACT_KEY, "a".repeat(300), 2, 2)

        assertThat(candidate.reason().length).isLessThan(255)
        assertThat(candidate.reason()).startsWith("2 of 2 past operations with \"aaa").endsWith("…\"")
    }

    private fun suggester(vararg history: LabeledOperation<String>) = CategorySuggester(history.toList(), emptyList(), asOf)

    private fun expense(merchant: String? = null, mcc: String? = null, bankCategory: String? = null) =
        SuggestionFacts(OperationType.EXPENSE, merchant = merchant, mcc = mcc, bankCategory = bankCategory)

    private fun op(
        date: LocalDate,
        category: String,
        merchant: String? = null,
        counterparty: String? = null,
        mcc: String? = null,
        bankCategory: String? = null,
        type: OperationType = OperationType.EXPENSE,
    ) = LabeledOperation(
        date = date,
        facts = SuggestionFacts(type, merchant, counterparty, mcc, bankCategory),
        category = category,
    )
}
