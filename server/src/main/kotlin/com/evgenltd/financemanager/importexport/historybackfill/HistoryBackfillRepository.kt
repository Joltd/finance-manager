package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import java.time.LocalDate
import java.util.UUID

/**
 * Queries of the history backfill (C-13). Every query starts from [Operation], so the tenant filter applies.
 */
@org.springframework.stereotype.Repository
interface HistoryBackfillRepository : Repository<OperationData, UUID> {

    /** Operation data of operations since [from] with non-blank `raw` and every structured fact blank ([hasNoFacts]). */
    @Query(
        """
        select d.id from Operation o join o.operationData d
        where o.date >= :from
          and trim(d.raw) <> ''
          and coalesce(trim(d.transactionId), '') = ''
          and coalesce(trim(d.mcc), '') = ''
          and coalesce(trim(d.bankType), '') = ''
          and coalesce(trim(d.bankCategory), '') = ''
          and coalesce(trim(d.merchant), '') = ''
          and coalesce(trim(d.counterparty), '') = ''
          and coalesce(trim(d.purpose), '') = ''
        order by o.date desc, d.id
        """
    )
    fun findCandidateIds(from: LocalDate): List<UUID>

    @Query("select o from Operation o join fetch o.operationData d where d.id in :ids")
    fun findOperations(ids: Collection<UUID>): List<Operation>

    @Query("select d from Operation o join o.operationData d left join fetch d.hint where d.id in :ids")
    fun findOperationData(ids: Collection<UUID>): List<OperationData>

}
