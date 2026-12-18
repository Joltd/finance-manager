package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.repository.OperationRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jpa.domain.Specification
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/** The pair matching itself is covered by `AutoLinkerTest`; here only the loading and the applying of the pairs. */
class ImportDataLinkingServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val operationRepository = mock<OperationRepository>()
    private val service = ImportDataLinkingService(importDataRepository, entryRepository, operationRepository)

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")
    private val category = Account(id = UUID.randomUUID(), name = "Groceries", type = AccountType.EXPENSE)
    private val linkDate = LocalDate.of(2026, 2, 3)
    private val linkDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = linkDate)

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
    }

    @Test
    fun `linkEntries - links the matched entries to the loaded operations`() {
        val entry = importEntry(linkDay, OperationType.EXPENSE, accountFrom = account)
        val operation = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))
        stubLinking(listOf(entry), listOf(operation))

        service.linkEntries(importId)

        assertThat(entry.operation).isSameAs(operation)
    }

    @Test
    fun `linkEntries - skips hidden and incomplete entries`() {
        val hidden = importEntry(linkDay, OperationType.EXPENSE, accountFrom = account).also { it.hidden = true }
        val noAmount = importEntry(linkDay, OperationType.EXPENSE, amount = null, accountFrom = account)
        val noImportSide = importEntry(linkDay, OperationType.EXPENSE)
        val noDate = ImportDataEntry(
            id = UUID.randomUUID(),
            importDataDay = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = null),
            operationData = OperationData(raw = "row"),
            amountFrom = Amount(1_000, "USD"),
            accountFrom = account,
        )
        val operation = operation(linkDate, OperationType.EXPENSE, account, category, Amount(1_000, "USD"))
        stubLinking(listOf(hidden, noAmount, noImportSide, noDate), listOf(operation))

        service.linkEntries(importId)

        assertThat(listOf(hidden, noAmount, noImportSide, noDate)).allSatisfy { assertThat(it.operation).isNull() }
        verify(operationRepository, never()).findAll(any<Specification<Operation>>())
    }

    private fun stubLinking(entries: List<ImportDataEntry>, operations: List<Operation>) {
        whenever(entryRepository.findEntriesByImportDataId(importId)).thenReturn(entries)
        whenever(operationRepository.findAll(any<Specification<Operation>>())).thenReturn(operations)
    }
}
