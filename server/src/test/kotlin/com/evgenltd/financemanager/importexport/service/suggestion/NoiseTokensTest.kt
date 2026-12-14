package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoiseTokensTest {

    private val history = listOf(
        categorized("ооо ромашка", GIFTS),
        categorized("ооо агроторг", PRODUCTS),
        categorized("ооо вкусно и точка", CAFE),
        categorized("ип иванов иван иванович", REPAIR),
        categorized("ип петров петр петрович", HAIRCUT),
        categorized("ип сидорова анна", GIFTS),
        categorized("nikora llc", PRODUCTS),
        categorized("wolt georgia llc", CAFE),
        categorized("bolt llc", TAXI),
        categorized("შპს ნიკორა", PRODUCTS),
        categorized("შპს გლოვო", CAFE),
        categorized("შპს ბოლტი", TAXI),
        categorized("pyaterochka moscow rus", PRODUCTS),
        categorized("pyaterochka khimki rus", PRODUCTS),
        categorized("pyaterochka podolsk rus", PRODUCTS),
        categorized("yandex taxi moscow rus", TAXI),
        categorized("apteka rigla moscow rus", HEALTH),
    )

    // noiseTokens

    @Test
    fun `noiseTokens - legal forms of different countries and cities are noise`() {
        assertThat(noiseTokens(history)).containsExactlyInAnyOrder("ооо", "ип", "llc", "შპს", "moscow", "rus")
    }

    @Test
    fun `noiseTokens - a frequent word with one category is not noise, however many import values have it`() {
        val import = listOf("pyaterochka tver", "pyaterochka kazan", "pyaterochka omsk", "pyaterochka ufa", "pyaterochka perm")
            .map { uncategorized(it) }

        assertThat(noiseTokens(history + import)).doesNotContain("pyaterochka")
    }

    @Test
    fun `noiseTokens - a new legal form from the current import alone is noise`() {
        val import = listOf("тоо small", "тоо magnum", "тоо kaspi магазин", "тоо arbuz kz", "тоо glovo kz")
            .map { uncategorized(it) }

        assertThat(noiseTokens(history + import)).contains("тоо").doesNotContain("kz")
    }

    @Test
    fun `noiseTokens - a word without categories needs more distinct values to be noise`() {
        val import = listOf("magnum almaty", "magnum astana", "magnum shymkent", "magnum karaganda")
            .map { uncategorized(it) }

        assertThat(noiseTokens(history + import)).doesNotContain("magnum")
    }

    @Test
    fun `noiseTokens - categories decide once there are enough categorized values`() {
        val samples = listOf(
            categorized("magnum almaty", PRODUCTS),
            categorized("magnum astana", PRODUCTS),
            uncategorized("magnum shymkent"),
            uncategorized("magnum karaganda"),
            uncategorized("magnum aktau"),
        )

        assertThat(noiseTokens(samples)).doesNotContain("magnum")
    }

    @Test
    fun `noiseTokens - every distinct value is one vote, whatever its weight or repeats`() {
        val samples = listOf(
            NoiseTokenSample("ооо агроторг", mapOf(PRODUCTS to 1000.0)),
            NoiseTokenSample("ооо агроторг", mapOf(PRODUCTS to 1000.0)),
            categorized("ооо ромашка", GIFTS),
            categorized("ооо вкусно и точка", CAFE),
        )
        val repeatsOnly = List(5) { categorized("ооо агроторг", PRODUCTS) }

        assertThat(noiseTokens(samples)).contains("ооо")
        assertThat(noiseTokens(repeatsOnly)).isEmpty()
    }

    @Test
    fun `noiseTokens - a value with several categories splits its vote`() {
        // products: 1 + 1 + 0.5 of 3 votes = 0.83, not below 0.8
        val samples = listOf(
            categorized("lenta spb", PRODUCTS),
            categorized("lenta msk", PRODUCTS),
            NoiseTokenSample("lenta online", mapOf(PRODUCTS to 3.0, HOUSEHOLD to 3.0)),
        )

        assertThat(noiseTokens(samples)).doesNotContain("lenta")
        assertThat(noiseTokens(samples, NoiseTokenThresholds(maxLeaderShare = 0.9))).contains("lenta")
    }

    @Test
    fun `noiseTokens - a token shared by too few values is not noise`() {
        val samples = listOf(categorized("ооо ромашка", GIFTS), categorized("ооо агроторг", PRODUCTS))

        assertThat(noiseTokens(samples)).isEmpty()
        assertThat(noiseTokens(samples, NoiseTokenThresholds(minValues = 2))).containsExactly("ооо")
    }

    // removeNoiseTokens

    @Test
    fun `removeNoiseTokens - removes noise tokens, null when nothing is left`() {
        val noise = setOf("ооо", "moscow", "rus")

        assertThat(removeNoiseTokens("ооо ромашка", noise)).isEqualTo("ромашка")
        assertThat(removeNoiseTokens("yandex taxi moscow rus", noise)).isEqualTo("yandex taxi")
        assertThat(removeNoiseTokens("ооо", noise)).isNull()
        assertThat(removeNoiseTokens("moscow rus", noise)).isNull()
    }

    // together with suggestionKey

    private val operations = listOf(
        Triple("PYATEROCHKA 14158 MOSCOW RUS", "ООО Агроторг", PRODUCTS),
        Triple("YANDEX.TAXI MOSCOW RUS", "ООО «Яндекс.Такси»", TAXI),
        Triple("APTEKA RIGLA 12 MOSCOW RUS", "ООО Ригла", HEALTH),
        Triple(null, "ООО «Ромашка»", GIFTS),
    )

    @Test
    fun `noise tokens from both fields of bank operations make the same party give one key`() {
        val samples = operations.flatMap { (merchant, counterparty, category) ->
            keyValues(merchant, counterparty).map { categorized(it, category) }
        }
        val noise = noiseTokens(samples)

        assertThat(noise).containsExactlyInAnyOrder("ооо", "moscow", "rus")
        assertThat(suggestionKey(OperationType.EXPENSE, "MOSCOW 1234", "ООО «РОМАШКА»", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ромашка"))
        assertThat(suggestionKey(OperationType.EXPENSE, "PYATEROCHKA 20711 MOSCOW RUS", "ООО Агроторг", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "pyaterochka"))
    }

    @Test
    fun `noise tokens - legal forms living in the counterparty are missed when only the chosen field is counted`() {
        val chosenOnly = operations.map { (merchant, counterparty, category) ->
            categorized(keyValues(merchant, counterparty).first(), category)
        }

        assertThat(noiseTokens(chosenOnly)).doesNotContain("ооо")
    }

    private fun categorized(value: String, category: String) = NoiseTokenSample(value, mapOf(category to 1.0))

    private fun uncategorized(value: String) = NoiseTokenSample<String>(value)

    private companion object {
        const val PRODUCTS = "Продукты"
        const val CAFE = "Кафе"
        const val TAXI = "Такси"
        const val GIFTS = "Подарки"
        const val REPAIR = "Ремонт"
        const val HAIRCUT = "Стрижка"
        const val HEALTH = "Здоровье"
        const val HOUSEHOLD = "Хозтовары"
    }
}
