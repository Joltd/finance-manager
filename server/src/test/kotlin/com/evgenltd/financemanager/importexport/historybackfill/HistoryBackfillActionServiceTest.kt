package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.UUID

class HistoryBackfillActionServiceTest {

    private val repository = mock<HistoryBackfillRepository>()
    private val service = HistoryBackfillActionService(repository)

    private val bank = Account(id = UUID.randomUUID(), name = "Black", type = AccountType.ACCOUNT, parser = "Tinkoff")
    private val shop = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)

    @Test
    fun `loadItems - keeps the requested order, adds the bank account and skips data that already has facts`() {
        val empty = data("row 1")
        val filled = data("row 2", merchant = "Shop")
        val other = data("row 3")
        whenever(repository.findOperations(any())).thenReturn(
            listOf(operation(other), operation(filled), operation(empty))
        )

        val items = service.loadItems(listOf(empty.id!!, filled.id!!, other.id!!))

        assertThat(items).containsExactly(
            HistoryBackfillItem(id = empty.id!!, account = "Black (Tinkoff)", raw = "row 1"),
            HistoryBackfillItem(id = other.id!!, account = "Black (Tinkoff)", raw = "row 3"),
        )
    }

    @Test
    fun `applyBatch - writes trimmed facts and dequeues`() {
        val target = data("row 1")
        whenever(repository.findOperationData(any())).thenReturn(listOf(target))

        val result = service.applyBatch(
            listOf(update(target.id!!, HistoryFacts(id = target.id.toString(), merchant = " Shop ", mcc = "5411"))),
            dequeue = listOf(target.id!!),
        )

        assertThat(result).isEqualTo(HistoryBackfillApplyResult(filled = 1, empty = 0, alreadyFilled = 0))
        assertThat(target.merchant).isEqualTo("Shop")
        assertThat(target.mcc).isEqualTo("5411")
        verify(repository).dequeue(listOf(target.id!!))
    }

    @Test
    fun `applyBatch - without updates only removes ids from the queue`() {
        val id = UUID.randomUUID()

        val result = service.applyBatch(emptyList(), dequeue = listOf(id))

        assertThat(result).isEqualTo(HistoryBackfillApplyResult(filled = 0, empty = 0, alreadyFilled = 0))
        verify(repository).dequeue(listOf(id))
        verify(repository, never()).findOperationData(any())
    }

    @Test
    fun `applyBatch - an empty answer keeps the facts empty and is counted as empty`() {
        val target = data("row 1")
        whenever(repository.findOperationData(any())).thenReturn(listOf(target))

        val result = service.applyBatch(
            listOf(update(target.id!!, HistoryFacts(id = target.id.toString()))),
            dequeue = listOf(target.id!!),
        )

        assertThat(result).isEqualTo(HistoryBackfillApplyResult(filled = 0, empty = 1, alreadyFilled = 0))
        assertThat(target.hasNoFacts()).isTrue()
    }

    @Test
    fun `applyBatch - data filled since it was queued is not touched, but leaves the queue`() {
        val target = data("row 1", merchant = "Kept")
        whenever(repository.findOperationData(any())).thenReturn(listOf(target))

        val result = service.applyBatch(
            listOf(update(target.id!!, HistoryFacts(id = target.id.toString(), merchant = "Other"))),
            dequeue = listOf(target.id!!),
        )

        assertThat(result).isEqualTo(HistoryBackfillApplyResult(filled = 0, empty = 0, alreadyFilled = 1))
        assertThat(target.merchant).isEqualTo("Kept")
        verify(repository).dequeue(listOf(target.id!!))
    }

    @Test
    fun `applyBatch - long facts are cut to the column length`() {
        val target = data("row 1")
        whenever(repository.findOperationData(any())).thenReturn(listOf(target))

        service.applyBatch(
            listOf(update(target.id!!, HistoryFacts(id = target.id.toString(), purpose = "x".repeat(400)))),
            dequeue = emptyList(),
        )

        assertThat(target.purpose).hasSize(MAX_FIELD_LENGTH)
    }

    private fun update(id: UUID, facts: HistoryFacts) = HistoryBackfillUpdate(operationDataId = id, facts = facts)

    private fun data(raw: String, merchant: String? = null) = OperationData(
        id = UUID.randomUUID(),
        raw = raw,
        merchant = merchant,
    )

    private fun operation(data: OperationData) = Operation(
        id = UUID.randomUUID(),
        date = LocalDate.now(),
        type = OperationType.EXPENSE,
        amountFrom = Amount(10000, "RUB"),
        accountFrom = bank,
        amountTo = Amount(10000, "RUB"),
        accountTo = shop,
        description = null,
        operationData = data,
    )
}
