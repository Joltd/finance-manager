package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.AbstractIntegrationTest
import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.ai.entity.Embedding
import com.evgenltd.financemanager.ai.repository.EmbeddingRepository
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.user.component.withRootTenant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.LocalDate
import java.util.UUID

/** Queue selection of the migration, queue queries and the batch transaction (not run during stages, D-34). */
class HistoryBackfillIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var historyBackfillActionService: HistoryBackfillActionService

    @Autowired
    private lateinit var embeddingRepository: EmbeddingRepository

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    private lateinit var account: Account
    private lateinit var category: Account

    @BeforeEach
    fun setUp() {
        cleanupTestData()
        jdbcTemplate.update("delete from history_backfill_queue")
        withTenant {
            account = accountRepository.save(Account(name = "Bank", type = AccountType.ACCOUNT, parser = "Tinkoff"))
            category = accountRepository.save(Account(name = "Food", type = AccountType.EXPENSE))
        }
    }

    @Test
    fun `migration selection - only operations of the last year with raw and without any facts`() {
        val today = LocalDate.now()
        val candidate = save(today.minusDays(10), OperationData(raw = "row 1"))
        val blankFacts = save(today.minusDays(20), OperationData(raw = "row 2", merchant = " ", purpose = ""))
        save(today.minusYears(2), OperationData(raw = "old row"))
        save(today.minusDays(5), OperationData(raw = "row 3", merchant = "Shop"))
        save(today.minusDays(5), OperationData(raw = "row 4", transactionId = "tx"))
        save(today.minusDays(5), OperationData(raw = " "))

        jdbcTemplate.update(migrationInsert())

        assertThat(queued()).containsExactlyInAnyOrder(candidate.id, blankFacts.id)
    }

    @Test
    fun `findQueued - pages the queue by id across tenants under the root tenant`() {
        val ids = (1..3).map { save(LocalDate.now(), OperationData(raw = "row $it")).id!! }
        ids.forEach { enqueue(it) }

        val firstPage = withRootTenant { historyBackfillActionService.findQueued(UUID(0, 0), 2) }
        val secondPage = withRootTenant { historyBackfillActionService.findQueued(firstPage.last(), 2) }

        assertThat(firstPage).hasSize(2)
        assertThat(firstPage + secondPage).containsExactlyInAnyOrderElementsOf(ids)
        assertThat(secondPage).hasSize(1)
        assertThat(withRootTenant { historyBackfillActionService.loadItems(ids) }.map { it.id })
            .containsExactlyElementsOf(ids)
    }

    @Test
    fun `applyBatch - writes facts, replaces the hint, deletes the old embedding and dequeues`() {
        val oldHint = withTenant { embeddingRepository.save(Embedding(input = "row 1", vector = FloatArray(1536) { 0.1f })) }
        val data = save(LocalDate.now(), OperationData(raw = "row 1", hint = oldHint))
        val other = save(LocalDate.now(), OperationData(raw = "row 2"))
        enqueue(data.id!!)
        enqueue(other.id!!)

        val result = withRootTenant {
            historyBackfillActionService.applyBatch(
                listOf(
                    HistoryBackfillUpdate(
                        operationDataId = data.id!!,
                        facts = HistoryFacts(id = data.id.toString(), merchant = "Shop"),
                        hintInput = "merchant: Shop",
                        hintVector = FloatArray(1536) { 0.2f },
                    )
                ),
                dequeue = listOf(data.id!!),
            )
        }

        assertThat(result.filled).isEqualTo(1)
        assertThat(queued()).containsExactly(other.id)
        withTenant {
            val saved = operationDataRepository.findById(data.id!!).orElseThrow()
            assertThat(saved.merchant).isEqualTo("Shop")
            assertThat(saved.hint!!.id).isNotEqualTo(oldHint.id)
            assertThat(saved.hint!!.input).isEqualTo("merchant: Shop")
            assertThat(embeddingRepository.existsById(oldHint.id!!)).isFalse()
        }
    }

    private fun migrationInsert(): String = javaClass.classLoader
        .getResource("db/migration/V79__History-backfill-queue.sql")!!
        .readText()
        .substringAfter("insert into history_backfill_queue")
        .let { "insert into history_backfill_queue$it" }
        .trim()
        .removeSuffix(";")

    private fun enqueue(id: UUID) {
        jdbcTemplate.update("insert into history_backfill_queue(operation_data_id) values (?)", id)
    }

    private fun queued(): List<UUID> =
        jdbcTemplate.queryForList("select operation_data_id from history_backfill_queue", UUID::class.java).filterNotNull()

    private fun save(date: LocalDate, data: OperationData): OperationData = withTenant {
        val saved = operationDataRepository.save(data)
        operationRepository.save(
            Operation(
                date = date,
                type = OperationType.EXPENSE,
                amountFrom = Amount(10000, "RUB"),
                accountFrom = account,
                amountTo = Amount(10000, "RUB"),
                accountTo = category,
                description = null,
                operationData = saved,
            )
        )
        saved
    }
}
