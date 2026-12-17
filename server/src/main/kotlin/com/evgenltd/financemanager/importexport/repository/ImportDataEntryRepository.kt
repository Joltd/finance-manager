package com.evgenltd.financemanager.importexport.repository

import com.evgenltd.financemanager.importexport.entity.ImportDataDay
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.record.ImportDataEntryCounts
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.util.*

@Repository
interface ImportDataEntryRepository : JpaRepository<ImportDataEntry,UUID>, JpaSpecificationExecutor<ImportDataEntry> {

    @Query("select ide.id from ImportDataEntry ide where ide.importDataDay.importData.id = :id")
    fun findByImportDataId(id: UUID): List<UUID>

    fun existsByImportDataDay(importDataDay: ImportDataDay): Boolean

    @Query("""
        select ide from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
    """)
    fun findEntriesByImportDataId(id: UUID): List<ImportDataEntry>

    @Query("""
        select ide.operation.id from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
            and ide.operation is not null
    """)
    fun findLinkedOperationIds(id: UUID): List<UUID>

    @Query("""
        select ide from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
            and ide.valid = true
            and ide.hidden = false
            and ide.operation is null
    """)
    fun findForCommit(id: UUID): List<ImportDataEntry>

    /** Linked entries whose operation has no `OperationData` (entered by hand): commit gives them the entry's (L-10). */
    @Query("""
        select ide from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
            and ide.operation is not null
            and ide.operation.operationData is null
    """)
    fun findLinkedWithoutOperationData(id: UUID): List<ImportDataEntry>

    /**
     * Counters of the whole import (D-65); entries without a date are not shown in the list and are left out.
     * Matched: linked to an operation. New: neither hidden nor linked. Need category: new and not valid.
     */
    @Query("""
        select
            sum(case when ide.operation is not null then 1 else 0 end) as matchedCount,
            sum(case when ide.operation is null and ide.hidden = false then 1 else 0 end) as newCount,
            sum(case when ide.operation is null and ide.hidden = false and ide.valid = false then 1 else 0 end)
                as needCategoryCount
        from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
            and ide.date is not null
    """)
    fun countEntries(id: UUID): ImportDataEntryCounts

    /** Whether some entry would be counted in `needCategoryCount` of [countEntries]: it blocks commit (D-68). */
    @Query("""
        select case when count(ide) > 0 then true else false end
        from ImportDataEntry ide
        where ide.importDataDay.importData.id = :id
            and ide.date is not null
            and ide.operation is null
            and ide.hidden = false
            and ide.valid = false
    """)
    fun existsNeedCategory(id: UUID): Boolean

}
