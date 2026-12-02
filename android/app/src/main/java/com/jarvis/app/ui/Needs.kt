package com.jarvis.app.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.InterventionAction
import kotlinx.coroutines.launch

/*
 * What waits on him, worked out once for every surface (2026-11-21, the final design): Home's NEEDS YOU card, the lock
 * screen's notifications and Tasks. Pure logic, no drawing: the screens are in ui/skye.
 */

/**
 * One thing NEEDS YOU shows (the UI brief §4c, roadmap M2): its limits are enforced here, when it is made, never left to
 * whoever wrote the words (a rule, a card, a model). The card shows [title] and [detail]; when either had to be cut,
 * [body] holds all of it and the sheet shows that.
 */
data class NeedsYouItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val body: String? = null,
    val chips: List<String> = emptyList(),
    val actions: List<NeedAction> = emptyList(),
    val priority: Int = 0,
    val expiresAt: Long? = null,
    /** Where it comes from ("SKYE · MONEY") and when ("12:20"), over the sheet's title. */
    val source: String = "",
    val time: String = "",
    /** What Skye suggests, under the body in the sheet. */
    val suggested: List<String> = emptyList(),
) {
    enum class Kind { ALERT, QUESTION, PERSON, SYSTEM, SUGGESTION, COURSEWORK, CLASS_CHECK }

    companion object {
        const val TITLE_MAX = 200
        const val DETAIL_MAX = 400
        const val CHIPS_MAX = 3
        const val ACTIONS_MAX = 4
        const val LABEL_MAX = 10

        /** [s] in at most [max] characters, an ellipsis where it was cut. */
        fun cut(s: String, max: Int): String {
            val t = s.trim()
            return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
        }

        /** An item within its limits: a title or detail too long is cut, and the whole of both goes to the body. */
        fun of(
            id: String,
            kind: Kind,
            title: String,
            detail: String = "",
            body: String? = null,
            chips: List<String> = emptyList(),
            actions: List<NeedAction> = emptyList(),
            priority: Int = 0,
            expiresAt: Long? = null,
            source: String = "",
            time: String = "",
            suggested: List<String> = emptyList(),
        ): NeedsYouItem {
            val shortTitle = cut(title, TITLE_MAX)
            val shortDetail = cut(detail, DETAIL_MAX)
            val clipped = shortTitle != title.trim() || shortDetail != detail.trim()
            val whole = listOfNotNull(title.trim().takeIf { clipped && shortTitle != title.trim() }, detail.trim().takeIf { clipped && it.isNotBlank() }, body?.trim()?.takeIf { it.isNotBlank() })
            return NeedsYouItem(
                id = id,
                kind = kind,
                title = shortTitle,
                detail = shortDetail,
                body = whole.joinToString("\n\n").ifBlank { null },
                chips = chips.filter { it.isNotBlank() }.take(CHIPS_MAX).map { cut(it, 24) },
                actions = actions.take(ACTIONS_MAX).map { it.copy(label = cut(it.label, LABEL_MAX)) },
                priority = priority,
                expiresAt = expiresAt,
                source = source,
                time = time,
                suggested = suggested,
            )
        }
    }
}

/** One answer on an item: [id] is what the screen hands back, [label] at most [NeedsYouItem.LABEL_MAX] characters. */
data class NeedAction(val id: String, val label: String, val primary: Boolean = false)

/**
 * An item ready to show: what it says, what each answer does, and anything the sheet draws beyond the words (a
 * question's options). The action [opens] names opens the sheet instead of answering in place: a question's "Answer"
 * on the card is a way to its options, which the sheet draws in [extra] — there it is not shown again (2026-10-22,
 * Brian: "the card has to be clicked to pop up but answer still does nothing").
 */
class NeedEntry(
    val item: NeedsYouItem,
    val onAction: (String) -> Unit,
    val extra: (@Composable (close: () -> Unit) -> Unit)? = null,
    val opens: String? = null,
    /** A question with more answers than fit as buttons: the card draws its options and sends them here. */
    val question: com.jarvis.app.brain.Questions.Question? = null,
    val onAnswer: ((List<String>) -> Unit)? = null,
    /** Choices the primary action opens on the card itself (v3 H4: PICK ONE), and what a choice says once made. */
    val choices: List<NeedAction> = emptyList(),
    val doneText: (String) -> String = { "" },
    /** The card's title once a choice is made ("Clash solved", "Daily cap on: KSh 210"). */
    val doneTitle: (String) -> String = { "" },
) {
    /** What a tap on [a] does outside the sheet: open it, or answer. */
    fun tap(a: NeedAction, onOpen: () -> Unit) = if (a.id == opens) onOpen() else onAction(a.id)

    /** The answers the sheet pins: all but the one that only opens it. */
    val sheetActions: List<NeedAction> get() = item.actions.filter { it.id != opens }
}


/**
 * Which folds of the home screen are open. The launcher holds one (v8) so a tap
 * on NEEDS YOU on its HOME page lands on the JARVIS page with that fold open.
 */
class HomeFocus {
    var needs by mutableStateOf(false)
    var hunches by mutableStateOf(false)

    /** The row open in the edit sheet; the launcher shows the one sheet for every page (2026-10-09). */
    var editing by mutableStateOf<Row?>(null)
}

/** Everything that waits on him, split the way the home screen shows it ([needs]). */
internal data class Waiting(
    /**
     * A timetable change he must act on soon ([Alert.pressing]): never folded, it is shown
     * open under the ring on both pages, and it is not counted again in NEEDS YOU.
     */
    val pressing: List<Alert>,
    /** Alerts that ask for a decision (a proposal, an adjustment). */
    val decisions: List<Alert>,
    /** Everything else Jarvis noticed — one line, the rest a tap away. */
    val hunches: List<Alert>,
    /** Settings that are off and what the watchdog could not fix, as one list. */
    val systems: List<SystemItem>,
    /** NEEDS YOU · N. */
    val count: Int,
    /** "a decision, a setting". */
    val summary: String,
)

/** Tailscale's Android app: its own switch is the fix for the Dell being out of reach. */
internal const val TAILSCALE_APP = "com.tailscale.ipn"

/** The watchdog's findings that mean the Dell can't be reached. */
internal val DELL_LINK = setOf("health:TAILSCALE", "health:SYNC")

/**
 * Today's share spent (2026-11-24, Brian: 170 of a 1,200 week gone in a day and Skye "just says great"): when what he
 * spent today reaches today's even share of what the period had left this morning, Skye says so on HOME with what is
 * left a day from tomorrow. Triggered by his own spending, never on a timer. Exact sums, no model.
 */
internal fun todaysShare(m: com.jarvis.app.ui.skye.MoneyView?, now: java.time.ZonedDateTime): NeedEntry? {
    m ?: return null
    val left = m.safeToday ?: return null
    if (m.todaySpent <= 0 || m.daysLeft < 2) return null
    val share = (left + m.todaySpent) / m.daysLeft
    // Said once most of today's share is gone (three quarters), so he hears it before it is over, not after.
    if (m.todaySpent * 4 < share * 3) return null
    val fmt = com.jarvis.app.ui.skye.MoneyView.Companion::fmt
    val perDay = left / (m.daysLeft - 1)
    return NeedEntry(
        NeedsYouItem.of(
            "money:share:${now.toLocalDate()}", NeedsYouItem.Kind.ALERT,
            if (m.todaySpent >= share) "Today's share is spent" else "KSh ${fmt(m.todaySpent)} of today's ${fmt(share)} spent",
            "From M-Pesa messages · KSh ${fmt(m.todaySpent)} today, share was ${fmt(share)}",
            // Nothing left is said as nothing left, not "KSh 0 … about 0 a day" (2026-12-01).
            body = if (left <= 0) "The budget is used up until ${m.endsLabel}." else "KSh ${fmt(left)} left for ${m.daysLeft - 1} more day${if (m.daysLeft == 2) "" else "s"} to ${m.endsLabel}: about ${fmt(perDay)} a day from tomorrow.",
            actions = listOf(NeedAction("ok", "OK", primary = true)),
            priority = 2,
            source = "SKYE · MONEY",
        ),
        onAction = {},
    )
}

/**
 * What the engine knows that the redesign stopped showing (2026-11-25 regression report, Brian: "lets do it"): a class
 * called off today, work due today or tomorrow, the Dell asking him to sign in again. One card each on HOME, after
 * anything pressing, each dismissed with × for the session. Words only from what the engine already worked out.
 */
internal fun awareEntries(state: HomeUiState): List<NeedEntry> {
    val out = mutableListOf<NeedEntry>()
    state.cancelledToday.filterNot { it.byHim }.forEach { c ->
        out += NeedEntry(
            NeedsYouItem.of("aware:off:${c.changeId}", NeedsYouItem.Kind.ALERT, "${c.title} is off today", listOf(c.time, c.venue).filter { it.isNotBlank() }.joinToString(" · "), priority = 2, source = "SKYE · FROM YOUR CLASS GROUP"),
            onAction = {},
        )
    }
    state.weekDue.filter { (day, _, _) -> day == "TODAY" || day == java.time.LocalDate.now().plusDays(1).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase() }.take(2).forEach { (day, what, from) ->
        out += NeedEntry(
            NeedsYouItem.of("aware:due:$what", NeedsYouItem.Kind.ALERT, "Due ${if (day == "TODAY") "today" else "tomorrow"}: $what", if (from == "SCHOOL") "Coursework" else "", priority = 1, source = "SKYE · YOUR DAY"),
            onAction = {},
        )
    }
    if (state.needsToken) {
        out += NeedEntry(NeedsYouItem.of("aware:token", NeedsYouItem.Kind.ALERT, "The Dell needs you to sign in again", "Until then the P4 can't read or teach", priority = 1, source = "SKYE · SYSTEM"), onAction = {})
    }
    return out
}

/** The card's kicker word for Skye's advice: what it is about. */
internal fun adviceKind(action: String, id: String = ""): String =
    when {
        // A body notice that is not about his body (2026-12-02, test phone: the morning news and "Rain coming" said BODY).
        id.startsWith("body:news:") -> "NEWS"
        id.startsWith("body:rain") -> "WEATHER"
        id.startsWith("body:phone-long:") -> "PHONE"
        else -> adviceKindOf(action)
    }

private fun adviceKindOf(action: String): String =
    when (action) {
        com.jarvis.app.brain.Intervention.TYPE_BODY -> "BODY"
        com.jarvis.app.brain.Intervention.TYPE_BUDGET -> "MONEY"
        com.jarvis.app.brain.Intervention.TYPE_RAIN -> "WEATHER"
        com.jarvis.app.brain.Intervention.TYPE_WATCH -> "WATCH"
        com.jarvis.app.brain.Intervention.TYPE_SUGGEST -> "FREE TIME"
        else -> "YOUR DAY"
    }

/** NEEDS YOU, worked out once for every surface that shows it: the JARVIS page and the launcher's HOME. */
internal fun needs(state: HomeUiState, systems: List<SystemItem>): Waiting {
    val (pressing, rest) = state.alerts.partition { it.pressing }
    val (decisions, hunches) = rest.partition { alert -> alert.actions.any { it == InterventionAction.ACCEPT || it == InterventionAction.ADJUST } || alert.id.startsWith("doubt:") || alert.id.startsWith("holiday:") }
    val broken = state.health.map { (check, problem) -> SystemItem("health:$check", healthTitle(check), problem.replaceFirstChar { it.uppercase() } + ".", opens = TAILSCALE_APP.takeIf { check == "TAILSCALE" }) }
    val count = systems.size + broken.size + decisions.size + (if (state.newPlace != null) 1 else 0)
    return Waiting(pressing, decisions, hunches, systems + broken, count, needsSummary(decisions.size, systems.size + broken.size, state.newPlace != null))
}

data class SystemItem(val key: String, val title: String, val detail: String, /** An app its Fix opens instead of Settings. */ val opens: String? = null)

/** The SYSTEMS title for something the watchdog raised. */
internal fun healthTitle(check: String): String =
    when (check) {
        "WORKER" -> "Background checks"
        "WATCH_LINK" -> "Watch link"
        "SYNC" -> "The Dell"
        "REMINDER_ALARMS" -> "Reminder alarms"
        "NOTIFICATIONS" -> "Notifications"
        "EXACT_ALARMS" -> "Alarms on time"
        "LOCATION" -> "Location"
        "USAGE_ACCESS" -> "Usage access"
        "HOME" -> "Home screen"
        "STORAGE" -> "Storage"
        "DATABASE" -> "Skye's records"
        "HEALTH_SYNC" -> "Watch health data"
        "UPDATES" -> "Updates"
        "TAILSCALE" -> "Tailscale is off"
        "STEPS" -> "Step counting"
        "BACKGROUND" -> "Running in the background"
        "SELF_CHECK" -> "Skye's self-check"
        else -> check.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

private fun has(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

/** What Jarvis needs and does not have — each one a thing that silently fails without it. */
fun missingSystems(context: Context): List<SystemItem> {
    val out = mutableListOf<SystemItem>()
    val app = context.applicationContext as? JarvisApp
    // A watch is optional (2026-12-01, fresh-phone run: "Watch link" was a setup card on a phone with no watch). Asked only
    // once one has been picked; linking one lives in Settings.
    if (app != null && app.container.watch.configured() && Build.VERSION.SDK_INT >= 31 && !has(context, Manifest.permission.BLUETOOTH_CONNECT)) {
        out += SystemItem("watch", "Watch link", "Bluetooth, so Skye reaches your wrist.")
    }
    if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION) || (Build.VERSION.SDK_INT >= 29 && !has(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION))) {
        out += SystemItem("location", "Location · all the time", "So “leave now” comes from where you actually are.")
    } else if (com.jarvis.app.places.Geofences.refused(context)) {
        // Found on the test phone (2026-12-02): with Google Location Accuracy off, Play refuses every place's fence.
        out += SystemItem("accuracy", "Google Location Accuracy", "Turn it on in Location settings, so Skye sees you arrive in a minute, not fifteen.")
    }
    if (!NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) {
        out += SystemItem("messages", "Read the groups", "Notification access, so class groups are read for you.")
    }
    if (!has(context, Manifest.permission.READ_CALENDAR) || !has(context, Manifest.permission.WRITE_CALENDAR)) {
        out += SystemItem("calendar", "Your calendars", "Read and add: your Google Calendar events count as commitments, and events you tell Skye go into it. On the phone, never sent.")
    }
    // Steps on the phone (2026-10-27: a reinstall dropped the grant and the phone stopped counting, unsaid).
    if (android.os.Build.VERSION.SDK_INT >= 29 && !has(context, Manifest.permission.ACTIVITY_RECOGNITION)) {
        out += SystemItem("steps", "Count your steps", "Physical activity, so the phone counts steps when the watch is off.")
    }
    // The Dell stopped taking this phone's token (2026-10-07): the queue waits, nothing is dropped.
    if (app?.container?.outbox?.signInRefusedAt != null) {
        out += SystemItem("signin", "Sign in to the Dell again", "Skye can't reach the Dell with this token — your tasks and reminders are kept until you paste a new one in Settings.")
    }
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
        out += SystemItem("battery", "Run unrestricted", "Or the phone delays reminders to save battery.")
    }
    return out
}

/** "a class change, a place" — what is waiting, in the fewest words. */
internal fun needsSummary(decisions: Int, systems: Int, place: Boolean): String =
    listOfNotNull(
        when (decisions) {
            0 -> null
            1 -> "a decision"
            else -> "$decisions decisions"
        },
        "a place".takeIf { place },
        when (systems) {
            0 -> null
            1 -> "a setting"
            else -> "$systems settings"
        },
    ).joinToString(", ")

/** Setup items HOME grants on the spot (Android's own permission prompt) instead of sending him to settings. */
internal val FIXED_HERE = setOf("calendar", "steps", "messages", "battery", "location")

/** A critical recommendation from TASKS, MONEY or BODY (spec §8): its action, or snooze / not useful. */
internal fun recEntries(
    state: HomeUiState,
    onRecAct: (com.jarvis.app.brain.Recommendation, InterventionAction) -> Unit,
    onRecHide: (com.jarvis.app.brain.Recommendation, Boolean) -> Unit,
): List<com.jarvis.app.ui.NeedEntry> =
    // An intervention already on HOME as an alert is not said twice.
    state.recs?.home.orEmpty().filter { r -> state.alerts.none { it.id == r.interventionId } }.map { r ->
        val answers = r.actions.map { com.jarvis.app.ui.NeedAction(it.name, it.label, primary = it == r.actions.last()) } + com.jarvis.app.ui.NeedAction("snooze", "Snooze") + com.jarvis.app.ui.NeedAction("not", "Not useful")
        com.jarvis.app.ui.NeedEntry(
            com.jarvis.app.ui.NeedsYouItem.of(r.id, com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, r.title, r.why, body = r.evidence.joinToString(" · "), actions = answers, priority = 3, source = "SKYE · ${r.scope.name}"),
            onAction = { id ->
                when (id) {
                    "snooze" -> onRecHide(r, false)
                    "not" -> onRecHide(r, true)
                    else -> runCatching { InterventionAction.valueOf(id) }.getOrNull()?.let { onRecAct(r, it) }
                }
            },
        )
    }

/**
 * Two things in his next three days that cannot both happen (2026-11-12, [com.jarvis.app.brain.Collisions]): one card,
 * never a push. "Noted" keeps it quiet until the day itself changes.
 */
internal fun collisionEntry(state: HomeUiState, noted: Set<String>, onNoted: (String) -> Unit, context: android.content.Context? = null, onUnnoted: (String) -> Unit = {}): List<com.jarvis.app.ui.NeedEntry> {
    val c = state.collision?.takeIf { it.id !in noted } ?: return emptyList()
    // Two events at once: pick one here (v3 H4). The other occurrence leaves his day ([com.jarvis.app.brain.EventDrops]:
    // calendar events only, by key, never deleted from his calendar), and Undo puts it back.
    if (c.aTitle.isNotBlank() && c.bTitle.isNotBlank() && context != null) {
        return listOf(
            com.jarvis.app.ui.NeedEntry(
                com.jarvis.app.ui.NeedsYouItem.of(c.id, com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, c.title, (if (ClashDrop.droppable(c.aKey) && c.aKey.startsWith("calendar:") && c.bKey.startsWith("calendar:")) "From your calendar · " else "") + "2 events at ${c.at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}", body = c.detail, actions = listOf(com.jarvis.app.ui.NeedAction("pick", "PICK ONE", primary = true)), priority = 3, source = "SKYE"),
                onAction = { id ->
                    when (id) {
                        "a" -> ClashDrop.drop(context, c.bKey)
                        "b" -> ClashDrop.drop(context, c.aKey)
                        "undo:a" -> ClashDrop.undo(context, c.bKey)
                        "undo:b" -> ClashDrop.undo(context, c.aKey)
                        "next" -> onNoted(c.id)
                    }
                },
                choices = listOf(com.jarvis.app.ui.NeedAction("a", "Go to “${c.aTitle}”"), com.jarvis.app.ui.NeedAction("b", "Go to “${c.bTitle}”")),
                // Says what really happened (2026-12-01: it said "declined the other" when nothing could be dropped).
                doneText = { id ->
                    val (kept, other, otherKey) = if (id == "a") Triple(c.aTitle, c.bTitle, c.bKey) else Triple(c.bTitle, c.aTitle, c.aKey)
                    if (ClashDrop.droppable(otherKey)) "Kept “$kept”. “$other” is off your day."
                    else "Kept “$kept”. “$other” is a class, so it stays on your timetable."
                },
                doneTitle = { "Clash solved" },
            ),
        )
    }
    return listOf(
        com.jarvis.app.ui.NeedEntry(
            com.jarvis.app.ui.NeedsYouItem.of(c.id, com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, c.title, c.detail, body = c.detail, actions = listOf(com.jarvis.app.ui.NeedAction("noted", "Noted", primary = true)), priority = 2, source = "SKYE · AHEAD"),
            onAction = { onNoted(c.id) },
        ),
    )
}

/** Every item NEEDS YOU holds, each made into a [com.jarvis.app.ui.NeedsYouItem] with what its answers do. */
internal fun needEntries(
    state: HomeUiState,
    waiting: com.jarvis.app.ui.Waiting,
    context: android.content.Context,
    onAlert: (Alert, InterventionAction) -> Unit,
    onDismissAlert: (Alert) -> Unit,
    onTake: (com.jarvis.app.ui.Row) -> Unit,
    onSkip: (com.jarvis.app.ui.Row) -> Unit,
    onAnswerQuestion: (String, List<String>) -> Unit,
    onLaterQuestion: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onJarvis: (Boolean) -> Unit,
    onOpenPerson: (com.jarvis.app.ui.Person) -> Unit,
    onPersonDone: (com.jarvis.app.ui.Person) -> Unit,
    onKeepTask: (com.jarvis.app.ui.Row) -> Unit,
    onNotTask: (com.jarvis.app.ui.Row) -> Unit,
    onFix: (com.jarvis.app.ui.SystemItem) -> Unit,
): List<com.jarvis.app.ui.NeedEntry> {
    val items = com.jarvis.app.ui.NeedsYouItem
    val out = mutableListOf<com.jarvis.app.ui.NeedEntry>()
    // Hunches too (2026-11-24, "everything converges at the home screen"): Skye's body, money and day advice that needs
    // no decision is a card on HOME, after anything pressing or waiting on him (priority 1, one card at a time).
    (waiting.pressing + waiting.decisions + waiting.hunches).forEach { a ->
        // The main answer second, so the card's two buttons always hold it (on the right, filled); dismiss last.
        val main = a.actions.firstOrNull { it != InterventionAction.DISMISS }
        val others = a.actions.filter { it != InterventionAction.DISMISS && it != main }.map { com.jarvis.app.ui.NeedAction(it.name, it.label) }
        val dismiss = if (InterventionAction.DISMISS in a.actions) listOf(com.jarvis.app.ui.NeedAction("OK", "Dismiss")) else emptyList()
        val answers = if (main == null) listOf(com.jarvis.app.ui.NeedAction("OK", "OK", primary = true)) else listOfNotNull(others.firstOrNull(), com.jarvis.app.ui.NeedAction(main.name, main.label, primary = true)) + others.drop(1) + dismiss
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("alert:${a.id}", com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, a.title, a.detail, body = a.why.takeIf { it.isNotEmpty() }?.let { "Why: " + it.joinToString("; ") }, actions = answers, priority = if (a.pressing) 3 else if (a in waiting.hunches) 1 else 2, source = if (a.warn || a.pressing) "SKYE · NOW" else "SKYE · " + adviceKind(a.action, a.id)),
                onAction = { id -> if (id == "OK") onDismissAlert(a) else runCatching { InterventionAction.valueOf(id) }.getOrNull()?.let { onAlert(a, it) } },
            )
    }
    // Tasks Skye read off a message, until he keeps them (2026-10-28, Brian: "stuff that REALLY need my input should be
    // displayed on the screen and not somewhere hidden" — "See Peggy" sat at the bottom of TODAY's To do).
    state.today.filter { it.taskId != null && it.origin != null && (it.taskId ?: it.id) !in state.keptTasks }.forEach { r ->
        val who = r.origin.orEmpty().substringBefore('\n')
        val due = listOf(r.time, r.pill).filter { it.isNotBlank() }.joinToString(" · ")
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("task:${r.taskId}", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, r.title, listOf(due, who).filter { it.isNotBlank() }.joinToString(" · "), body = r.origin, actions = listOf(com.jarvis.app.ui.NeedAction("not", "Not a task"), com.jarvis.app.ui.NeedAction("keep", "Keep", primary = true)), priority = 2, source = "FROM A MESSAGE"),
                onAction = { id -> if (id == "keep") onKeepTask(r) else onNotTask(r) },
            )
    }
    // An hour somewhere none of his places is (2026-10-29): one question, the map's name as the answer to save.
    if (state.askWhere) {
        val here = state.hereLabel
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("where", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, if (here.isNotBlank()) "Are you at $here?" else "Where are you?", "You've been here over an hour. Saved once, Skye knows it next time.", actions = listOfNotNull(com.jarvis.app.ui.NeedAction("later", "Not now"), com.jarvis.app.ui.NeedAction("notsure", "Not sure"), com.jarvis.app.ui.NeedAction("save", "Yes, save it", primary = true).takeIf { here.isNotBlank() }), priority = 2, source = "SKYE ASKS"),
                onAction = { id -> onFix(com.jarvis.app.ui.SystemItem(if (id == "save") "where:save" else "where:later", "", "")) },
            )
    }
    state.question?.let { q ->
        val few = !q.id.startsWith("film.") && q.kind == com.jarvis.app.brain.Questions.Kind.ONE && q.options.size <= 3 && q.options.all { it.length <= items.LABEL_MAX }
        val actions = if (few) q.options.map { com.jarvis.app.ui.NeedAction("opt:$it", it) } + com.jarvis.app.ui.NeedAction("later", "Later") else listOf(com.jarvis.app.ui.NeedAction("later", "Later"), com.jarvis.app.ui.NeedAction("answer", "Answer", primary = true))
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("q:${q.id}", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, q.ask, q.why, actions = actions, priority = 2, source = "SKYE ASKS"),
                onAction = { id ->
                    when {
                        id == "later" -> onLaterQuestion(q.id)
                        id.startsWith("opt:") -> onAnswerQuestion(q.id, listOf(id.removePrefix("opt:")))
                    }
                },
                question = q.takeIf { !few },
                onAnswer = { values -> onAnswerQuestion(q.id, values) },
                opens = "answer",
            )
    }
    state.waiting.forEach { p ->
        val what = p.reading.ifBlank { p.quotes.lastOrNull().orEmpty() }
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("person:${p.key}", com.jarvis.app.ui.NeedsYouItem.Kind.PERSON, "${p.name}${if (p.count > 1) " · ${p.count}" else ""}", what, body = p.quotes.takeIf { it.isNotEmpty() }?.joinToString("\n\n") { "“$it”" }, actions = listOf(com.jarvis.app.ui.NeedAction("done", "Done"), com.jarvis.app.ui.NeedAction("open", "Open", primary = true)), priority = 1, source = "WAITING", time = p.last),
                onAction = { id -> if (id == "open") onOpenPerson(p) else onPersonDone(p) },
            )
    }
    waiting.systems.forEach { item ->
        val opens = item.opens?.let { pkg -> context.packageManager.getLaunchIntentForPackage(pkg) }
        out +=
            com.jarvis.app.ui.NeedEntry(
                // The Dell out of reach goes first (2026-12-01: Tailscale was off from Sat to Mon night, 4,379 writes queued,
                // and the card sat eighth behind a clash; everything the P4 does stops until it is back).
                items.of("sys:${item.key}", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, item.title, item.detail, actions = listOf(com.jarvis.app.ui.NeedAction("fix", if (opens != null) "Open" else "Fix", primary = true)), priority = if (item.key in DELL_LINK) 3 else 0, source = if (item.key in DELL_LINK) "SKYE · THE DELL" else "SKYE · SETUP"),
                // A watchdog finding is healed here, not sent to settings (2026-10-29): the Dell's link is diagnosed on the spot.
                onAction = { if (item.key.startsWith("health:") || item.key in FIXED_HERE) onFix(item) else if (opens != null) runCatching { context.startActivity(opens) } else onOpenSettings() },
            )
    }
    state.suggestions.firstOrNull()?.let { s ->
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("suggest:${s.id}", com.jarvis.app.ui.NeedsYouItem.Kind.SUGGESTION, "${s.time}  ${s.title}".trim(), s.meta, actions = listOf(com.jarvis.app.ui.NeedAction("skip", "Not today"), com.jarvis.app.ui.NeedAction("take", "Take", primary = true)), source = listOf("SUGGESTED", state.freeLine).filter { it.isNotBlank() }.joinToString(" · ")),
                onAction = { id -> if (id == "take") onTake(s) else onSkip(s) },
            )
    }
    // Not in NEEDS YOU (2026-11-13, Brian: "What does this open even do?"): open coursework is a status, it asks him
    // nothing, and its one button only opened another page. It stays on the TASKS page, where it can be acted on.
    return out
}

/** The edit sheet's actions, on the one view model. */
fun editActions(vm: HomeViewModel): EditActions =
    EditActions(
        saveReminder = { row, title, date, time -> vm.editReminder(row, title, date, time) },
        deleteReminder = { vm.removeReminder(it) },
        moveBlock = { row, time -> vm.moveBlock(row, time) },
        notToday = { vm.blockNotToday(it) },
        done = { vm.completeTask(it.taskId ?: it.id) },
        notDoing = { row, reason -> vm.skipTask(row.taskId ?: row.id, reason) },
        remindAt = { row, time -> vm.remindTask(row, time) },
        deleteTask = { vm.deleteTask(it) },
        notATask = { vm.notATask(it) },
        fromMessage = { vm.fromMessage(it) },
        checklist = { vm.checklist(it) },
        tickItem = { row, i -> vm.tickItem(row, i) },
        addItem = { row, text -> vm.addItem(row, text) },
        saveTask = { row, title, date, time, notes -> vm.editTask(row, title, date, time, notes) },
        taskDue = { vm.taskDue(it) },
        taskNotes = { vm.taskNotes(it) },
        taskWhere = { vm.taskWhere(it) },
        setTaskWhere = { r, w -> vm.setTaskWhere(r, w) },
    )

/** The kinds he can say a line really was, in his words (roadmap M1; the keys are [com.jarvis.app.ai.LabelBook.KINDS]). */
internal val KIND_WORDS =
    linkedMapOf(
        "task" to "A task for me",
        "ask" to "A question to me",
        "event" to "An event",
        "move" to "Class moved",
        "cancel" to "Class off",
        "venue" to "Room change",
        "confirm" to "Class is on",
        "fyi" to "Just news",
        "noise" to "Noise",
    )

/**
 * The money heads-up (v3 T5, board Main card 2): when the period's money runs out before it ends at this pace. CAP AT
 * n/DAY sets his daily cap (n = his daily target) and Skye warns when today passes it; Undo takes the cap off. Exact
 * code: the run-out day comes from [com.jarvis.app.ui.skye.MoneyView.of].
 */
internal fun moneyHeadsUp(money: com.jarvis.app.ui.skye.MoneyView?, now: java.time.ZonedDateTime, context: android.content.Context, onChanged: () -> Unit): List<NeedEntry> {
    // The coach speaks when it knows his usual day (2026-12-01): broke ahead, or a big day and what it does to the next.
    money?.coach?.takeIf { it.usualDaily != null }?.let { c -> return listOfNotNull(coachCard(c, now)) }
    // Running out before the period ends is the bigger news; today's share only when it is not.
    val m = money?.takeIf { it.runsOut.isNotBlank() } ?: return listOfNotNull(todaysShare(money, now))
    val plan = com.jarvis.app.sensors.MoneyPlan.load(context)
    // The cap is what keeps the period on course: today's safe amount (the board's 210), never above his target.
    val cap = m.target.coerceAtLeast(0)
    val fmt = com.jarvis.app.ui.skye.MoneyView.Companion::fmt
    val day = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
    return listOf(
        NeedEntry(
            NeedsYouItem.of(
                "money:runout:${now.toLocalDate()}", NeedsYouItem.Kind.ALERT,
                if (plan.dailyCap != null) "Daily cap on: KSh ${fmt(plan.dailyCap)}" else "At this pace, money runs out ${m.runsOut}",
                "From M-Pesa messages · ${fmt(m.monthSpent)} of ${fmt(m.monthBudget)} spent by $day",
                body = "You have ${fmt((m.monthBudget - m.monthSpent).coerceAtLeast(0))} left. At your usual pace ${m.runsOut} would run out.",
                actions = if (plan.dailyCap != null) emptyList() else listOf(NeedAction("cap", "CAP AT ${fmt(cap)}/DAY", primary = true)),
                priority = 2,
                source = "SKYE · MONEY HEADS-UP",
            ),
            onAction = { id ->
                val p = com.jarvis.app.sensors.MoneyPlan.load(context)
                when (id) {
                    "cap" -> com.jarvis.app.sensors.MoneyPlan.save(context, p.copy(dailyCap = cap))
                    "undo:cap" -> com.jarvis.app.sensors.MoneyPlan.save(context, p.copy(dailyCap = null))
                }
                onChanged()
            },
            doneText = { "Skye warns you when today passes ${fmt(cap)}." },
            doneTitle = { "Daily cap on: KSh ${fmt(cap)}" },
        ),
    )
}


/**
 * Money came in: how much of it to save (Brian, 2026-12-01: "it asks for the amount you want to save and even looks for the
 * amount you should save based on the amount you [get]"). Asked once per arrival his money period was learned from, with
 * the 50/30/20 rule's 20 % and a gentler 10 %; his answer is held back from that period's safe-to-spend, Undo clears it.
 */
internal fun saveAsk(money: com.jarvis.app.ui.skye.MoneyView?, context: android.content.Context, onChanged: () -> Unit): List<NeedEntry> {
    val m = money ?: return emptyList()
    val start = m.periodStart ?: return emptyList()
    if (m.cameIn <= 0 || m.savedChoice != null) return emptyList()
    val fmt = com.jarvis.app.ui.skye.MoneyView.Companion::fmt
    // Skye's figure from his finances when it has one (what came in less his usual days), else the 50/30/20 rule's 20 %.
    val twenty = m.coach?.saveTarget?.takeIf { it > 0 } ?: com.jarvis.app.sensors.MoneySavings.suggest(m.cameIn)
    val ten = com.jarvis.app.sensors.MoneySavings.suggest(m.cameIn, com.jarvis.app.sensors.MoneySavings.GENTLE)
    return listOf(
        NeedEntry(
            NeedsYouItem.of(
                "money:save:$start", NeedsYouItem.Kind.QUESTION,
                "KSh ${fmt(m.cameIn)} came in. Save KSh ${fmt(twenty)}?",
                if (m.coach?.saveTarget?.let { it > 0 } == true) "What's left after your usual days until the next money" else "20 % (the 50/30/20 rule)",
                actions = listOf(NeedAction("pick", "CHOOSE", primary = true)),
                priority = 2,
                source = "SKYE · MONEY",
            ),
            onAction = { id ->
                when {
                    id.startsWith("undo:") -> com.jarvis.app.sensors.MoneySavings.answer(context, start, null)
                    id == "s20" -> com.jarvis.app.sensors.MoneySavings.answer(context, start, twenty)
                    id == "s10" -> com.jarvis.app.sensors.MoneySavings.answer(context, start, ten)
                    id == "none" -> com.jarvis.app.sensors.MoneySavings.answer(context, start, 0)
                }
                if (id != "next") onChanged()
            },
            choices = listOf(NeedAction("s20", "Save KSh ${fmt(twenty)}"), NeedAction("s10", "Save KSh ${fmt(ten)} (10 %)"), NeedAction("none", "Not this time")),
            doneText = { id -> if (id == "none") "Nothing held back this time." else "KSh ${fmt(if (id == "s20") twenty else ten)} is held back from safe to spend until the next money comes in." },
            doneTitle = { id -> if (id == "none") "Not saving this time" else "Saving KSh ${fmt(if (id == "s20") twenty else ten)}" },
        ),
    )
}

/**
 * Taking the other event of a clash off his day (2026-12-01). A calendar event is dropped by its key (his calendar is never
 * touched); an event read from a chat ("event:<change id>") is declined at its source, the accepted change, so the plan,
 * the rings and every tab lose it together, and Undo accepts it again. A timetable class is never dropped this way.
 */
internal object ClashDrop {
    fun droppable(key: String): Boolean = key.startsWith("calendar:") || key.startsWith("event:")

    private fun changeId(key: String): Long? = key.removePrefix("event:").toLongOrNull()

    fun drop(context: android.content.Context, key: String) = set(context, key, dropped = true)

    fun undo(context: android.content.Context, key: String) = set(context, key, dropped = false)

    private fun set(context: android.content.Context, key: String, dropped: Boolean) {
        if (!droppable(key)) return
        if (dropped) com.jarvis.app.brain.EventDrops.drop(context, key) else com.jarvis.app.brain.EventDrops.undo(context, key)
        val id = changeId(key) ?: return
        val app = context.applicationContext as? com.jarvis.app.JarvisApp ?: return
        app.container.scope.launch {
            runCatching {
                val status = if (dropped) com.jarvis.app.data.local.ScheduleChangeRow.IGNORED else com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED
                app.container.database.scheduleChangeDao().decide(id, status, System.currentTimeMillis())
                com.jarvis.app.brain.EventLog.record(app.container.database, com.jarvis.app.brain.EventType.EVENT_DROPPED, key, mapOf("via" to if (dropped) "clash" else "clash undo"))
            }
        }
    }
}


/** HOME's money card from [com.jarvis.app.sensors.MoneyCoach]: broke ahead first, then a big day; nothing on a normal day. */
internal fun coachCard(c: com.jarvis.app.sensors.MoneyCoach.Read, now: java.time.ZonedDateTime): NeedEntry? {
    val fmt = com.jarvis.app.ui.skye.MoneyView.Companion::fmt
    val day = java.time.format.DateTimeFormatter.ofPattern("EEE d", java.util.Locale.ENGLISH)
    val usual = c.usualDaily ?: return null
    val item =
        when {
            c.status == com.jarvis.app.sensors.MoneyCoach.Status.BROKE ->
                NeedsYouItem.of(
                    "money:broke:${now.toLocalDate()}", NeedsYouItem.Kind.ALERT,
                    c.runsOut?.takeIf { it.isAfter(now.toLocalDate()) }?.let { "Prepare to be broke by ${it.format(day)}" } ?: "Less than a day of money left",
                    "KSh ${fmt(c.balance ?: 0)} left, your usual day is KSh ${fmt(usual)}" + (c.nextMoney?.let { "; next money about ${it.format(day)}" } ?: "") + ".",
                    priority = 3, source = "SKYE · MONEY",
                )
            c.bigDay ->
                NeedsYouItem.of(
                    "money:big:${now.toLocalDate()}", NeedsYouItem.Kind.ALERT,
                    "Big day: KSh ${fmt(c.spentToday)}",
                    "Your usual day is KSh ${fmt(usual)}. From tomorrow: KSh ${fmt(c.perDayAfter)} a day" + (c.nextMoney?.let { " until ${it.format(day)}" } ?: "") + ".",
                    priority = 2, source = "SKYE · MONEY",
                )
            else -> return null
        }
    return NeedEntry(item, onAction = {})
}
