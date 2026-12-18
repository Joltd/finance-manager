package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.record.TransactionDirection
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.record.ImportDataParsedEntry
import com.evgenltd.financemanager.importexport.repository.ImportDataDayRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.repository.OperationDataRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

class ImportDataPreparationServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val dayRepository = mock<ImportDataDayRepository>()
    private val entryRepository = mock<ImportDataEntryRepository>()
    private val operationDataRepository = mock<OperationDataRepository>()
    private val service = ImportDataPreparationService(
        mock<ImportDataParserResolver>(),
        importDataRepository,
        dayRepository,
        entryRepository,
        operationDataRepository,
    )

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
        whenever(dayRepository.saveAll(any<Iterable<ImportDataDay>>())).thenAnswer {
            it.getArgument<Iterable<ImportDataDay>>(0).onEach { day -> day.id = UUID.randomUUID() }.toList()
        }
        whenever(operationDataRepository.save(any<OperationData>())).thenAnswer {
            it.getArgument<OperationData>(0).apply { id = UUID.randomUUID() }
        }
        whenever(entryRepository.save(any<ImportDataEntry>())).thenAnswer {
            it.getArgument<ImportDataEntry>(0).apply { id = UUID.randomUUID() }
        }
    }

    @Test
    fun `prepareImportData - maps complete and partial parsed entries`() {
        val date = LocalDate.of(2026, 2, 3)
        val complete = parsedEntry(
            raw = "complete row",
            date = date,
            direction = TransactionDirection.OUT,
            amount = "-12.34",
            currency = "EUR",
            transactionId = "tx-1",
            mcc = "5411",
            bankType = "Card purchase",
            bankCategory = "Groceries",
            merchant = "Market",
            counterparty = "Market LLC",
            purpose = "Food",
            description = "Weekly shop",
        )
        val partial = parsedEntry(raw = "unparsed row", message = "Missing required facts")

        val ids = service.prepareImportData(importId, listOf(complete, partial))

        assertThat(ids).hasSize(2)
        val entryCaptor = argumentCaptor<ImportDataEntry>()
        verify(entryRepository, times(2)).save(entryCaptor.capture())
        val completeEntry = entryCaptor.allValues[0]
        assertThat(completeEntry.importDataDay.date).isEqualTo(date)
        assertThat(completeEntry.date).isEqualTo(date)
        assertThat(completeEntry.type).isEqualTo(OperationType.EXPENSE)
        assertThat(completeEntry.amountFrom).isEqualTo(Amount(123400, "EUR"))
        assertThat(completeEntry.amountTo).isEqualTo(Amount(123400, "EUR"))
        assertThat(completeEntry.accountFrom).isSameAs(account)
        assertThat(completeEntry.accountTo).isNull()
        assertThat(completeEntry.description).isEqualTo("Weekly shop")
        assertThat(completeEntry.valid).isFalse()
        assertThat(completeEntry.operationData.transactionId).isEqualTo("tx-1")
        assertThat(completeEntry.operationData.mcc).isEqualTo("5411")
        assertThat(completeEntry.operationData.bankType).isEqualTo("Card purchase")
        assertThat(completeEntry.operationData.bankCategory).isEqualTo("Groceries")
        assertThat(completeEntry.operationData.merchant).isEqualTo("Market")
        assertThat(completeEntry.operationData.counterparty).isEqualTo("Market LLC")
        assertThat(completeEntry.operationData.purpose).isEqualTo("Food")
        assertThat(completeEntry.operationData.raw).isEqualTo("complete row")

        val partialEntry = entryCaptor.allValues[1]
        assertThat(partialEntry.importDataDay.date).isNull()
        assertThat(partialEntry.date).isNull()
        assertThat(partialEntry.type).isNull()
        assertThat(partialEntry.amountFrom).isNull()
        assertThat(partialEntry.amountTo).isNull()
        assertThat(partialEntry.accountFrom).isNull()
        assertThat(partialEntry.accountTo).isNull()
        assertThat(partialEntry.operationData.raw).isEqualTo("unparsed row")
        assertThat(partialEntry.valid).isFalse()
    }

    private fun parsedEntry(
        raw: String,
        date: LocalDate? = null,
        direction: TransactionDirection? = null,
        amount: String? = null,
        currency: String? = null,
        transactionId: String? = null,
        mcc: String? = null,
        bankType: String? = null,
        bankCategory: String? = null,
        merchant: String? = null,
        counterparty: String? = null,
        purpose: String? = null,
        description: String? = null,
        message: String? = null,
    ) = ImportDataParsedEntry(
        raw,
        date,
        direction,
        amount,
        currency,
        transactionId,
        mcc,
        bankType,
        bankCategory,
        merchant,
        counterparty,
        purpose,
        description,
        message,
    )
}
