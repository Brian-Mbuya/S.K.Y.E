package com.jarvis.app.watch

import com.jarvis.app.brain.Activity
import com.jarvis.app.brain.Assessed
import com.jarvis.app.brain.Assessment
import com.jarvis.app.brain.Availability
import com.jarvis.app.brain.Intervention
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.Movement
import com.jarvis.app.brain.Provenance
import com.jarvis.app.brain.SamplingFacts
import com.jarvis.app.brain.SleepState
import com.jarvis.app.brain.Urgency
import com.jarvis.app.brain.WatchPresence
import com.jarvis.app.brain.WatchSampling
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch as a first-class node: its link, its buttons, when to ask it anything (§11–§15). */
class WatchNodeTest {
    private val now = 1_800_000_000_000L

    // --- the link ---------------------------------------------------------------------

    private fun facts(
        permission: Boolean = true,
        chosen: Boolean = true,
        bluetooth: Boolean = true,
        handle: Boolean = false,
        connected: Boolean = false,
        attemptAgoMs: Long = 0,
        background: Boolean = false,
        attempts: Int = 0,
        shared: Boolean = false,
    ) = LinkPolicy.Facts(permission, chosen, bluetooth, handle, connected, now - attemptAgoMs, background, attempts, shared, now)

    @Test
    fun `nothing is dialled without the grant, a chosen watch and Bluetooth on`() {
        assertTrue(LinkPolicy.next(facts(permission = false)) is LinkPolicy.Step.Idle)
        assertTrue(LinkPolicy.next(facts(chosen = false)) is LinkPolicy.Step.Idle)
        assertTrue(LinkPolicy.next(facts(bluetooth = false)) is LinkPolicy.Step.Idle)
    }

    @Test
    fun `a live link, or an attempt inside its patience, is left alone`() {
        assertTrue(LinkPolicy.next(facts(handle = true, connected = true)) is LinkPolicy.Step.Idle)
        assertEquals(LinkPolicy.Step.Wait, LinkPolicy.next(facts(handle = true, attemptAgoMs = 10_000)))
        assertEquals(LinkPolicy.Step.Wait, LinkPolicy.next(facts(handle = true, background = true, attemptAgoMs = 5 * 60_000L)))
    }

    @Test
    fun `a stale attempt is torn down and redialled — the Bluetooth off-on hang`() {
        // 23 Sep: Bluetooth went off, the stack dropped the client silently, the handle stayed.
        val step = LinkPolicy.next(facts(handle = true, attemptAgoMs = 50_000))
        assertEquals(LinkPolicy.Step.Dial(background = false, viaSharedLink = false, teardownFirst = true), step)
        assertEquals(
            LinkPolicy.Step.Dial(background = true, viaSharedLink = false, teardownFirst = true),
            LinkPolicy.next(facts(handle = true, background = true, attemptAgoMs = 11 * 60_000L, attempts = 3)),
        )
    }

    @Test
    fun `direct first, background after two misses, and the companion's link always direct`() {
        assertEquals(false, (LinkPolicy.next(facts(attempts = 1)) as LinkPolicy.Step.Dial).background)
        assertEquals(true, (LinkPolicy.next(facts(attempts = 2)) as LinkPolicy.Step.Dial).background)
        val shared = LinkPolicy.next(facts(attempts = 5, shared = true)) as LinkPolicy.Step.Dial
        assertFalse(shared.background)
        assertTrue(shared.viaSharedLink)
    }

    @Test
    fun `redials back off and are bounded, and Bluetooth coming back starts afresh`() {
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), (0..5).map { LinkPolicy.redialDelayMs(it) })
        assertEquals(0, LinkPolicy.attemptsAfter(LinkPolicy.AdapterChange.ON, 7))
        assertEquals(7, LinkPolicy.attemptsAfter(LinkPolicy.AdapterChange.OFF, 7))
    }

    // --- the buttons --------------------------------------------------------------------

    private fun op(o: Moyoung.Operation) = Moyoung.Reply.PhoneOperation(o, o.code)

    private fun moment(ringing: String? = null, music: Boolean = false, live: LiveIntervention? = null, lastFind: Long? = null) =
        ControlMoment(ringing, music, live, lastFind, now)

    private val classLive = LiveIntervention("class:COSC 464:2026-10-06", "going", snoozable = true)

    @Test
    fun `while an alarm rings, play dismisses and previous snoozes`() {
        assertEquals(WatchCommand.DismissAlarm, WatchControls.map(op(Moyoung.Operation.PLAY_PAUSE), moment(ringing = "r1", music = true, live = classLive)))
        assertEquals(WatchCommand.SnoozeAlarm, WatchControls.map(op(Moyoung.Operation.PREVIOUS), moment(ringing = "r1")))
    }

    @Test
    fun `while music plays, the music buttons control the music`() {
        assertEquals(WatchCommand.Media(MediaKey.PLAY_PAUSE), WatchControls.map(op(Moyoung.Operation.PAUSE), moment(music = true, live = classLive)))
        assertEquals(WatchCommand.Media(MediaKey.NEXT), WatchControls.map(op(Moyoung.Operation.NEXT), moment(music = true)))
        assertEquals(WatchCommand.Media(MediaKey.VOLUME_DOWN), WatchControls.map(op(Moyoung.Operation.VOLUME_DOWN), moment()))
    }

    @Test
    fun `otherwise the buttons act on what the wrist shows`() {
        assertEquals(WatchCommand.Answer(classLive.id, "going"), WatchControls.map(op(Moyoung.Operation.PLAY), moment(live = classLive)))
        assertEquals(WatchCommand.Answer(classLive.id, "snoozed"), WatchControls.map(op(Moyoung.Operation.PREVIOUS), moment(live = classLive)))
        assertEquals(WatchCommand.WhatsNext, WatchControls.map(op(Moyoung.Operation.NEXT), moment(live = classLive)))
        // Nothing live and no music: play is just play.
        assertEquals(WatchCommand.Media(MediaKey.PLAY_PAUSE), WatchControls.map(op(Moyoung.Operation.PLAY_PAUSE), moment()))
    }

    @Test
    fun `a revision card on the wrist takes the buttons - next shows the answer, play got it, previous missed it`() {
        val card = ControlMoment(null, false, null, null, now, card = true)
        assertEquals(WatchCommand.CardReveal, WatchControls.map(op(Moyoung.Operation.NEXT), card))
        assertEquals(WatchCommand.CardMark(correct = true), WatchControls.map(op(Moyoung.Operation.PLAY), card))
        assertEquals(WatchCommand.CardMark(correct = false), WatchControls.map(op(Moyoung.Operation.PREVIOUS), card))
        // An alarm or music still comes first.
        assertEquals(WatchCommand.DismissAlarm, WatchControls.map(op(Moyoung.Operation.PLAY), card.copy(ringing = "r1")))
        assertEquals(WatchCommand.Media(MediaKey.NEXT), WatchControls.map(op(Moyoung.Operation.NEXT), card.copy(musicActive = true)))
    }

    @Test
    fun `find-my-phone says what is next, and pressed twice rings the phone`() {
        assertEquals(WatchCommand.WhatsNext, WatchControls.map(Moyoung.Reply.FindPhone, moment()))
        assertEquals(WatchCommand.RingPhone, WatchControls.map(Moyoung.Reply.FindPhone, moment(lastFind = now - 8_000)))
        assertEquals(WatchCommand.WhatsNext, WatchControls.map(Moyoung.Reply.FindPhone, moment(lastFind = now - 60_000)))
    }

    @Test
    fun `what the phone cannot honestly do is unsupported, not faked`() {
        assertEquals(WatchCommand.Unsupported("camera shutter"), WatchControls.map(Moyoung.Reply.Camera, moment()))
        assertEquals(WatchCommand.Unsupported("music button 9"), WatchControls.map(Moyoung.Reply.PhoneOperation(null, 9), moment()))
        assertFalse(WatchAction.CAMERA_SHUTTER in WatchControls.SUPPORTED)
        assertFalse(WatchAction.START_GYM in WatchControls.SUPPORTED)
        assertTrue(WatchAction.ACKNOWLEDGE in WatchControls.SUPPORTED)
    }

    private fun iv(id: String, type: String, urgency: Urgency, level: Int, actions: List<InterventionAction>) =
        Intervention(id, type, "e", "S", level, urgency, "t", "b", null, null, null, null, actions, null)

    @Test
    fun `the wrist answers the loudest live intervention, never a timetable change`() {
        val budget = iv("budget:day:x", Intervention.TYPE_BUDGET, Urgency.NORMAL, 1, listOf(InterventionAction.DISMISS))
        val leave = iv("class:A:x", Intervention.TYPE_CLASS, Urgency.HIGH, 2, listOf(InterventionAction.GOING, InterventionAction.SKIP))
        val change = iv("change:1", Intervention.TYPE_CHANGE, Urgency.URGENT, 1, listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE))
        val live = WatchControls.live(listOf(budget, leave, change))!!
        assertEquals("class:A:x", live.id)
        assertEquals("going", live.primary)
        assertTrue(live.snoozable)
        assertEquals("dismissed", WatchControls.live(listOf(budget))!!.primary)
        assertEquals(null, WatchControls.live(listOf(change)))
    }

    // --- when to ask the watch anything ----------------------------------------------------

    private fun assessment(sleep: SleepState = SleepState.AWAKE, activity: Activity = Activity.UNKNOWN, conf: Double = 0.2) =
        Assessment(
            Assessed(Movement.UNKNOWN, conf, Provenance.INFERRED),
            Assessed(sleep, 0.7, Provenance.INFERRED),
            Assessed(activity, conf, Provenance.INFERRED),
            Assessed(Availability.AVAILABLE, 0.6, Provenance.INFERRED),
        )

    private fun sampling(
        presence: WatchPresence = WatchPresence.CONNECTED,
        battery: Int? = 60,
        hrAgoMin: Long? = null,
        askedAgoMin: Long? = null,
        a: Assessment = assessment(),
        gymLive: Boolean = false,
        gymConfirmed: Boolean = false,
        screenOn: Boolean? = false,
    ) = WatchSampling.plan(SamplingFacts(now, presence, battery, hrAgoMin?.let { now - it * 60_000L }, askedAgoMin?.let { now - it * 60_000L }, a, gymLive, gymConfirmed, screenOn))

    @Test
    fun `an unconfirmed gym block asks the watch for a pulse`() {
        val p = sampling(gymLive = true, a = assessment(activity = Activity.RESTING, conf = 0.7))
        assertTrue(p.reason, p.requestHeartRate)
        assertFalse(sampling(gymLive = true, gymConfirmed = true, a = assessment(activity = Activity.EXERCISING, conf = 0.85)).requestHeartRate)
    }

    @Test
    fun `an unclear moment asks, at most every half hour`() {
        assertTrue(sampling().requestHeartRate)
        assertFalse(sampling(askedAgoMin = 15).requestHeartRate)
        assertTrue(sampling(askedAgoMin = 31).requestHeartRate)
        assertFalse("he is on the phone — the screen says enough", sampling(screenOn = true).requestHeartRate)
    }

    @Test
    fun `never at night, on a low watch, without a link, too often, or when fresh`() {
        assertFalse(sampling(a = assessment(sleep = SleepState.SLEEP_CANDIDATE), gymLive = true).requestHeartRate)
        assertFalse(sampling(battery = 12, gymLive = true).requestHeartRate)
        assertFalse(sampling(presence = WatchPresence.PRESENT, gymLive = true).requestHeartRate)
        assertFalse(sampling(askedAgoMin = 4, gymLive = true).requestHeartRate)
        assertFalse(sampling(hrAgoMin = 2, gymLive = true).requestHeartRate)
    }
}

class WatchDiscoveryTest {
    private fun u(short: String) = java.util.UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    @org.junit.Test
    fun `discovery names what the watch exposes, JieLi's channel included`() {
        val services = listOf(u("1800"), u("feea"), u("180d"), u("180f"), u("ae00"), java.util.UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"))
        val line = WatchDiscovery.describe(services)
        org.junit.Assert.assertEquals("1800 (generic access), feea (MoYoung), 180d (heart rate), 180f (battery), ae00 (JieLi RCSP), 6e400001-b5a3-f393-e0a9-e50e24dcca9e", line)
        org.junit.Assert.assertTrue(WatchDiscovery.hasRcsp(services))
        org.junit.Assert.assertFalse(WatchDiscovery.hasRcsp(services.dropLast(2)))
    }
}
