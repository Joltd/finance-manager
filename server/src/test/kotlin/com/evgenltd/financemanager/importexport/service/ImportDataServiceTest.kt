package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.entity.emptyTotal
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID

class ImportDataServiceTest {

    private val importDataRepository = mock<ImportDataRepository>()
    private val service = ImportDataService(
        mock(),
        mock(),
        importDataRepository,
        ImportDataConverter(mock(), mock()),
        mock(),
        mock(),
        mock(),
        mock(),
    )

    private val importId = UUID.randomUUID()
    private val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
    private val importData = ImportData(id = importId, account = account, currency = "USD")

    @BeforeEach
    fun setUp() {
        whenever(importDataRepository.findById(importId)).thenReturn(Optional.of(importData))
    }

    @Test
    fun `updateParsingStatus - sets the status and the message`() {
        service.updateParsingStatus(importId, ImportDataParsingStatus.FAILED, "No transaction entries were parsed")

        assertThat(importData.parsingStatus).isEqualTo(ImportDataParsingStatus.FAILED)
        assertThat(importData.message).isEqualTo("No transaction entries were parsed")
    }

    @Test
    fun `saveActualBalance - sets the actual balance of the currency total`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        val total = emptyTotal("USD").also { it.importData = importData }
        importData.totals.add(total)

        service.saveActualBalance(importId, Amount(12_000, "USD"))

        assertThat(total.actual).isEqualTo(Amount(12_000, "USD"))
    }

    @Test
    fun `saveActualBalance - rejects a currency without a total and an import that is not ready`() {
        importData.parsingStatus = ImportDataParsingStatus.DONE
        importData.totals.add(emptyTotal("USD").also { it.importData = importData })

        assertThatThrownBy { service.saveActualBalance(importId, Amount(12_000, "EUR")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Import has no total in EUR")

        importData.parsingStatus = ImportDataParsingStatus.PARSING
        assertThatThrownBy { service.saveActualBalance(importId, Amount(12_000, "USD")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Import is not ready for editing")
        assertThat(importData.totals.single().actual).isNull()
    }
}
