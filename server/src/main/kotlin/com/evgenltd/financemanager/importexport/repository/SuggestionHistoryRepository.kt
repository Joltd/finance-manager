package com.evgenltd.financemanager.importexport.repository

import com.evgenltd.financemanager.account.entity.AccountType
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationType
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import java.time.LocalDate
import java.util.UUID

/**
 * Labeled history of the category suggestion (CATEGORY_SUGGESTION.md, C-03, C-12): operations of a period with
 * their bank facts and counter account. Only operations with `operation_data`, and only counter accounts of the
 * expected type that are not deleted: a deleted account is never suggested (C-21).
 */
@org.springframework.stereotype.Repository
interface SuggestionHistoryRepository : Repository<Operation, UUID> {

    /** Operations of [type] whose counter account is `accountTo` (expenses). */
    @Query("""
        select
            o.date as date,
            o.type as type,
            counter.id as accountId,
            d.merchant as merchant,
            d.counterparty as counterparty,
            d.mcc as mcc,
            d.bankCategory as bankCategory
        from Operation o
        join o.operationData d
        join o.accountTo counter
        where o.type = :type
            and counter.type = :accountType
            and counter.deleted = false
            and o.date >= :from
            and o.date <= :to
        order by o.date, o.id
    """)
    fun findByAccountTo(type: OperationType, accountType: AccountType, from: LocalDate, to: LocalDate): List<SuggestionHistoryRow>

    /** Operations of [type] whose counter account is `accountFrom` (incomes). */
    @Query("""
        select
            o.date as date,
            o.type as type,
            counter.id as accountId,
            d.merchant as merchant,
            d.counterparty as counterparty,
            d.mcc as mcc,
            d.bankCategory as bankCategory
        from Operation o
        join o.operationData d
        join o.accountFrom counter
        where o.type = :type
            and counter.type = :accountType
            and counter.deleted = false
            and o.date >= :from
            and o.date <= :to
        order by o.date, o.id
    """)
    fun findByAccountFrom(type: OperationType, accountType: AccountType, from: LocalDate, to: LocalDate): List<SuggestionHistoryRow>

}

interface SuggestionHistoryRow {
    val date: LocalDate
    val type: OperationType
    val accountId: UUID
    val merchant: String?
    val counterparty: String?
    val mcc: String?
    val bankCategory: String?
}
