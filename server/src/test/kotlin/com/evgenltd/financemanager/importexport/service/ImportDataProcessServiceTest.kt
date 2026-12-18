package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.account.record.BalanceCalculationCompleted
import com.evgenltd.financemanager.common.service.LockService
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.record.ImportDataParsedEntry
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.record.OperationChangeRecord
import com.evgenltd.financemanager.operation.record.OperationChangeStateRecord
import com.evgenltd.financemanager.operation.service.OperationProcessService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/**
 * Composition of the import processes. Every step records itself in [events] together with the lock (`lock`,
 * `unlock`) and the transaction of the process (`begin`, `commit`, `rollback`), so a test sees the order of the
 * steps, which of them share one transaction and that the SSE goes out after it.
 */
class ImportDataProcessServiceTest {

    private val events = mutableListOf<String>()

    private val importDataService = mock<ImportDataService>()
    private val preparationService = mock<ImportDataPreparationService>()
    private val linkingService = mock<ImportDataLinkingService>()
    private val suggestionService = mock<ImportDataSuggestionService>()
    private val totalsService = mock<ImportDataTotalsService>()
    private val editService = mock<ImportDataEditService>()
    private val commitService = mock<ImportDataCommitService>()
    private val eventService = mock<ImportDataEventService>()
    private val importDataRepository = mock<ImportDataRepository>()
    private val operationProcessService = mock<OperationProcessService>()
    private val lockService = mock<LockService>()
    private val service = ImportDataProcessService(
        importDataService,
        preparationService,
        linkingService,
        suggestionService,
        totalsService,
        editService,
        commitService,
        eventService,
        importDataRepository,
        operationProcessService,
        lockService,
        TransactionTemplate(RecordingTransactionManager(events)),
    )
    private val importId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        whenever(lockService.withTryLockEntity(eq("ImportData"), eq(importId), any())).thenAnswer {
            events += "lock"
            it.getArgument<() -> Unit>(2).invoke()
            events += "unlock"
            true
        }
        whenever(lockService.withLockEntity(eq("ImportData"), eq(importId), any<() -> Any?>())).thenAnswer {
            events += "lock"
            try {
                it.getArgument<() -> Any?>(2).invoke()
            } finally {
                events += "unlock"
            }
        }
        doAnswer { events += "status ${it.getArgument<ImportDataParsingStatus>(1)}"; null }
            .whenever(importDataService).updateParsingStatus(eq(importId), any(), anyOrNull())
        doAnswer { events += "sse"; null }.whenever(eventService).importData(importId)
        doAnswer { events += "totals"; null }.whenever(totalsService).calculateTotals(importId)
    }

    @Test
    fun `beginNewImport - runs the stages in order, each in its own transaction`() {
        whenever(preparationService.parseImportData(importId, "statement.csv")).thenAnswer {
            events += "parse"
            listOf(parsedEntry())
        }
        whenever(preparationService.prepareImportData(eq(importId), any())).thenAnswer {
            events += "prepare"
            listOf(UUID.randomUUID())
        }
        doAnswer { events += "link"; null }.whenever(linkingService).linkEntries(importId)
        doAnswer { events += "suggest"; null }.whenever(suggestionService).suggestCategories(importId)

        service.beginNewImport(importId, "statement.csv")

        // no transaction of the process: every step runs in the transaction of its own service
        assertThat(events).containsExactly(
            "lock",
            "status PARSING", "sse",
            "parse",
            "status PREPARATION", "sse",
            "prepare",
            "status LINKING", "sse",
            "link",
            "status SUGGESTION", "sse",
            "suggest",
            "status CALCULATION", "sse",
            "totals",
            "status DONE", "sse",
            "unlock",
        )
    }

    @Test
    fun `beginNewImport - empty parse result marks import failed`() {
        whenever(preparationService.parseImportData(importId, "empty.csv")).thenReturn(emptyList())

        service.beginNewImport(importId, "empty.csv")

        verify(importDataService).updateParsingStatus(
            importId,
            ImportDataParsingStatus.FAILED,
            "No transaction entries were parsed",
        )
        verify(preparationService, never()).prepareImportData(eq(importId), any())
    }

    @Test
    fun `beginNewImport - stage exception marks import failed`() {
        whenever(preparationService.parseImportData(importId, "broken.csv")).thenThrow(IllegalStateException("AI unavailable"))

        service.beginNewImport(importId, "broken.csv")

        verify(importDataService).updateParsingStatus(importId, ImportDataParsingStatus.FAILED, "AI unavailable")
        assertThat(events).endsWith("status FAILED", "sse", "unlock")
    }

    @Test
    fun `beginNewImport - does nothing while the import is locked`() {
        doReturn(false).whenever(lockService).withTryLockEntity(eq("ImportData"), eq(importId), any())

        service.beginNewImport(importId, "statement.csv")

        verifyNoInteractions(importDataService, preparationService, eventService)
    }

    @Test
    fun `updateEntries - edits, propagates the choices and recalculates the totals in one transaction`() {
        val choices = listOf(choice())
        val errors = mapOf(UUID.randomUUID() to "Entry does not belong to the import")
        val records = listOf<ImportDataEntryRecord>()
        whenever(editService.updateEntries(importId, records)).thenAnswer {
            events += "edit"
            ImportDataEdit(errors = errors, changed = true, choices = choices)
        }
        doAnswer { events += "propagate"; null }.whenever(suggestionService).propagateChoices(importId, choices)

        val result = service.updateEntries(importId, records)

        assertThat(result.errors).isEqualTo(errors)
        // no SSE: the client reloads the affected days itself (D-20)
        assertThat(events).containsExactly("lock", "begin", "edit", "propagate", "totals", "commit", "unlock")
    }

    @Test
    fun `updateEntries - neither propagates nor recalculates when the batch changed nothing`() {
        val errors = mapOf(UUID.randomUUID() to "Entry is already linked to an operation")
        whenever(editService.updateEntries(importId, emptyList())).thenAnswer {
            events += "edit"
            ImportDataEdit(errors = errors, changed = false, choices = emptyList())
        }

        val result = service.updateEntries(importId, emptyList())

        assertThat(result.errors).isEqualTo(errors)
        assertThat(events).containsExactly("lock", "begin", "edit", "commit", "unlock")
        verifyNoInteractions(suggestionService)
    }

    @Test
    fun `updateEntries - a failed step rolls the whole batch back`() {
        whenever(editService.updateEntries(importId, emptyList())).thenAnswer {
            events += "edit"
            ImportDataEdit(errors = emptyMap(), changed = true, choices = emptyList())
        }
        whenever(suggestionService.propagateChoices(importId, emptyList())).thenThrow(IllegalStateException("broken"))

        assertThatThrownBy { service.updateEntries(importId, emptyList()) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(events).containsExactly("lock", "begin", "edit", "rollback", "unlock")
    }

    @Test
    fun `commit - commits and recalculates the totals in one transaction, then notifies`() {
        val date = LocalDate.of(2026, 2, 3)
        val changes = listOf(change(date), change(date), change(date.plusDays(1)))
        whenever(commitService.commit(importId)).thenAnswer {
            events += "commit import"
            changes
        }
        doAnswer { events += "notify"; null }.whenever(operationProcessService).notifyChanges(changes)

        service.commit(importId)

        // the client reloads the entries itself after commit (D-59), only the import channel is notified (D-20)
        assertThat(events).containsExactly("lock", "begin", "commit import", "totals", "commit", "unlock", "notify", "sse")
    }

    @Test
    fun `commit - skips the totals when no operation was created`() {
        whenever(commitService.commit(importId)).thenAnswer {
            events += "commit import"
            emptyList<OperationChangeRecord>()
        }

        service.commit(importId)

        assertThat(events).containsExactly("lock", "begin", "commit import", "commit", "unlock", "sse")
        verify(operationProcessService).notifyChanges(emptyList())
    }

    @Test
    fun `commit - failed commit does not notify changes`() {
        whenever(commitService.commit(importId)).thenThrow(IllegalStateException("constraint violation"))

        assertThatThrownBy { service.commit(importId) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(events).containsExactly("lock", "begin", "rollback", "unlock")
        verifyNoInteractions(operationProcessService, eventService)
    }

    @Test
    fun `saveActualBalance - saves under the lock, then refreshes the import`() {
        val balance = Amount(12_000, "USD")
        doAnswer { events += "save balance"; null }.whenever(importDataService).saveActualBalance(importId, balance)

        service.saveActualBalance(importId, balance)

        assertThat(events).containsExactly("lock", "save balance", "unlock", "sse")
    }

    @Test
    fun `delete - deletes under the lock`() {
        doAnswer { events += "delete"; null }.whenever(importDataService).delete(importId)

        service.delete(importId)

        assertThat(events).containsExactly("lock", "delete", "unlock")
    }

    @Test
    fun `balanceCalculationCompleted - refreshes imports of the account`() {
        val accountId = UUID.randomUUID()
        val account = Account(id = accountId, name = "Bank", type = AccountType.ACCOUNT)
        val first = ImportData(id = UUID.randomUUID(), account = account)
        val second = ImportData(id = UUID.randomUUID(), account = account)
        whenever(importDataRepository.findByAccountId(accountId)).thenReturn(listOf(first, second))

        service.balanceCalculationCompleted(BalanceCalculationCompleted(accountId, "USD"))

        verify(eventService).importData(first.id!!)
        verify(eventService).importData(second.id!!)
    }

    private fun choice(): CategoryChoice {
        val account = Account(id = UUID.randomUUID(), name = "Bank", type = AccountType.ACCOUNT)
        val importData = ImportData(id = importId, account = account)
        val day = ImportDataDay(id = UUID.randomUUID(), importData = importData, date = LocalDate.of(2026, 2, 3))
        return importEntry(day, OperationType.EXPENSE, accountFrom = account).categoryChoice()
    }

    private fun change(date: LocalDate) = OperationChangeRecord(
        old = null,
        new = OperationChangeStateRecord(
            id = UUID.randomUUID(),
            date = date,
            type = OperationType.EXPENSE,
            amountFrom = Amount(1_000, "USD"),
            accountFrom = UUID.randomUUID(),
            accountFromType = AccountType.ACCOUNT,
            amountTo = Amount(1_000, "USD"),
            accountTo = UUID.randomUUID(),
            accountToType = AccountType.EXPENSE,
        ),
    )

    private fun parsedEntry() = ImportDataParsedEntry(
        raw = "2026-01-02,10.00,USD",
        date = null,
        direction = null,
        amount = null,
        currency = null,
        transactionId = null,
        mcc = null,
        bankType = null,
        bankCategory = null,
        merchant = null,
        counterparty = null,
        purpose = null,
        description = null,
        message = null,
    )

    /** Records the transaction of the process; a nested one would be a composition error. */
    private class RecordingTransactionManager(private val events: MutableList<String>) : PlatformTransactionManager {
        private var active = false

        override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
            check(!active) { "Transaction already started" }
            active = true
            events += "begin"
            return SimpleTransactionStatus()
        }

        override fun commit(status: TransactionStatus) {
            active = false
            events += "commit"
        }

        override fun rollback(status: TransactionStatus) {
            active = false
            events += "rollback"
        }
    }
}
