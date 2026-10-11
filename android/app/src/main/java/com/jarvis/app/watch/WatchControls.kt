package com.jarvis.app.watch

/** A media key the phone can press for the watch. */
enum class MediaKey { PLAY_PAUSE, NEXT, PREVIOUS, VOLUME_UP, VOLUME_DOWN }

/** What a watch button does, once the moment is taken into account. */
sealed interface WatchCommand {
    /** A reminder is ringing on the phone: stop it. */
    data object DismissAlarm : WatchCommand

    /** A reminder is ringing: snooze it. */
    data object SnoozeAlarm : WatchCommand

    /** Answer the intervention on the wrist — "I'm going", Done, or not now. */
    data class Answer(val interventionId: String, val response: String) : WatchCommand

    /** Say what is next, on the wrist. */
    data object WhatsNext : WatchCommand

    /** Ring the phone so it can be found. */
    data object RingPhone : WatchCommand

    /** Real media control of whatever is playing. */
    data class Media(val key: MediaKey) : WatchCommand

    /** Redraw the status line (the watch asked for its weather screen again). */
    data object RefreshStatus : WatchCommand

    /** The watch sent something the phone cannot honestly do. Logged, never faked. */
    data class Unsupported(val what: String) : WatchCommand

    data object Ignore : WatchCommand

    /** A revision card is on the wrist: show its answer (2026-10-11). */
    data object CardReveal : WatchCommand

    /** A revision card is on the wrist: his own verdict on it. */
    data class CardMark(val correct: Boolean) : WatchCommand
}

/** The intervention the wrist is showing, if any, and what its buttons may say to it. */
data class LiveIntervention(
    val id: String,
    /** What "yes" means for it: "going" for a class or the gym, "dismissed" for a budget line. */
    val primary: String?,
    /** Whether "not now" is an answer it takes. */
    val snoozable: Boolean,
)

/** The moment a button is pressed in. */
data class ControlMoment(
    /** The reminder ringing on the phone, if one is. */
    val ringing: String?,
    val musicActive: Boolean,
    val live: LiveIntervention?,
    /** When find-my-phone was last pressed. */
    val lastFindPhoneAt: Long?,
    val nowMs: Long,
    /** A revision card is up on the wrist (WristCards). */
    val card: Boolean = false,
)

/**
 * The watch as a control surface (2026-09-24, §15). The Watch 5 Max has the
 * buttons it has — its music screen's play / previous / next / volume, find-my-
 * phone, the remote-camera shutter — and this decides what each one means *now*:
 *
 *  - while a reminder rings: play dismisses it, previous snoozes it;
 *  - while music plays: the music buttons control the music (they did nothing
 *    before, because Jarvis held the link and only listened during alarms);
 *  - otherwise the music screen shows Jarvis's status line, so its buttons act
 *    on what it shows: play answers the live intervention ("I'm going"),
 *    previous says "not now", next asks what is next;
 *  - find-my-phone answers with what is next; pressed again within
 *    [FIND_TWICE_MS], it rings the phone — the button still finds the phone;
 *  - the camera shutter cannot press another app's shutter: unsupported, logged.
 *
 * Only buttons the hardware sends are mapped; nothing is invented. Pure.
 */
object WatchControls {
    const val FIND_TWICE_MS = 20_000L

    fun map(reply: Moyoung.Reply, m: ControlMoment): WatchCommand =
        when (reply) {
            is Moyoung.Reply.PhoneOperation ->
                when (reply.operation) {
                    Moyoung.Operation.PLAY_PAUSE, Moyoung.Operation.PLAY, Moyoung.Operation.PAUSE ->
                        when {
                            m.ringing != null -> WatchCommand.DismissAlarm
                            m.musicActive -> WatchCommand.Media(MediaKey.PLAY_PAUSE)
                            m.card -> WatchCommand.CardMark(correct = true)
                            m.live?.primary != null -> WatchCommand.Answer(m.live.id, m.live.primary)
                            else -> WatchCommand.Media(MediaKey.PLAY_PAUSE)
                        }
                    Moyoung.Operation.PREVIOUS ->
                        when {
                            m.ringing != null -> WatchCommand.SnoozeAlarm
                            m.musicActive -> WatchCommand.Media(MediaKey.PREVIOUS)
                            m.card -> WatchCommand.CardMark(correct = false)
                            m.live?.snoozable == true -> WatchCommand.Answer(m.live.id, "snoozed")
                            else -> WatchCommand.Media(MediaKey.PREVIOUS)
                        }
                    Moyoung.Operation.NEXT -> if (m.musicActive) WatchCommand.Media(MediaKey.NEXT) else if (m.card) WatchCommand.CardReveal else WatchCommand.WhatsNext
                    Moyoung.Operation.VOLUME_UP -> WatchCommand.Media(MediaKey.VOLUME_UP)
                    Moyoung.Operation.VOLUME_DOWN -> WatchCommand.Media(MediaKey.VOLUME_DOWN)
                    // The phone's own call handling answers the call buttons.
                    Moyoung.Operation.REJECT_CALL -> WatchCommand.Ignore
                    null -> WatchCommand.Unsupported("music button ${reply.code}")
                }
            Moyoung.Reply.FindPhone ->
                if (m.lastFindPhoneAt != null && m.nowMs - m.lastFindPhoneAt in 0..FIND_TWICE_MS) WatchCommand.RingPhone else WatchCommand.WhatsNext
            Moyoung.Reply.WeatherRequest -> WatchCommand.RefreshStatus
            Moyoung.Reply.Camera -> WatchCommand.Unsupported("camera shutter")
            // The face's transfer and queries are the link's own business (BleWatchProvider.sendFace), never a button.
            is Moyoung.Reply.HeartRate, is Moyoung.Reply.Unknown, is Moyoung.Reply.FileRequest, is Moyoung.Reply.FileDone,
            is Moyoung.Reply.PacketLength, is Moyoung.Reply.Layout, is Moyoung.Reply.Face, is Moyoung.Reply.PulseLog, is Moyoung.Reply.HourlySteps,
            is Moyoung.Reply.Sleep,
            -> WatchCommand.Ignore
        }

    /**
     * What the wrist's buttons may answer: the loudest live intervention that
     * takes an answer. A proposed timetable change is a decision for the phone's
     * screen, not a button press, so it is never answered from the wrist.
     */
    fun live(interventions: List<com.jarvis.app.brain.Intervention>): LiveIntervention? {
        val speaking =
            interventions
                .filter { it.speaks && it.type != com.jarvis.app.brain.Intervention.TYPE_CHANGE && it.type != com.jarvis.app.brain.Intervention.TYPE_ADJUST }
                .maxByOrNull { it.urgency.ordinal * 10 + it.level } ?: return null
        val actions = speaking.actions
        val primary =
            when {
                com.jarvis.app.brain.InterventionAction.GOING in actions -> com.jarvis.app.brain.InterventionAction.GOING.response
                com.jarvis.app.brain.InterventionAction.DONE in actions -> com.jarvis.app.brain.InterventionAction.DONE.response
                com.jarvis.app.brain.InterventionAction.DISMISS in actions -> com.jarvis.app.brain.InterventionAction.DISMISS.response
                else -> null
            }
        return LiveIntervention(speaking.id, primary, snoozable = speaking.type == com.jarvis.app.brain.Intervention.TYPE_CLASS || speaking.type == com.jarvis.app.brain.Intervention.TYPE_ROUTINE)
    }

    /** What the watch can honestly do with Jarvis, action by action (§15). */
    val SUPPORTED: Set<WatchAction> =
        setOf(
            WatchAction.ACKNOWLEDGE, WatchAction.SNOOZE, WatchAction.NEXT_TASK, WatchAction.FIND_PHONE,
            WatchAction.MEDIA_PLAY_PAUSE, WatchAction.MEDIA_NEXT, WatchAction.VOLUME,
        )
}
