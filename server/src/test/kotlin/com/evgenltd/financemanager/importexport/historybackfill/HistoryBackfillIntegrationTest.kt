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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/** Selection query and batch transaction against the database (not run during stages, D-34). */
class HistoryBackfillIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var historyBackfillActionService: HistoryBackfillActionService

    @Autowired
    private lateinit var embeddingRepository: EmbeddingRepository

    private lateinit var account: Account
    private lateinit var category: Account

    @BeforeEach
    fun setUp() {
        cleanupTestData()
        withTenant {
            account = accountRepository.save(Account(name = "Bank", type = AccountType.ACCOUNT, parser = "Tinkoff"))
            category = accountRepository.save(Account(name = "Food", type = AccountType.EXPENSE))
        }
    }

    @Test
    fun `findCandidateIds - only operations of the last year with raw and without any facts`() {
        val today = LocalDate.now()
        val candidate = save(today.minusDays(10), OperationData(raw = "row 1"))
        val blankFacts = save(today.minusDays(20), OperationData(raw = "row 2", merchant = " ", purpose = ""))
        save(today.minusYears(2), OperationData(raw = "old row"))
        save(today.minusDays(5), OperationData(raw = "row 3", merchant = "Shop"))
        save(today.minusDays(5), OperationData(raw = "row 4", transactionId = "tx"))
        save(today.minusDays(5), OperationData(raw = " "))

        val ids = withTenant { historyBackfillActionService.findCandidateIds(today.minusYears(1)) }

        assertThat(ids).containsExactly(candidate.id, blankFacts.id)
    }

    @Test
    fun `applyBatch - writes facts, replaces the hint and deletes the old embedding`() {
        val oldHint = withTenant { embeddingRepository.save(Embedding(input = "row 1", vector = FloatArray(1536) { 0.1f })) }
        val data = save(LocalDate.now(), OperationData(raw = "row 1", hint = oldHint))

        val result = withTenant {
            historyBackfillActionService.applyBatch(
                listOf(
                    HistoryBackfillUpdate(
                        operationDataId = data.id!!,
                        facts = HistoryFacts(id = data.id.toString(), merchant = "Shop"),
                        hintInput = "merchant: Shop",
                        hintVector = FloatArray(1536) { 0.2f },
                    )
                )
            )
        }

        assertThat(result.filled).isEqualTo(1)
        withTenant {
            val saved = operationDataRepository.findById(data.id!!).orElseThrow()
            assertThat(saved.merchant).isEqualTo("Shop")
            assertThat(saved.hint!!.id).isNotEqualTo(oldHint.id)
            assertThat(saved.hint!!.input).isEqualTo("merchant: Shop")
            assertThat(embeddingRepository.existsById(oldHint.id!!)).isFalse()
            assertThat(historyBackfillActionService.findCandidateIds(LocalDate.now().minusYears(1))).isEmpty()
        }
    }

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
