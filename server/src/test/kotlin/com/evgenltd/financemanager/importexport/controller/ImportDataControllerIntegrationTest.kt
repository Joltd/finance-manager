package com.evgenltd.financemanager.importexport.controller

import com.evgenltd.financemanager.AbstractIntegrationTest
import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.record.AccountReferenceRecord
import com.evgenltd.financemanager.common.record.Reference
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataDayRecord
import com.evgenltd.financemanager.importexport.record.ImportDataEntryBatchResult
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.record.ImportDataEntryUpdateRecord
import com.evgenltd.financemanager.importexport.record.ImportDataRecord
import com.evgenltd.financemanager.importexport.service.ImportDataActionService
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.testsupport.ApiResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.HttpStatus
import java.time.LocalDate
import java.util.UUID

/**
 * Covers the import endpoints intentionally kept while the UI-specific import API is disabled.
 */
class ImportDataControllerIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var importDataActionService: ImportDataActionService

    private lateinit var account: Account

    @BeforeEach
    fun setUp() {
        cleanupTestData()
        withTenant { account = accountRepository.save(Account(name = "Bank", type = AccountType.ACCOUNT)) }
    }

    @Test
    fun `list - returns a reference for every import`() {
        withTenant { importDataRepository.save(ImportData(account = account)) }

        val response = restClient.get()
            .uri("/api/v1/import-data")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .body(object : ParameterizedTypeReference<ApiResponse<List<Reference>>>() {})

        assertThat(response!!.body).hasSize(1)
        assertThat(response.body!!.first().name).startsWith("Bank - ")
    }

    @Test
    fun `get - returns the full record with account and empty totals`() {
        val importData = withTenant { importDataRepository.save(ImportData(account = account, currency = "USD")) }

        val response = restClient.get()
            .uri("/api/v1/import-data/${importData.id}")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .body(object : ParameterizedTypeReference<ApiResponse<ImportDataRecord>>() {})

        val record = response!!.body!!
        assertThat(record.account.name).isEqualTo("Bank")
        assertThat(record.currency).isEqualTo("USD")
        assertThat(record.dateRange).isNull()
        assertThat(record.totals).isEmpty()
    }

    @Test
    fun `get - exposes processing and failure states`() {
        val cases = listOf(
            ImportDataParsingStatus.PARSING to null,
            ImportDataParsingStatus.DONE to null,
            ImportDataParsingStatus.FAILED to "Unable to parse file",
        )

        cases.forEach { (status, message) ->
            val importData = withTenant {
                importDataRepository.save(
                    ImportData(account = account, parsingStatus = status, message = message)
                )
            }
            val response = restClient.get()
                .uri("/api/v1/import-data/${importData.id}")
                .headers { it.addAll(authHeaders()) }
                .retrieve()
                .body(object : ParameterizedTypeReference<ApiResponse<ImportDataRecord>>() {})

            val record = response!!.body!!
            assertThat(record.parsingStatus).isEqualTo(status)
            assertThat(record.message).isEqualTo(message)
        }
    }

    @Test
    fun `entry list - returns linked, import-only and operation-only rows without duplicates`() {
        val date = LocalDate.of(2026, 9, 14)
        val counterparty = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = withTenant {
            importDataRepository.save(ImportData(account = account, currency = "USD"))
        }
        val day = withTenant {
            importDataDayRepository.save(ImportDataDay(importData = importData, date = date))
        }
        val linkedOperation = withTenant {
            operationRepository.save(operation(date, counterparty, Amount(10_000, "USD")))
        }
        val standaloneOperation = withTenant {
            operationRepository.save(operation(date, counterparty, Amount(20_000, "USD")))
        }
        withTenant {
            operationRepository.save(operation(date, counterparty, Amount(30_000, "EUR")))
            val linkedData = operationDataRepository.save(OperationData(raw = "linked row"))
            val importOnlyData = operationDataRepository.save(OperationData(raw = "import-only row"))
            val undatedData = operationDataRepository.save(OperationData(raw = "undated row"))
            importDataEntryRepository.save(
                ImportDataEntry(
                    importDataDay = day,
                    operation = linkedOperation,
                    operationData = linkedData,
                    date = date,
                    type = OperationType.EXPENSE,
                    amountFrom = Amount(10_000, "USD"),
                    accountFrom = account,
                    amountTo = Amount(10_000, "USD"),
                    accountTo = counterparty,
                )
            )
            importDataEntryRepository.save(
                ImportDataEntry(
                    importDataDay = day,
                    operationData = importOnlyData,
                    date = date,
                    type = OperationType.EXPENSE,
                    amountFrom = Amount(40_000, "USD"),
                    accountFrom = account,
                    amountTo = Amount(40_000, "USD"),
                    accountTo = counterparty,
                )
            )
            val undatedDay = importDataDayRepository.save(ImportDataDay(importData = importData, date = null))
            importDataEntryRepository.save(
                ImportDataEntry(importDataDay = undatedDay, operationData = undatedData)
            )
        }

        val response = restClient.get()
            .uri("/api/v1/import-data/${importData.id}/entry?pointers=$date")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .body(object : ParameterizedTypeReference<ApiResponse<List<ImportDataDayRecord>>>() {})

        val record = response!!.body!!.single()
        assertThat(record.entries).hasSize(2)
        assertThat(record.entries).anySatisfy { entry ->
            assertThat(entry.raw).isEqualTo("linked row")
            assertThat(entry.operationId).isEqualTo(linkedOperation.id)
        }
        assertThat(record.entries).anySatisfy { entry ->
            assertThat(entry.raw).isEqualTo("import-only row")
            assertThat(entry.operationId).isNull()
        }
        // linked operations of the day's entries first, then free operations of the date
        assertThat(record.operations.map { it.id }).containsExactly(linkedOperation.id, standaloneOperation.id)
    }

    @Test
    fun `entry list - places a linked operation in the day of its entry`() {
        val entryDate = LocalDate.of(2026, 9, 14)
        val operationDate = entryDate.minusDays(2)
        val counterparty = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val linkedOperation = withTenant {
            operationRepository.save(operation(operationDate, counterparty, Amount(10_000, "USD")))
        }
        val freeOperation = withTenant {
            operationRepository.save(operation(operationDate, counterparty, Amount(20_000, "USD")))
        }
        val entry = linkedEntry(importData, entryDate, linkedOperation, counterparty)

        val days = entryList(importData, entryDate, operationDate).associateBy { it.date }

        assertThat(days.keys).containsExactlyInAnyOrder(entryDate, operationDate)
        assertThat(days.getValue(entryDate).entries.single().id).isEqualTo(entry.id)
        assertThat(days.getValue(entryDate).entries.single().operationId).isEqualTo(linkedOperation.id)
        assertThat(days.getValue(entryDate).operations.map { it.id }).containsExactly(linkedOperation.id)
        assertThat(days.getValue(operationDate).entries).isEmpty()
        assertThat(days.getValue(operationDate).operations.map { it.id }).containsExactly(freeOperation.id)
    }

    @Test
    fun `entry list - free operations exclude ones linked from entries of other days`() {
        val entryDate = LocalDate.of(2026, 9, 14)
        val operationDate = entryDate.minusDays(2)
        val counterparty = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val linkedOperation = withTenant {
            operationRepository.save(operation(operationDate, counterparty, Amount(10_000, "USD")))
        }
        val freeOperation = withTenant {
            operationRepository.save(operation(operationDate, counterparty, Amount(20_000, "USD")))
        }
        linkedEntry(importData, entryDate, linkedOperation, counterparty)

        // the entry's day is not requested, its linked operation still is not free
        val day = entryList(importData, operationDate).single()

        assertThat(day.date).isEqualTo(operationDate)
        assertThat(day.entries).isEmpty()
        assertThat(day.operations.map { it.id }).containsExactly(freeOperation.id)
    }

    @Test
    fun `entry list - seeks in both directions across import and operation-only dates`() {
        val pointer = LocalDate.of(2026, 9, 14)
        val olderDate = pointer.minusDays(1)
        val newerDate = pointer.plusDays(1)
        val counterparty = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = withTenant {
            importDataRepository.save(ImportData(account = account, currency = "USD"))
        }
        withTenant {
            importDataDayRepository.save(ImportDataDay(importData = importData, date = olderDate))
            operationRepository.save(operation(newerDate, counterparty, Amount(10_000, "USD")))
        }

        fun seek(direction: String): List<ImportDataDayRecord> = restClient.get()
            .uri("/api/v1/import-data/${importData.id}/entry?pointer=$pointer&direction=$direction")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .body(object : ParameterizedTypeReference<ApiResponse<List<ImportDataDayRecord>>>() {})!!
            .body!!

        assertThat(seek("BACKWARD").map { it.date }).containsExactly(olderDate)
        assertThat(seek("FORWARD").map { it.date }).containsExactly(newerDate)
    }

    @Test
    fun `commit - creates and links operations only for valid unlinked entries`() {
        val date = LocalDate.of(2026, 9, 14)
        val counterparty = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = withTenant {
            importDataRepository.save(
                ImportData(account = account, currency = "USD", parsingStatus = ImportDataParsingStatus.DONE)
            )
        }
        val existingOperation = withTenant {
            operationRepository.save(operation(date, counterparty, Amount(10_000, "USD")))
        }
        val (linked, committable, invalid) = withTenant {
            val day = importDataDayRepository.save(ImportDataDay(importData = importData, date = date))
            fun entry(raw: String, accountTo: Account?, amount: Amount, operation: Operation? = null) =
                importDataEntryRepository.save(
                    ImportDataEntry(
                        importDataDay = day,
                        operation = operation,
                        operationData = operationDataRepository.save(OperationData(raw = raw)),
                        date = date,
                        type = OperationType.EXPENSE,
                        amountFrom = amount,
                        accountFrom = account,
                        amountTo = amount,
                        accountTo = accountTo,
                        description = raw,
                        valid = accountTo != null,
                    )
                )
            Triple(
                entry("linked row", counterparty, Amount(10_000, "USD"), existingOperation),
                entry("committable row", counterparty, Amount(40_000, "USD")),
                entry("invalid row", null, Amount(50_000, "USD")),
            )
        }

        fun commit() = restClient.post()
            .uri("/api/v1/import-data/${importData.id}/commit")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .toEntity(String::class.java)

        fun parsedTotals() = withTenant {
            importDataTotalRepository.findAll()
                .partition { it.importData?.id == importData.id }
                .let { (importTotals, dayTotals) ->
                    importTotals.single().parsed to dayTotals.single().parsed
                }
        }

        // a processed import always has totals, so commit has to rebuild existing ones
        withTenant { importDataActionService.calculateTotals(importData.id!!) }
        assertThat(parsedTotals()).isEqualTo(Amount(-90_000, "USD") to Amount(-90_000, "USD"))

        assertThat(commit().statusCode).isEqualTo(HttpStatus.OK)

        assertThat(parsedTotals()).isEqualTo(Amount(-50_000, "USD") to Amount(-50_000, "USD"))
        withTenant {
            assertThat(operationRepository.count()).isEqualTo(2)
            val committed = importDataEntryRepository.findById(committable.id!!).get().operation!!
            assertThat(committed.id).isNotEqualTo(existingOperation.id)
            assertThat(committed.amountFrom).isEqualTo(Amount(40_000, "USD"))
            assertThat(committed.accountTo.id).isEqualTo(counterparty.id)
            assertThat(committed.description).isEqualTo("committable row")
            assertThat(committed.operationData?.id).isEqualTo(committable.operationData.id)
            assertThat(importDataEntryRepository.findById(linked.id!!).get().operation?.id)
                .isEqualTo(existingOperation.id)
            assertThat(importDataEntryRepository.findById(invalid.id!!).get().operation).isNull()
            assertThat(accountRepository.findById(account.id!!).get().reviseDate).isEqualTo(date)
        }

        assertThat(commit().statusCode).isEqualTo(HttpStatus.OK)
        withTenant { assertThat(operationRepository.count()).isEqualTo(2) }
    }

    @Test
    fun `update entry - saves the draft in place and recalculates totals`() {
        val date = LocalDate.of(2026, 9, 14)
        val groceries = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val entry = importEntry(day, "row", Amount(10_000, "USD"))
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        val response = updateEntry(
            importData,
            entry,
            updateRecord(date, accountTo = groceries, amount = Amount(25_000, "USD"), description = "Lunch"),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        withTenant {
            val updated = importDataEntryRepository.findById(entry.id!!).get()
            assertThat(updated.accountTo?.id).isEqualTo(groceries.id)
            assertThat(updated.amountFrom).isEqualTo(Amount(25_000, "USD"))
            assertThat(updated.description).isEqualTo("Lunch")
            assertThat(updated.valid).isTrue()
        }
        assertThat(parsedTotals(importData))
            .isEqualTo(Amount(-25_000, "USD") to mapOf(day.id to Amount(-25_000, "USD")))
    }

    @Test
    fun `update entry - moves the entry to an existing day and removes the emptied one`() {
        val firstDate = LocalDate.of(2026, 9, 14)
        val secondDate = firstDate.plusDays(1)
        val importData = doneImport()
        val (firstDay, secondDay) = withTenant {
            importDataDayRepository.save(ImportDataDay(importData = importData, date = firstDate)) to
                importDataDayRepository.save(ImportDataDay(importData = importData, date = secondDate))
        }
        val moved = importEntry(firstDay, "moved row", Amount(10_000, "USD"))
        importEntry(secondDay, "staying row", Amount(20_000, "USD"))
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        val response = updateEntry(importData, moved, updateRecord(secondDate, amount = Amount(10_000, "USD")))

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        withTenant {
            val updated = importDataEntryRepository.findById(moved.id!!).get()
            assertThat(updated.importDataDay.id).isEqualTo(secondDay.id)
            assertThat(updated.date).isEqualTo(secondDate)
            assertThat(operationDataRepository.findById(moved.operationData.id!!)).isPresent
            assertThat(importDataDayRepository.findById(firstDay.id!!)).isEmpty
        }
        assertThat(parsedTotals(importData))
            .isEqualTo(Amount(-30_000, "USD") to mapOf(secondDay.id to Amount(-30_000, "USD")))
        assertThat(entryList(importData, firstDate)).isEmpty()
        assertThat(entryList(importData, secondDate).single().entries).hasSize(2)
    }

    @Test
    fun `update entry - moves the entry to a new day and keeps the old day with remaining entries`() {
        val date = LocalDate.of(2026, 9, 14)
        val newDate = date.minusDays(3)
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val moved = importEntry(day, "moved row", Amount(10_000, "USD"))
        importEntry(day, "staying row", Amount(20_000, "USD"))
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        val response = updateEntry(importData, moved, updateRecord(newDate, amount = Amount(10_000, "USD")))

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val newDay = withTenant {
            val updated = importDataEntryRepository.findById(moved.id!!).get()
            assertThat(updated.date).isEqualTo(newDate)
            assertThat(importDataDayRepository.findById(day.id!!)).isPresent
            importDataDayRepository.findById(updated.importDataDay.id!!).get()
        }
        assertThat(newDay.id).isNotEqualTo(day.id)
        assertThat(newDay.date).isEqualTo(newDate)
        assertThat(parsedTotals(importData)).isEqualTo(
            Amount(-30_000, "USD") to mapOf(
                day.id to Amount(-20_000, "USD"),
                newDay.id to Amount(-10_000, "USD"),
            )
        )
        assertThat(entryList(importData, newDate).single().entries.single().raw).isEqualTo("moved row")
    }

    @Test
    fun `update entry - rejects an entry linked to an operation`() {
        val date = LocalDate.of(2026, 9, 14)
        val groceries = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val linked = withTenant {
            val operation = operationRepository.save(operation(date, groceries, Amount(10_000, "USD")))
            importDataEntryRepository.save(
                ImportDataEntry(
                    importDataDay = day,
                    operation = operation,
                    operationData = operationDataRepository.save(OperationData(raw = "linked row")),
                    date = date,
                    type = OperationType.EXPENSE,
                    amountFrom = Amount(10_000, "USD"),
                    accountFrom = account,
                    amountTo = Amount(10_000, "USD"),
                    accountTo = groceries,
                )
            )
        }

        val response = updateEntry(importData, linked, updateRecord(date, amount = Amount(99_000, "USD")))

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        withTenant {
            assertThat(importDataEntryRepository.findById(linked.id!!).get().amountFrom)
                .isEqualTo(Amount(10_000, "USD"))
        }
    }

    @Test
    fun `batch update - applies valid snapshots, reports invalid ones and recalculates totals`() {
        val date = LocalDate.of(2026, 9, 14)
        val (groceries, salary) = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE)) to
                accountRepository.save(Account(name = "Salary", type = AccountType.INCOME))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val first = importEntry(day, "first row", Amount(10_000, "USD"))
        val second = importEntry(day, "second row", Amount(20_000, "USD"))
        val invalid = importEntry(day, "invalid row", Amount(30_000, "USD"))
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        val response = batchUpdate(
            importData,
            snapshot(first).copy(
                accountTo = reference(groceries),
                amountFrom = Amount(25_000, "USD"),
                amountTo = Amount(25_000, "USD"),
                description = "Lunch",
                raw = "ignored",
            ),
            snapshot(second).copy(amountFrom = Amount(5_000, "USD"), amountTo = Amount(5_000, "USD")),
            snapshot(invalid).copy(accountTo = reference(salary), amountFrom = Amount(99_000, "USD")),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body!!.body!!.errors)
            .isEqualTo(mapOf(invalid.id to "Invalid counterpart account type for EXPENSE"))
        withTenant {
            val updated = importDataEntryRepository.findById(first.id!!).get()
            assertThat(updated.accountTo?.id).isEqualTo(groceries.id)
            assertThat(updated.amountFrom).isEqualTo(Amount(25_000, "USD"))
            assertThat(updated.description).isEqualTo("Lunch")
            assertThat(updated.valid).isTrue()
            assertThat(updated.operationData.raw).isEqualTo("first row")
            assertThat(importDataEntryRepository.findById(second.id!!).get().amountFrom)
                .isEqualTo(Amount(5_000, "USD"))
            val skipped = importDataEntryRepository.findById(invalid.id!!).get()
            assertThat(skipped.accountTo).isNull()
            assertThat(skipped.amountFrom).isEqualTo(Amount(30_000, "USD"))
        }
        // totals reflect every applied snapshot of the batch: 25 + 5 + 30 (skipped entry unchanged)
        assertThat(parsedTotals(importData))
            .isEqualTo(Amount(-60_000, "USD") to mapOf(day.id to Amount(-60_000, "USD")))
    }

    @Test
    fun `batch update - moves entries to an existing and a new day and removes the emptied one`() {
        val firstDate = LocalDate.of(2026, 9, 14)
        val secondDate = firstDate.plusDays(1)
        val newDate = firstDate.minusDays(3)
        val importData = doneImport()
        val (firstDay, secondDay) = withTenant {
            importDataDayRepository.save(ImportDataDay(importData = importData, date = firstDate)) to
                importDataDayRepository.save(ImportDataDay(importData = importData, date = secondDate))
        }
        val toExisting = importEntry(firstDay, "to existing day", Amount(10_000, "USD"))
        val toNew = importEntry(secondDay, "to new day", Amount(20_000, "USD"))
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        // the first move empties the first day; the second day keeps the moved-in entry after the second move
        val response = batchUpdate(
            importData,
            snapshot(toExisting).copy(date = secondDate),
            snapshot(toNew).copy(date = newDate),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body!!.body!!.errors).isEmpty()
        val newDay = withTenant {
            assertThat(importDataDayRepository.findById(firstDay.id!!)).isEmpty
            assertThat(importDataDayRepository.findById(secondDay.id!!)).isPresent
            val movedToExisting = importDataEntryRepository.findById(toExisting.id!!).get()
            assertThat(movedToExisting.importDataDay.id).isEqualTo(secondDay.id)
            assertThat(movedToExisting.date).isEqualTo(secondDate)
            val movedToNew = importDataEntryRepository.findById(toNew.id!!).get()
            assertThat(movedToNew.date).isEqualTo(newDate)
            movedToNew.importDataDay
        }
        assertThat(newDay.id).isNotIn(firstDay.id, secondDay.id)
        assertThat(newDay.date).isEqualTo(newDate)
        assertThat(parsedTotals(importData)).isEqualTo(
            Amount(-30_000, "USD") to mapOf(
                secondDay.id to Amount(-10_000, "USD"),
                newDay.id to Amount(-20_000, "USD"),
            )
        )
        assertThat(entryList(importData, firstDate)).isEmpty()
        assertThat(entryList(importData, secondDate).single().entries.map { it.id }).containsExactly(toExisting.id)
        assertThat(entryList(importData, newDate).single().entries.map { it.id }).containsExactly(toNew.id)
    }

    @Test
    fun `batch update - reports an error per invalid snapshot and leaves those entries unchanged`() {
        val date = LocalDate.of(2026, 9, 14)
        val groceries = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val noDate = importEntry(day, "no date", Amount(10_000, "USD"))
        val noType = importEntry(day, "no type", Amount(10_000, "USD"))
        val wrongAccounts = importEntry(day, "wrong accounts", Amount(10_000, "USD"))
        val linkedOperation = withTenant {
            operationRepository.save(operation(date, groceries, Amount(10_000, "USD")))
        }
        val linkedChanged = linkedEntry(importData, date.plusDays(1), linkedOperation, groceries)
        val linkedUnchanged = withTenant {
            operationRepository.save(operation(date, groceries, Amount(40_000, "USD")))
        }.let { linkedEntry(importData, date.plusDays(3), it, groceries) }
        val foreign = doneImport()
            .let { other -> withTenant { importDataDayRepository.save(ImportDataDay(importData = other, date = date)) } }
            .let { otherDay -> importEntry(otherDay, "foreign", Amount(10_000, "USD")) }
        val missingId = UUID.randomUUID()
        withTenant { importDataActionService.calculateTotals(importData.id!!) }
        val totalsBefore = parsedTotals(importData)

        val response = batchUpdate(
            importData,
            snapshot(noDate).copy(date = null),
            snapshot(noType).copy(type = null),
            snapshot(wrongAccounts).copy(accountFrom = reference(groceries)),
            snapshot(linkedChanged).copy(amountFrom = Amount(99_000, "USD")),
            snapshot(linkedUnchanged),
            snapshot(foreign).copy(description = "foreign change"),
            snapshot(noDate).copy(id = missingId),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body!!.body!!.errors).isEqualTo(
            mapOf(
                noDate.id to "Date is required",
                noType.id to "Type is required",
                wrongAccounts.id to "Expense must be paid from the import account",
                linkedChanged.id to "Entry is already linked to an operation",
                foreign.id to "Entry does not belong to the import",
                missingId to "ImportDataEntry [$missingId] not found",
            )
        )
        withTenant {
            listOf(noDate, noType, wrongAccounts, linkedChanged, linkedUnchanged, foreign)
                .forEach { before ->
                    val after = importDataEntryRepository.findById(before.id!!).get()
                    assertThat(snapshot(after)).isEqualTo(snapshot(before))
                }
        }
        assertThat(parsedTotals(importData)).isEqualTo(totalsBefore)
    }

    @Test
    fun `batch update - unlinks, links to an operation of another date and relinks a released operation`() {
        val date = LocalDate.of(2026, 9, 14)
        val groceries = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val linking = importEntry(day, "linking", Amount(10_000, "USD"))
        val relinking = importEntry(day, "relinking", Amount(20_000, "USD"))
        val (otherDateOperation, releasedOperation) = withTenant {
            operationRepository.save(operation(date.minusDays(2), groceries, Amount(10_000, "USD"))) to
                operationRepository.save(operation(date, groceries, Amount(20_000, "USD")))
        }
        val unlinking = linkedEntry(importData, date.plusDays(1), releasedOperation, groceries)
        withTenant { importDataActionService.calculateTotals(importData.id!!) }

        // the link comes before the release in the batch: releases are applied first anyway
        val response = batchUpdate(
            importData,
            snapshot(relinking).copy(operationId = releasedOperation.id),
            snapshot(linking).copy(operationId = otherDateOperation.id),
            snapshot(unlinking).copy(operationId = null),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body!!.body!!.errors).isEmpty()
        withTenant {
            assertThat(importDataEntryRepository.findById(linking.id!!).get().operation?.id)
                .isEqualTo(otherDateOperation.id)
            assertThat(importDataEntryRepository.findById(relinking.id!!).get().operation?.id)
                .isEqualTo(releasedOperation.id)
            assertThat(importDataEntryRepository.findById(unlinking.id!!).get().operation).isNull()
        }
        // only the unlinked entry is left to add
        assertThat(parsedTotals(importData)).isEqualTo(
            Amount(-20_000, "USD") to mapOf(
                day.id to Amount(0, "USD"),
                unlinking.importDataDay.id to Amount(-20_000, "USD"),
            )
        )
        // linked operations are listed in the day of their entries, whatever their own date is
        val listed = entryList(importData, date).single()
        assertThat(listed.entries.associate { it.id to it.operationId }).isEqualTo(
            mapOf(linking.id to otherDateOperation.id, relinking.id to releasedOperation.id)
        )
        assertThat(listed.operations.map { it.id })
            .containsExactlyInAnyOrder(otherDateOperation.id, releasedOperation.id)
    }

    @Test
    fun `batch update - rejects links to taken, foreign and missing operations`() {
        val date = LocalDate.of(2026, 9, 14)
        val (groceries, otherBank) = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE)) to
                accountRepository.save(Account(name = "Other bank", type = AccountType.ACCOUNT))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val (heldOperation, freeOperation, keptOperation, foreignAccountOperation, foreignCurrencyOperation) =
            withTenant {
                listOf(
                    operation(date, groceries, Amount(10_000, "USD")),
                    operation(date, groceries, Amount(20_000, "USD")),
                    operation(date, groceries, Amount(30_000, "USD")),
                    operation(date, groceries, Amount(40_000, "USD")).also { it.accountFrom = otherBank },
                    operation(date, groceries, Amount(50_000, "EUR")),
                ).map { operationRepository.save(it) }
            }
        linkedEntry(importData, date.plusDays(1), heldOperation, groceries)
        val relinkingToHeld = linkedEntry(importData, date.plusDays(2), keptOperation, groceries)
        val toHeld = importEntry(day, "to held", Amount(10_000, "USD"))
        val first = importEntry(day, "first", Amount(20_000, "USD"))
        val second = importEntry(day, "second", Amount(20_000, "USD"))
        val toKept = importEntry(day, "to kept", Amount(30_000, "USD"))
        val toForeignAccount = importEntry(day, "to foreign account", Amount(40_000, "USD"))
        val toForeignCurrency = importEntry(day, "to foreign currency", Amount(50_000, "USD"))
        val toMissing = importEntry(day, "to missing", Amount(60_000, "USD"))
        val missingId = UUID.randomUUID()

        // relinkingToHeld fails, so it keeps its operation and toKept fails too
        val response = batchUpdate(
            importData,
            snapshot(toHeld).copy(operationId = heldOperation.id),
            snapshot(first).copy(operationId = freeOperation.id),
            snapshot(second).copy(operationId = freeOperation.id),
            snapshot(relinkingToHeld).copy(operationId = heldOperation.id),
            snapshot(toKept).copy(operationId = keptOperation.id),
            snapshot(toForeignAccount).copy(operationId = foreignAccountOperation.id),
            snapshot(toForeignCurrency).copy(operationId = foreignCurrencyOperation.id),
            snapshot(toMissing).copy(operationId = missingId),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val taken = "Operation is already linked to another entry"
        assertThat(response.body!!.body!!.errors).isEqualTo(
            mapOf(
                toHeld.id to taken,
                second.id to taken,
                relinkingToHeld.id to taken,
                toKept.id to taken,
                toForeignAccount.id to "Operation does not belong to the import account",
                toForeignCurrency.id to "Operation currency does not match the import",
                toMissing.id to "Operation [$missingId] not found",
            )
        )
        withTenant {
            assertThat(importDataEntryRepository.findById(first.id!!).get().operation?.id)
                .isEqualTo(freeOperation.id)
            listOf(toHeld, second, relinkingToHeld, toKept, toForeignAccount, toForeignCurrency, toMissing)
                .forEach { before ->
                    val after = importDataEntryRepository.findById(before.id!!).get()
                    assertThat(snapshot(after)).isEqualTo(snapshot(before))
                }
        }
    }

    @Test
    fun `batch update - hides and unhides entries, excluding hidden ones from totals and commit`() {
        val date = LocalDate.of(2026, 9, 14)
        val groceries = withTenant {
            accountRepository.save(Account(name = "Groceries", type = AccountType.EXPENSE))
        }
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        fun categorized(raw: String, amount: Amount, hidden: Boolean): ImportDataEntry {
            val entry = importEntry(day, raw, amount)
            return withTenant {
                entry.accountTo = groceries
                entry.hidden = hidden
                entry.refreshValid()
                importDataEntryRepository.save(entry)
            }
        }
        val toHide = categorized("to hide", Amount(10_000, "USD"), hidden = false)
        val toUnhide = categorized("to unhide", Amount(20_000, "USD"), hidden = true)
        val hiddenLinking = categorized("hidden linking", Amount(30_000, "USD"), hidden = true)
        val linkingHidden = categorized("linking hidden", Amount(50_000, "USD"), hidden = false)
        val (linkedOperation, rejectedOperation) = withTenant {
            operationRepository.save(operation(date, groceries, Amount(30_000, "USD"))) to
                operationRepository.save(operation(date, groceries, Amount(50_000, "USD")))
        }
        withTenant { importDataActionService.calculateTotals(importData.id!!) }
        // hidden entries are left out of the parsed totals: 10 + 50
        assertThat(parsedTotals(importData))
            .isEqualTo(Amount(-60_000, "USD") to mapOf(day.id to Amount(-60_000, "USD")))

        val response = batchUpdate(
            importData,
            snapshot(toHide).copy(hidden = true),
            snapshot(toUnhide).copy(hidden = false),
            // a link comes with hidden = false (D-15)
            snapshot(hiddenLinking).copy(operationId = linkedOperation.id, hidden = false),
            snapshot(linkingHidden).copy(operationId = rejectedOperation.id, hidden = true),
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body!!.body!!.errors)
            .isEqualTo(mapOf(linkingHidden.id to "Linked entry cannot be hidden"))
        withTenant {
            assertThat(importDataEntryRepository.findById(toHide.id!!).get().hidden).isTrue()
            assertThat(importDataEntryRepository.findById(toUnhide.id!!).get().hidden).isFalse()
            val linked = importDataEntryRepository.findById(hiddenLinking.id!!).get()
            assertThat(linked.hidden).isFalse()
            assertThat(linked.operation?.id).isEqualTo(linkedOperation.id)
            assertThat(snapshot(importDataEntryRepository.findById(linkingHidden.id!!).get()))
                .isEqualTo(snapshot(linkingHidden))
        }
        // 20 (unhidden) + 50 (rejected, unchanged); the hidden and the linked entries are left out
        assertThat(parsedTotals(importData))
            .isEqualTo(Amount(-70_000, "USD") to mapOf(day.id to Amount(-70_000, "USD")))
        assertThat(entryList(importData, date).single().entries.associate { it.id to it.hidden }).isEqualTo(
            mapOf(toHide.id to true, toUnhide.id to false, hiddenLinking.id to false, linkingHidden.id to false)
        )

        val commit = restClient.post()
            .uri("/api/v1/import-data/${importData.id}/commit")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .toEntity(String::class.java)

        assertThat(commit.statusCode).isEqualTo(HttpStatus.OK)
        withTenant {
            // a hidden entry is not committed even when it is valid
            assertThat(importDataEntryRepository.findById(toHide.id!!).get().operation).isNull()
            assertThat(importDataEntryRepository.findById(toUnhide.id!!).get().operation).isNotNull()
            assertThat(importDataEntryRepository.findById(linkingHidden.id!!).get().operation).isNotNull()
            assertThat(operationRepository.count()).isEqualTo(4)
        }
    }

    @Test
    fun `batch update - rejects the whole request when the import is not done`() {
        val date = LocalDate.of(2026, 9, 14)
        val importData = withTenant {
            importDataRepository.save(
                ImportData(account = account, currency = "USD", parsingStatus = ImportDataParsingStatus.CALCULATION)
            )
        }
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val entry = importEntry(day, "row", Amount(10_000, "USD"))

        val response = batchUpdate(importData, snapshot(entry).copy(description = "changed"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        withTenant { assertThat(importDataEntryRepository.findById(entry.id!!).get().description).isNull() }
    }

    @Test
    fun `batch update - rejects the whole request with duplicate entries or too many entries`() {
        val date = LocalDate.of(2026, 9, 14)
        val importData = doneImport()
        val day = withTenant { importDataDayRepository.save(ImportDataDay(importData = importData, date = date)) }
        val entry = importEntry(day, "row", Amount(10_000, "USD"))

        val duplicates = batchUpdate(
            importData,
            snapshot(entry).copy(description = "first"),
            snapshot(entry).copy(description = "second"),
        )
        val tooMany = batchUpdate(
            importData,
            *(0..100).map { snapshot(entry).copy(id = UUID.randomUUID()) }.toTypedArray(),
        )

        assertThat(duplicates.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(tooMany.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        withTenant { assertThat(importDataEntryRepository.findById(entry.id!!).get().description).isNull() }
    }

    @Test
    fun `delete - removes the import data row`() {
        val importData = withTenant { importDataRepository.save(ImportData(account = account)) }

        val response = restClient.delete()
            .uri("/api/v1/import-data/${importData.id}")
            .headers { it.addAll(authHeaders()) }
            .retrieve()
            .toEntity(String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        withTenant { assertThat(importDataRepository.findById(importData.id!!)).isEmpty() }
    }

    private fun doneImport(): ImportData = withTenant {
        importDataRepository.save(
            ImportData(account = account, currency = "USD", parsingStatus = ImportDataParsingStatus.DONE)
        )
    }

    private fun importEntry(day: ImportDataDay, raw: String, amount: Amount): ImportDataEntry = withTenant {
        importDataEntryRepository.save(
            ImportDataEntry(
                importDataDay = day,
                operationData = operationDataRepository.save(OperationData(raw = raw)),
                date = day.date,
                type = OperationType.EXPENSE,
                amountFrom = amount,
                accountFrom = account,
                amountTo = amount,
            )
        )
    }

    private fun updateRecord(
        date: LocalDate,
        accountTo: Account? = null,
        amount: Amount? = null,
        description: String? = null,
    ) = ImportDataEntryUpdateRecord(
        date = date,
        type = OperationType.EXPENSE,
        amountFrom = amount,
        accountFrom = reference(account),
        amountTo = amount,
        accountTo = accountTo?.let { reference(it) },
        description = description,
    )

    private fun reference(account: Account) = AccountReferenceRecord(
        id = account.id!!,
        name = account.name,
        deleted = account.deleted,
        type = account.type,
        reviseDate = account.reviseDate,
    )

    private fun updateEntry(importData: ImportData, entry: ImportDataEntry, record: ImportDataEntryUpdateRecord) =
        restClient.post()
            .uri("/api/v1/import-data/${importData.id}/entry/${entry.id}")
            .headers { it.addAll(authHeaders()) }
            .body(record)
            .retrieve()
            .toEntity(String::class.java)

    private fun snapshot(entry: ImportDataEntry) = ImportDataEntryRecord(
        id = entry.id!!,
        date = entry.date,
        type = entry.type,
        amountFrom = entry.amountFrom,
        accountFrom = entry.accountFrom?.let { reference(it) },
        amountTo = entry.amountTo,
        accountTo = entry.accountTo?.let { reference(it) },
        description = entry.description,
        operationId = entry.operation?.id,
        hidden = entry.hidden,
        raw = entry.operationData.raw,
    )

    private fun batchUpdate(importData: ImportData, vararg records: ImportDataEntryRecord) =
        restClient.post()
            .uri("/api/v1/import-data/${importData.id}/entry/batch")
            .headers { it.addAll(authHeaders()) }
            .body(records.toList())
            .retrieve()
            .toEntity(object : ParameterizedTypeReference<ApiResponse<ImportDataEntryBatchResult>>() {})

    private fun linkedEntry(
        importData: ImportData,
        date: LocalDate,
        operation: Operation,
        counterparty: Account,
    ): ImportDataEntry = withTenant {
        val day = importDataDayRepository.save(ImportDataDay(importData = importData, date = date))
        importDataEntryRepository.save(
            ImportDataEntry(
                importDataDay = day,
                operation = operation,
                operationData = operationDataRepository.save(OperationData(raw = "linked row")),
                date = date,
                type = OperationType.EXPENSE,
                amountFrom = operation.amountFrom,
                accountFrom = account,
                amountTo = operation.amountTo,
                accountTo = counterparty,
            )
        )
    }

    private fun entryList(importData: ImportData, vararg dates: LocalDate): List<ImportDataDayRecord> = restClient.get()
        .uri("/api/v1/import-data/${importData.id}/entry?${dates.joinToString("&") { "pointers=$it" }}")
        .headers { it.addAll(authHeaders()) }
        .retrieve()
        .body(object : ParameterizedTypeReference<ApiResponse<List<ImportDataDayRecord>>>() {})!!
        .body!!

    /** Import-level parsed total and parsed totals per day id. */
    private fun parsedTotals(importData: ImportData): Pair<Amount, Map<UUID?, Amount>> = withTenant {
        importDataTotalRepository.findAll()
            .partition { it.importData?.id == importData.id }
            .let { (importTotals, dayTotals) ->
                importTotals.single().parsed to dayTotals.associate { it.importDataDay?.id to it.parsed }
            }
    }

    private fun operation(date: LocalDate, counterparty: Account, amount: Amount) = Operation(
        date = date,
        type = OperationType.EXPENSE,
        amountFrom = amount,
        accountFrom = account,
        amountTo = amount,
        accountTo = counterparty,
        description = null,
    )
}
