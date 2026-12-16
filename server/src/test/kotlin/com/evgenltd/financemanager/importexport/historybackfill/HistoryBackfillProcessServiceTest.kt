package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.ai.record.EmbeddingResult
import com.evgenltd.financemanager.ai.service.AiService
import com.evgenltd.financemanager.importexport.service.ImportDataActionService
import com.evgenltd.financemanager.importexport.service.ImportDataConverter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class HistoryBackfillProcessServiceTest {

    private val actionService = mock<HistoryBackfillActionService>()
    private val client = mock<HistoryBackfillOpenAiClient>()
    private val aiService = mock<AiService>()

    /** Real `hintInput`, so the test checks the new hint format. */
    private val importDataActionService = ImportDataActionService(
        mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(),
        ImportDataConverter(mock(), mock()),
        mock(),
        mock(),
    )

    private val first = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val second = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val third = UUID.fromString("00000000-0000-0000-0000-000000000003")

    @BeforeEach
    fun setUp() {
        whenever(aiService.embedding(any())).thenAnswer { invocation ->
            invocation.getArgument<List<String>>(0).map { EmbeddingResult(input = it, vector = floatArrayOf(it.length.toFloat())) }
        }
        whenever(actionService.applyBatch(any(), any())).thenAnswer { invocation ->
            val updates = invocation.getArgument<List<HistoryBackfillUpdate>>(0)
            HistoryBackfillApplyResult(
                filled = updates.count { !it.facts.isEmpty() },
                empty = updates.count { it.facts.isEmpty() },
                alreadyFilled = 0,
            )
        }
    }

    @Test
    fun `runBatch - applies facts strictly by id, recomputes hints in the new format and dequeues answered ids`() {
        whenever(actionService.loadItems(listOf(first, second, third))).thenReturn(
            listOf(item(first, "row 1"), item(second, "row 2"), item(third, "row 3"))
        )
        whenever(client.extract(any())).thenReturn(
            listOf(
                HistoryFacts(id = third.toString()),
                HistoryFacts(id = first.toString(), merchant = "Shop", mcc = "5411"),
                HistoryFacts(id = UUID.randomUUID().toString(), merchant = "Foreign"),
            )
        )

        val outcome = service().runBatch(listOf(first, second, third))

        val updatesCaptor = argumentCaptor<List<HistoryBackfillUpdate>>()
        val dequeueCaptor = argumentCaptor<Collection<UUID>>()
        verify(actionService).applyBatch(updatesCaptor.capture(), dequeueCaptor.capture())
        val updates = updatesCaptor.firstValue.associateBy { it.operationDataId }
        assertThat(updates.keys).containsExactlyInAnyOrder(first, third)
        assertThat(updates.getValue(first).facts.merchant).isEqualTo("Shop")
        assertThat(updates.getValue(first).hintInput).isEqualTo("merchant: Shop\nmcc: 5411")
        assertThat(updates.getValue(first).hintVector).containsExactly("merchant: Shop\nmcc: 5411".length.toFloat())
        assertThat(updates.getValue(third).hintInput).isEqualTo("row 3")
        assertThat(updates.getValue(third).hintVector).containsExactly("row 3".length.toFloat())
        // second is missing in the answer: kept in the queue
        assertThat(dequeueCaptor.firstValue).containsExactlyInAnyOrder(first, third)
        assertThat(outcome).isEqualTo(HistoryBackfillBatchOutcome(filled = 1, empty = 1, skipped = 1, alreadyFilled = 0))
    }

    @Test
    fun `runBatch - sends only records that are still empty and dequeues the rest`() {
        whenever(actionService.loadItems(listOf(first, second))).thenReturn(listOf(item(second, "row 2")))
        whenever(client.extract(any())).thenReturn(listOf(HistoryFacts(id = second.toString(), merchant = "Shop")))

        val outcome = service().runBatch(listOf(first, second))

        verify(client).extract(listOf(item(second, "row 2")))
        val dequeueCaptor = argumentCaptor<Collection<UUID>>()
        verify(actionService).applyBatch(any(), dequeueCaptor.capture())
        assertThat(dequeueCaptor.firstValue).containsExactlyInAnyOrder(first, second)
        assertThat(outcome).isEqualTo(HistoryBackfillBatchOutcome(filled = 1, empty = 0, skipped = 0, alreadyFilled = 1))
    }

    @Test
    fun `runBatch - nothing left to fill calls no model and only dequeues`() {
        whenever(actionService.loadItems(listOf(first))).thenReturn(emptyList())

        val outcome = service().runBatch(listOf(first))

        verify(client, never()).extract(any())
        verify(actionService).applyBatch(emptyList(), listOf(first))
        assertThat(outcome.alreadyFilled).isEqualTo(1)
    }

    @Test
    fun `run - an empty queue calls no model`() {
        whenever(actionService.findQueued(any(), any())).thenReturn(emptyList())

        val summary = service().run()

        assertThat(summary).isEqualTo(HistoryBackfillSummary())
        verify(client, never()).extract(any())
        verify(actionService, never()).loadItems(any())
    }

    @Test
    fun `run - drains the queue in batches by keyset, so ids kept in the queue are not picked again`() {
        whenever(actionService.findQueued(UUID(0, 0), 2)).thenReturn(listOf(first, second))
        whenever(actionService.findQueued(second, 2)).thenReturn(listOf(third))
        whenever(actionService.findQueued(third, 2)).thenReturn(emptyList())
        whenever(actionService.loadItems(any())).thenAnswer { invocation ->
            invocation.getArgument<List<UUID>>(0).map { item(it, "row") }
        }
        // first is never answered: it stays in the queue, but the run moves on
        whenever(client.extract(any())).thenAnswer { invocation ->
            invocation.getArgument<List<HistoryBackfillItem>>(0)
                .filter { it.id != first }
                .map { HistoryFacts(id = it.id.toString(), merchant = "Shop") }
        }

        val summary = service(batchSize = 2).run()

        verify(actionService).loadItems(listOf(first, second))
        verify(actionService).loadItems(listOf(third))
        assertThat(summary).isEqualTo(HistoryBackfillSummary(batches = 2, filled = 2, skipped = 1))
    }

    @Test
    fun `run - a failed batch stops the run and leaves the queue to the next start`() {
        whenever(actionService.findQueued(any(), any())).thenReturn(listOf(first))
        whenever(actionService.loadItems(any())).thenReturn(listOf(item(first, "row")))
        whenever(client.extract(any())).thenThrow(IllegalStateException("OpenAI request failed"))

        val summary = service().run()

        assertThat(summary.error).isEqualTo("OpenAI request failed")
        assertThat(summary.batches).isEqualTo(0)
        verify(actionService, never()).applyBatch(any(), any())
        verify(actionService).findQueued(any(), any())
    }

    @Test
    fun `run - an invalid batch size is reported without touching the queue`() {
        val summary = service(batchSize = 0).run()

        assertThat(summary.error).contains("batch-size")
        verify(actionService, never()).findQueued(any(), any())
    }

    private fun service(batchSize: Int = DEFAULT_BATCH_SIZE) = HistoryBackfillProcessService(
        actionService,
        client,
        aiService,
        importDataActionService,
        batchSize,
    )

    private fun item(id: UUID, raw: String) = HistoryBackfillItem(id = id, account = "Black (Tinkoff)", raw = raw)
}
