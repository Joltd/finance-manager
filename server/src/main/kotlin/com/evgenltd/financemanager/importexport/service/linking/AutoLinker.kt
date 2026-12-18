package com.evgenltd.financemanager.importexport.service.linking

import com.evgenltd.financemanager.account.entity.Account
import com.evgenltd.financemanager.common.record.TransactionDirection
import com.evgenltd.financemanager.common.util.Amount
import com.evgenltd.financemanager.importexport.entity.ImportDataEntry
import com.evgenltd.financemanager.importexport.service.suggestion.keyValues
import com.evgenltd.financemanager.operation.entity.Operation
import com.evgenltd.financemanager.operation.entity.OperationData
import java.time.LocalDate
import java.util.UUID

/**
 * Pair matching of auto-linking (AUTO_LINKING.md, L-03…L-07), with no repositories: [linkable] are the unlinked,
 * visible entries of the import that have a key, ordered by date and id; [match] pairs them with the operations of
 * the import account loaded for [dates], one operation per entry.
 */
class AutoLinker(
    private val account: Account,
    entries: List<ImportDataEntry>,
) {

    private val linkedOperationIds: Set<UUID> = entries.mapNotNull { it.operation?.id }.toSet()

    val linkable: List<LinkableEntry> = entries
        .filter { it.operation == null && !it.hidden }
        .mapNotNull { entry -> entry.linkKeyOrNull(account)?.let { LinkableEntry(entry, it) } }
        .sortedWith(compareBy<LinkableEntry> { it.key.date }.thenBy { it.entry.id })

    /** Dates of the [linkable] entries: the candidate operations are loaded for them. */
    val dates: List<LocalDate>
        get() = linkable.map { it.key.date }.distinct()

    /**
     * Pairs the [linkable] entries with [operations] in three tiers (L-07): the same transaction id, the same merchant
     * key, then by order. Operations already linked in this import are skipped (L-05). Returns the pairs in link order.
     */
    fun match(operations: List<Operation>): Map<ImportDataEntry, Operation> {
        if (linkable.isEmpty()) {
            return emptyMap()
        }

        // an exchange within the import account moves money both ways, so it is indexed under both keys
        val operationIndex = operations
            .filterNot { it.id in linkedOperationIds }
            .sortedWith(compareBy<Operation> { it.date }.thenBy { it.id })
            .flatMap { operation -> operation.linkKeys(account).map { it to operation } }
            .groupBy({ it.first }, { it.second })

        // the same entry and operation keys are reused by every tier, so they are computed once
        val entryMerchants = linkable.associate { (entry, _) -> entry to entry.operationData.merchantKey() }
        val operationMerchants = operationIndex.values.flatten().distinct()
            .associateWith { it.operationData?.merchantKey() }

        val links = linkedMapOf<ImportDataEntry, Operation>()
        val taken = mutableSetOf<UUID>()
        val tiers: List<(ImportDataEntry, Operation) -> Boolean> = listOf(
            { entry, operation -> entry.operationData.transactionId.sameAs(operation.operationData?.transactionId) },
            { entry, operation -> entryMerchants[entry].sameAs(operationMerchants[operation]) },
            { _, _ -> true },
        )
        tiers.forEach { tier ->
            linkable.forEach { (entry, key) ->
                if (entry in links) {
                    return@forEach
                }
                val operation = operationIndex[key].orEmpty().firstOrNull { operation ->
                    operation.id !in taken && entry.canLinkTo(operation) && tier(entry, operation)
                } ?: return@forEach
                links[entry] = operation
                taken.add(operation.id!!)
            }
        }
        return links
    }
}

/** An entry that takes part in auto-linking, with its [key]. */
data class LinkableEntry(
    val entry: ImportDataEntry,
    val key: LinkKey,
)

/** Key of auto-linking (L-03): date, direction over the import account and the amount on its side. */
data class LinkKey(
    val date: LocalDate,
    val direction: TransactionDirection,
    val amount: Amount,
)

private fun Operation.linkKeys(account: Account): List<LinkKey> = listOfNotNull(
    LinkKey(date, TransactionDirection.OUT, amountFrom).takeIf { accountFrom.id == account.id },
    LinkKey(date, TransactionDirection.IN, amountTo).takeIf { accountTo.id == account.id },
)

private fun ImportDataEntry.linkKeyOrNull(account: Account): LinkKey? {
    val date = date ?: return null
    return when {
        accountFrom?.id == account.id -> amountFrom?.let { LinkKey(date, TransactionDirection.OUT, it) }
        accountTo?.id == account.id -> amountTo?.let { LinkKey(date, TransactionDirection.IN, it) }
        else -> null
    }
}

/** Different transaction ids on both sides forbid the pair (L-06). */
private fun ImportDataEntry.canLinkTo(operation: Operation): Boolean {
    val entryTransactionId = operationData.transactionId ?: return true
    val operationTransactionId = operation.operationData?.transactionId ?: return true
    return entryTransactionId == operationTransactionId
}

private fun OperationData.merchantKey(): String? = keyValues(merchant, counterparty).firstOrNull()

private fun String?.sameAs(other: String?): Boolean = this != null && this == other
