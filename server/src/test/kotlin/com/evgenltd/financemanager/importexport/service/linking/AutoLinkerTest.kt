package com.evgenltd.financemanager.importexport.service.linking

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.record.TransactionDirection
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.service.operation
import com.evgenltd.financemanager.importexport.service.uuid
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class AutoLinkerTest {

    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = UUID.randomUUID(), account = account, currency = "USD")
    private val linkDate = LocalDate.of(2026, 2, 3)
    private val linkDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = linkDate)

    @Test
    fun `links an entry without a category to an operation of another type`() {
        val savings = Account(id = UUID.randomUUID(), name = "Savings", type = AccountType.ACCOUNT)
        val salary = Account(id = UUID.randomUUID(), name = "Salary", type = AccountType.INCOME)
        val expense = linkEntry(TransactionDirection.OUT)
        val income = linkEntry(TransactionDirection.IN)
        val transfer = operation(linkDate, OperationType.TRANSFER, account, savings, Amount(1_000, "USD"))
        val salaryIncome = operation(linkDate, OperationType.INCOME, salary, account, Amount(1_000, "USD"))

        link(listOf(expense, income), listOf(transfer, salaryIncome))

        assertThat(expense.operation).isSameAs(transfer)
        assertThat(income.operation).isSameAs(salaryIncome)
    }

    @Test
    fun `requires the same direction, currency, amount on the import account side and date`() {
        val savings = Account(id = UUID.randomUUID(), name = "Savings", type = AccountType.ACCOUNT)
        val entry = linkEntry(TransactionDirection.OUT)
        val inflow = operation(linkDate, OperationType.TRANSFER, savings, account, Amount(1_000, "USD"))
        val otherCurrency = operation(linkDate, OperationType.TRANSFER, account, savings, Amount(1_000, "EUR"))
        val otherAmount = operation(linkDate, OperationType.TRANSFER, account, savings, Amount(1_001, "USD"))
        val otherDate = operation(linkDate.plusDays(1), OperationType.TRANSFER, account, savings, Amount(1_000, "USD"))
        // the amount on the other side does not matter
        val exchange = Operation(
            id = UUID.randomUUID(),
            date = linkDate,
            type = OperationType.EXCHANGE,
            amountFrom = Amount(1_000, "EUR"),
            accountFrom = savings,
            amountTo = Amount(1_000, "USD"),
            accountTo = account,
            description = null,
        )

        link(listOf(entry), listOf(inflow, otherCurrency, otherAmount, otherDate, exchange))

        assertThat(entry.operation).isNull()
    }

    @Test
    fun `takes the amount on the import account side of an exchange`() {
        val savings = Account(id = UUID.randomUUID(), name = "Savings", type = AccountType.ACCOUNT)
        val entry = linkEntry(TransactionDirection.IN, amount = Amount(900, "USD"))
        val exchange = Operation(
            id = UUID.randomUUID(),
            date = linkDate,
            type = OperationType.EXCHANGE,
            amountFrom = Amount(1_000, "EUR"),
            accountFrom = savings,
            amountTo = Amount(900, "USD"),
            accountTo = account,
            description = null,
        )

        link(listOf(entry), listOf(exchange))

        assertThat(entry.operation).isSameAs(exchange)
    }

    @Test
    fun `skips operations taken in this import and links operations of other imports`() {
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val taken = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))
        val linkedElsewhere = operation(linkDate, OperationType.EXPENSE, account, category, Amount(2_000, "USD"))
        val holder = linkEntry(TransactionDirection.OUT).also { it.operation = taken }
        val first = linkEntry(TransactionDirection.OUT)
        val second = linkEntry(TransactionDirection.OUT, amount = Amount(2_000, "USD"))

        link(listOf(holder, first, second), listOf(taken, linkedElsewhere))

        assertThat(holder.operation).isSameAs(taken)
        assertThat(first.operation).isNull()
        assertThat(second.operation).isSameAs(linkedElsewhere)
    }

    @Test
    fun `skips hidden and incomplete entries`() {
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val hidden = linkEntry(TransactionDirection.OUT).also { it.hidden = true }
        val noAmount = linkEntry(TransactionDirection.OUT, amount = null)
        val noImportSide = linkEntry(TransactionDirection.OUT).also { it.accountFrom = null }
        val noDate = ImportDataEntry(
            id = UUID.randomUUID(),
            importDataDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = null),
            operationData = OperationData(raw = "row"),
            amountFrom = Amount(1_000, "USD"),
            accountFrom = account,
        )
        val operation = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))
        val linker = AutoLinker(account, listOf(hidden, noAmount, noImportSide, noDate))

        assertThat(linker.linkable).isEmpty()
        assertThat(linker.dates).isEmpty()
        assertThat(linker.match(listOf(operation))).isEmpty()
    }

    @Test
    fun `forbids a pair with different transaction ids and prefers the same one`() {
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val other = linkEntry(TransactionDirection.OUT, id = uuid(1), transactionId = "tx-2")
        val first = linkEntry(TransactionDirection.OUT, id = uuid(2), transactionId = "tx-1")
        val forbidden = linkEntry(TransactionDirection.OUT, id = uuid(3), transactionId = "tx-3")
        val plain = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"), id = uuid(10))
        val same = operation(
            linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"),
            id = uuid(11), data = OperationData(raw = "op", transactionId = "tx-1"),
        )
        val different = operation(
            linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"),
            id = uuid(12), data = OperationData(raw = "op", transactionId = "tx-9"),
        )

        link(listOf(forbidden, first, other), listOf(different, same, plain))

        assertThat(first.operation).isSameAs(same)
        // an operation without a transaction id is allowed for any entry
        assertThat(other.operation).isSameAs(plain)
        assertThat(forbidden.operation).isNull()
    }

    @Test
    fun `prefers the same merchant key regardless of the type`() {
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val savings = Account(id = UUID.randomUUID(), name = "Savings", type = AccountType.ACCOUNT)
        val first = linkEntry(TransactionDirection.OUT, id = uuid(1), merchant = "Coffee House 1234")
        val second = linkEntry(TransactionDirection.OUT, id = uuid(2), counterparty = "MARKET")
        val market = operation(
            linkDate, OperationType.TRANSFER, account, savings, Amount(1_000, "USD"),
            id = uuid(10), data = OperationData(raw = "op", merchant = "Market"),
        )
        val coffee = operation(
            linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"),
            id = uuid(11), data = OperationData(raw = "op", counterparty = "coffee house"),
        )

        link(listOf(first, second), listOf(market, coffee))

        assertThat(first.operation).isSameAs(coffee)
        assertThat(second.operation).isSameAs(market)
    }

    @Test
    fun `pairs the rest by entry and operation order, one operation per entry`() {
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val earlierDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = linkDate.minusDays(1))
        val later = linkEntry(TransactionDirection.OUT, id = uuid(1), merchant = "Shop")
        val first = linkEntry(TransactionDirection.OUT, id = uuid(2))
        val second = linkEntry(TransactionDirection.OUT, id = uuid(3))
        val earlier = linkEntry(TransactionDirection.OUT, id = uuid(4), day = earlierDay)
        val earlierOperation = operation(
            earlierDay.date!!, OperationType.EXPENSE, account, category, Amount(1_000, "USD"), id = uuid(9),
        )
        // operations without data (entered by hand) and with data of another merchant match by order only
        val manual = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"), id = uuid(10))
        val imported = operation(
            linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"),
            id = uuid(11), data = OperationData(raw = "op", merchant = "Other"),
        )

        link(listOf(second, earlier, later, first), listOf(imported, manual, earlierOperation))

        assertThat(earlier.operation).isSameAs(earlierOperation)
        assertThat(later.operation).isSameAs(manual)
        assertThat(first.operation).isSameAs(imported)
        assertThat(second.operation).isNull()
    }

    @Test
    fun `gives the linkable entries in date and id order with their distinct dates`() {
        val earlierDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = linkDate.minusDays(1))
        val second = linkEntry(TransactionDirection.OUT, id = uuid(2))
        val first = linkEntry(TransactionDirection.IN, id = uuid(1))
        val earlier = linkEntry(TransactionDirection.OUT, id = uuid(3), day = earlierDay)

        val linker = AutoLinker(account, listOf(second, first, earlier))

        assertThat(linker.linkable.map { it.entry }).containsExactly(earlier, first, second)
        assertThat(linker.linkable.map { it.key }).containsExactly(
            LinkKey(earlierDay.date!!, TransactionDirection.OUT, Amount(1_000, "USD")),
            LinkKey(linkDate, TransactionDirection.IN, Amount(1_000, "USD")),
            LinkKey(linkDate, TransactionDirection.OUT, Amount(1_000, "USD")),
        )
        assertThat(linker.dates).containsExactly(earlierDay.date, linkDate)
    }

    /** Applies the matched pairs, as `ImportDataLinkingService` does. */
    private fun link(entries: List<ImportDataEntry>, operations: List<Operation>) {
        AutoLinker(account, entries).match(operations).forEach { (entry, operation) -> entry.operation = operation }
    }

    /** An entry as prepared from the file: only the import account side is set, no category. */
    private fun linkEntry(
        direction: TransactionDirection,
        amount: Amount? = Amount(1_000, "USD"),
        id: UUID = UUID.randomUUID(),
        transactionId: String? = null,
        merchant: String? = null,
        counterparty: String? = null,
        day: ImportDataDay = linkDay,
    ) = ImportDataEntry(
        id = id,
        importDataDay = day,
        operationData = OperationData(
            raw = "row",
            transactionId = transactionId,
            merchant = merchant,
            counterparty = counterparty,
        ),
        date = day.date,
        type = if (direction == TransactionDirection.OUT) OperationType.EXPENSE else OperationType.INCOME,
        amountFrom = amount,
        accountFrom = account.takeIf { direction == TransactionDirection.OUT },
        amountTo = amount,
        accountTo = account.takeIf { direction == TransactionDirection.IN },
    )
}
