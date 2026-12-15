package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import java.util.UUID

/**
 * Queries of the history backfill (C-13, C-17). The queue `history_backfill_queue` is filled by the migration
 * `V79__History-backfill-queue.sql` and drained on application start under the root tenant.
 */
@org.springframework.stereotype.Repository
interface HistoryBackfillRepository : Repository<OperationData, UUID> {

    /** Next queued ids after [after] in id order (keyset: ids kept in the queue are not picked twice in a run). */
    @Query(
        value = """
        select q.operation_data_id from history_backfill_queue q
        where q.operation_data_id > :after
        order by q.operation_data_id
        limit :limit
        """,
        nativeQuery = true,
    )
    fun findQueued(after: UUID, limit: Int): List<UUID>

    @Modifying
    @Query(value = "delete from history_backfill_queue where operation_data_id in :ids", nativeQuery = true)
    fun dequeue(ids: Collection<UUID>): Int

    @Query("select o from Operation o join fetch o.operationData d where d.id in :ids")
    fun findOperations(ids: Collection<UUID>): List<Operation>

    @Query("select d from Operation o join o.operationData d left join fetch d.hint where d.id in :ids")
    fun findOperationData(ids: Collection<UUID>): List<OperationData>

}
