package com.evgenltd.financemanager.importexport.record

import com.evgenltd.financemanager.account.record.AccountReferenceRecord
import com.evgenltd.financemanager.common.record.Range
import com.evgenltd.financemanager.common.record.SeekDirection
import com.evgenltd.financemanager.common.record.TransactionDirection
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.operation.entity.OperationType
import com.evgenltd.financemanager.operation.record.OperationRecord
import java.time.LocalDate
import java.util.*

data class ImportDataCreateRequest(
    val account: UUID,
    val currency: String?,
)

data class ImportDataRecord(
    val id: UUID,
    val account: AccountReferenceRecord,
    val currency: String?,
    val dateRange: Range<LocalDate>?,
    val parsingStatus: ImportDataParsingStatus,
    val message: String?,
    val totals: List<ImportDataTotalRecord>,
    val matchedCount: Long,
    val newCount: Long,
    val needCategoryCount: Long,
)

data class ImportDataTotalRecord(
    val currency: String,
    val parsed: Amount,
    val actual: Amount?,
    val balance: Amount,
)

data class ImportDataEntryFilter(
    val pointer: LocalDate? = null,
    val direction: SeekDirection? = null,
    val pointers: List<LocalDate>? = null,
)

data class ImportDataDayRecord(
    val date: LocalDate,
    val totals: List<ImportDataTotalRecord> = emptyList(),
    val entries: List<ImportDataEntryRecord> = emptyList(),
    val operations: List<OperationRecord> = emptyList(),
)

data class ImportDataEntryRecord(
    val id: UUID,
    val date: LocalDate?,
    val type: OperationType?,
    val amountFrom: Amount?,
    val accountFrom: AccountReferenceRecord?,
    val amountTo: Amount?,
    val accountTo: AccountReferenceRecord?,
    val description: String?,
    val operationId: UUID?,
    val hidden: Boolean = false,
    val raw: String,
    val suggestions: List<ImportDataSuggestionRecord> = emptyList(),
    val autoAssignSource: SuggestionSource? = null,
    val autoAssignReason: String? = null,
)

data class ImportDataSuggestionRecord(
    val account: AccountReferenceRecord,
    val score: Double,
    val description: String? = null,
)

data class ImportDataEntryBatchResult(
    val errors: Map<UUID, String>,
)

data class ImportDataParsedEntry(
    val raw: String,
    val date: LocalDate?,
    val direction: TransactionDirection?,
    val amount: String?,
    val currency: String?,
    val transactionId: String?,
    val mcc: String?,
    val bankType: String?,
    val bankCategory: String?,
    val merchant: String?,
    val counterparty: String?,
    val purpose: String?,
    val description: String?,
    val message: String?,
)

interface ImportDataEntryCounts {
    val matchedCount: Long?
    val newCount: Long?
    val needCategoryCount: Long?
}

interface ImportDataDateRange {
    val min: LocalDate?
    val max: LocalDate?
}

interface AccountScore {
    val accountId: UUID
    val score: Double
}
