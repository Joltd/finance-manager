package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataSuggestionRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRepository
import com.evgenltd.financemanager.importexport.repository.SuggestionHistoryRow
import com.evgenltd.financemanager.importexport.service.ImportDataSuggestionService
import com.evgenltd.financemanager.importexport.service.categoryChoice
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

class ImportDataSuggestionServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val suggestionRepository = mock<ImportDataSuggestionRepository>()
    private val accountRepository = mock<AccountRepository>()
    private val historyRepository = mock<SuggestionHistoryRepository>()
    private val service = ImportDataSuggestionService(
        importDataRepository,
        entryRepository,
        suggestionRepository,
        accountRepository,
        historyRepository,
    )

    private val asOf = LocalDate.of(2026, 6, 30)
    private val importId = UUID.randomUUID()
    private val bank = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = bank, currency = "USD")
    private val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = asOf)
    private val food = Account(id = UUID.randomUUID(), name = "Food", type = AccountType.EXPENSE)
    private val cafe = Account(id = UUID.randomUUID(), name = "Cafe", type = AccountType.EXPENSE)
    private val salary = Account(id = UUID.randomUUID(), name = "Salary", type = AccountType.INCOME)
    private val removed = Account(id = UUID.randomUUID(), name = "Old", type = AccountType.EXPENSE, deleted = true)

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
        whenever(accountRepository.findAllById(any())).thenAnswer { invocation ->
            val ids = invocation.getArgument<Iterable<UUID>>(0).toSet()
            listOf(food, cafe, salary, removed).filter { it.id in ids }
        }
        whenever(historyRepository.findByAccountTo(eq(OperationType.EXPENSE), eq(AccountType.EXPENSE), any(), any()))
            .thenReturn(
                listOf(
                    row(OperationType.EXPENSE, food, merchant = "Shop", mcc = "5411"),
                    row(OperationType.EXPENSE, food, merchant = "Shop", mcc = "5411"),
                    row(OperationType.EXPENSE, removed, merchant = "Other", mcc = "5411"),
                ),
            )
        whenever(historyRepository.findByAccountFrom(eq(OperationType.INCOME), eq(AccountType.INCOME), any(), any()))
            .thenReturn(
                listOf(
                    row(OperationType.INCOME, salary, counterparty = "Employer LLC"),
                    row(OperationType.INCOME, salary, counterparty = "Employer LLC"),
                ),
            )
    }

    @Test
    fun `suggestCategories - stores suggestions with confidence and reason, assigns the counter account`() {
        val expense = expense(merchant = "SHOP")
        val income = entry(OperationType.INCOME, counterparty = "Employer LLC", accountTo = bank)
        stubEntries(expense, income)

        service.suggestCategories(importId, asOf, SuggestionParameters())

        assertThat(expense.accountTo).isSameAs(food)
        assertThat(expense.autoAssignSource).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(expense.autoAssignReason).isEqualTo("2 of 2 past operations with \"shop\"")
        assertThat(expense.valid).isTrue()
        assertThat(expense.suggestions.map { Triple(it.account, it.score, it.description) })
            .containsExactly(Triple(food, 1.0, "2 of 2 past operations with \"shop\""))

        assertThat(income.accountFrom).isSameAs(salary)
        assertThat(income.accountTo).isSameAs(bank)
        assertThat(income.autoAssignSource).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(income.valid).isTrue()
        verify(historyRepository).findByAccountTo(OperationType.EXPENSE, AccountType.EXPENSE, asOf.minusYears(1), asOf)
        verify(historyRepository).findByAccountFrom(OperationType.INCOME, AccountType.INCOME, asOf.minusYears(1), asOf)
    }

    @Test
    fun `suggestCategories - the bank category assigns where the key does not, a transfer to a person as any entry`() {
        whenever(historyRepository.findByAccountTo(eq(OperationType.EXPENSE), eq(AccountType.EXPENSE), any(), any()))
            .thenReturn(
                listOf("Shop A", "Shop B", "Shop C").map { row(OperationType.EXPENSE, food, merchant = it, bankCategory = "Супермаркеты") } +
                    listOf(
                        row(OperationType.EXPENSE, cafe, counterparty = "Ivan P.", bankCategory = "Переводы"),
                        row(OperationType.EXPENSE, cafe, counterparty = "Ivan P.", bankCategory = "Переводы"),
                    ),
            )
        val newShop = entry(OperationType.EXPENSE, merchant = "New shop", bankCategory = "супермаркеты", accountFrom = bank)
        val transfer = entry(OperationType.EXPENSE, counterparty = "Ivan P.", bankCategory = "Переводы", accountFrom = bank)
        stubEntries(newShop, transfer)

        service.suggestCategories(importId, asOf, SuggestionParameters())

        assertThat(newShop.accountTo).isSameAs(food)
        assertThat(newShop.autoAssignSource).isEqualTo(SuggestionSource.BANK_CATEGORY)
        assertThat(newShop.autoAssignReason).isEqualTo("3 of 3 past operations with bank category \"супермаркеты\"")
        assertThat(newShop.valid).isTrue()
        assertThat(transfer.accountTo).isSameAs(cafe)
        assertThat(transfer.autoAssignSource).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(transfer.autoAssignReason).isEqualTo("2 of 2 past operations with \"ivan p\"")
    }

    @Test
    fun `suggestCategories - keeps a counter account the entry already has`() {
        val expense = expense(merchant = "Shop", accountTo = cafe)
        stubEntries(expense)

        service.suggestCategories(importId, asOf, SuggestionParameters())

        assertThat(expense.accountTo).isSameAs(cafe)
        assertThat(expense.autoAssignSource).isNull()
        assertThat(expense.autoAssignReason).isNull()
        assertThat(expense.suggestions.map { it.account }).containsExactly(food)
    }

    @Test
    fun `suggestCategories - deleted accounts are not suggested`() {
        val expense = expense(merchant = "New shop", mcc = "5411")
        stubEntries(expense)

        service.suggestCategories(importId, asOf, SuggestionParameters())

        // the mcc gives Food two thirds and the deleted account one third, only Food is stored
        assertThat(expense.suggestions.map { it.account }).containsExactly(food)
        assertThat(expense.suggestions.single().description).isEqualTo("2 of 3 past operations with MCC 5411")
        assertThat(expense.accountTo).isNull()
        assertThat(expense.autoAssignSource).isNull()
    }

    @Test
    fun `suggestCategories - skips linked, hidden and untyped entries`() {
        val operation = Operation(
            id = UUID.randomUUID(),
            date = asOf,
            type = OperationType.EXPENSE,
            amountFrom = Amount(1_000, "USD"),
            accountFrom = bank,
            amountTo = Amount(1_000, "USD"),
            accountTo = cafe,
            description = null,
        )
        val linked = expense(merchant = "Shop").also { it.operation = operation }
        val hidden = expense(merchant = "Shop").also { it.hidden = true }
        val untyped = entry(type = null, merchant = "Shop")
        stubEntries(linked, hidden, untyped)

        service.suggestCategories(importId, asOf, SuggestionParameters())

        listOf(linked, hidden, untyped).forEach {
            assertThat(it.accountTo).isNull()
            assertThat(it.suggestions).isEmpty()
        }
        verify(historyRepository, never()).findByAccountTo(any(), any(), any(), any())
    }

    @Test
    fun `propagateChoices - a manual choice goes to the visible unlinked entries with the same key, with a mark`() {
        val chosen = expense(merchant = "Pyaterochka 123")
        val choice = chosen.categoryChoice()
        chosen.accountTo = cafe
        val same = expense(merchant = "PYATEROCHKA")
        val sameAsCounterparty = entry(OperationType.EXPENSE, counterparty = "pyaterochka", accountFrom = bank)
        val income = entry(OperationType.INCOME, merchant = "Pyaterochka", accountTo = bank)
        val hidden = expense(merchant = "Pyaterochka").also { it.hidden = true }
        val assigned = expense(merchant = "Pyaterochka", accountTo = food).also { it.autoAssignSource = SuggestionSource.EXACT_KEY }
        val other = expense(merchant = "Other")
        stubEntries(chosen, same, sameAsCounterparty, income, hidden, assigned, other)

        service.propagateChoices(importId, listOf(choice), asOf, SuggestionParameters())

        listOf(same, sameAsCounterparty).forEach {
            assertThat(it.accountTo).isSameAs(cafe)
            assertThat(it.autoAssignSource).isEqualTo(SuggestionSource.SAME_IMPORT)
            assertThat(it.autoAssignReason).isEqualTo("chosen for another entry with \"pyaterochka\"")
            assertThat(it.valid).isTrue()
        }
        assertThat(chosen.autoAssignSource).isNull()
        assertThat(income.accountFrom).isNull()
        assertThat(hidden.accountTo).isNull()
        assertThat(assigned.accountTo).isSameAs(food)
        assertThat(assigned.autoAssignSource).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(other.accountTo).isNull()
    }

    @Test
    fun `propagateChoices - a removed choice clears its followers`() {
        val chosen = expense(merchant = "Shop", accountTo = cafe)
        val choice = chosen.categoryChoice()
        chosen.accountTo = null
        val follower = expense(merchant = "Shop", accountTo = cafe).also {
            it.autoAssignSource = SuggestionSource.SAME_IMPORT
            it.autoAssignReason = "chosen for another entry with \"shop\""
            it.refreshValid()
        }
        stubEntries(chosen, follower)

        service.propagateChoices(importId, listOf(choice), asOf, SuggestionParameters())

        assertThat(follower.accountTo).isNull()
        assertThat(follower.autoAssignSource).isNull()
        assertThat(follower.autoAssignReason).isNull()
        assertThat(follower.valid).isFalse()
    }

    @Test
    fun `propagateChoices - loads nothing without a manual choice before or after the batch`() {
        val retyped = entry(OperationType.EXPENSE, merchant = "Shop", accountFrom = bank)
        val choice = retyped.categoryChoice()
        retyped.type = OperationType.TRANSFER
        val cascade = expense(merchant = "Shop", accountTo = food).also { it.autoAssignSource = SuggestionSource.EXACT_KEY }
        val cascadeChoice = cascade.categoryChoice()
        cascade.hidden = true

        service.propagateChoices(importId, listOf(choice, cascadeChoice), asOf, SuggestionParameters())

        verify(entryRepository, never()).findEntriesByImportDataId(any())
        verify(historyRepository, never()).findByAccountTo(any(), any(), any(), any())
    }

    private fun stubEntries(vararg entries: ImportDataEntry) {
        whenever(entryRepository.findEntriesByImportDataId(importId)).thenReturn(entries.toList())
    }

    private fun expense(merchant: String, mcc: String? = null, accountTo: Account? = null) =
        entry(OperationType.EXPENSE, merchant = merchant, mcc = mcc, accountFrom = bank, accountTo = accountTo)

    private fun entry(
        type: OperationType?,
        merchant: String? = null,
        counterparty: String? = null,
        mcc: String? = null,
        bankCategory: String? = null,
        accountFrom: Account? = null,
        accountTo: Account? = null,
    ) = ImportDataEntry(
        id = UUID.randomUUID(),
        importDataDay = day,
        operationData = OperationData(
            raw = "row",
            merchant = merchant,
            counterparty = counterparty,
            mcc = mcc,
            bankCategory = bankCategory,
        ),
        date = asOf,
        type = type,
        amountFrom = Amount(1_000, "USD"),
        accountFrom = accountFrom,
        amountTo = Amount(1_000, "USD"),
        accountTo = accountTo,
    )

    private fun row(
        type: OperationType,
        account: Account,
        merchant: String? = null,
        counterparty: String? = null,
        mcc: String? = null,
        bankCategory: String? = null,
    ): SuggestionHistoryRow = HistoryRow(asOf.minusDays(1), type, account.id!!, merchant, counterparty, mcc, bankCategory)

    private data class HistoryRow(
        override val date: LocalDate,
        override val type: OperationType,
        override val accountId: UUID,
        override val merchant: String?,
        override val counterparty: String?,
        override val mcc: String?,
        override val bankCategory: String?,
    ) : SuggestionHistoryRow
}
