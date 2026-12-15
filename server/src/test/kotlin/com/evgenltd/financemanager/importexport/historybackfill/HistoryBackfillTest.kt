package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.operation.entity.OperationData
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class HistoryBackfillTest {

    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val third = UUID.randomUUID()

    @Test
    fun `matchFacts - matches answers by id regardless of order`() {
        val match = matchFacts(
            listOf(first, second),
            listOf(HistoryFacts(id = second.toString(), merchant = "B"), HistoryFacts(id = " $first ", merchant = "A")),
        )

        assertThat(match.matched.mapValues { it.value.merchant }).isEqualTo(mapOf(first to "A", second to "B"))
        assertThat(match.unknown).isEmpty()
        assertThat(match.duplicated).isEmpty()
        assertThat(match.missing).isEmpty()
    }

    @Test
    fun `matchFacts - ignores unknown ids and reports missing ones`() {
        val foreign = UUID.randomUUID()
        val match = matchFacts(
            listOf(first, second),
            listOf(
                HistoryFacts(id = first.toString(), merchant = "A"),
                HistoryFacts(id = foreign.toString(), merchant = "X"),
                HistoryFacts(id = "1", merchant = "Y"),
            ),
        )

        assertThat(match.matched.keys).containsExactly(first)
        assertThat(match.unknown).containsExactly(foreign.toString(), "1")
        assertThat(match.missing).containsExactly(second)
    }

    @Test
    fun `matchFacts - skips ids answered more than once`() {
        val match = matchFacts(
            listOf(first, second, third),
            listOf(
                HistoryFacts(id = first.toString(), merchant = "A"),
                HistoryFacts(id = first.toString(), merchant = "A2"),
                HistoryFacts(id = second.toString(), merchant = "B"),
            ),
        )

        assertThat(match.matched.keys).containsExactly(second)
        assertThat(match.duplicated).containsExactly(first)
        assertThat(match.missing).containsExactly(third)
    }

    @Test
    fun `hasNoFacts - blank values count as empty, raw does not count`() {
        assertThat(OperationData(raw = "row", merchant = " ", purpose = "").hasNoFacts()).isTrue()
        assertThat(OperationData(raw = "row", mcc = "5411").hasNoFacts()).isFalse()
        assertThat(OperationData(raw = "row", transactionId = "tx").hasNoFacts()).isFalse()
    }

    @Test
    fun `applyFacts - trims, turns blanks into null and cuts to the column length`() {
        val data = OperationData(raw = "row")

        data.applyFacts(
            HistoryFacts(
                id = first.toString(),
                transactionId = " tx-1 ",
                mcc = "",
                bankType = "  ",
                bankCategory = "Groceries",
                merchant = "M".repeat(300),
                counterparty = null,
                purpose = "Food",
            )
        )

        assertThat(data.transactionId).isEqualTo("tx-1")
        assertThat(data.mcc).isNull()
        assertThat(data.bankType).isNull()
        assertThat(data.bankCategory).isEqualTo("Groceries")
        assertThat(data.merchant).hasSize(MAX_FIELD_LENGTH)
        assertThat(data.counterparty).isNull()
        assertThat(data.purpose).isEqualTo("Food")
        assertThat(data.raw).isEqualTo("row")
    }

    @Test
    fun `isEmpty - an answer with only blank facts is empty`() {
        assertThat(HistoryFacts(id = "x", merchant = " ").isEmpty()).isTrue()
        assertThat(HistoryFacts(id = "x", purpose = "Rent").isEmpty()).isFalse()
    }
}
