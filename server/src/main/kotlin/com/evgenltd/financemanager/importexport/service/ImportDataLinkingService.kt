package com.evgenltd.financemanager.importexport.service

import com.evgenltd.financemanager.common.repository.and
import com.evgenltd.financemanager.common.repository.contains
import com.evgenltd.financemanager.common.repository.find
import com.evgenltd.financemanager.importexport.repository.ImportDataEntryRepository
import com.evgenltd.financemanager.importexport.repository.ImportDataRepository
import com.evgenltd.financemanager.importexport.service.linking.AutoLinker
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.repository.OperationRepository
import com.evgenltd.financemanager.operation.service.byAccount
import com.evgenltd.financemanager.operation.service.byCurrency
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Stage `LINKING` of an import (AUTO_LINKING.md): links entries to existing operations, matched by [AutoLinker]. */
@Service
class ImportDataLinkingService(
    private val importDataRepository: ImportDataRepository,
    private val importDataEntryRepository: ImportDataEntryRepository,
    private val operationRepository: OperationRepository,
) {

    @Transactional
    fun linkEntries(id: UUID) {
        val importData = importDataRepository.find(id)
        val account = importData.account
        val linker = AutoLinker(account, importDataEntryRepository.findEntriesByImportDataId(id))
        if (linker.linkable.isEmpty()) {
            return
        }

        val operations = ((Operation::date contains linker.dates) and byAccount(account) and byCurrency(importData.currency))
            .let { operationRepository.findAll(it) }
        linker.match(operations).forEach { (entry, operation) -> entry.operation = operation }
    }
}
