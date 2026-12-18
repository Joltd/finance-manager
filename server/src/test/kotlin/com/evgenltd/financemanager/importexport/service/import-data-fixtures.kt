package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import com.evgenltd.financemanager.operation.entity.OperationType
import java.time.LocalDate
import java.util.UUID

/** Fixtures shared by the unit tests of the import step services. */
internal fun importEntry(
    day: ImportDataDay,
    type: OperationType?,
    amount: Amount? = Amount(1_000, "USD"),
    accountFrom: Account? = null,
    accountTo: Account? = null,
) = ImportDataEntry(
    id = UUID.randomUUID(),
    importDataDay = day,
    operationData = OperationData(raw = "row"),
    date = day.date,
    type = type,
    amountFrom = amount,
    accountFrom = accountFrom,
    amountTo = amount,
    accountTo = accountTo,
    description = "Description",
)

internal fun operation(
    date: LocalDate,
    type: OperationType,
    accountFrom: Account,
    accountTo: Account,
    amount: Amount,
    id: UUID = UUID.randomUUID(),
    data: OperationData? = null,
) = Operation(
    id = id,
    date = date,
    type = type,
    amountFrom = amount,
    accountFrom = accountFrom,
    amountTo = amount,
    accountTo = accountTo,
    description = null,
    operationData = data,
)

internal fun autoAssigned(entry: ImportDataEntry): ImportDataEntry = entry.also {
    it.autoAssignSource = SuggestionSource.EXACT_KEY
    it.autoAssignReason = "2 of 2 past operations with \"shop\""
}

internal fun uuid(value: Long) = UUID(0, value)
