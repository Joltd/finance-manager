package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.emptyTotal
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

class ImportDataTotalsServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val service = ImportDataTotalsService(importDataRepository, entryRepository)

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
    }

    @Test
    fun `calculateTotals - aggregates parsed entries without linked operation by currency`() {
        val date = LocalDate.of(2026, 2, 3)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = date)
        val linkedDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = date.plusDays(1))
        importData.days.addAll(listOf(day, linkedDay))
        val expenseAccount = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val incomeAccount = Account(id = UUID.randomUUID(), name = "Salary", type = AccountType.INCOME)
        val expense = importEntry(
            day,
            OperationType.EXPENSE,
            amount = Amount(1_000, "USD"),
            accountFrom = account,
            accountTo = expenseAccount,
        )
        val income = importEntry(
            day,
            OperationType.INCOME,
            amount = Amount(400, "USD"),
            accountFrom = incomeAccount,
            accountTo = account,
        )
        val foreignCurrency = importEntry(
            day,
            OperationType.EXPENSE,
            amount = Amount(2_000, "EUR"),
            accountFrom = account,
            accountTo = expenseAccount,
        )
        val incomplete = importEntry(day, null, amount = null)
        income.operation = operation(date, OperationType.INCOME, incomeAccount, account, Amount(400, "USD"))
        val linkedExpense = importEntry(
            linkedDay,
            OperationType.EXPENSE,
            amount = Amount(300, "USD"),
            accountFrom = account,
            accountTo = expenseAccount,
        )
        linkedExpense.operation = operation(linkedDay.date!!, OperationType.EXPENSE, account, expenseAccount, Amount(300, "USD"))
        whenever(entryRepository.findEntriesByImportDataId(importId))
            .thenReturn(listOf(expense, income, foreignCurrency, incomplete, linkedExpense))

        service.calculateTotals(importId)

        assertThat(day.totals).hasSize(1)
        assertThat(day.totals.single().parsed).isEqualTo(Amount(-1_000, "USD"))
        assertThat(day.totals.single().actual).isNull()
        assertThat(linkedDay.totals.single().parsed).isEqualTo(Amount(0, "USD"))
        assertThat(importData.totals.single().parsed).isEqualTo(Amount(-1_000, "USD"))
        assertThat(importData.totals.single().actual).isNull()
    }

    @Test
    fun `calculateTotals - keeps the entered actual balance of a currency that still has a total`() {
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        importData.days.add(day)
        importData.totals.add(emptyTotal("USD").also { it.importData = importData; it.actual = Amount(5_000, "USD") })
        importData.totals.add(emptyTotal("EUR").also { it.importData = importData; it.actual = Amount(7_000, "EUR") })
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val expense = importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = category)
        whenever(entryRepository.findEntriesByImportDataId(importId)).thenReturn(listOf(expense))

        service.calculateTotals(importId)

        val total = importData.totals.single()
        assertThat(total.currency).isEqualTo("USD")
        assertThat(total.parsed).isEqualTo(Amount(-1_000, "USD"))
        assertThat(total.actual).isEqualTo(Amount(5_000, "USD"))
    }
}
