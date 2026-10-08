package com.jarvis.app.brain

/**
 * Whether now is a useful time to speak (2026-09-24, §9) — the other half of
 * "is this important". Importance is the intervention's; the cost of the
 * interruption is his, and it is read here from what the phone and watch can
 * see, deterministically, with the evidence kept.
 *
 * From most to least protected:
 *  - [UNAVAILABLE] — asleep, or the phone is not with him: only urgent things.
 *  - [BUSY] — in class, training, on a call: only what is about that, or pressing.
 *  - [MILDLY_OCCUPIED] — on the move, in a game or a film, winding down, or
 *    batting notifications away: ordinary things only if they matter now.
 *  - [INTERRUPTIBLE] — awake, idle, phone down: fine.
 *  - [AVAILABLE] — on the phone, nothing absorbing: fine.
 *  - [EXPECTING_INTERACTION] — looking at Jarvis, or just answered him.
 *
 * The state is recorded with every interruption, so the response model can
 * learn which states actually land ([ResponseModel]) — the rules here are the
 * prior, the log is the evidence.
 */
enum class AttentionState { UNAVAILABLE, BUSY, MILDLY_OCCUPIED, INTERRUPTIBLE, AVAILABLE, EXPECTING_INTERACTION }

/** What the foreground app says about his focus. Coarse on purpose, and editable in one place. */
enum class AppFocus { JARVIS, GAME, VIDEO, NAVIGATION, CAMERA, STUDY, SOCIAL, OTHER, NONE }

/** Device signals the attention read uses — all local, none uploaded by this. */
data class DeviceSignals(
    /** The package in the foreground, while the screen is on. Stays on the phone. */
    val foregroundApp: String? = null,
    /** A phone or VoIP call is live (AudioManager mode). */
    val inCall: Boolean? = null,
    val musicActive: Boolean? = null,
    val headset: Boolean? = null,
    /** "normal" / "vibrate" / "silent". */
    val ringer: String? = null,
    val powerSave: Boolean? = null,
    /** Minutes the screen has been on since midnight (2026-10-08: "screen 0h05 today" was one session, not the day). */
    val screenTodayMinutes: Int? = null,
)

data class AttentionInputs(
    val nowMs: Long,
    val assessment: Assessment,
    val screenOn: Boolean?,
    val lastInteractiveAt: Long?,
    val device: DeviceSignals = DeviceSignals(),
    /** When he last opened Jarvis or answered one of its interventions. */
    val lastJarvisTouchAt: Long? = null,
    /** How many of Jarvis's notifications he dismissed in the last hour. */
    val recentDismissals: Int = 0,
    /** The watch says the phone was left behind (see [WatchFusion.phoneLeftBehind]). */
    val phoneLeftBehind: Assessed<Boolean>? = null,
)

object AttentionModel {
    /** Looking at Jarvis this recently is "expecting". */
    const val EXPECTING_WINDOW_MS = 3 * 60_000L

    /** This many dismissals in an hour reads as "not now", one step more protected. */
    const val DISMISSALS_TO_BACK_OFF = 2

    private val GAMES = listOf("game", "supercell", "com.tencent.ig", "pubg", "callofduty", "activision", "miniclip", "com.king.", "roblox", "freefire", "garena", "efootball", "konami", "ea.gp", "fifa", "chess", "ludo")
    private val VIDEO = listOf("youtube", "netflix", "showmax", "primevideo", "amazon.avod", "disney", "vlc", "mxtech", "videoplayer", "tiktok", "twitch")
    private val NAVIGATION = listOf("com.google.android.apps.maps", "waze", "uber", "bolt", "littlecab")
    private val CAMERA = listOf("camera")
    private val STUDY = listOf("moodle", "docs.editors", "com.google.android.apps.docs", "drive", "pdf", "acrobat", "xodo", "notion", "obsidian", "anki", "classroom", "readera", "notebooklm", "office", "wps")
    private val SOCIAL = listOf("whatsapp", "instagram", "facebook", "twitter", "x.android", "snapchat", "telegram", "reddit", "discord", "threads", "messaging", "mms")

    fun focusOf(packageName: String?): AppFocus {
        val p = packageName?.lowercase() ?: return AppFocus.NONE
        return when {
            p.startsWith("com.jarvis.app") -> AppFocus.JARVIS
            GAMES.any { p.contains(it) } -> AppFocus.GAME
            VIDEO.any { p.contains(it) } -> AppFocus.VIDEO
            NAVIGATION.any { p.contains(it) } -> AppFocus.NAVIGATION
            CAMERA.any { p.contains(it) } -> AppFocus.CAMERA
            STUDY.any { p.contains(it) } -> AppFocus.STUDY
            SOCIAL.any { p.contains(it) } -> AppFocus.SOCIAL
            else -> AppFocus.OTHER
        }
    }

    fun read(i: AttentionInputs): Assessed<AttentionState> {
        val a = i.assessment
        // Asleep: the only thing worth waking him for is urgent.
        if (a.sleep.value == SleepState.ASLEEP && a.sleep.confidence >= 0.55) {
            return Assessed(AttentionState.UNAVAILABLE, a.sleep.confidence, Provenance.INFERRED, listOf("looks asleep") + a.sleep.why.take(2))
        }
        i.phoneLeftBehind?.takeIf { it.value }?.let {
            return Assessed(AttentionState.UNAVAILABLE, it.confidence, Provenance.INFERRED, listOf("the phone is not with him") + it.why.take(1))
        }
        if (i.device.inCall == true) {
            return Assessed(AttentionState.BUSY, 0.95, Provenance.OBSERVED, listOf("on a call"))
        }
        when (a.activity.value) {
            Activity.IN_CLASS, Activity.EXERCISING ->
                if (a.activity.confidence >= 0.55) {
                    return Assessed(AttentionState.BUSY, a.activity.confidence, a.activity.basis, listOf(a.activity.value.name.lowercase().replace('_', ' ')) + a.activity.why.take(1))
                }
            else -> Unit
        }
        val base = baseState(i)
        // Two or more dismissals in the last hour: he is saying "not now". One step more careful.
        if (i.recentDismissals >= DISMISSALS_TO_BACK_OFF && base.value.ordinal > AttentionState.MILDLY_OCCUPIED.ordinal && base.value != AttentionState.EXPECTING_INTERACTION) {
            return base.copy(value = AttentionState.MILDLY_OCCUPIED, why = base.why + "dismissed ${i.recentDismissals} of Jarvis's notifications in the last hour")
        }
        return base
    }

    private fun baseState(i: AttentionInputs): Assessed<AttentionState> {
        val a = i.assessment
        val touchedJarvis = i.lastJarvisTouchAt?.let { i.nowMs - it in 0..EXPECTING_WINDOW_MS } == true
        val focus = if (i.screenOn == true) focusOf(i.device.foregroundApp) else AppFocus.NONE
        if (i.screenOn == true && (focus == AppFocus.JARVIS || touchedJarvis)) {
            return Assessed(AttentionState.EXPECTING_INTERACTION, 0.9, Provenance.OBSERVED, listOf(if (focus == AppFocus.JARVIS) "Jarvis is open" else "just answered Jarvis"))
        }
        if (a.activity.value == Activity.TRAVELLING || a.movement.value == Movement.VEHICLE || a.movement.value == Movement.WALKING) {
            val src = if (a.activity.value == Activity.TRAVELLING) a.activity else a.movement
            return Assessed(AttentionState.MILDLY_OCCUPIED, src.confidence, src.basis, listOf("on the move") + src.why.take(1))
        }
        if (i.screenOn == true) {
            return when (focus) {
                AppFocus.GAME -> Assessed(AttentionState.MILDLY_OCCUPIED, 0.8, Provenance.OBSERVED, listOf("in a game"))
                AppFocus.VIDEO -> Assessed(AttentionState.MILDLY_OCCUPIED, 0.75, Provenance.OBSERVED, listOf("watching something"))
                AppFocus.NAVIGATION -> Assessed(AttentionState.MILDLY_OCCUPIED, 0.8, Provenance.OBSERVED, listOf("navigating"))
                AppFocus.CAMERA -> Assessed(AttentionState.MILDLY_OCCUPIED, 0.7, Provenance.OBSERVED, listOf("using the camera"))
                AppFocus.STUDY -> Assessed(AttentionState.MILDLY_OCCUPIED, 0.7, Provenance.OBSERVED, listOf("in a study app"))
                else -> Assessed(AttentionState.AVAILABLE, 0.75, Provenance.OBSERVED, listOf("on the phone"))
            }
        }
        if (a.activity.value == Activity.STUDYING || a.sleep.value == SleepState.SLEEP_CANDIDATE) {
            val src = if (a.activity.value == Activity.STUDYING) a.activity else a.sleep
            return Assessed(AttentionState.MILDLY_OCCUPIED, src.confidence, Provenance.INFERRED, listOf(if (a.activity.value == Activity.STUDYING) "studying" else "settling for the night") + src.why.take(1))
        }
        if (i.device.ringer == "silent") {
            return Assessed(AttentionState.MILDLY_OCCUPIED, 0.6, Provenance.OBSERVED, listOf("the phone is on silent"))
        }
        val idleMin = i.lastInteractiveAt?.let { (i.nowMs - it) / 60_000L }
        return Assessed(AttentionState.INTERRUPTIBLE, if (idleMin != null) 0.6 else 0.45, Provenance.INFERRED, listOfNotNull("awake, phone down", idleMin?.let { "last used ${it}m ago" }))
    }
}
