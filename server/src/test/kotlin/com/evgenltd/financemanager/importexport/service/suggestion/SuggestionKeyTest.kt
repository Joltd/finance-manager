package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SuggestionKeyTest {

    // normalizeKeyValue

    @Test
    fun `normalizeKeyValue - lowercases and replaces yo with ye`() {
        assertThat(normalizeKeyValue("Пятёрочка")).isEqualTo("пятерочка")
        assertThat(normalizeKeyValue("ПЯТЁРОЧКА")).isEqualTo("пятерочка")
        assertThat(normalizeKeyValue("Пятерочка")).isEqualTo("пятерочка")
    }

    @Test
    fun `normalizeKeyValue - drops store numbers and terminal ids`() {
        assertThat(normalizeKeyValue("PYATEROCHKA 14158")).isEqualTo("pyaterochka")
        assertThat(normalizeKeyValue("MAGNIT MM ALTAIR 2 TERMINAL 10203040")).isEqualTo("magnit mm altair terminal")
        assertThat(normalizeKeyValue("Аптека №12")).isEqualTo("аптека")
        assertThat(normalizeKeyValue("SBOL перевод 4276****1234")).isEqualTo("sbol перевод")
    }

    @Test
    fun `normalizeKeyValue - drops card masks of any style`() {
        assertThat(normalizeKeyValue("Карта *1234")).isEqualTo("карта")
        assertThat(normalizeKeyValue("Карта **1234")).isEqualTo("карта")
        assertThat(normalizeKeyValue("Карта 220220XXXXXX1234")).isEqualTo("карта")
        assertThat(normalizeKeyValue("CARD XXXX XXXX XXXX 1234 GLOVO")).isEqualTo("card glovo")
        assertThat(normalizeKeyValue("XXXX-XXXX-XXXX-1234 OZON")).isEqualTo("ozon")
        assertThat(normalizeKeyValue("Карта 2202 20хх хххх 1234")).isEqualTo("карта") // Cyrillic х
        assertThat(normalizeKeyValue("VISA•1234")).isEqualTo("visa")
        assertThat(normalizeKeyValue("CARD*XXXX1234")).isEqualTo("card")
    }

    @Test
    fun `normalizeKeyValue - a single x next to digits or a run of x without digits is part of the name`() {
        assertThat(normalizeKeyValue("X5 RETAIL GROUP")).isEqualTo("x retail group")
        assertThat(normalizeKeyValue("XXX Bar")).isEqualTo("xxx bar")
    }

    @Test
    fun `normalizeKeyValue - turns signs into word breaks and drops apostrophes`() {
        assertThat(normalizeKeyValue("YANDEX.TAXI")).isEqualTo("yandex taxi")
        assertThat(normalizeKeyValue("Yandex Taxi")).isEqualTo("yandex taxi")
        assertThat(normalizeKeyValue("YANDEX*4121*TAXI")).isEqualTo("yandex taxi")
        assertThat(normalizeKeyValue("Coca-Cola HBC")).isEqualTo("coca cola hbc")
        assertThat(normalizeKeyValue("OZON.RU")).isEqualTo("ozon ru")
        assertThat(normalizeKeyValue("McDonald's")).isEqualTo("mcdonalds")
        assertThat(normalizeKeyValue("MCDONALDS")).isEqualTo("mcdonalds")
        assertThat(normalizeKeyValue("Вкусно — и точка")).isEqualTo("вкусно и точка")
    }

    @Test
    fun `normalizeKeyValue - collapses any whitespace`() {
        assertThat(normalizeKeyValue("  SBER MARKET\t\t12  \n")).isEqualTo("sber market")
    }

    @Test
    fun `normalizeKeyValue - keeps legal forms and geography, they are left to noise tokens`() {
        // C-16: no word lists in the normalization.
        assertThat(normalizeKeyValue("ООО «Ромашка»")).isEqualTo("ооо ромашка")
        assertThat(normalizeKeyValue("ИНДИВИДУАЛЬНЫЙ ПРЕДПРИНИМАТЕЛЬ ИВАНОВ И.И."))
            .isEqualTo("индивидуальный предприниматель иванов и и")
        assertThat(normalizeKeyValue("NIKORA LLC")).isEqualTo("nikora llc")
        assertThat(normalizeKeyValue("შპს ნიკორა")).isEqualTo("შპს ნიკორა")
        assertThat(normalizeKeyValue("PYATEROCHKA 14158 MOSCOW RUS")).isEqualTo("pyaterochka moscow rus")
    }

    @Test
    fun `normalizeKeyValue - nothing left gives null`() {
        assertThat(normalizeKeyValue(null)).isNull()
        assertThat(normalizeKeyValue("")).isNull()
        assertThat(normalizeKeyValue("   ")).isNull()
        assertThat(normalizeKeyValue("12345")).isNull()
        assertThat(normalizeKeyValue("*1234")).isNull()
        assertThat(normalizeKeyValue("XXXX1234")).isNull()
        assertThat(normalizeKeyValue("--- / ---")).isNull()
    }

    // suggestionKey

    @Test
    fun `suggestionKey - takes the merchant when it is present`() {
        val key = suggestionKey(OperationType.EXPENSE, "PYATEROCHKA 14158", "ООО Агроторг", emptySet())

        assertThat(key).isEqualTo(SuggestionKey(OperationType.EXPENSE, "pyaterochka"))
    }

    @Test
    fun `suggestionKey - falls back to the counterparty when the merchant is missing`() {
        assertThat(suggestionKey(OperationType.INCOME, null, "ООО «Ромашка»", emptySet()))
            .isEqualTo(SuggestionKey(OperationType.INCOME, "ооо ромашка"))
        assertThat(suggestionKey(OperationType.INCOME, "  ", "ООО «Ромашка»", emptySet()))
            .isEqualTo(SuggestionKey(OperationType.INCOME, "ооо ромашка"))
    }

    @Test
    fun `suggestionKey - falls back to the counterparty when nothing is left of the merchant`() {
        val key = suggestionKey(OperationType.EXPENSE, "*1234", "Иван Иванович И.", emptySet())

        assertThat(key).isEqualTo(SuggestionKey(OperationType.EXPENSE, "иван иванович и"))
    }

    @Test
    fun `suggestionKey - the same value from the merchant and from the counterparty gives the same key`() {
        assertThat(suggestionKey(OperationType.EXPENSE, "Пятёрочка", null, emptySet()))
            .isEqualTo(suggestionKey(OperationType.EXPENSE, null, "ПЯТЕРОЧКА", emptySet()))
    }

    @Test
    fun `suggestionKey - the operation type is part of the key`() {
        assertThat(suggestionKey(OperationType.EXPENSE, "OZON.RU", null, emptySet()))
            .isNotEqualTo(suggestionKey(OperationType.INCOME, "OZON.RU", null, emptySet()))
    }

    @Test
    fun `suggestionKey - removes noise tokens`() {
        val noise = setOf("ооо", "тоо", "moscow", "rus")

        assertThat(suggestionKey(OperationType.EXPENSE, "ООО «Ромашка»", null, noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ромашка"))
        assertThat(suggestionKey(OperationType.EXPENSE, "ТОО Ромашка", null, noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ромашка"))
        assertThat(suggestionKey(OperationType.EXPENSE, "PYATEROCHKA 14158 MOSCOW RUS", null, noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "pyaterochka"))
    }

    @Test
    fun `suggestionKey - falls back to the counterparty when the merchant is nothing but noise`() {
        val noise = setOf("ооо", "moscow")

        assertThat(suggestionKey(OperationType.EXPENSE, "MOSCOW 1234", "ООО Ромашка", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ромашка"))
    }

    @Test
    fun `suggestionKey - the merchant without noise wins over the counterparty`() {
        val noise = setOf("ооо", "moscow")

        assertThat(suggestionKey(OperationType.EXPENSE, "PYATEROCHKA MOSCOW", "ООО Агроторг", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "pyaterochka"))
    }

    @Test
    fun `suggestionKey - keeps the value as it is when both fields are nothing but noise`() {
        val noise = setOf("ооо", "moscow", "rus")

        assertThat(suggestionKey(OperationType.EXPENSE, "MOSCOW RUS", "ООО", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "moscow rus"))
        assertThat(suggestionKey(OperationType.EXPENSE, null, "ООО", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ооо"))
        assertThat(suggestionKey(OperationType.EXPENSE, "*1234", "ООО", noise))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "ооо"))
    }

    // keyValues

    @Test
    fun `keyValues - gives both normalized fields, merchant first, and skips empty ones`() {
        assertThat(keyValues("PYATEROCHKA 14158", "ООО Агроторг")).containsExactly("pyaterochka", "ооо агроторг")
        assertThat(keyValues("*1234", "ООО Агроторг")).containsExactly("ооо агроторг")
        assertThat(keyValues(null, "  ")).isEmpty()
    }

    @Test
    fun `suggestionKey - no type or nothing usable gives null`() {
        assertThat(suggestionKey(null, "PYATEROCHKA", null, emptySet())).isNull()
        assertThat(suggestionKey(OperationType.EXPENSE, null, null, emptySet())).isNull()
        assertThat(suggestionKey(OperationType.EXPENSE, "XXXX1234", "12345", emptySet())).isNull()
    }

    @Test
    fun `suggestionKey - uses merchant and counterparty of operation data and ignores the purpose`() {
        val data = OperationData(
            mcc = "5411",
            bankType = "Покупка",
            bankCategory = "Супермаркеты",
            merchant = "PYATEROCHKA 14158",
            counterparty = "ООО Агроторг",
            purpose = "Оплата товаров",
            raw = "15.01.2024;Покупка;PYATEROCHKA 14158;-1234,56 RUB",
        )
        val onlyPurpose = OperationData(purpose = "Оплата товаров", raw = "15.01.2024;Оплата товаров")

        assertThat(suggestionKey(OperationType.EXPENSE, data, emptySet()))
            .isEqualTo(SuggestionKey(OperationType.EXPENSE, "pyaterochka"))
        assertThat(suggestionKey(OperationType.EXPENSE, onlyPurpose, emptySet())).isNull()
    }
}
