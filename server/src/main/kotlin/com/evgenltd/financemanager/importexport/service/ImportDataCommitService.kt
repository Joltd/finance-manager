package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.common.util.badRequestException
import com.evgenltd.financemanager.importexport.entity.ImportDataParsingStatus
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.operation.record.OperationChangeRecord
import com.evgenltd.financemanager.operation.service.OperationService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Commit of an import: the new entries become operations; the totals are recalculated by the process. */
@Service
class ImportDataCommitService(
    private val importDataRepository: ImportDataRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val importDataConverter: ImportDataConverter,
    private val operationService: OperationService,
) {

    /** Returns the changes of the created operations, empty when no operation was created. */
    @Transactional
    fun commit(id: UUID): List<OperationChangeRecord> {
        val importData = importDataRepository.find(id)
        if (importData.parsingStatus != ImportDataParsingStatus.DONE) {
            throw badRequestException("Import is not ready for commit")
        }
        // commit takes every visible new entry or nothing: an entry to skip is hidden (D-68)
        if (importDataEntryRepository.existsNeedCategory(id)) {
            throw badRequestException("Some entries need a category")
        }

        // a linked entry gives its data to an operation that has none (entered by hand), so the history used by
        // the category suggestion grows; it is done at commit, since a link can still be undone (L-10)
        importDataEntryRepository.findLinkedWithoutOperationData(id)
            .forEach { entry -> entry.operation?.operationData = entry.operationData }

        val pairs = importDataEntryRepository.findForCommit(id)
            .map { entry -> entry to importDataConverter.toOperationRecord(entry) }
        if (pairs.isEmpty()) {
            return emptyList()
        }

        val changes = operationService.save(pairs.map { (_, operation) -> operation })
        pairs.forEach { (entry, operation) -> entry.operation = operation }

        val account = importData.account
        val lastDate = pairs.maxOf { (_, operation) -> operation.date }
        account.reviseDate = account.reviseDate
            ?.let { maxOf(it, lastDate) }
            ?: lastDate

        return changes
    }
}
