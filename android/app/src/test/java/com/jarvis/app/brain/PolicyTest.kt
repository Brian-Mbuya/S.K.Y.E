package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One decision about interrupting, for both of Jarvis's voices (§7). */
class PolicyTest {
    private fun att(s: AttentionState, why: String = s.name.lowercase()) = Assessed(s, 0.8, Provenance.INFERRED, listOf(why))

    private fun learned(rate: Double, samples: Int) = Assessed(rate, 0.5, Provenance.INFERRED, listOf("1 of $samples landed"), samples = samples)

    private fun decide(
        urgency: Urgency,
        attention: AttentionState = AttentionState.AVAILABLE,
        about: Boolean = false,
        underway: String? = null,
        nag: Boolean = false,
        landRate: Assessed<Double>? = null,
        recent: Int = 0,
    ) = Policy.decide(Proposal("NUDGE:X", urgency, about, underway, nag), att(attention), landRate, recent)

    @Test
    fun `urgent always cuts through`() {
        for (s in AttentionState.entries) assertEquals(s.name, Verdict.ACT, decide(Urgency.URGENT, s).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.URGENT, recent = 9, landRate = learned(0.05, 40)).verdict)
    }

    @Test
    fun `sleeping holds everything that is not urgent`() {
        assertEquals(Verdict.WAIT, decide(Urgency.HIGH, AttentionState.UNAVAILABLE).verdict)
        assertEquals(Verdict.WAIT, decide(Urgency.NORMAL, AttentionState.UNAVAILABLE).verdict)
    }

    @Test
    fun `busy lets through only what is about it, or pressing`() {
        assertEquals(Verdict.WAIT, decide(Urgency.NORMAL, AttentionState.BUSY).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, AttentionState.BUSY, about = true).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.HIGH, AttentionState.BUSY).verdict)
    }

    @Test
    fun `mildly occupied waits for ordinary things but not for nags he asked for`() {
        assertEquals(Verdict.WAIT, decide(Urgency.NORMAL, AttentionState.MILDLY_OCCUPIED).verdict)
        assertEquals(Verdict.WAIT, decide(Urgency.LOW, AttentionState.MILDLY_OCCUPIED).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, AttentionState.MILDLY_OCCUPIED, nag = true).verdict)
    }

    @Test
    fun `already under way is held a tick, unless urgent`() {
        val v = decide(Urgency.HIGH, underway = "walking")
        assertEquals(Verdict.WAIT, v.verdict)
        assertTrue(v.reason.contains("walking"))
        assertEquals(Verdict.ACT, decide(Urgency.URGENT, underway = "walking").verdict)
    }

    @Test
    fun `too many interruptions lately and the next ordinary one waits`() {
        assertEquals(Verdict.WAIT, decide(Urgency.NORMAL, recent = 2).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, recent = 1).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.HIGH, recent = 5).verdict)
    }

    @Test
    fun `a poor learned landing rate holds ordinary things — on enough evidence only`() {
        val v = decide(Urgency.NORMAL, landRate = learned(0.15, 12))
        assertEquals(Verdict.WAIT, v.verdict)
        assertTrue(v.reason.startsWith("usually lands badly"))
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, landRate = learned(0.15, 3)).verdict)
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, landRate = learned(0.6, 12)).verdict)
        // His own nags are not learned away.
        assertEquals(Verdict.ACT, decide(Urgency.NORMAL, nag = true, landRate = learned(0.1, 20)).verdict)
    }

    @Test
    fun `nothing to act on is suppressed, not deferred`() = assertEquals(Verdict.SUPPRESS, decide(Urgency.NONE).verdict)

    @Test
    fun `the trail names the reads it weighed`() {
        val v = decide(Urgency.NORMAL, AttentionState.BUSY, landRate = learned(0.5, 8))
        assertTrue(v.trail.any { it.startsWith("attention busy") })
        assertTrue(v.trail.any { it.startsWith("landing") })
    }

    @Test
    fun `the class alert is about travelling to class, the gym alert about the gym`() {
        assertTrue(Policy.aboutActivity(Intervention.TYPE_CLASS, Activity.TRAVELLING))
        assertTrue(Policy.aboutActivity(Intervention.TYPE_ROUTINE, Activity.EXERCISING))
        assertTrue(!Policy.aboutActivity(Intervention.TYPE_BUDGET, Activity.IN_CLASS))
    }

    @Test
    fun `a kind he has let pass every time is shown, not pushed, until one lands`() {
        fun ep(i: Int, outcome: Outcome) = Episode("budget:$i", "BUDGET", "OVER", i * 1000L, 20, Predictor.Daypart.EVENING, "AVAILABLE", outcome, null)
        val ignored = (1..27).map { ep(it, Outcome.IGNORED) }
        val never = ResponseModel.neverLands(ignored, "BUDGET")
        assertTrue(never!!.startsWith("0 of 27"))
        val p = Proposal("BUDGET", Urgency.HIGH)
        assertEquals(Verdict.SUPPRESS, Policy.decide(p, att(AttentionState.AVAILABLE), neverLands = never).verdict)
        // Urgent and asked-for nags still go.
        assertEquals(Verdict.ACT, Policy.decide(Proposal("CLASS", Urgency.URGENT), att(AttentionState.AVAILABLE), neverLands = never).verdict)
        // One landing brings the push back; too few to judge is not "never".
        assertEquals(null, ResponseModel.neverLands(ignored + ep(28, Outcome.ACTED), "BUDGET"))
        assertEquals(null, ResponseModel.neverLands(ignored.take(10), "BUDGET"))
    }

    @Test
    fun `after six pushes in a day an ordinary one is a card only`() {
        fun said(n: Int, urgency: Urgency = Urgency.NORMAL, nag: Boolean = false) =
            Policy.decide(Proposal("NUDGE:X", urgency, nag = nag), att(AttentionState.AVAILABLE), saidToday = n)
        assertEquals(Verdict.ACT, said(Policy.DAY_BUDGET - 1).verdict)
        val over = said(Policy.DAY_BUDGET)
        assertEquals(Verdict.SUPPRESS, over.verdict)
        assertTrue(over.reason, over.reason.startsWith("said enough today"))
        // What presses, what is urgent and what he asked to be nagged about are never counted out.
        assertEquals(Verdict.ACT, said(20, Urgency.HIGH).verdict)
        assertEquals(Verdict.ACT, said(20, Urgency.URGENT).verdict)
        assertEquals(Verdict.ACT, said(20, nag = true).verdict)
    }
}
