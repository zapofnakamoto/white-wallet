package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState

class PayPlannerTest {
    private fun notes(vararg sats: Long) = sats.mapIndexed { i, s ->
        Note("q$i", "a", "h", NoteKind.KeyPath, 0, i.toLong(), s * 1000, null, NoteState.Outstanding, 0)
    }

    private val fee = 1_000L

    @Test
    fun `a note worth exactly the amount is used as is, for free`() {
        val plan = assertNotNull(PayPlanner.plan(notes(500, 21), 21_000, fee))
        assertEquals(listOf("q1"), plan.inputs.map { it.id })
        assertEquals(PayPlan(plan.inputs, merge = false, split = false, feeMsat = 0), plan)
    }

    @Test
    fun `an amount that isn't whole sats is never split off, only paid by a note or a merge worth exactly that`() {
        assertNull(PayPlanner.plan(notes(500), 1_500, fee), "a split for 1,500 msat")
        val msatNote = Note("m", "a", "h", NoteKind.KeyPath, 0, 9, 1_500, null, NoteState.Outstanding, 0)
        assertEquals(listOf("m"), assertNotNull(PayPlanner.plan(notes(500) + msatNote, 1_500, fee)).inputs.map { it.id })
        val half = Note("n", "a", "h", NoteKind.KeyPath, 0, 8, 500, null, NoteState.Outstanding, 0)
        val merged = assertNotNull(PayPlanner.plan(listOf(msatNote, half), 3_000, fee), "1,500 + 500 + the merge refund")
        assertEquals(PayPlan(merged.inputs, merge = true, split = false, feeMsat = -1_000), merged)
        assertNull(PayPlanner.plan(listOf(msatNote, half), 2_500, fee), "needs a split")
    }

    @Test
    fun `one bigger note is split, and the base fee comes out of the change`() {
        val plan = assertNotNull(PayPlanner.plan(notes(500), 100_000, fee))
        assertEquals(true, plan.split)
        assertEquals(false, plan.merge)
        assertEquals(1_000, plan.feeMsat)
    }

    @Test
    fun `notes are merged when no single one is enough, and the merge refund offsets the split fee`() {
        val plan = assertNotNull(PayPlanner.plan(notes(300, 200, 100), 450_000, fee))
        assertEquals(listOf("q0", "q1"), plan.inputs.map { it.id }, "largest first, as few as needed")
        assertEquals(true, plan.merge)
        assertEquals(true, plan.split)
        assertEquals(0, plan.feeMsat, "one refund, one split fee")
    }

    @Test
    fun `everything can be paid exactly by merging, but not one sat less`() {
        val all = notes(300, 200)
        assertEquals(501_000, PayPlanner.max(all, fee), "the merge refunds one base fee")
        val exact = assertNotNull(PayPlanner.plan(all, 501_000, fee))
        assertEquals(PayPlan(exact.inputs, merge = true, split = false, feeMsat = -1_000), exact)
        assertNull(PayPlanner.plan(all, 500_500, fee), "the change wouldn't cover the split fee")
        assertEquals(499_000, PayPlanner.maxWithChange(all, fee), "whole sats")
        assertNotNull(PayPlanner.plan(all, PayPlanner.maxWithChange(all, fee), fee))
        assertNull(PayPlanner.plan(all, 502_000, fee))
    }

    @Test
    fun `without fees any amount up to the balance works`() {
        assertNotNull(PayPlanner.plan(notes(10), 9_000, 0))
        assertNull(PayPlanner.plan(notes(10), 9_999, 0), "a split is whole sats")
        assertNull(PayPlanner.plan(notes(10), 10_001, 0))
    }
}
