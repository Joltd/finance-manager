package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.common.util.emptyAmount
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.entity.emptyTotal
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Stage `CALCULATION` of an import: totals of the days and of the import; also run after a batch and a commit. */
@Service
class ImportDataTotalsService(
    private val importDataRepository: ImportDataRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
) {

    @Transactional
    fun calculateTotals(id: UUID) {
        val importData = importDataRepository.find(id)
        val entries = importDataEntryRepository.findEntriesByImportDataId(id)
        val entriesByDay = entries.groupBy { it.importDataDay.id }

        importData.days.forEach { day ->
            val parsedEntries = entriesByDay[day.id].orEmpty().filter { it.isParsed() }
            val parsed = parsedEntries
                .filter { it.operation == null && !it.hidden }
                .flatMap { it.amountsForAccount(importData.account) }
                .totalByCurrency()
            // currencies of linked and hidden entries are kept, so a fully linked or hidden currency still has
            // a (zero) total
            val currencies = parsedEntries
                .flatMap { it.amountsForAccount(importData.account) }
                .map { it.currency }
                .filter { importData.currency == null || it == importData.currency }
                .distinct()
                .sorted()

            day.totals.clear()
            day.totals.addAll(currencies.map { currency ->
                emptyTotal(currency).also { total ->
                    total.importDataDay = day
                    total.parsed = parsed[currency] ?: emptyAmount(currency)
                }
            })
        }

        // the actual balance is entered by the user, it survives the recalculation while its currency has a total (D-69)
        val actuals = importData.totals.associate { it.currency to it.actual }
        importData.totals.clear()
        importData.totals.addAll(
            importData.days
                .flatMap { it.totals }
                .groupBy { it.currency }
                .toSortedMap()
                .map { (currency, totals) ->
                    emptyTotal(currency).also { total ->
                        total.importData = importData
                        total.parsed = totals.map { it.parsed }.sum(currency)
                        total.actual = actuals[currency]
                    }
                },
        )
    }

    private fun ImportDataEntry.isParsed(): Boolean =
        date != null && type != null && amountFrom != null && amountTo != null

    private fun ImportDataEntry.amountsForAccount(account: Account): List<Amount> = listOfNotNull(
        amountFrom?.takeIf { accountFrom == account }?.let { -it },
        amountTo?.takeIf { accountTo == account },
    )

    private fun List<Amount>.totalByCurrency(): Map<String, Amount> =
        groupBy { it.currency }.mapValues { (currency, amounts) -> amounts.sum(currency) }

    private fun List<Amount>.sum(currency: String): Amount =
        fold(emptyAmount(currency)) { total, amount -> total + amount }
}
