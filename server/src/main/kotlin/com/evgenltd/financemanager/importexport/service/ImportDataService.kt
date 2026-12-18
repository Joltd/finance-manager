package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.account.repository.AccountRepository
import com.evgenltd.financemanager.account.repository.BalanceRepository
import com.evgenltd.financemanager.common.component.SkipLogging
import com.evgenltd.financemanager.common.record.SeekDirection
import com.evgenltd.financemanager.common.record.Reference
import com.evgenltd.financemanager.common.repository.*
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.common.util.badRequestException
import com.evgenltd.financemanager.importexport.entity.ImportData
import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.record.ImportDataCreateRequest
import com.evgenltd.financemanager.importexport.record.ImportDataDayRecord
import com.evgenltd.financemanager.importexport.record.ImportDataEntryFilter
import com.evgenltd.financemanager.importexport.record.ImportDataRecord
import com.evgenltd.financemanager.importexport.repository.ImportDataDayRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.repository.OperationRepository
import com.evgenltd.financemanager.operation.service.OperationService
import com.evgenltd.financemanager.operation.service.byAccount
import com.evgenltd.financemanager.operation.service.byCurrency
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@SkipLogging
class ImportDataService(
    private val accountRepository: AccountRepository,
    private val balanceRepository: BalanceRepository,
    private val importDataRepository: ImportDataRepository,
    private val importDataConverter: ImportDataConverter,
    private val importDataDayRepository: ImportDataDayRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val operationRepository: OperationRepository,
    private val operationService: OperationService,
) {

    fun list(): List<Reference> = importDataRepository.findAll().map { importDataConverter.toReference(it) }

    @Transactional
    fun get(id: UUID): ImportDataRecord {
        val importData = importDataRepository.find(id)
        val dateRange = importDataDayRepository.findImportDataDateRange(importData)
        val balances = balanceRepository.findByAccount(importData.account).associate { it.amount.currency to it.amount }
        val counts = importDataEntryRepository.countEntries(id)
        return importDataConverter.toRecord(importData, dateRange, balances, counts)
    }

    @Transactional
    fun entryList(id: UUID, filter: ImportDataEntryFilter): List<ImportDataDayRecord> {
        val importData = importDataRepository.find(id)
        var dates = filter.pointers
        if (dates == null && filter.pointer != null && filter.direction != null) {
            dates = findNearDates(filter.pointer, filter.direction, importData)
        }
        if (dates == null) {
            throw badRequestException("Either pointers or pointer with direction should be provided")
        }
        if (dates.isEmpty()) {
            return emptyList()
        }

        val days = ((ImportDataDay::importData eq importData) and (ImportDataDay::date contains dates))
            .let { importDataDayRepository.findAll(it) }
        val daysByDate = days.mapNotNull { day -> day.date?.let { it to day } }.toMap()
        // an operation is free only when no entry of the whole import is linked to it,
        // entries of other days may be linked to operations of the requested dates
        val linkedOperationIds = importDataEntryRepository.findLinkedOperationIds(id)

        val freeOperations = (
            (Operation::date contains dates) and
                byAccount(importData.account) and
                byCurrency(importData.currency) and
                (Operation::id containsNot linkedOperationIds)
            )
            .let { operationRepository.findAll(it) }
            .groupBy { it.date }

        // todo implement special list for empty dates
        val reload = filter.pointers != null
        // every operation is placed in exactly one day of the response
        val placedOperationIds = mutableSetOf<UUID>()
        return dates.distinct().mapNotNull { date ->
            val day = daysByDate[date]
            val entries = day?.entries.orEmpty()
                .filter { it.date != null }
                .sortedBy { it.id }
            // linked operations go to the day of their entry, whatever the operation date is
            val linkedOperations = entries.mapNotNull { it.operation }
            val operations = (linkedOperations + freeOperations[date].orEmpty().sortedBy { it.id })
                .filter { placedOperationIds.add(it.id!!) }
            // a reloaded date without rows (e.g. its last entry moved to another day) is omitted,
            // so the client drops that day instead of keeping an empty group
            if (reload && entries.isEmpty() && operations.isEmpty()) {
                return@mapNotNull null
            }
            ImportDataDayRecord(
                date = date,
                totals = day?.totals.orEmpty().map { importDataConverter.toRecord(it) },
                entries = entries.map { importDataConverter.toRecord(it) },
                operations = operations.map { importDataConverter.toRecord(it) },
            )
        }.sortedByDescending { it.date }
    }

    private fun findNearDates(
        pointer: java.time.LocalDate,
        direction: SeekDirection,
        importData: ImportData,
    ): List<java.time.LocalDate> {
        val daySpecification = (ImportDataDay::importData eq importData) and when (direction) {
            SeekDirection.FORWARD -> ImportDataDay::date gt pointer
            SeekDirection.BACKWARD -> ImportDataDay::date lt pointer
        }
        val sortDirection = when (direction) {
            SeekDirection.FORWARD -> Sort.Direction.ASC
            SeekDirection.BACKWARD -> Sort.Direction.DESC
        }
        val page = PageRequest.of(0, NEAREST_DATE_LIMIT, sortDirection, "date")
        val importDates = importDataDayRepository.findAll(daySpecification, page)
            .mapNotNull { it.date }

        val operationSpecification = byAccount(importData.account) and byCurrency(importData.currency)
        val operationDates = operationService.findNearDates(
            pointer,
            direction,
            operationSpecification,
            NEAREST_DATE_LIMIT,
        )

        return (importDates + operationDates)
            .distinct()
            .let { candidates ->
                when (direction) {
                    SeekDirection.FORWARD -> candidates.sorted()
                    SeekDirection.BACKWARD -> candidates.sortedDescending()
                }
            }
            .take(NEAREST_DATE_LIMIT)
    }

    fun save(request: ImportDataCreateRequest): ImportData = ImportData(
        account = accountRepository.find(request.account),
        currency = request.currency,
    ).let { importDataRepository.save(it) }

    @Transactional
    fun updateParsingStatus(id: UUID, status: ImportDataParsingStatus, message: String? = null) {
        val importData = importDataRepository.find(id)
        importData.parsingStatus = status
        importData.message = message
    }

    @Transactional
    fun saveActualBalance(id: UUID, balance: Amount) {
        val importData = importDataRepository.findEditable(id)
        val total = importData.totals.firstOrNull { it.currency == balance.currency }
            ?: throw badRequestException("Import has no total in ${balance.currency}")
        total.actual = balance
    }

    fun delete(id: UUID) {
        importDataRepository.deleteById(id)
    }

    private companion object {
        const val NEAREST_DATE_LIMIT = 5
    }
}
