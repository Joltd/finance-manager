package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.record.OperationChangeRecord
import com.evgenltd.financemanager.operation.service.OperationService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/** The totals after a commit are composed by `ImportDataProcessService`, see `ImportDataProcessServiceTest`. */
class ImportDataCommitServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val operationService = mock<OperationService>()
    private val service = ImportDataCommitService(
        importDataRepository,
        entryRepository,
        ImportDataConverter(mock(), mock()),
        operationService,
    )

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
    }

    @Test
    fun `commit - rejects import while some entries need a category`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        whenever(entryRepository.existsNeedCategory(importId)).thenReturn(true)

        assertThatThrownBy { service.commit(importId) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Some entries need a category")
        verify(entryRepository, never()).findForCommit(any())
        verifyNoInteractions(operationService)
    }

    @Test
    fun `commit - rejects import that is not processed yet`() {
        importData.parsingStatus = ImportDataParsingStatus.SUGGESTION

        assertThatThrownBy { service.commit(importId) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Import is not ready for commit")
        verifyNoInteractions(operationService)
    }

    @Test
    fun `commit - saves operations for candidates and links them to entries`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val date = LocalDate.of(2026, 2, 3)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = date)
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val entry = importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = category)
        val changes = listOf(OperationChangeRecord(old = null, new = null))
        whenever(entryRepository.findForCommit(importId)).thenReturn(listOf(entry))
        whenever(operationService.save(any())).thenReturn(changes)

        val result = service.commit(importId)

        assertThat(result).isSameAs(changes)
        val operationsCaptor = argumentCaptor<List<Operation>>()
        verify(operationService).save(operationsCaptor.capture())
        val operation = operationsCaptor.firstValue.single()
        assertThat(operation.id).isNull()
        assertThat(operation.date).isEqualTo(date)
        assertThat(operation.type).isEqualTo(OperationType.EXPENSE)
        assertThat(operation.amountFrom).isEqualTo(Amount(1_000, "USD"))
        assertThat(operation.accountFrom).isSameAs(account)
        assertThat(operation.amountTo).isEqualTo(Amount(1_000, "USD"))
        assertThat(operation.accountTo).isSameAs(category)
        assertThat(operation.description).isEqualTo("Description")
        assertThat(operation.operationData).isSameAs(entry.operationData)
        assertThat(entry.operation).isSameAs(operation)
        assertThat(account.reviseDate).isEqualTo(date)
    }

    @Test
    fun `commit - moves account revise date to the latest committed entry`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        account.reviseDate = LocalDate.of(2026, 1, 31)
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val entries = listOf(LocalDate.of(2026, 2, 5), LocalDate.of(2026, 2, 3))
            .map { ImportDataDay(id = UUID.randomUUID(), importData = importData, date = it) }
            .map { importEntry(it, OperationType.EXPENSE, accountFrom = account, accountTo = category) }
        whenever(entryRepository.findForCommit(importId)).thenReturn(entries)
        whenever(operationService.save(any())).thenReturn(emptyList())

        service.commit(importId)

        assertThat(account.reviseDate).isEqualTo(LocalDate.of(2026, 2, 5))
    }

    @Test
    fun `commit - keeps later account revise date`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        account.reviseDate = LocalDate.of(2026, 3, 1)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val entry = importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = category)
        whenever(entryRepository.findForCommit(importId)).thenReturn(listOf(entry))
        whenever(operationService.save(any())).thenReturn(emptyList())

        service.commit(importId)

        assertThat(account.reviseDate).isEqualTo(LocalDate.of(2026, 3, 1))
    }

    @Test
    fun `commit - gives the data of a linked entry to an operation without one`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val manual = operation(day.date!!, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))
        val linked = importEntry(day, OperationType.EXPENSE, accountFrom = account).also { it.operation = manual }
        whenever(entryRepository.findLinkedWithoutOperationData(importId)).thenReturn(listOf(linked))
        whenever(entryRepository.findForCommit(importId)).thenReturn(emptyList())

        val result = service.commit(importId)

        assertThat(result).isEmpty()
        assertThat(manual.operationData).isSameAs(linked.operationData)
        verify(operationService, never()).save(any())
    }

    @Test
    fun `commit - keeps the data of a linked operation that has one`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
        val ownData = OperationData(raw = "earlier import")
        val imported = operation(day.date!!, OperationType.EXPENSE, account, category, Amount(1_000, "USD"), data = ownData)
        val linked = importEntry(day, OperationType.EXPENSE, accountFrom = account).also { it.operation = imported }
        val entry = importEntry(day, OperationType.EXPENSE, accountFrom = account, accountTo = category)
        // the query returns only operations without data, so the linked entry is not among its results
        whenever(entryRepository.findLinkedWithoutOperationData(importId)).thenReturn(emptyList())
        whenever(entryRepository.findForCommit(importId)).thenReturn(listOf(entry))
        whenever(operationService.save(any())).thenReturn(emptyList())

        service.commit(importId)

        assertThat(imported.operationData).isSameAs(ownData)
        assertThat(linked.operation).isSameAs(imported)
        assertThat(entry.operation!!.operationData).isSameAs(entry.operationData)
    }

    @Test
    fun `commit - does nothing without candidates`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        whenever(entryRepository.findForCommit(importId)).thenReturn(emptyList())

        val result = service.commit(importId)

        assertThat(result).isEmpty()
        assertThat(account.reviseDate).isNull()
        verify(operationService, never()).save(any())
    }
}
