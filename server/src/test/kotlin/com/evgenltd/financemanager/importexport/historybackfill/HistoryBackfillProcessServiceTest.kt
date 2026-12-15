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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.UUID

class HistoryBackfillProcessServiceTest {

    private val actionService = mock<HistoryBackfillActionService>()
    private val client = mock<HistoryBackfillOpenAiClient>()
    private val aiService = mock<AiService>()
    private val asyncRunner = mock<HistoryBackfillAsyncRunner>()

    /** Real `hintInput`, so the test checks the new hint format. */
    private val importDataActionService = ImportDataActionService(
        mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(),
        ImportDataConverter(mock(), mock()),
        mock(),
    )

    private val service = HistoryBackfillProcessService(
        actionService,
        client,
        aiService,
        importDataActionService,
        asyncRunner,
    )

    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val third = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        whenever(aiService.embedding(any())).thenAnswer { invocation ->
            invocation.getArgument<List<String>>(0).map { EmbeddingResult(input = it, vector = floatArrayOf(it.length.toFloat())) }
        }
        whenever(actionService.applyBatch(any())).thenAnswer { invocation ->
            val updates = invocation.getArgument<List<HistoryBackfillUpdate>>(0)
            HistoryBackfillApplyResult(
                filled = updates.count { !it.facts.isEmpty() },
                empty = updates.count { it.facts.isEmpty() },
                alreadyFilled = 0,
            )
        }
        doAnswer { it.getArgument<() -> Unit>(0).invoke() }.whenever(asyncRunner).run(any())
    }

    @Test
    fun `runBatch - applies facts strictly by id and recomputes hints in the new format`() {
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

        val outcome = service.runBatch(listOf(first, second, third))

        val captor = argumentCaptor<List<HistoryBackfillUpdate>>()
        verify(actionService).applyBatch(captor.capture())
        val updates = captor.firstValue.associateBy { it.operationDataId }
        assertThat(updates.keys).containsExactlyInAnyOrder(first, third)
        assertThat(updates.getValue(first).facts.merchant).isEqualTo("Shop")
        assertThat(updates.getValue(first).hintInput).isEqualTo("merchant: Shop\nmcc: 5411")
        assertThat(updates.getValue(first).hintVector).containsExactly("merchant: Shop\nmcc: 5411".length.toFloat())
        assertThat(updates.getValue(third).hintInput).isEqualTo("row 3")
        assertThat(updates.getValue(third).hintVector).containsExactly("row 3".length.toFloat())
        assertThat(outcome).isEqualTo(
            HistoryBackfillProcessService.BatchOutcome(filled = 1, empty = 1, skipped = 1, alreadyFilled = 0)
        )
    }

    @Test
    fun `runBatch - sends only records that are still empty`() {
        whenever(actionService.loadItems(listOf(first, second))).thenReturn(listOf(item(second, "row 2")))
        whenever(client.extract(any())).thenReturn(listOf(HistoryFacts(id = second.toString(), merchant = "Shop")))

        val outcome = service.runBatch(listOf(first, second))

        verify(client).extract(listOf(item(second, "row 2")))
        assertThat(outcome).isEqualTo(
            HistoryBackfillProcessService.BatchOutcome(filled = 1, empty = 0, skipped = 0, alreadyFilled = 1)
        )
    }

    @Test
    fun `runBatch - nothing left to fill calls no model`() {
        whenever(actionService.loadItems(listOf(first))).thenReturn(emptyList())

        val outcome = service.runBatch(listOf(first))

        verify(client, never()).extract(any())
        verify(actionService, never()).applyBatch(any())
        assertThat(outcome.alreadyFilled).isEqualTo(1)
    }

    @Test
    fun `start - selects the last year and processes candidates in batches`() {
        whenever(actionService.findCandidateIds(any())).thenReturn(listOf(first, second, third))
        whenever(actionService.loadItems(any())).thenAnswer { invocation ->
            invocation.getArgument<List<UUID>>(0).map { item(it, "row") }
        }
        whenever(client.extract(any())).thenAnswer { invocation ->
            invocation.getArgument<List<HistoryBackfillItem>>(0).map { HistoryFacts(id = it.id.toString(), merchant = "Shop") }
        }

        val result = service.start(batchSize = 2, maxBatches = null)

        assertThat(result.started).isTrue()
        verify(actionService).findCandidateIds(LocalDate.now().minusYears(1))
        verify(actionService).loadItems(listOf(first, second))
        verify(actionService).loadItems(listOf(third))
        val status = service.status()
        assertThat(status.running).isFalse()
        assertThat(status.error).isNull()
        assertThat(status.candidates).isEqualTo(3)
        assertThat(status.batches).isEqualTo(2)
        assertThat(status.filled).isEqualTo(3)
    }

    @Test
    fun `start - max batches limits a trial run`() {
        whenever(actionService.findCandidateIds(any())).thenReturn(listOf(first, second, third))
        whenever(actionService.loadItems(any())).thenReturn(emptyList())

        service.start(batchSize = 1, maxBatches = 2)

        verify(actionService, times(2)).loadItems(any())
        assertThat(service.status().batches).isEqualTo(2)
    }

    @Test
    fun `start - a failed batch stops the run and keeps the error, a new run starts again`() {
        whenever(actionService.findCandidateIds(any())).thenReturn(listOf(first, second))
        whenever(actionService.loadItems(any())).thenAnswer { invocation ->
            invocation.getArgument<List<UUID>>(0).map { item(it, "row") }
        }
        whenever(client.extract(any())).thenThrow(IllegalStateException("OpenAI request failed"))

        service.start(batchSize = 1, maxBatches = null)

        verify(actionService, times(1)).loadItems(any())
        assertThat(service.status().running).isFalse()
        assertThat(service.status().error).isEqualTo("OpenAI request failed")
        assertThat(service.start(batchSize = 1, maxBatches = null).started).isTrue()
    }

    @Test
    fun `start - a second start while running is refused`() {
        var nested: HistoryBackfillStartRecord? = null
        doAnswer { nested = service.start(batchSize = null, maxBatches = null) }.whenever(asyncRunner).run(any())

        val result = service.start(batchSize = null, maxBatches = null)

        assertThat(result.started).isTrue()
        val refused = nested!!
        assertThat(refused.started).isFalse()
        assertThat(refused.status.running).isTrue()
    }

    private fun item(id: UUID, raw: String) = HistoryBackfillItem(id = id, account = "Black (Tinkoff)", raw = raw)
}
