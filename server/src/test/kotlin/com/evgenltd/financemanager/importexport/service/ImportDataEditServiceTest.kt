package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.record.AccountReferenceRecord
import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.repository.ImportDataDayRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.repository.OperationRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/**
 * The propagation and the totals after a batch are composed by `ImportDataProcessService`, see
 * `ImportDataProcessServiceTest`; here [ImportDataEdit.changed] and [ImportDataEdit.choices] tell what they get.
 */
class ImportDataEditServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val dayRepository = mock<ImportDataDayRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val operationRepository = mock<OperationRepository>()
    private val accountRepository = mock<AccountRepository>()
    private val service = ImportDataEditService(
        importDataRepository,
        dayRepository,
        entryRepository,
        operationRepository,
        accountRepository,
    )

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
    }

    @Test
    fun `updateEntries - applies the snapshot and recalculates validity`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val date = LocalDate.of(2026, 2, 3)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = date)
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val entry = stubEntry(importEntry(day, type = null, amount = null))
        stubAccounts(account, category)

        val result = service.updateEntries(
            importId,
            listOf(
                snapshot(
                    entry,
                    date,
                    OperationType.EXPENSE,
                    accountFrom = account,
                    accountTo = category,
                    amount = Amount(2_000, "USD"),
                    description = "Lunch",
                ),
            ),
        )

        assertThat(result.errors).isEmpty()
        // the batch changed something, so the process recalculates the totals
        assertThat(result.changed).isTrue()
        assertThat(entry.type).isEqualTo(OperationType.EXPENSE)
        assertThat(entry.amountFrom).isEqualTo(Amount(2_000, "USD"))
        assertThat(entry.accountFrom).isSameAs(account)
        assertThat(entry.amountTo).isEqualTo(Amount(2_000, "USD"))
        assertThat(entry.accountTo).isSameAs(category)
        assertThat(entry.description).isEqualTo("Lunch")
        assertThat(entry.valid).isTrue()
    }

    @Test
    fun `updateEntries - keeps an incomplete snapshot invalid`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val entry = stubEntry(importEntry(day, OperationType.EXPENSE))
        stubAccounts(account)

        val result = service.updateEntries(
            importId,
            listOf(snapshot(entry, day.date!!, OperationType.EXPENSE, accountFrom = account, amount = null)),
        )

        assertThat(result.errors).isEmpty()
        assertThat(entry.accountTo).isNull()
        assertThat(entry.amountFrom).isNull()
        assertThat(entry.valid).isFalse()
    }

    @Test
    fun `updateEntries - allows exchange within the import account`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val entry = stubEntry(importEntry(day, OperationType.EXPENSE))
        stubAccounts(account)

        val result = service.updateEntries(
            importId,
            listOf(snapshot(entry, day.date!!, OperationType.EXCHANGE, accountFrom = account, accountTo = account)),
        )

        assertThat(result.errors).isEmpty()
        assertThat(entry.type).isEqualTo(OperationType.EXCHANGE)
        assertThat(entry.valid).isTrue()
    }

    @Test
    fun `updateEntries - clears the auto-assignment when the counter account changes`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val food = Account(id = UUID.randomUUID(), name = "Food", type = AccountType.EXPENSE)
        val cafe = Account(id = UUID.randomUUID(), name = "Cafe", type = AccountType.EXPENSE)
        val changed = stubEntry(autoAssigned(importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = food)))
        val kept = stubEntry(autoAssigned(importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = food)))
        stubAccounts(account, food, cafe)

        val result = service.updateEntries(
            importId,
            listOf(
                snapshot(changed, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = cafe),
                snapshot(kept, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = food, description = "Lunch"),
            ),
        )

        assertThat(result.errors).isEmpty()
        assertThat(changed.accountTo).isSameAs(cafe)
        assertThat(changed.autoAssignSource).isNull()
        assertThat(changed.autoAssignReason).isNull()
        assertThat(kept.description).isEqualTo("Lunch")
        assertThat(kept.autoAssignSource).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(kept.autoAssignReason).isEqualTo("2 of 2 past operations with \"shop\"")
    }

    @Test
    fun `updateEntries - gives the entries with a changed counter account for the propagation with their state before`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val food = Account(id = UUID.randomUUID(), name = "Food", type = AccountType.EXPENSE)
        val cafe = Account(id = UUID.randomUUID(), name = "Cafe", type = AccountType.EXPENSE)
        val changed = stubEntry(autoAssigned(importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = food)))
        val kept = stubEntry(importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = food))
        stubAccounts(account, food, cafe)

        val result = service.updateEntries(
            importId,
            listOf(
                snapshot(changed, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = cafe),
                snapshot(kept, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = food, description = "Lunch"),
            ),
        )

        assertThat(result.changed).isTrue()
        // the batch is applied before the propagation runs
        assertThat(changed.accountTo).isSameAs(cafe)
        val choice = result.choices.single()
        assertThat(choice.entry).isSameAs(changed)
        assertThat(choice.type).isEqualTo(OperationType.EXPENSE)
        assertThat(choice.counterAccount).isSameAs(food)
        assertThat(choice.source).isEqualTo(SuggestionSource.EXACT_KEY)
        assertThat(choice.eligible).isTrue()
    }

    @Test
    fun `updateEntries - ignores auto-assignment fields sent by the client`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val food = Account(id = UUID.randomUUID(), name = "Food", type = AccountType.EXPENSE)
        val entry = stubEntry(importEntry(day, OperationType.EXPENSE, accountFrom = account))
        stubAccounts(account, food)

        service.updateEntries(
            importId,
            listOf(
                snapshot(entry, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = food)
                    .copy(autoAssignSource = SuggestionSource.EXACT_KEY, autoAssignReason = "forged"),
            ),
        )

        assertThat(entry.accountTo).isSameAs(food)
        assertThat(entry.autoAssignSource).isNull()
        assertThat(entry.autoAssignReason).isNull()
    }

    @Test
    fun `updateEntries - rejects the whole batch when the import is not ready for editing`() {
        importData.parsingStatus = ImportDataParsingStatus.CALCULATION
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val entry = stubEntry(importEntry(day, OperationType.EXPENSE))

        assertThatThrownBy {
            service.updateEntries(importId, listOf(snapshot(entry, day.date!!, OperationType.EXPENSE)))
        }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Import is not ready for editing")
        assertThat(entry.description).isEqualTo("Description")
    }

    @Test
    fun `updateEntries - reports entries that cannot be edited and leaves them unchanged`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val foreignDay = ImportDataDay(
            id = UUID.randomUUID(),
            importData = ImportData(id = UUID.randomUUID(), account = account),
            date = day.date,
        )
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        stubAccounts(account, category)
        val foreign = stubEntry(importEntry(foreignDay, OperationType.EXPENSE))
        val linked = stubEntry(importEntry(day, OperationType.EXPENSE))
        linked.operation = operation(day.date!!, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))

        val result = service.updateEntries(
            importId,
            listOf(
                snapshot(foreign, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = category),
                // keeps its operation but changes the fields
                snapshot(linked, day.date!!, OperationType.EXPENSE, accountFrom = account, accountTo = category),
            ),
        )

        assertThat(result.errors).isEqualTo(
            mapOf(
                foreign.id to "Entry does not belong to the import",
                linked.id to "Entry is already linked to an operation",
            )
        )
        listOf(foreign, linked).forEach {
            assertThat(it.accountFrom).isNull()
            assertThat(it.description).isEqualTo("Description")
        }
        // nothing changed, so the process runs neither the propagation nor the totals
        assertThat(result.changed).isFalse()
        assertThat(result.choices).isEmpty()
    }

    @Test
    fun `updateEntries - rejects accounts that break the import account rules`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val date = LocalDate.of(2026, 2, 3)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = date)
        val other = Account(id = UUID.randomUUID(), name = "Cash", type = AccountType.ACCOUNT)
        val groceries = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val salary = Account(id = UUID.randomUUID(), name = "Salary", type = AccountType.INCOME)
        stubAccounts(account, other, groceries, salary)
        val entry = stubEntry(importEntry(day, OperationType.EXPENSE, accountFrom = account))

        val cases = listOf(
            snapshot(entry, date, OperationType.EXPENSE, accountFrom = other, accountTo = groceries)
                to "Expense must be paid from the import account",
            snapshot(entry, date, OperationType.INCOME, accountFrom = salary, accountTo = other)
                to "Income must be received to the import account",
            snapshot(entry, date, OperationType.TRANSFER, accountFrom = other, accountTo = null)
                to "Import account must be one of the operation sides",
            snapshot(entry, date, OperationType.EXPENSE, accountFrom = account, accountTo = salary)
                to "Invalid counterpart account type for EXPENSE",
            snapshot(entry, date, OperationType.EXCHANGE, accountFrom = groceries, accountTo = account)
                to "Invalid counterpart account type for EXCHANGE",
            snapshot(entry, date, OperationType.TRANSFER, accountFrom = account, accountTo = account)
                to "Transfer accounts must differ",
        )

        cases.forEach { (record, message) ->
            val result = service.updateEntries(importId, listOf(record))
            assertThat(result.errors).isEqualTo(mapOf(entry.id to message))
            assertThat(result.changed).isFalse()
        }
        assertThat(entry.accountFrom).isSameAs(account)
    }

    private fun stubEntry(entry: ImportDataEntry): ImportDataEntry = entry.also {
        whenever(entryRepository.findById(it.id!!)).thenReturn(Optional.of(it))
    }

    private fun stubAccounts(vararg accounts: Account) {
        accounts.forEach { whenever(accountRepository.findById(it.id!!)).thenReturn(Optional.of(it)) }
    }

    /** A batch snapshot of [entry] with new fields; it keeps the entry's operation. */
    private fun snapshot(
        entry: ImportDataEntry,
        date: LocalDate,
        type: OperationType,
        accountFrom: Account? = null,
        accountTo: Account? = null,
        amount: Amount? = Amount(1_000, "USD"),
        description: String? = null,
    ) = ImportDataEntryRecord(
        id = entry.id!!,
        date = date,
        type = type,
        amountFrom = amount,
        accountFrom = accountFrom?.let { reference(it) },
        amountTo = amount,
        accountTo = accountTo?.let { reference(it) },
        description = description,
        operationId = entry.operation?.id,
        raw = "row",
    )

    private fun reference(account: Account) = AccountReferenceRecord(
        id = account.id!!,
        name = account.name,
        deleted = account.deleted,
        type = account.type,
        reviseDate = account.reviseDate,
    )
}
