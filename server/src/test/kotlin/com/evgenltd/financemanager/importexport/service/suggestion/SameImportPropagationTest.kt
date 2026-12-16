package com.evgenltd.financemanager.importexport.service.suggestion

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.operation.entity.OperationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SameImportPropagationTest {

    private val shop = SuggestionKey(OperationType.EXPENSE, "pyaterochka")
    private val shopIncome = SuggestionKey(OperationType.INCOME, "pyaterochka")
    private val cafe = SuggestionKey(OperationType.EXPENSE, "cafe")

    @Test
    fun `a manual choice fills the entries with the same key and no category`() {
        val entries = mapOf(
            "chosen" to manual(shop, "food"),
            "same" to empty(shop),
            "other key" to empty(cafe),
            "no key" to empty(null),
        )

        val result = propagateChoices(entries, listOf(change("chosen", empty(shop))))

        assertThat(result).containsExactlyEntriesOf(mapOf("same" to PropagatedCategory("food", shop)))
        assertThat(result.getValue("same").reason()).isEqualTo("chosen for another entry with \"pyaterochka\"")
    }

    @Test
    fun `the type is part of the key`() {
        val entries = mapOf("chosen" to manual(shop, "food"), "income" to empty(shopIncome))

        assertThat(propagateChoices(entries, listOf(change("chosen", empty(shop))))).isEmpty()
    }

    @Test
    fun `a category already set is never overwritten`() {
        val entries = mapOf(
            "chosen" to manual(shop, "food"),
            "manual" to manual(shop, "cafe"),
            "cascade" to state(shop, "cafe", SuggestionSource.EXACT_KEY),
            "propagated" to propagated(shop, "cafe"),
        )

        assertThat(propagateChoices(entries, listOf(change("chosen", empty(shop))))).isEmpty()
    }

    @Test
    fun `hidden, linked and transfer entries are neither filled nor propagate`() {
        val entries = mapOf(
            "chosen" to manual(shop, "food"),
            "not eligible" to empty(shop).copy(eligible = false),
            "hidden choice" to manual(cafe, "food").copy(eligible = false),
            "cafe" to empty(cafe),
        )

        val result = propagateChoices(
            entries,
            listOf(change("chosen", empty(shop)), change("hidden choice", empty(cafe))),
        )

        assertThat(result).isEmpty()
    }

    @Test
    fun `entries the batch changed are not filled`() {
        val entries = mapOf("chosen" to manual(shop, "food"), "cleared" to empty(shop), "other" to empty(shop))

        val result = propagateChoices(
            entries,
            listOf(change("chosen", empty(shop)), change("cleared", manual(shop, "cafe"))),
        )

        assertThat(result.keys).containsExactly("other")
    }

    @Test
    fun `a changed choice moves its followers, not the manual and cascade categories`() {
        val entries = mapOf(
            "chosen" to manual(shop, "cafe"),
            "follower" to propagated(shop, "food"),
            "edited" to manual(shop, "food"),
            "cascade" to state(shop, "food", SuggestionSource.EXACT_KEY),
            "other follower" to propagated(shop, "gifts"),
        )
        // "edited" is a manual choice of food: the followers stay with it
        val withManual = propagateChoices(entries, listOf(change("chosen", manual(shop, "food"))))
        assertThat(withManual).isEmpty()

        val result = propagateChoices(entries - "edited", listOf(change("chosen", manual(shop, "food"))))
        assertThat(result).containsExactlyEntriesOf(mapOf("follower" to PropagatedCategory("cafe", shop)))
    }

    @Test
    fun `a removed choice clears its followers, and so does a choice that left the key`() {
        val entries = mapOf(
            "chosen" to empty(shop),
            "follower" to propagated(shop, "food"),
        )
        val removed = propagateChoices(entries, listOf(change("chosen", manual(shop, "food"))))
        assertThat(removed).containsExactlyEntriesOf(mapOf("follower" to PropagatedCategory<String>(null, shop)))
        assertThat(removed.getValue("follower").reason()).isNull()

        val retyped = propagateChoices(
            entries + ("chosen" to manual(shopIncome, "salary")),
            listOf(change("chosen", manual(shop, "food"))),
        )
        assertThat(retyped).containsExactlyEntriesOf(mapOf("follower" to PropagatedCategory<String>(null, shop)))
    }

    @Test
    fun `a cleared choice refills its followers from another entry chosen in the same batch`() {
        val entries = mapOf(
            "old" to empty(shop),
            "new" to manual(shop, "cafe"),
            "follower" to propagated(shop, "food"),
        )

        val result = propagateChoices(
            entries,
            listOf(change("old", manual(shop, "food")), change("new", empty(shop))),
        )

        assertThat(result).containsExactlyEntriesOf(mapOf("follower" to PropagatedCategory("cafe", shop)))
    }

    @Test
    fun `a manual edit of a propagated entry changes only that entry`() {
        val entries = mapOf(
            "origin" to manual(shop, "food"),
            "edited" to manual(shop, "cafe"),
            "follower" to propagated(shop, "food"),
        )

        assertThat(propagateChoices(entries, listOf(change("edited", propagated(shop, "food"))))).isEmpty()
        assertThat(propagateChoices(entries + ("edited" to empty(shop)), listOf(change("edited", propagated(shop, "food")))))
            .isEmpty()
    }

    @Test
    fun `a propagated category propagates nothing further`() {
        val entries = mapOf(
            "origin" to manual(shop, "food"),
            "follower" to propagated(shop, "food"),
            "late" to empty(shop),
        )

        // no change in the batch: the follower does not fill the entry that turned up later (unhidden)
        assertThat(propagateChoices(entries, emptyList<ManualChange<String, String>>())).isEmpty()
    }

    @Test
    fun `an unchanged choice and a cascade category changed by the user`() {
        val unchanged = mapOf("chosen" to manual(shop, "food"), "follower" to propagated(shop, "food"))
        assertThat(propagateChoices(unchanged, listOf(change("chosen", manual(shop, "food"))))).isEmpty()

        // the cascade category had no followers; the new manual choice fills the empty entries
        val entries = mapOf("chosen" to manual(shop, "cafe"), "follower" to propagated(shop, "food"), "empty" to empty(shop))
        val result = propagateChoices(entries, listOf(change("chosen", state(shop, "food", SuggestionSource.EXACT_KEY))))
        assertThat(result).containsExactlyEntriesOf(mapOf("empty" to PropagatedCategory("cafe", shop)))
    }

    @Test
    fun `the reason keeps the value short`() {
        assertThat(sameImportReason("a".repeat(150))).isEqualTo("chosen for another entry with \"${"a".repeat(99)}…\"")
    }

    private fun change(entry: String, before: PropagationState<String>) = ManualChange(entry, before)

    private fun empty(key: SuggestionKey?) = state(key, null, null)

    private fun manual(key: SuggestionKey, category: String) = state(key, category, null)

    private fun propagated(key: SuggestionKey, category: String) = state(key, category, SuggestionSource.SAME_IMPORT)

    private fun state(key: SuggestionKey?, category: String?, source: SuggestionSource?) =
        PropagationState(key = key, category = category, source = source, eligible = true)
}
