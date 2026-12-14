package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.converter.AccountConverter
import com.evgenltd.financemanager.common.component.SkipLogging
import com.evgenltd.financemanager.common.record.Range
import com.evgenltd.financemanager.common.record.Reference
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.common.util.emptyAmount
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.ImportDataTotal
import com.evgenltd.financemanager.importexport.record.ImportDataDateRange
import com.evgenltd.financemanager.importexport.record.ImportDataEntryCounts
import com.evgenltd.financemanager.importexport.record.ImportDataRecord
import com.evgenltd.financemanager.importexport.record.ImportDataSuggestionRecord
import com.evgenltd.financemanager.importexport.record.ImportDataEntryRecord
import com.evgenltd.financemanager.importexport.record.ImportDataTotalRecord
import com.evgenltd.financemanager.operation.converter.OperationConverter
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.record.OperationRecord
import org.springframework.stereotype.Service

@Service
@SkipLogging
class ImportDataConverter(
    private val accountConverter: AccountConverter,
    private val operationConverter: OperationConverter,
) {

    fun toReference(entity: ImportData): Reference = Reference(
        id = entity.id!!,
        name = "${entity.account.name} - ${entity.id!!.toString().substring(0, 4)}",
    )

    fun toRecord(
        importData: ImportData,
        dateRange: ImportDataDateRange,
        balances: Map<String, Amount>,
        counts: ImportDataEntryCounts,
    ): ImportDataRecord =
        ImportDataRecord(
            id = importData.id!!,
            account = accountConverter.toAccountReference(importData.account),
            currency = importData.currency,
            dateRange = dateRange.takeIf { it.min != null && it.max != null }
                ?.let { Range(from = it.min, to = it.max) },
            parsingStatus = importData.parsingStatus,
            message = importData.message,
            valid = importData.valid,
            totals = importData.totals.map { toRecord(it, balances[it.currency]) },
            matchedCount = counts.matchedCount ?: 0,
            newCount = counts.newCount ?: 0,
            needCategoryCount = counts.needCategoryCount ?: 0,
        )

    @Suppress("DEPRECATION")
    private fun toRecord(total: ImportDataTotal, balance: Amount?): ImportDataTotalRecord =
        ImportDataTotalRecord(
            currency = total.currency,
            parsed = total.parsed,
            suggested = total.suggested,
            operation = total.operation,
            actual = total.actual,
            balance = balance ?: emptyAmount(total.currency),
            valid = total.valid,
        )

    fun toRecord(entry: ImportDataEntry): ImportDataEntryRecord = ImportDataEntryRecord(
        id = entry.id!!,
        date = entry.date,
        type = entry.type,
        amountFrom = entry.amountFrom,
        accountFrom = entry.accountFrom?.let { accountConverter.toAccountReference(it) },
        amountTo = entry.amountTo,
        accountTo = entry.accountTo?.let { accountConverter.toAccountReference(it) },
        description = entry.description,
        operationId = entry.operation?.id,
        hidden = entry.hidden,
        raw = entry.operationData.raw,
        suggestions = entry.suggestions.map {
            ImportDataSuggestionRecord(
                account = accountConverter.toAccountReference(it.account),
                score = it.score,
            )
        },
    )

    fun toRecord(operation: Operation): OperationRecord = operationConverter.toRecord(operation)

    fun toRecord(total: ImportDataTotal): ImportDataTotalRecord = toRecord(total, null)

    fun toOperationRecord(entry: ImportDataEntry): Operation = Operation(
        date = entry.date!!,
        type = entry.type!!,
        amountFrom = entry.amountFrom!!,
        accountFrom = entry.accountFrom!!,
        amountTo = entry.amountTo!!,
        accountTo = entry.accountTo!!,
        description = entry.description,
        operationData = entry.operationData,
    )
}
