package com.evgenltd.financemanager.importexport.repository

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.repository.OperationDataRepository
import com.evgenltd.financemanager.operation.repository.OperationRepository
import com.evgenltd.financemanager.testsupport.AbstractRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/** History of the category suggestion (CATEGORY_SUGGESTION.md, stage 3); not run during stages (D-34). */
class SuggestionHistoryRepositoryTest : AbstractRepositoryTest() {

    @Autowired
    private lateinit var suggestionHistoryRepository: SuggestionHistoryRepository

    @Autowired
    private lateinit var accountRepository: AccountRepository

    @Autowired
    private lateinit var operationRepository: OperationRepository

    @Autowired
    private lateinit var operationDataRepository: OperationDataRepository

    private val today = LocalDate.of(2026, 6, 30)

    @Test
    fun `findByAccountTo - expenses of the period with facts and a live counter account of the expected type`() {
        val bank = account("Bank", AccountType.ACCOUNT)
        val food = account("Food", AccountType.EXPENSE)
        val removed = account("Old", AccountType.EXPENSE, deleted = true)
        val salary = account("Salary", AccountType.INCOME)
        save(today.minusDays(1), OperationType.EXPENSE, bank, food, OperationData(raw = "row", merchant = "Shop", mcc = "5411"))
        save(today.minusDays(2), OperationType.EXPENSE, bank, food, data = null)
        save(today.minusDays(3), OperationType.EXPENSE, bank, removed, OperationData(raw = "row"))
        save(today.minusYears(2), OperationType.EXPENSE, bank, food, OperationData(raw = "row"))
        save(today.minusDays(4), OperationType.INCOME, salary, bank, OperationData(raw = "row", counterparty = "Employer"))

        val expenses = suggestionHistoryRepository.findByAccountTo(
            OperationType.EXPENSE,
            AccountType.EXPENSE,
            today.minusYears(1),
            today,
        )
        val incomes = suggestionHistoryRepository.findByAccountFrom(
            OperationType.INCOME,
            AccountType.INCOME,
            today.minusYears(1),
            today,
        )

        assertThat(expenses.map { listOf(it.date, it.type, it.accountId, it.merchant, it.mcc) })
            .containsExactly(listOf(today.minusDays(1), OperationType.EXPENSE, food.id, "Shop", "5411"))
        assertThat(incomes.map { listOf(it.accountId, it.counterparty) })
            .containsExactly(listOf(salary.id, "Employer"))
    }

    private fun account(name: String, type: AccountType, deleted: Boolean = false): Account =
        accountRepository.save(Account(name = name, type = type, deleted = deleted))

    private fun save(date: LocalDate, type: OperationType, from: Account, to: Account, data: OperationData?) {
        operationRepository.save(
            Operation(
                date = date,
                type = type,
                amountFrom = Amount(10_000, "USD"),
                accountFrom = from,
                amountTo = Amount(10_000, "USD"),
                accountTo = to,
                description = null,
                operationData = data?.let { operationDataRepository.save(it) },
            ),
        )
    }
}
