package com.evgenltd.financemanager.importexport.service.suggestion.retro

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.service.suggestion.CategoryCandidate
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionFacts
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionParameters
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.time.LocalDate

class RetroTestTest {

    private val day = LocalDate.of(2026, 9, 15)
    private val parameters = SuggestionParameters()

    // --- replay ---

    @Test
    fun `replay - only operations strictly before the date of the test operation are history`() {
        val operations = listOf(
            op(day.minusDays(1), "Food", merchant = "Shop"),
            op(day, "Cafe", merchant = "Shop", testable = false),
            op(day.plusDays(1), "Cafe", merchant = "Shop", testable = false),
            op(day, "Food", merchant = "Shop"),
        )

        val observations = replay(operations, day, day, parameters)

        assertThat(observations).hasSize(1)
        val exact = observations.single().bySource.getValue(SuggestionSource.EXACT_KEY)
        assertThat(exact.map { it.category }).containsExactly("Food")
        assertThat(exact.single().total).isEqualTo(1)
    }

    @Test
    fun `replay - the history window is the year before the date of the test operation`() {
        val operations = listOf(
            op(day.minusYears(1).minusDays(2), "Cafe", merchant = "Shop"),
            op(day.minusDays(10), "Food", merchant = "Shop"),
            op(day, "Food", merchant = "Shop"),
        )

        val exact = replay(operations, day, day, parameters).single().bySource.getValue(SuggestionSource.EXACT_KEY)

        assertThat(exact.map { it.category }).containsExactly("Food")
    }

    @Test
    fun `replay - tenants never see each other's history`() {
        val operations = listOf(
            op(day.minusDays(3), "Food", merchant = "Shop", tenant = "a"),
            op(day.minusDays(2), "Food", merchant = "Shop", tenant = "a"),
            op(day.minusDays(1), "Other", merchant = "Shop", tenant = "b"),
            op(day, "Food", merchant = "Shop", tenant = "a"),
        )

        val observations = replay(operations, day, day, parameters)

        val exact = observations.single().bySource.getValue(SuggestionSource.EXACT_KEY)
        assertThat(exact.map { it.category }).containsExactly("Food")
        assertThat(exact.single().total).isEqualTo(2)
        assertThat(exact.single().confidence).isEqualTo(1.0)
    }

    @Test
    fun `replay - only testable operations within the test period are tested, the rest stay history`() {
        val operations = listOf(
            op(day.minusDays(40), "Food", merchant = "Shop"),
            op(day.minusDays(5), "Food", merchant = "Shop", testable = false),
            op(day, "Food", merchant = "Shop"),
            op(day.plusDays(40), "Food", merchant = "Shop"),
        )

        val observations = replay(operations, day.minusDays(10), day.plusDays(10), parameters)

        assertThat(observations.map { it.operation.date }).containsExactly(day)
        assertThat(observations.single().leader(SuggestionSource.EXACT_KEY)?.total).isEqualTo(2)
    }

    @Test
    fun `replay - noise tokens come from the past and the batch, not from later imports`() {
        val history = listOf(
            op(day.minusDays(3), "Food", merchant = "Shop City"),
            op(day.minusDays(2), "Food", merchant = "Shop City"),
        )
        val later = listOf("Alpha", "Beta", "Gamma", "Delta", "Omega").mapIndexed { index, name ->
            op(day.plusDays(30), "Category $index", merchant = "$name City", batch = "later", testable = false)
        }
        val test = op(day, "Food", merchant = "Shop City")

        val observation = replay(history + later + test, day, day, parameters).single()

        assertThat(observation.key).isEqualTo("shop city")
        assertThat(observation.leader(SuggestionSource.EXACT_KEY)?.category).isEqualTo("Food")
    }

    @Test
    fun `replay - values of the batch join the noise, as the entries of a real import do`() {
        val batch = listOf("Alpha", "Beta", "Gamma", "Delta").map { name ->
            op(day.plusDays(5), "Other", merchant = "$name ТОО", testable = false)
        }
        val test = op(day, "Food", merchant = "Ромашка ТОО")

        val observation = replay(batch + test, day, day, parameters).single()

        assertThat(observation.key).isEqualTo("ромашка")
    }

    @Test
    fun `replay - suggestions are those of the suggester, merged and by source`() {
        val operations = listOf(
            op(day.minusDays(3), "Food", merchant = "Shop", mcc = "5411"),
            op(day.minusDays(2), "Cafe", merchant = "Bar", mcc = "5411"),
            op(day.minusDays(1), "Cafe", merchant = "Bar", mcc = "5411"),
            op(day, "Food", merchant = "Shop", mcc = "5411"),
        )

        val observation = replay(operations, day, day, parameters).single()

        assertThat(observation.bySource.getValue(SuggestionSource.EXACT_KEY).map { it.category }).containsExactly("Food")
        assertThat(observation.bySource.getValue(SuggestionSource.MCC).map { it.category }).containsExactly("Cafe", "Food")
        assertThat(observation.bySource.getValue(SuggestionSource.BANK_CATEGORY)).isEmpty()
        assertThat(observation.candidates.map { it.category to it.source })
            .containsExactly("Food" to SuggestionSource.EXACT_KEY, "Cafe" to SuggestionSource.MCC)
    }

    // --- metrics ---

    @Test
    fun `autoAssignStats - applies the production thresholds to the leader of the source`() {
        val observations = listOf(
            observation("Food", exact = listOf(candidate("Food", 1.0, total = 3))),
            observation("Food", exact = listOf(candidate("Cafe", 0.9, total = 5))),
            observation("Food", exact = listOf(candidate("Food", 1.0, total = 1))),
            observation("Food", exact = listOf(candidate("Food", 0.7, total = 4))),
            observation("Food", mcc = listOf(candidate("Food", 1.0, total = 9, source = SuggestionSource.MCC))),
        )

        val keyOnly = SuggestionParameters(minKeyOperations = 2, minLeaderShare = 0.8).withoutFallbacks()
        val stats = autoAssignStats(observations, keyOnly)

        assertThat(stats).isEqualTo(AutoAssignStats(total = 5, assigned = 2, correct = 1))
        assertThat(stats.coverage).isEqualTo(0.4)
        assertThat(stats.precision).isEqualTo(0.5)
        assertThat(stats.errors).isEqualTo(1)
        assertThat(assignmentStats(observations, sourceAlone(parameters, SuggestionSource.MCC)))
            .isEqualTo(AutoAssignStats(total = 5, assigned = 1, correct = 1))
        assertThat(AutoAssignStats(3, 0, 0).precision).isNaN()
    }

    @Test
    fun `precisionUpperBound - the other end of the Wilson interval`() {
        val stats = AutoAssignStats(total = 20, assigned = 10, correct = 5)
        assertThat(stats.precisionUpperBound).isCloseTo(1 - stats.precisionLowerBound, within(1e-9))
        assertThat(AutoAssignStats(total = 20, assigned = 10, correct = 10).precisionUpperBound).isCloseTo(1.0, within(1e-9))
    }

    @Test
    fun `precisionLowerBound - Wilson interval, wide on a small sample`() {
        assertThat(AutoAssignStats(total = 20, assigned = 10, correct = 10).precisionLowerBound).isCloseTo(0.7225, within(1e-4))
        assertThat(AutoAssignStats(total = 2000, assigned = 1000, correct = 1000).precisionLowerBound).isGreaterThan(0.99)
        assertThat(AutoAssignStats(total = 20, assigned = 10, correct = 5).precisionLowerBound).isCloseTo(0.2366, within(1e-4))
        assertThat(AutoAssignStats(total = 3, assigned = 0, correct = 0).precisionLowerBound).isNaN()
    }

    @Test
    fun `sourceStats and mergedStats - coverage, top 1 and top 5`() {
        val six = listOf("A", "B", "C", "D", "E", "Food").map { candidate(it, 0.1) }
        val observations = listOf(
            observation("Food", exact = listOf(candidate("Food", 0.9)), candidates = listOf(candidate("Food", 0.9))),
            observation("Food", exact = listOf(candidate("Cafe", 0.6), candidate("Food", 0.4)), candidates = six.take(5)),
            observation("Food", exact = six, candidates = six),
            observation("Food"),
        )

        assertThat(sourceStats(observations, SuggestionSource.EXACT_KEY))
            .isEqualTo(SuggestionStats(total = 4, covered = 3, top1 = 1, top5 = 2))
        assertThat(sourceStats(observations, SuggestionSource.MCC)).isEqualTo(SuggestionStats(4, 0, 0, 0))
        assertThat(mergedStats(observations)).isEqualTo(SuggestionStats(total = 4, covered = 3, top1 = 1, top5 = 1))
        assertThat(SuggestionStats(4, 3, 1, 2).share(3)).isEqualTo(0.75)
    }

    @Test
    fun `calibration - accuracy of the leader by its confidence, confidence one apart`() {
        val observations = listOf(
            observation("Food", exact = listOf(candidate("Food", 1.0))),
            observation("Food", exact = listOf(candidate("Cafe", 1.0))),
            observation("Food", exact = listOf(candidate("Food", 0.85))),
            observation("Food", exact = listOf(candidate("Food", 0.3))),
            observation("Food"),
        )

        val buckets = calibration(observations, SuggestionSource.EXACT_KEY, listOf(0.0, 0.5, 1.0))

        assertThat(buckets.map { Triple(it.from, it.count, it.correct) })
            .containsExactly(Triple(0.0, 1, 1), Triple(0.5, 1, 1), Triple(1.0, 2, 1))
        assertThat(buckets.last().to).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(buckets.last().accuracy).isEqualTo(0.5)
    }

    @Test
    fun `cascade - the fallback assigns only where the exact key did not, under its own thresholds`() {
        val observations = listOf(
            observation(
                "Food",
                exact = listOf(candidate("Food", 1.0, total = 3)),
                mcc = listOf(candidate("Cafe", 1.0, total = 9, source = SuggestionSource.MCC)),
            ),
            observation("Food", mcc = listOf(candidate("Food", 1.0, total = 9, source = SuggestionSource.MCC))),
            observation("Food", mcc = listOf(candidate("Cafe", 0.95, total = 9, source = SuggestionSource.MCC))),
            observation("Food", mcc = listOf(candidate("Food", 1.0, total = 2, source = SuggestionSource.MCC))),
            // the leader of the key falls short of its share: the fallback assigns
            observation(
                "Food",
                exact = listOf(candidate("Cafe", 0.5, total = 2)),
                mcc = listOf(candidate("Food", 1.0, total = 9, source = SuggestionSource.MCC)),
            ),
        )
        val mcc = parameters.withThresholds(SuggestionSource.MCC, 5, 0.9)

        assertThat(autoAssignStats(observations, mcc)).isEqualTo(AutoAssignStats(total = 5, assigned = 4, correct = 3))
        // only where the key has no candidates at all
        assertThat(assignmentStats(observations, cascadeWithoutKey(mcc))).isEqualTo(AutoAssignStats(5, 3, 2))
        assertThat(autoAssignStats(observations, mcc.withoutFallbacks())).isEqualTo(AutoAssignStats(5, 1, 1))
    }

    @Test
    fun `assignmentChange - added and removed, a changed category is both`() {
        val observations = listOf(
            observation("Food", exact = listOf(candidate("Food", 1.0))),
            observation("Food", exact = listOf(candidate("Cafe", 1.0))),
            observation("Food", exact = listOf(candidate("Food", 1.0)), mcc = listOf(candidate("Cafe", 1.0, source = SuggestionSource.MCC))),
            observation("Food", mcc = listOf(candidate("Food", 1.0, source = SuggestionSource.MCC))),
        )
        val before: Assignment<String> = { it.leader(SuggestionSource.EXACT_KEY) }
        val after: Assignment<String> = { it.leader(SuggestionSource.MCC) ?: it.leader(SuggestionSource.EXACT_KEY) }

        val change = assignmentChange(observations, before, after)

        assertThat(change).isEqualTo(AssignmentChange(added = 2, addedCorrect = 1, removed = 1, removedCorrect = 1))
        assertThat(change.addedErrors).isEqualTo(1)
        assertThat(change.addedStats).isEqualTo(AutoAssignStats(2, 2, 1))
    }

    @Test
    fun `sweepThresholds - a fallback source swept over the cascade of the base`() {
        val observations = listOf(
            observation("Food", mcc = listOf(candidate("Food", 1.0, total = 3, source = SuggestionSource.MCC))),
            observation("Food", mcc = listOf(candidate("Cafe", 0.9, total = 9, source = SuggestionSource.MCC))),
        )

        val points = sweepThresholds(observations, listOf(1, 5), listOf(0.9), base = parameters, source = SuggestionSource.MCC)

        assertThat(points.map { it.stats.assigned }).containsExactly(2, 1)
    }

    // --- thresholds ---

    @Test
    fun `sweepThresholds and bestPoint - the most coverage at the target precision`() {
        val observations = listOf(
            observation("Food", exact = listOf(candidate("Food", 1.0, total = 5))),
            observation("Food", exact = listOf(candidate("Food", 1.0, total = 2))),
            observation("Food", exact = listOf(candidate("Food", 0.75, total = 4))),
            observation("Food", exact = listOf(candidate("Cafe", 0.7, total = 3))),
            observation("Food", exact = listOf(candidate("Cafe", 1.0, total = 1))),
        )

        val points = sweepThresholds(observations, listOf(1, 2, 3), listOf(0.7, 0.75, 1.0))

        assertThat(points).hasSize(9)
        val best = bestPoint(points, targetPrecision = 0.95)!!
        // (1, 0.75) assigns 4 with an error; (2, 0.75) assigns 3 without one
        assertThat(best.minKeyOperations to best.minLeaderShare).isEqualTo(2 to 0.75)
        assertThat(best.stats).isEqualTo(AutoAssignStats(total = 5, assigned = 3, correct = 3))
        assertThat(bestPoint(points, targetPrecision = 0.7)!!.stats.assigned).isEqualTo(4)
    }

    @Test
    fun `bestPoint - by the lower bound, a small sample needs more correct assignments`() {
        val small = ThresholdPoint(1, 0.6, AutoAssignStats(total = 400, assigned = 300, correct = 291))
        val large = ThresholdPoint(2, 0.8, AutoAssignStats(total = 400, assigned = 280, correct = 277))
        val points = listOf(small, large)

        assertThat(bestPoint(points, 0.95)).isEqualTo(small)
        assertThat(bestPoint(points, 0.95) { it.precisionLowerBound }).isEqualTo(large)
    }

    @Test
    fun `bestPoint - ties go to the stricter thresholds, null when the target is out of reach`() {
        val stats = AutoAssignStats(total = 10, assigned = 5, correct = 5)
        val points = listOf(ThresholdPoint(2, 0.8, stats), ThresholdPoint(3, 0.8, stats), ThresholdPoint(3, 0.7, stats))

        assertThat(bestPoint(points, 0.95)).isEqualTo(ThresholdPoint(3, 0.8, stats))
        assertThat(bestPoint(listOf(ThresholdPoint(2, 0.8, AutoAssignStats(10, 5, 4))), 0.95)).isNull()
        assertThat(bestPoint(listOf(ThresholdPoint(2, 0.8, AutoAssignStats(10, 0, 0))), 0.95)).isNull()
    }

    @Test
    fun `gridSearch - a replay per construction, thresholds swept over each`() {
        val operations = listOf(
            op(day.minusDays(200), "Cafe", merchant = "Shop"),
            op(day.minusDays(2), "Food", merchant = "Shop"),
            op(day.minusDays(1), "Food", merchant = "Shop"),
            op(day, "Food", merchant = "Shop"),
        )

        val results = gridSearch(
            operations,
            day,
            day,
            constructions = listOf(parameters.copy(halfLifeDays = 1e9), parameters.copy(halfLifeDays = 30.0)),
            minKeyOperations = listOf(2),
            minLeaderShare = listOf(0.8),
            targetPrecision = 0.95,
        )

        // without decay the old Cafe keeps a third of the weight, with a short half-life it fades away
        assertThat(results.map { it.best?.stats?.assigned }).containsExactly(null, 1)
        assertThat(results.map { it.points.single().stats.assigned }).containsExactly(0, 1)
    }

    // --- helpers ---

    private fun op(
        date: LocalDate,
        category: String,
        merchant: String? = null,
        mcc: String? = null,
        tenant: String = "t",
        batch: String = "account:${date.year}-${date.monthValue}",
        testable: Boolean = true,
    ) = RetroOperation(
        tenant = tenant,
        date = date,
        facts = SuggestionFacts(OperationType.EXPENSE, merchant = merchant, mcc = mcc),
        category = category,
        batch = batch,
        testable = testable,
    )

    private fun candidate(
        category: String,
        confidence: Double,
        total: Int = 1,
        source: SuggestionSource = SuggestionSource.EXACT_KEY,
    ) = CategoryCandidate(category, confidence, source, "feature", count = total, total = total)

    private fun observation(
        actual: String,
        exact: List<CategoryCandidate<String>> = emptyList(),
        mcc: List<CategoryCandidate<String>> = emptyList(),
        candidates: List<CategoryCandidate<String>> = (exact + mcc).distinctBy { it.category },
    ) = RetroObservation(
        operation = op(day, actual),
        key = null,
        bySource = mapOf(
            SuggestionSource.EXACT_KEY to exact,
            SuggestionSource.MCC to mcc,
            SuggestionSource.BANK_CATEGORY to emptyList(),
        ),
        candidates = candidates,
    )
}
