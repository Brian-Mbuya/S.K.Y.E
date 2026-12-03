package com.jarvis.app.capture

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.brain.ScheduleEngine
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.notifications.ReminderSyncWorker
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class CaptureUiState(
    val text: String = "",
    val parse: Capture? = null,
    /** "Deadline saved" — shown briefly, then cleared. */
    val saved: String? = null,
    /** What he asked the on-phone brain, while it thinks and after it answers. */
    val asked: String? = null,
    /** The brain is working on [asked]. */
    val thinking: Boolean = false,
    /** The brain's answer, kept on screen until he closes it or asks again. */
    val answer: String? = null,
    /** An act the brain proposed, waiting for his yes: the executor's token, never the model's. */
    val confirmToken: String? = null,
    /** What takes back a fact he just told Skye ([LifeFacts]); its button sits where the Yes does. */
    val undo: (suspend () -> Unit)? = null,
)

/**
 * One text field above every tab (ambient pivot, phase 2).
 *
 * Parses locally as the user types, commits through the outbox so it works
 * with the Dell unreachable, and drains the outbox at once so it lands now
 * when the Dell is up. A deadline needs a unit and a date; without either it
 * saves as a task rather than refusing — the line is never lost.
 */
class CaptureViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(CaptureUiState())

    /** How long a confirmation line stays above the bar. */
    private val SAVED_SHOWN_MS = 6_000L
    val state: StateFlow<CaptureUiState> = _state
    private var units: Map<String, String> = emptyMap() // code -> course id
    private val zone: ZoneId = ZoneId.systemDefault()

    init {
        // "Noted — you're at the gym" and every other confirmation goes after a few seconds (2026-10-29, Brian: "that
        // notification never goes away"); a newer line restarts the wait, typing clears it at once.
        viewModelScope.launch {
            _state.map { it.saved }.distinctUntilChanged().collectLatest { said ->
                if (said == null) return@collectLatest
                kotlinx.coroutines.delay(SAVED_SHOWN_MS)
                if (_state.value.saved == said) _state.value = _state.value.copy(saved = null)
            }
        }
        viewModelScope.launch {
            units =
                runCatching { container.database.academicDao().courses() }
                    .getOrDefault(emptyList())
                    .associate { it.code.uppercase(Locale.ROOT) to it.id }
            reparse()
        }
    }

    private var parsing: kotlinx.coroutines.Job? = null

    /** Which day his "tomorrow" means right now: still up after midnight, the same awake stretch (2026-10-19). */
    private fun dayRef() = com.jarvis.app.brain.DayReference.now(container.appContext, zone)

    fun onTextChange(value: String) {
        // The model is not woken by a letter (2026-10-27, device audit D3: loading 2.6 GB while he typed made
        // 95% of the bar's frames late). It loads when he taps the bar, before he types ([warm]), and on Enter if it has to.
        typed = value
        _state.value = _state.value.copy(text = value, saved = null)
        // Read once he pauses, off the main thread (2026-10-12): a parse per keystroke on the main
        // thread made the field drop letters while he typed.
        parsing?.cancel()
        parsing =
            viewModelScope.launch {
                kotlinx.coroutines.delay(90)
                reparse()
            }
    }

    private suspend fun reparse() {
        val text = _state.value.text
        val parsed = withContext(Dispatchers.Default) { com.jarvis.app.brain.DayReference.parse(text, dayRef(), units.keys) }
        if (_state.value.text == text) _state.value = _state.value.copy(parse = parsed)
    }

    /** What he has typed and not sent: a result landing while he types a second line must not take it from the field. */
    private var typed = ""

    private val lines = kotlinx.coroutines.sync.Mutex()

    /** The saved line under the field has been shown. */
    fun savedShown() {
        _state.value = _state.value.copy(saved = null)
    }

    /** He tapped the bar: load the model before he sends a line, so the first line after an unload does not wait for the load. */
    fun warm() {
        // The bar's own small model trains in ~0.2 s; done as he taps, so his first line never waits on it.
        viewModelScope.launch(Dispatchers.Default) { com.jarvis.app.ai.BarHead.warm(container.appContext) }
        if (!container.brainModel.present) return
        viewModelScope.launch(Dispatchers.Default) { runCatching { container.brainModel.use { } } }
    }

    /** One line is one save, however many times Enter arrives (2026-10-09: six copies in 0.3 s). */
    private var committing: String? = null

    fun commit(context: Context) {
        val text = _state.value.text.trim()
        if (text.isEmpty() || committing == text) return
        committing = text
        // The reading of exactly these words, never a stale one from a keystroke ago.
        val ref = dayRef()
        val capture = com.jarvis.app.brain.DayReference.parse(text, ref, units.keys)
        // The line is his the moment he sends it (2026-11-04): the field empties at once and the model reads behind him, however
        // long it takes. The result lands in the card with what was saved; a second line waits its turn.
        parsing?.cancel()
        typed = ""
        _state.value = _state.value.copy(text = "", parse = null)
        viewModelScope.launch {
            try {
                lines.withLock { commitLine(context, text, capture) }
            } finally {
                // The same words again, a moment later, are a new line he means; the repeat Enter is not.
                kotlinx.coroutines.delay(1_500)
                if (committing == text) committing = null
            }
        }
    }

    /** Days the model read as "I won't attend class" and he has not said yes to yet (2026-10-20). */
    private var pendingSkip: ClosedRange<java.time.LocalDate>? = null

    /** "today", "tomorrow", "on Fri 30 Oct", or "until Sun 1 Nov" for a run of days. */
    private fun spanLabel(from: java.time.LocalDate, to: java.time.LocalDate, today: java.time.LocalDate): String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        return when {
            from != to -> "until " + to.format(fmt)
            to == today -> "today"
            to == today.plusDays(1) -> "tomorrow"
            else -> "on " + to.format(fmt)
        }
    }

    /**
     * "Gym at 5", "gym tomorrow", "move gym to 17:00": the gym session itself on that day at that time, with its workout and
     * its ring, never a reminder called "gym" (2026-12-02, Brian: "i still can't move gym or say i want gym tomorrow or at 5
     * without it being just a reminder"). Null when the line is not about the gym or names no day or time.
     */
    private suspend fun gymAt(text: String, context: Context): String? {
        if (!GYM_LINE.containsMatchIn(text)) return null
        val now = ZonedDateTime.now(zone)
        val today = now.toLocalDate()
        val parsed = CaptureParser.parse(text, today) ?: return null
        if (parsed.date == null && parsed.time == null) return null
        val routine = container.sensors.routine.first()
        var time = parsed.time ?: routine.gymStart ?: LocalTime.of(17, 0)
        // "at 5" with no am/pm is the evening: nobody trains at 5 in the morning by default.
        if (time.hour in 1..6 && !Regex("""(?i)\b(am|a\.m\.|asubuhi|morning)\b""").containsMatchIn(text)) time = time.plusHours(12)
        var day = parsed.date ?: today
        if (parsed.date == null && !day.atTime(time).atZone(zone).isAfter(now)) day = day.plusDays(1)
        val start = day.atTime(time).atZone(zone)
        val minutes = com.jarvis.app.brain.DayTick.gymMinutes(container, now.toInstant().toEpochMilli(), routine.gymMinutes)
        val slots = runCatching { container.database.academicDao().slots() }.getOrDefault(emptyList())
        val planned = runCatching { com.jarvis.app.sensors.RoutinePlanner.day(routine, slots, day, zone, today = today) }.getOrDefault(emptyList()).any { it.key == "gym" }
        if (planned) {
            // A gym day of his plan: its block moves, with its workout.
            com.jarvis.app.brain.PlanMoves.move(context.applicationContext, day, "gym", time)
            com.jarvis.app.brain.HandMoved.mark(context.applicationContext, day, "gym")
        } else {
            // Any other day: the gym taken onto that day, as a taken offer is (Body carries the next workout), its old ring down.
            val app = context.applicationContext
            val old = com.jarvis.app.brain.DayOptimizer.picks(app, day).filter { it.kind == "gym" }
            val rows = runCatching { container.database.reminderDao().all() }.getOrDefault(emptyList())
            // One gym a day: the one there (a club session, an offer he took) is replaced, its ring with it.
            for (p in old) {
                rows.filter { com.jarvis.app.brain.DayOptimizer.pickFor(listOf(p), it) != null }.forEach { LocalReminders.remove(container, app, it) }
                com.jarvis.app.brain.DayOptimizer.untake(app, day, p.id)
            }
            com.jarvis.app.brain.DayOptimizer.take(app, com.jarvis.app.brain.DayOptimizer.Suggestion("gym:You:$day", "gym", "Gym", "GYM", start, start.plusMinutes(minutes), "you asked for it", 1.0))
            if (start.isAfter(now.plusMinutes(5))) LocalReminders.add(container, app, "Gym · gym", start)
            com.jarvis.app.brain.HandMoved.mark(app, day, "pick:gym:gym")
        }
        com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.RHYTHM_ADJUST, "gym:$day", mapOf("to" to time.toString(), "via" to "bar"), outcome = "moved")
        com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
        return "Gym " + whenLabel(start, now) + "."
    }

    private suspend fun commitLine(context: Context, text: String, capture: com.jarvis.app.capture.Capture?) {
        // His yes to "Skip your classes until …?": each class gets his Skip, as from its card.
        pendingSkip?.let { days ->
            pendingSkip = null
            if (Regex("""^\s*(yes|yeah|yep|ok|okay|sure|skip them|do it|ndio)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                val said = withContext(Dispatchers.IO) { runCatching { edit(Edits.Edit.SkipClasses(days.start, days.endInclusive), context) }.getOrElse { "Couldn't do that (${it.javaClass.simpleName})." } }
                _state.value = CaptureUiState(text = typed, saved = said)
                return
            }
        }
        // "/" opens the command list; a line with no word in it is never a task (2026-10-12: "/" was saved as one).
        if (text.none { it.isLetterOrDigit() }) {
            _state.value = CaptureUiState(text = typed)
            return
        }
        // The gym at a day or time he names is the gym session, moved or taken, never a reminder named gym (2026-12-02).
        withContext(Dispatchers.IO) { runCatching { gymAt(text, context) }.getOrNull() }?.let { said ->
            _state.value = CaptureUiState(text = typed, saved = said)
            return
        }
        // A social line — thanks, how are you, I'm tired, good night — answered at once in J.A.R.V.I.S.'s manner, from his own
        // day (2026-10-22, the JARVIS bench: "thanks" had been saved as a note, "I'm tired" as a statement).
        com.jarvis.app.ai.Manner.kind(text)?.let { k ->
            val said =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val ctx = container.context.build(ZonedDateTime.now(zone))
                        com.jarvis.app.ai.Manner.reply(k, ctx, com.jarvis.app.ai.Manner.nextLine(ctx, com.jarvis.app.watch.WatchLine.whatsNext(ctx)))
                    }.getOrElse { "At your service, sir." }
                }
            _state.value = CaptureUiState(text = typed, asked = text, answer = said)
            return
        }
        // What he means, read before anything is saved (2026-10-11, Bar): a greeting, a look-up for
        // Jarvis, where he is, a repeat, his alarm clock — never a task called "hello".
        val ref = dayRef()
        // "No classes tomorrow", "skip my classes this week": his word, done at once with no model (2026-10-28: Gemma gave
        // no label in time and the line was saved as a task). Each class gets his Skip, so it is crossed off with Undo.
        if (com.jarvis.app.brain.NotGoing.plainly(text)) {
            val days = com.jarvis.app.brain.NotGoing.days(text, com.jarvis.app.brain.DayReference.baseFor(text, ref))
            val said = withContext(Dispatchers.IO) { runCatching { edit(Edits.Edit.SkipClasses(days.start, days.endInclusive), context) }.getOrElse { "Couldn't do that (${it.javaClass.simpleName})." } }
            _state.value = CaptureUiState(text = typed, saved = said)
            return
        }
        Bar.read(text, com.jarvis.app.brain.DayReference.baseFor(text, ref))?.let { intent ->
            when (intent) {
                is Bar.Intent.Hello -> ask(text)
                is Bar.Intent.Lookup -> ask("tell me about ${intent.query}", shown = text)
                else -> {
                    val said = withContext(Dispatchers.IO) { runCatching { bar(intent, context) }.getOrElse { "Couldn't do that (${it.javaClass.simpleName})." } }
                    // "My alarms" is a question: its answer stays to be read, not a 1.6 s confirmation (2026-10-12, seen on the emulator).
                    _state.value = if (intent == Bar.Intent.Alarms) CaptureUiState(text = typed, asked = text, answer = said) else CaptureUiState(text = typed, saved = said)
                }
            }
            return
        }
        // A command ("open whatsapp", "timer 20", "what's next") is done, not saved —
        // through the seam: the rules, then the executor, no model.
        val rules =
            withContext(Dispatchers.IO) { runCatching { container.reasoning.turn(text) }.getOrNull()?.result }
        if (rules != null && rules.status == com.jarvis.app.reasoning.ToolResult.Status.NEEDS_CONFIRMATION) {
            // Asked back before it is done (a reply he dictated): the same yes as the brain's proposals.
            _state.value = CaptureUiState(text = typed, asked = text, answer = rules.message, confirmToken = rules.token)
            return
        }
        if (rules != null && rules.status != com.jarvis.app.reasoning.ToolResult.Status.NOT_A_TOOL) {
            // A question the commands answer ("what's next") stays to be read, not a 1.6 s confirmation (device audit D6).
            val asked = com.jarvis.app.ai.Ask.isForBrain(text, null) || NEXT_ASK.containsMatchIn(text)
            _state.value = if (asked) CaptureUiState(text = typed, asked = text, answer = rules.message) else CaptureUiState(text = typed, saved = rules.message)
            return
        }
        // "Delete that task", "move that reminder to 6", "not today": done, not saved (repair notes M, N, S).
        Edits.parse(text, com.jarvis.app.brain.DayReference.baseFor(text, ref))?.let { e ->
            val said = withContext(Dispatchers.IO) { runCatching { edit(e, context) }.getOrElse { "Couldn't do that (${it.javaClass.simpleName})." } }
            _state.value = CaptureUiState(text = typed, saved = said)
            return
        }
        // What the line IS, read in milliseconds by the phone's own small model ([com.jarvis.app.ai.BarHead], 2026-11-19, Brian:
        // "the input bar is stupid, why does it even take so long … even for gym … it just creates a task"). He is telling Skye
        // what he is doing, or asking for a film: done now, never a task. A line with a day or a clock in it is a plan, not
        // what he is doing: it goes on to Gemma and the exact-time code. Unsure: on as before.
        val head = withContext(Dispatchers.Default) { runCatching { com.jarvis.app.ai.BarHead.read(container.appContext, text) }.getOrNull() }
        val timed = capture?.time != null || capture?.date != null
        if (head != null && !timed && head.sure >= com.jarvis.app.ai.BarHead.SURE) {
            when (head.intent) {
                "film" -> {
                    val said = withContext(Dispatchers.IO) { runCatching { com.jarvis.app.ai.FilmBook.onDemandAnswer(container.appContext, ZonedDateTime.now(zone), text) }.getOrElse { "Couldn't pick a film just now (${it.javaClass.simpleName})." } }
                    _state.value = CaptureUiState(text = typed, asked = text, answer = said, undo = suspend { com.jarvis.app.ai.BarHead.correct(container.appContext, text, "other"); capture?.let { save(it, context) }; Unit })
                    return
                }
                "doing" -> {
                    val said = withContext(Dispatchers.IO) { runCatching { doing(text, head.activity, context) }.getOrElse { "Noted (${it.javaClass.simpleName})." } }
                    _state.value = CaptureUiState(text = typed, asked = text, answer = said, undo = suspend { com.jarvis.app.ai.BarHead.correct(container.appContext, text, "other"); capture?.let { save(it, context) }; Unit })
                    return
                }
            }
        }
        // A plain question is answered at once (device audit D4: Gemma took 7–11 s on the phone's CPU to say "question").
        if (com.jarvis.app.ai.Ask.isForBrain(text, capture) && com.jarvis.app.ai.Ask.remember(text) == null) {
            ask(text)
            return
        }
        // What the line is, read by the phone's model (2026-10-20, Brian: "I thought the model had real world knowledge to
        // distinguish what from what"): a statement about himself is never saved as a task or an errand. The rules then
        // fill only the exact fields. No model, too slow or no label: the rules decide as before.
        // Since 2026-11-04 (Brian: "are the static rules still in place") every line that reaches here goes to the model first.
        // A shortcut from 2026-10-27 skipped it for short lines with one time, so "gym closes at 7pm" never reached it. Each act
        // is checked against his words before it is done; anything unbacked goes to the rules, the model's absence too.
        if (container.brainModel.present) _state.value = CaptureUiState(text = typed, asked = text, thinking = true)
        val plan = withContext(Dispatchers.IO) { com.jarvis.app.ai.BarPlan.read(container.brainModel, text)?.let { com.jarvis.app.ai.BarPlan.vouch(text, it) } }
        // How his life works: into How I Live where it has a setting, said back, with Undo.
        if (plan != null && plan.all { it.kind == "fact" || it.kind == "note" }) {
            val (said, undo) = withContext(Dispatchers.IO) { fact(text, context) }
            _state.value = CaptureUiState(text = typed, asked = text, answer = said, undo = undo)
            return
        }
        val single = plan?.singleOrNull()?.kind
        // Gemma read it as what he is doing, or a film he wants (2026-11-19): the same as the bar's own head would do.
        if (single == "film" && !timed) {
            val said = withContext(Dispatchers.IO) { runCatching { com.jarvis.app.ai.FilmBook.onDemandAnswer(container.appContext, ZonedDateTime.now(zone), text) }.getOrElse { "Couldn't pick a film just now." } }
            com.jarvis.app.ai.BarHead.correct(container.appContext, text, "film")
            _state.value = CaptureUiState(text = typed, asked = text, answer = said)
            return
        }
        if (single == "doing" && !timed) {
            val activity = head?.activity
            val said = withContext(Dispatchers.IO) { runCatching { doing(text, activity, context) }.getOrElse { "Noted." } }
            _state.value = CaptureUiState(text = typed, asked = text, answer = said, undo = suspend { com.jarvis.app.ai.BarHead.correct(container.appContext, text, "other"); capture?.let { save(it, context) }; Unit })
            return
        }
        val read = if (single in setOf("skip_classes", "question")) single else null
        if (plan != null && read == null && plan.none { it.kind in setOf("skip_classes", "question", "doing", "film") }) {
            val said = withContext(Dispatchers.IO) { runCatching { acts(plan, text, context) }.getOrElse { "Couldn't do that (${it.javaClass.simpleName})." } }
            _state.value = CaptureUiState(text = typed, saved = said)
            return
        }
        if (read == null && container.brainModel.present) _state.value = CaptureUiState(text = typed)
        when (read) {
            "skip_classes" -> {
                val today = ZonedDateTime.now(zone).toLocalDate()
                val days = com.jarvis.app.brain.NotGoing.days(text, com.jarvis.app.brain.DayReference.baseFor(text, ref))
                val classes = withContext(Dispatchers.IO) { container.context.build(ZonedDateTime.now(zone)).let { com.jarvis.app.brain.NotGoing.classes(days, it.slots, it.changes) } }
                val until = spanLabel(days.start, days.endInclusive, today)
                if (classes.isEmpty()) {
                    _state.value = CaptureUiState(text = typed, asked = text, answer = "You have no classes $until, so there's nothing to skip.")
                } else {
                    pendingSkip = days
                    _state.value = CaptureUiState(text = typed, asked = text, answer = "Skip your ${classes.size} class${if (classes.size == 1) "" else "es"} $until (" + classes.joinToString(", ") { (_, u, d) -> "$u ${d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}" } + ")? Type yes to skip them.")
                }
                return
            }
            "statement", "note" -> {
                val n = withContext(Dispatchers.IO) { container.notebook.remember(text) }
                _state.value = CaptureUiState(text = typed, saved = "Noted — ${n.text}. Not a task.")
                return
            }
            "question" -> {
                ask(text)
                return
            }
        }
        // "Remember that …" is kept as said: no model needed to write a note down.
        com.jarvis.app.ai.Ask.remember(text)?.let { fact ->
            val n = withContext(Dispatchers.IO) { container.notebook.remember(fact) }
            _state.value = CaptureUiState(text = typed, saved = "Noted — ${n.text}")
            return
        }
        // A question, or an ask the parser can't pin down, goes to the brain on the phone.
        if (com.jarvis.app.ai.Ask.isForBrain(text, capture)) {
            ask(text)
            return
        }
        // Read as a task, with no unit to be a deadline of: saved as a task with every word kept (device audit D10).
        val c =
            (if (read == "task" && capture?.kind == com.jarvis.app.capture.CaptureKind.DEADLINE && capture.unitCode == null) {
                CaptureParser.parse(text, com.jarvis.app.brain.DayReference.baseFor(text, ref), units.keys, asTask = true)
            } else capture) ?: return
        val label = withContext(Dispatchers.IO) { save(c, context) }
        _state.value = CaptureUiState(text = typed, saved = label)
    }

    /**
     * A fact he told Skye (2026-11-04): into How I Live where it has a setting ([com.jarvis.app.brain.LifeFacts]), else kept in
     * his notebook as he said it. What was saved, and how to take it back.
     */
    private suspend fun fact(text: String, context: Context): Pair<String, suspend () -> Unit> {
        val before = container.sensors.routine.first()
        com.jarvis.app.brain.LifeFacts.change(before, text)?.let { c ->
            container.sensors.setRoutineJson(c.routine.toJson())
            com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
            return c.said to suspend {
                container.sensors.setRoutineJson(before.toJson())
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
            }
        }
        val n = container.notebook.remember(text)
        return "Noted — ${n.text}. Skye keeps it in mind; no setting changed." to suspend { container.notebook.forget(n.text); Unit }
    }

    /**
     * He told Skye what he is doing (2026-11-19): kept in the event log with where he is and the hour; where Skye already learns
     * from it, it goes there too. The gym starts today's session; gaming, resting, studying, unwell, chores and going out are his
     * "why are you home" answer, which holds offers back for a while, eases the day off ([com.jarvis.app.brain.Adapt]) and,
     * said twice at the same part of the same kind of day, becomes his habit ([com.jarvis.app.brain.Learner]). The worker
     * runs at once so the plan bends now, not at the next tick.
     */
    private suspend fun doing(text: String, activity: String?, context: Context): String {
        val now = ZonedDateTime.now(zone)
        val nowMs = now.toInstant().toEpochMilli()
        val ctx = runCatching { container.context.build(now) }.getOrNull()
        com.jarvis.app.brain.EventLog.record(
            container.database, com.jarvis.app.brain.EventType.SAID_DOING, activity ?: "other",
            mapOf("text" to text.take(80), "place" to (ctx?.place ?: ""), "hour" to now.hour.toString()), at = nowMs,
        )
        val reason =
            when (activity) {
                "gaming" -> com.jarvis.app.brain.HomeWhy.Reason.GAMING
                "resting" -> com.jarvis.app.brain.HomeWhy.Reason.RESTING
                "studying" -> com.jarvis.app.brain.HomeWhy.Reason.STUDYING
                "unwell" -> com.jarvis.app.brain.HomeWhy.Reason.UNWELL
                "chores", "out" -> com.jarvis.app.brain.HomeWhy.Reason.BUSY
                else -> null
            }
        val said =
            if (activity == "gym") {
                runCatching { container.reasoning.turn("start gym").result?.message }.getOrNull() ?: "Gym — I'll log the session."
            } else {
                reason?.let {
                    com.jarvis.app.brain.HomeWhy.record(context, it, now, com.jarvis.app.brain.OfferLearning.dayType(now.toLocalDate(), ctx?.slots.orEmpty()))
                    com.jarvis.app.brain.Learner.forget()
                    it.said
                } ?: "Noted."
            }
        com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
        val what = activity?.takeIf { it != "other" }?.let { "$it" } ?: "noted"
        return "Got it: $what. $said\n^ Logged for learning: what you do, where, and when. Meant it as a task? Tap Undo: it's saved as one and I learn from it."
    }

    /** His alarm clock, his repeats, where he is: done, and said back (Bar). */
    private suspend fun bar(intent: Bar.Intent, context: Context): String {
        val now = ZonedDateTime.now(zone)
        val nowMs = now.toInstant().toEpochMilli()
        suspend fun wakes() = container.database.reminderDao().upcoming(nowMs).filter { (it.kind == "reminder" || it.kind == LocalReminders.CLOCK) && (it.title == "Wake up" || WAKE_WORDS.containsMatchIn(it.title)) }.sortedBy { it.fireAt }
        fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone)
        return when (intent) {
            is Bar.Intent.SaysPlace -> {
                val label = com.jarvis.app.brain.World.kind(intent.place)?.at?.replaceFirstChar { it.lowercase() } ?: "at ${intent.place.lowercase().replace('_', ' ')}"
                if (intent.going) {
                    "On your way — Skye will know you're there when you arrive."
                } else {
                    container.sensors.setManualPlace(intent.place, nowMs)
                    com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.PLACE_CHANGED, intent.place, mapOf("via" to "him"), at = nowMs)
                    com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                    "Noted — you're $label. Skye goes by that."
                }
            }
            is Bar.Intent.Repeat -> {
                // A repeating wake alarm is the Clock app's, on its days (2026-10-15).
                // "Every day" is all seven days to the Clock app: with no days it sets a one-time alarm (audit 2 N1).
                val clockDays = intent.days.ifEmpty { java.time.DayOfWeek.entries.toSet() }
                if (intent.wake && com.jarvis.app.control.ClockAlarms.set(context, intent.at, clockDays)) {
                    // Its next ring is kept here as the Clock app's, so "no alarm tomorrow", the night planner and the check
                    // that the Clock app really holds it (else Skye rings it) all see it.
                    val next = generateSequence(now.toLocalDate()) { it.plusDays(1) }.take(8)
                        .map { it.atTime(intent.at).atZone(zone) }
                        .firstOrNull { it.isAfter(now) && it.dayOfWeek in clockDays }
                    if (next != null) runCatching { LocalReminders.add(container, context, "Wake up", next, kind = LocalReminders.CLOCK) }
                    return "Alarm set in your Clock app — ${com.jarvis.app.capture.Bar.days(intent.days)} at %02d:%02d.".format(intent.at.hour, intent.at.minute)
                }
                val r = com.jarvis.app.notifications.RepeatBook.add(context, intent.title, intent.days, intent.at)
                com.jarvis.app.notifications.RepeatBook.arm(container, context, now)
                com.jarvis.app.notifications.RepeatBook.said(r) + ". Say “stop ${intent.title.lowercase()}” to end it."
            }
            is Bar.Intent.AlarmMove -> {
                val old = wakes().firstOrNull { intent.date == null || at(it.fireAt).toLocalDate() == intent.date }
                val day = intent.date ?: old?.let { at(it.fireAt).toLocalDate() } ?: now.toLocalDate()
                var target = day.atTime(intent.at).atZone(zone)
                if (!target.isAfter(now)) target = target.plusDays(1)
                old?.let {
                    com.jarvis.app.notifications.RepeatBook.skip(context, it.title, at(it.fireAt).toLocalDate())
                    LocalReminders.remove(container, context, it)
                }
                wakeAlarm(context, old?.title ?: "Wake up", target)
                (if (old != null) "Alarm moved to " else "Alarm set for ") + whenLabel(target, now) + " in your Clock app."
            }
            is Bar.Intent.AlarmOff -> {
                val hit = wakes().filter { r -> (intent.date == null || at(r.fireAt).toLocalDate() == intent.date) && (intent.at == null || at(r.fireAt).toLocalTime().withSecond(0).withNano(0) == intent.at) }
                val gone = if (intent.date == null && intent.at == null) hit.take(1) else hit
                if (gone.isEmpty()) return "No alarm set " + (intent.date?.let { if (it == now.toLocalDate().plusDays(1)) "for tomorrow" else "for ${it.dayOfWeek.name.lowercase().replaceFirstChar { c -> c.uppercase() }}" } ?: "ahead") + "."
                gone.forEach {
                    com.jarvis.app.notifications.RepeatBook.skip(context, it.title, at(it.fireAt).toLocalDate())
                    LocalReminders.remove(container, context, it)
                }
                "Off — " + gone.joinToString { whenLabel(at(it.fireAt), now) } + ". A repeating alarm comes back the day after."
            }
            Bar.Intent.Alarms -> {
                val list = wakes().take(5).map { "${whenLabel(at(it.fireAt), now)} — ${LocalReminders.displayTitle(it.title)}" }
                val repeats = com.jarvis.app.notifications.RepeatBook.all(context).map { com.jarvis.app.notifications.RepeatBook.said(it) }
                com.jarvis.app.control.ClockAlarms.show(context)
                if (list.isEmpty() && repeats.isEmpty()) "Your Clock app's alarms are open. Say “wake me at 6:30” or “wake me at 6:30 every weekday”."
                else (listOf("Alarms:") + list + (if (repeats.isNotEmpty()) listOf("Repeating:") + repeats else emptyList())).joinToString("\n")
            }
            else -> ""
        }
    }

    /**
     * His wake alarm, set in the phone's Clock app (2026-10-15: Skye's own did not wake him) and kept as a "clock" row so
     * his night is planned to it; Skye's own alarm only when the phone has no Clock app that takes it. True when in Clock.
     */
    /**
     * "Delete buy milk" with no reminder of that name: the open task it names, gone here and on the Dell (2026-10-27, on
     * his phone: "delete buy milk" answered "No reminder says buy milk" and left the task). Null when no task matches.
     */
    private suspend fun deleteTaskNamed(needle: String): String? {
        val db = container.database
        val open = runCatching { db.taskDao().pending() }.getOrDefault(emptyList())
        val target = com.jarvis.app.ai.BrainTools.bestMatch(needle, open) ?: return null
        db.taskDao().setStatus(target.id, "deleted")
        container.outbox.queueTaskDelete(target.id, target.title)
        com.jarvis.app.brain.EventLog.record(db, com.jarvis.app.brain.EventType.TASK_SKIPPED, target.id, mapOf("why" to "deleted"), outcome = "deleted")
        drain()
        return "Deleted — ${target.title}"
    }

    /**
     * What Gemma read from a line, done ([com.jarvis.app.ai.BarPlan], 2026-10-28): each alarm in the Clock app, each reminder
     * and event armed on the phone, each task on his list, each note kept. Its day is the one his words name, else the next
     * time that clock comes round. Said back as one line, so he sees every act.
     */
    private suspend fun acts(plan: List<com.jarvis.app.ai.BarPlan.Checked>, text: String, context: Context): String {
        val now = ZonedDateTime.now(zone)
        val base = com.jarvis.app.brain.DayReference.baseFor(text, dayRef())
        val done = mutableListOf<String>()
        for (a in plan) {
            val date = com.jarvis.app.ai.dateOf(a.day, base)
            when (a.kind) {
                "alarm" -> {
                    val at = com.jarvis.app.ai.BarPlan.at(a.time!!, date, now)
                    val inClock = wakeAlarm(context, "Wake up", at)
                    done += "alarm ${whenLabel(at, now)}" + if (inClock) "" else " (Skye rings it)"
                }
                "reminder" -> {
                    val at = com.jarvis.app.ai.BarPlan.at(a.time!!, date, now)
                    LocalReminders.add(container, context, a.title, at)
                    done += "${a.title} ${whenLabel(at, now)}"
                }
                // An event goes into his own calendar too, an hour long unless he said otherwise (2026-10-29), and still rings.
                "event" -> {
                    val at = com.jarvis.app.ai.BarPlan.at(a.time!!, date, now)
                    LocalReminders.add(container, context, a.title, at)
                    val inCalendar = com.jarvis.app.control.CalendarWriter.add(context, a.title, at, at.plusHours(1)) != null
                    done += "${a.title} ${whenLabel(at, now)}" + if (inCalendar) " · in your calendar" else ""
                }
                "task" -> {
                    val c = Capture(CaptureKind.TASK, a.title, a.title, null, null, date, a.time, null)
                    save(c, context)
                    done += "task ${a.title}" + (date?.let { " · " + whenLabel(it.atTime(a.time ?: LocalTime.of(9, 0)).atZone(zone), now) } ?: "")
                }
                "note", "fact" -> {
                    container.notebook.remember(a.title)
                    done += "noted ${a.title}"
                }
            }
        }
        if (plan.any { it.kind == "reminder" || it.kind == "event" }) ReminderSyncWorker.enqueue(context.applicationContext)
        return "Done — " + done.joinToString(" · ")
    }

    private suspend fun wakeAlarm(context: Context, title: String, at: ZonedDateTime): Boolean {
        val inClock = com.jarvis.app.control.ClockAlarms.set(context, at.toLocalTime())
        LocalReminders.add(container, context, title, at, kind = if (inClock) LocalReminders.CLOCK else "reminder")
        if (!inClock) return false
        // Asked is not set: a few seconds on, Skye checks the Clock app holds it, and rings it itself if not.
        kotlinx.coroutines.delay(4_000)
        val v = LocalReminders.checkClock(container, context).values.firstOrNull()
        return v != com.jarvis.app.control.ClockAlarms.Verdict.MISSING
    }

    /** Do an edit he said in words, and say what was done. */
    private suspend fun edit(e: Edits.Edit, context: Context): String {
        val db = container.database
        val now = ZonedDateTime.now(zone)
        return when (e) {
            is Edits.Edit.DeleteTask -> {
                val open = db.taskDao().pending()
                val target =
                    if (e.needle.isBlank()) {
                        // "That task": the last one he made, else the newest on the list.
                        val last = db.eventDao().ofType(com.jarvis.app.brain.EventType.TASK_CREATED, now.minusDays(3).toInstant().toEpochMilli())
                            .mapNotNull { com.jarvis.app.brain.EventFields.string(it, "title") }.lastOrNull()
                        open.firstOrNull { it.title == last } ?: open.maxByOrNull { it.seenAt }
                    } else {
                        com.jarvis.app.ai.BrainTools.bestMatch(e.needle, open)
                    } ?: return if (open.isEmpty()) "No open tasks." else "No open task matches “${e.needle}”."
                db.taskDao().setStatus(target.id, "deleted")
                container.outbox.queueTaskDelete(target.id, target.title)
                com.jarvis.app.brain.EventLog.record(db, com.jarvis.app.brain.EventType.TASK_SKIPPED, target.id, mapOf("why" to "deleted"), outcome = "deleted")
                drain()
                "Deleted — ${target.title}"
            }
            is Edits.Edit.DoneTask -> {
                // A task or coursework first, then an errand (2026-10-12: "done with the 451 assignment" was saved as a deadline).
                val open = db.taskDao().pending()
                val task = com.jarvis.app.ai.BrainTools.bestMatch(e.needle, open)
                if (task != null) {
                    db.taskDao().setStatus(task.id, "done")
                    com.jarvis.app.brain.EventLog.record(db, com.jarvis.app.brain.EventType.TASK_COMPLETED, task.id, mapOf("via" to "bar"), outcome = "completed")
                    container.outbox.queueTaskComplete(task.id)
                    drain()
                    return "Done — ${task.title}. Ticked off."
                }
                val words = e.needle.lowercase(Locale.ROOT).split(Regex("""\W+""")).filter { it.length > 2 }
                val errand = db.errandDao().open().firstOrNull { r -> words.any { r.title.lowercase(Locale.ROOT).contains(it) } }
                if (errand != null) {
                    db.errandDao().done(errand.id, now.toInstant().toEpochMilli())
                    com.jarvis.app.brain.EventLog.record(db, com.jarvis.app.brain.EventType.TASK_COMPLETED, "errand:${errand.id}", mapOf("via" to "bar"), outcome = "completed")
                    return "Done — ${errand.title}."
                }
                if (open.isEmpty()) "No open tasks to tick." else "No open task matches “${e.needle}”."
            }
            is Edits.Edit.SkipClass -> {
                // As the class card's Skip: the answer on that class id, so nothing sends him to it (2026-10-12).
                val ctx = container.context.build(now)
                val digits = e.unit.takeLast(3)
                val units = ctx.slots.filter { s -> (s.courseCode.equals(e.unit, ignoreCase = true) || s.courseCode.endsWith(" $digits")) }
                val slot = units.firstOrNull { it.weekday == e.date.dayOfWeek.value - 1 }
                val day = if (e.date == now.toLocalDate()) "today" else e.date.dayOfWeek.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                if (slot == null) return if (units.isEmpty()) "No class ${e.unit} on your timetable." else "${units.first().courseCode} isn't on $day."
                val app = context.applicationContext as com.jarvis.app.JarvisApp
                com.jarvis.app.notifications.InterventionReceiver.respond(app, "class:${slot.courseCode}:${e.date}", com.jarvis.app.brain.InterventionAction.SKIP.response)
                "Skipping ${slot.courseCode} $day. Skye won't send you to it."
            }
            is Edits.Edit.SkipClasses -> {
                val ctx = container.context.build(now)
                val classes = com.jarvis.app.brain.NotGoing.classes(e.from..e.to, ctx.slots, ctx.changes)
                val until = spanLabel(e.from, e.to, now.toLocalDate())
                if (classes.isEmpty()) return "No classes $until — nothing to skip."
                val app = context.applicationContext as com.jarvis.app.JarvisApp
                val nowMs = System.currentTimeMillis()
                classes.forEach { (id, unit, d) ->
                    com.jarvis.app.notifications.InterventionReceiver.respond(app, id, com.jarvis.app.brain.InterventionAction.SKIP.response)
                    com.jarvis.app.brain.crossOff(db, unit, d.toString(), nowMs)
                }
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                "Skipping ${classes.size} class${if (classes.size == 1) "" else "es"} $until: " + classes.joinToString(", ") { (_, unit, d) -> "$unit ${d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}" } + ". Skye won't send you to them."
            }
            is Edits.Edit.ClassOn -> {
                // His own "off" for that class and day, taken back: the class, its wake and its trip return.
                val units = db.academicDao().slots().map { it.courseCode }.distinct()
                val unit = units.firstOrNull { it.equals(e.unit, ignoreCase = true) } ?: units.firstOrNull { it.endsWith(e.unit.takeLast(3)) } ?: return "No class ${e.unit} on your timetable."
                val mine = db.scheduleChangeDao().about(unit, e.date.toString()).filter { it.kind == com.jarvis.app.brain.ScheduleChange.Kind.CANCELLED.name && it.status == com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED }
                if (mine.isEmpty()) return "$unit on ${whenLabel(e.date.atStartOfDay(zone), now)} is already on."
                val nowMs = System.currentTimeMillis()
                mine.forEach { db.scheduleChangeDao().decide(it.id, com.jarvis.app.data.local.ScheduleChangeRow.IGNORED, nowMs) }
                com.jarvis.app.brain.Holidays.forget(context, "holiday:$unit:${e.date}")
                com.jarvis.app.brain.EventLog.record(db, com.jarvis.app.brain.EventType.SCHEDULE_CHANGE, "class:$unit:${e.date}", mapOf("unit" to unit, "kind" to "ON", "date" to e.date.toString(), "via" to "him"), outcome = "accepted", at = nowMs)
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                "$unit is back on your day — your wake and the trip return with it."
            }
            is Edits.Edit.DeleteReminder -> {
                // By its words, never a sweep: one upcoming reminder, the soonest that matches, gone here and on the Dell.
                val words = e.needle.split(Regex("""\s+""")).filter { it.length > 2 && it !in setOf("the", "my", "that", "this") }
                val row =
                    db.reminderDao().upcoming(now.toInstant().toEpochMilli()).filter { it.kind == "reminder" }.sortedBy { it.fireAt }
                        .firstOrNull { r -> words.isNotEmpty() && words.all { LocalReminders.displayTitle(r.title).lowercase(Locale.ROOT).contains(it) } }
                        ?: return deleteTaskNamed(e.needle) ?: "No reminder or task says “${e.needle}”."
                LocalReminders.remove(container, context, row)
                drain()
                ReminderSyncWorker.enqueue(context.applicationContext)
                "Deleted the reminder “${LocalReminders.displayTitle(row.title)}” (${whenLabel(java.time.Instant.ofEpochMilli(row.fireAt).atZone(zone), now)})."
            }
            is Edits.Edit.MoveReminder -> {
                val rows =
                    db.reminderDao().upcoming(now.toInstant().toEpochMilli()).filter { it.kind == "reminder" }.filter { r ->
                        // Named by when it is: only the one on that day, at that time.
                        val at = java.time.Instant.ofEpochMilli(r.fireAt).atZone(zone)
                        (e.fromDate == null || at.toLocalDate() == e.fromDate) && (e.fromTime == null || kotlin.math.abs(java.time.Duration.between(at.toLocalTime(), e.fromTime).toMinutes()) <= 30)
                    }
                val words = e.needle.split(Regex("""\s+""")).filter { it.length > 2 }
                // "move my alarm to 10am": the needle is empty once "my alarm" is stripped; it is still his wake.
                if (e.wake) moveElse(e, words.ifEmpty { listOf("wake") }, now, context)?.let { return it }
                val row =
                    (if (words.isEmpty()) rows.minByOrNull { it.fireAt } else rows.firstOrNull { r -> words.any { LocalReminders.displayTitle(r.title).lowercase(Locale.ROOT).contains(it) } })
                        // Not a reminder: an event from a chat, or a block of today's plan (2026-10-09: "move game"
                        // answered "no reminder says game" — the game was an event, and moving it did nothing).
                        ?: return moveElse(e, words, now, context) ?: if (rows.isEmpty()) "No reminder then to move." else "No reminder says “${e.needle}”."
                val was = java.time.Instant.ofEpochMilli(row.fireAt).atZone(zone)
                var at = LocalDateTime.of(e.date ?: was.toLocalDate(), e.time ?: was.toLocalTime()).atZone(zone)
                if (e.date == null && !at.isAfter(now)) at = at.plusDays(1)
                LocalReminders.remove(container, context, row)
                LocalReminders.add(container, context, row.title, at)
                // A taken offer's block moves with its reminder (device audit D1).
                runCatching { com.jarvis.app.brain.TakenMoves.followReminder(context, row.title, row.fireAt, at) }
                // Where it came from moves with it.
                runCatching { container.provenance.of(row.title, row.fireAt)?.sources?.forEach { container.provenance.add(row.title, at.toInstant().toEpochMilli(), it) } }
                drain()
                ReminderSyncWorker.enqueue(context.applicationContext)
                "Moved “${LocalReminders.displayTitle(row.title)}” to ${whenLabel(at, now)}"
            }
            is Edits.Edit.AddHabit -> {
                val routine = container.sensors.routine.first()
                val h = com.jarvis.app.sensors.Habit(e.name, e.days, e.at, e.minutes)
                val next = routine.copy(enabled = true, habits = routine.habits.filterNot { it.key == h.key } + h)
                container.sensors.setRoutineJson(next.toJson())
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                val days = if (e.days.isEmpty()) "every day" else e.days.sortedBy { it.value }.joinToString("/") { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }
                "Habit added — ${h.name}, $days around ${"%02d:%02d".format(e.at.hour, e.at.minute)}; it moves when that time is taken."
            }
            is Edits.Edit.StopHabit -> {
                // A repeating reminder or alarm first (2026-10-11): "stop reminding me to drink water".
                val needle = e.needle.replace(STOP_LEAD, "").replace(Regex("""\s+reminders?$"""), "").trim()
                val repeats = com.jarvis.app.notifications.RepeatBook.remove(context, needle)
                if (repeats.isNotEmpty()) {
                    container.database.reminderDao().upcoming(System.currentTimeMillis()).filter { r -> repeats.any { it.title == r.title } }.forEach { LocalReminders.remove(container, context, it) }
                    return "Stopped — " + repeats.joinToString { com.jarvis.app.notifications.RepeatBook.said(it) } + ". It won't ring again."
                }
                // Whatever repeats under that name: a habit, a chore, a weekly block, a meal, revision (RoutineStop).
                val routine = container.sensors.routine.first()
                val (kept, gone) = com.jarvis.app.sensors.RoutineStop.stop(routine, e.needle)
                if (gone.isEmpty()) return "Nothing repeats as “${e.needle}”."
                container.sensors.setRoutineJson(kept.toJson())
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                "Stopped — ${gone.joinToString()}. It won't come back; say it again to add it."
            }
            is Edits.Edit.NotToday -> {
                val today = container.context.build().routineToday
                // What can be dropped: the routine's blocks, his habits and chores, and the offers he took (2026-10-13:
                // "not today doesn't work" — a taken walk or library sitting was never one of them).
                fun droppable(key: String) = key == "revision" || key == "gym" || key.startsWith("chore:") || key.startsWith("habit:") || key.startsWith("pick:")
                fun named(w: String) =
                    today.firstOrNull { droppable(it.key) && (it.key == w || it.title.lowercase(Locale.ROOT).contains(w) || it.key.contains(w)) && (it.end ?: it.start).isAfter(now) }?.key
                val key =
                    when {
                        // "no movie today", "not today walk": by its words.
                        e.what?.startsWith("word:") == true -> {
                            val w = e.what.removePrefix("word:")
                            named(w) ?: return "Nothing called “$w” on today's plan."
                        }
                        // "skip gym today": the routine's gym, else a gym habit or a gym he took.
                        e.what != null -> named(e.what) ?: e.what
                        else -> today.firstOrNull { droppable(it.key) && (it.end ?: it.start).isAfter(now) }?.key ?: return "Nothing on today's plan to drop."
                    }
                NotToday.add(context.applicationContext, now.toLocalDate(), key)
                // A taken offer's ring goes with it.
                if (key.startsWith("pick:")) {
                    val picks = com.jarvis.app.brain.DayOptimizer.picks(context.applicationContext, now.toLocalDate()).filter { "pick:${it.kind}:${it.title.lowercase().replace(' ', '_')}" == key }
                    db.reminderDao().upcoming(now.toInstant().toEpochMilli())
                        .filter { r -> picks.any { p -> com.jarvis.app.brain.DayOptimizer.madeFor(r, p.title, p.startMs) } }
                        .forEach { LocalReminders.remove(container, context, it) }
                }
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                "Not today — ${today.firstOrNull { it.key == key }?.title ?: key.removePrefix("chore:")} is off today's plan; tomorrow is as usual."
            }
        }
    }

    private suspend fun drain() {
        runCatching {
            val token = container.settings.token.first()
            if (token.isNotBlank()) container.outbox.drain(container.api(container.settings.baseUrl.first()), "Bearer $token")
        }
    }

    /** Hand [text] to the on-phone brain and keep its answer on screen. */
    private suspend fun ask(text: String, shown: String = text) {
        _state.value = CaptureUiState(text = typed, asked = shown, thinking = true)
        val turn = withContext(Dispatchers.IO) { runCatching { container.mind.turn(text) } }
        val out = turn.getOrNull()
        val answer =
            when {
                out == null -> "My brain hit a snag (${turn.exceptionOrNull()?.javaClass?.simpleName}). Try again in a moment."
                out.decision is com.jarvis.app.reasoning.Decision.Respond -> (out.decision as com.jarvis.app.reasoning.Decision.Respond).text
                out.result != null -> out.result!!.message
                else -> out.decision?.let { describe(it) } ?: "I'm not sure."
            }
        val token = out?.result?.takeIf { it.status == com.jarvis.app.reasoning.ToolResult.Status.NEEDS_CONFIRMATION }?.token
        _state.value = CaptureUiState(text = typed, asked = text, answer = answer, confirmToken = token)
    }

    /** His yes to what the brain proposed: run it, as his act, through the executor. */
    fun confirm() {
        _state.value.undo?.let { undo ->
            viewModelScope.launch {
                withContext(Dispatchers.IO) { runCatching { undo() } }
                _state.value = _state.value.copy(answer = "Taken back.", undo = null)
            }
            return
        }
        val token = _state.value.confirmToken ?: return
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { container.executor.confirm(token) }
            _state.value = _state.value.copy(answer = r.message, confirmToken = null)
        }
    }

    /** Close the answer card. */
    fun dismissAnswer() {
        _state.value = _state.value.copy(asked = null, answer = null, confirmToken = null, undo = null, thinking = false)
    }

    private fun describe(d: com.jarvis.app.reasoning.Decision): String =
        when (d) {
            is com.jarvis.app.reasoning.Decision.Clarify -> d.question
            is com.jarvis.app.reasoning.Decision.NoOp -> d.reason
            is com.jarvis.app.reasoning.Decision.Refuse -> d.reason
            is com.jarvis.app.reasoning.Decision.Uncertain -> "Not sure: ${d.what}"
            else -> d.toString()
        }

    private suspend fun save(capture: Capture, context: Context): String {
        // A pasted class-group message carries real events — read it into the
        // right things (a reschedule proposal, a CAT, an assignment, a reminder)
        // instead of one lossy reminder. Only fires when a class event is found.
        val app = context.applicationContext as? com.jarvis.app.JarvisApp
        // Only a pasted message, or a line about a class (2026-11-04): every typed line came through here, so the reader's rule for
        // "form closes at 5:45" made "gym closes at 7pm" a deadline.
        if (app != null && com.jarvis.app.brain.LifeFacts.forMessageReader(capture.text, looksPasted(capture.text))) {
            val read = runCatching { com.jarvis.app.brain.MessageIntake.handle(app, "capture", capture.text, pasted = true) }.getOrNull()
            if (read != null && read.captured.isNotEmpty()) {
                return "Captured — " + read.captured.joinToString(" · ") + read.notes.joinToString("") { " · $it" }
            }
            // A listing that only repeats his timetable (or names units he does not
            // take) is read and said back — never saved as a reminder called
            // "classes . COSC 428 SRPR 604 4:00 PM COSC SRP B01A".
            if (read != null && read.notes.isNotEmpty()) return "Read it — " + read.notes.joinToString(" ")
        }
        // A pasted message Jarvis could not place is not a reminder either: a
        // reminder is one thing at one time, and a paragraph with three times in
        // it is none. Say so, and keep nothing.
        // A checklist typed one item a line is his list, not a pasted message.
        if (Checklists.parse(capture.text) == null && looksPasted(capture.text)) return "Read it — nothing in that message changes your timetable."

        // A task for a place or a window ("when in town: buy bread", "renew the ID this week") is an
        // errand: it waits on the phone for where or when it can be done (2026-09-28).
        run {
            val now = ZonedDateTime.now(zone)
            val places = runCatching { container.sensors.spots.first().map { it.place } }.getOrDefault(emptyList()).toSet()
            val errand = if (capture.kind == CaptureKind.TASK || capture.kind == CaptureKind.REMINDER && capture.time == null) com.jarvis.app.brain.Errands.parse(capture.text, now, places + com.jarvis.app.brain.Errands.CATEGORIES) else null
            if (errand != null) {
                val row = com.jarvis.app.data.local.ErrandRow(java.util.UUID.randomUUID().toString(), errand.title, errand.place, errand.windowStart, errand.windowEnd, now.toInstant().toEpochMilli(), null, null)
                container.database.errandDao().put(row)
                com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.TASK_CREATED, "errand:${row.id}", mapOf("place" to errand.place, "window" to (errand.windowEnd != null)))
                com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
                return "Errand saved — ${errand.title}" + com.jarvis.app.brain.Errands.meta(row, now).let { if (it.isBlank()) "" else " · $it" }
            }
        }
        val outbox = container.outbox
        val courseId = capture.unitCode?.let { units[it] }
        val label =
            when {
                capture.kind == CaptureKind.DEADLINE && courseId != null && capture.date != null -> {
                    outbox.queueAssessment(
                        AssessmentCreate(
                            courseId = courseId,
                            kind = capture.deadlineKind ?: "Deadline",
                            title = capture.title.takeUnless { it == capture.deadlineKind },
                            assessmentDate = capture.date.toString(),
                            dueTime = capture.time?.let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) },
                        )
                    )
                    "Deadline saved — ${capture.unitCode}, ${capture.dayLabel ?: capture.date}"
                }
                capture.kind == CaptureKind.REMINDER -> {
                    val now = ZonedDateTime.now(zone)
                    val routine = container.sensors.routine.first()
                    val slots = runCatching { container.database.academicDao().slots() }.getOrDefault(emptyList())
                    val fireAt = fireAt(capture, now, routine, slots)
                    // Armed on the phone first: the alarm clock does not wait for the Dell. A wake alarm is the Clock app's.
                    if (capture.title == "Wake up") {
                        val inClock = wakeAlarm(context, capture.title, fireAt)
                        "Alarm set — " + whenLabel(fireAt, now) + if (inClock) " in your Clock app" else " (Skye rings it)"
                    } else {
                        LocalReminders.add(container, context, capture.title, fireAt)
                        "Reminder set — " + whenLabel(fireAt, now)
                    }
                }
                capture.kind == CaptureKind.REMOVE -> return remove(capture, context)
                else -> {
                    // A deadline with no unit or no date is still worth keeping — and the date he gave is
                    // kept with it (repair notes M3, 2026-10-07: "COSC 464 CAT/test Tuesday" lost its Tuesday).
                    // "pack for Nairobi: charger, ID, shirts": one task, its items a checklist (Checklists, 2026-10-13).
                    val list = Checklists.parse(capture.text)
                    val title = list?.first ?: capture.title.ifBlank { capture.text }
                    list?.let { (t, items) -> Checklists.put(context.applicationContext, t, items) }
                    val due = capture.date?.let { d -> d.atTime(capture.time ?: LocalTime.of(9, 0)).atZone(zone) }
                    // What the world adds (2026-10-20): a holiday on its day, or a weekend for an office.
                    val dueLabel = listOfNotNull(due?.let { "due " + whenLabel(it, ZonedDateTime.now(zone)) }, com.jarvis.app.ai.WorldNow.taskNote(capture.text, LocalDate.now(zone)))
                        .joinToString(" · ").ifBlank { null }
                    val queued = outbox.queueTask(title, dueLabel, due?.toOffsetDateTime()?.toString())
                    // Asked about once it is due: "Done: <title>?" (2026-10-08).
                    due?.let { com.jarvis.app.brain.CheckIns.setDue(context.applicationContext, title, it.toInstant().toEpochMilli()) }
                    // On his list at once, with its date, before the Dell has it.
                    runCatching {
                        container.database.taskDao().put(listOf(com.jarvis.app.data.local.CachedTask(com.jarvis.app.data.sync.Outbox.localId(queued), title, dueLabel, "pending", System.currentTimeMillis())))
                    }
                    com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.TASK_CREATED, null, mapOf("title" to title, "due" to due?.toString()))
                    (if (dueLabel != null) "Task saved — $dueLabel" else "Task saved") + (list?.let { " · ${it.second.size} items to tick" } ?: "")
                }
            }
        runCatching {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                outbox.drain(api, "Bearer $token")
            }
        }
        // The phone fires reminders from its own store: fetch the window again
        // so a reminder set a minute ago is armed a minute from now.
        if (capture.kind == CaptureKind.REMINDER) ReminderSyncWorker.enqueue(context.applicationContext)
        return label
    }

    /**
     * A move that names no reminder: an event he accepted from a chat (a MOVED word of his own, which the day obeys
     * like a class's), else a block on today's plan (where he puts it, as the edit sheet does). Null: nothing by that name.
     */
    private suspend fun moveElse(e: Edits.Edit.MoveReminder, words: List<String>, now: java.time.ZonedDateTime, context: Context): String? {
        val time = e.time ?: return null
        if (words.isEmpty()) return null
        val db = container.database
        // His wake (2026-10-30, "move wake up time to 10am" answered "No reminder says wake up time"): Skye's own wake
        // reminder moves, or one is set; a Clock app alarm it cannot change is named so he can turn it off.
        if (e.wake || Regex("""(?i)\b(wake|waking|alarm|amka)\b""").containsMatchIn(e.needle)) {
            val zone = now.zone
            var at = (e.date ?: now.toLocalDate()).atTime(time).atZone(zone)
            if (e.date == null && !at.isAfter(now)) at = at.plusDays(1)
            val upcoming = runCatching { db.reminderDao().upcoming(now.toInstant().toEpochMilli()) }.getOrDefault(emptyList())
            fun onDay(r: com.jarvis.app.data.local.ReminderEventEntity) = java.time.Instant.ofEpochMilli(r.fireAt).atZone(zone).toLocalDate() == at.toLocalDate()
            val wakeWord = Regex("""(?i)^\s*(wake|amka|alarm)\b""")
            val mine = upcoming.filter { it.kind == "reminder" && wakeWord.containsMatchIn(LocalReminders.displayTitle(it.title)) && onDay(it) }
            mine.forEach { LocalReminders.remove(container, context, it) }
            LocalReminders.add(container, context, mine.firstOrNull()?.title ?: "Wake up", at)
            drain()
            ReminderSyncWorker.enqueue(context.applicationContext)
            com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
            val clock = upcoming.filter { it.kind == "clock" && onDay(it) && it.fireAt < at.toInstant().toEpochMilli() }.minByOrNull { it.fireAt }
            val clockNote = clock?.let { " Your Clock app alarm at %s still rings — turn it off in Clock.".format(java.time.Instant.ofEpochMilli(it.fireAt).atZone(zone).toLocalTime().toString().take(5)) }.orEmpty()
            return "Wake-up moved to ${whenLabel(at, now)}.$clockNote"
        }
        val day = e.fromDate ?: e.date ?: now.toLocalDate()
        val event =
            // His accepted events, and a "maybe" still waiting (2026-11-24, "i can't edit the with Tracy at 2pm"): moving a
            // maybe is his yes to it at the new time.
            (runCatching { db.scheduleChangeDao().accepted(day.toString()) }.getOrDefault(emptyList()) + runCatching { db.scheduleChangeDao().proposed() }.getOrDefault(emptyList()))
                .filter { it.kind == com.jarvis.app.brain.ScheduleChange.Kind.EVENT.name && it.date == day.toString() }
                .firstOrNull { c -> words.any { w -> com.jarvis.app.brain.ClassChanges.eventName(c).lowercase(Locale.ROOT).contains(w) || c.unit.lowercase(Locale.ROOT).contains(w) } }
        if (event != null) {
            val at = System.currentTimeMillis()
            if (event.status != com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED) db.scheduleChangeDao().decide(event.id, com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED, at)
            val id =
                db.scheduleChangeDao().put(
                    com.jarvis.app.data.local.ScheduleChangeRow(
                        unit = com.jarvis.app.brain.ClassChanges.eventName(event), kind = com.jarvis.app.brain.ScheduleChange.Kind.MOVED.name, date = day.toString(),
                        time = "%02d:%02d".format(time.hour, time.minute), venue = null, source = "You", excerpt = "You moved it.", confidence = 1.0,
                        status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED, createdAt = at, decidedAt = at,
                    ),
                )
            com.jarvis.app.brain.ClassChangeIntake.settle(db, id, at)
            com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
            return "Moved ${com.jarvis.app.brain.ClassChanges.eventName(event)} to %02d:%02d".format(time.hour, time.minute)
        }
        if (day != now.toLocalDate()) return null
        val block = container.context.build().routineToday.firstOrNull { item -> words.any { w -> item.title.lowercase(Locale.ROOT).contains(w) || item.key.lowercase(Locale.ROOT).contains(w) } } ?: return null
        com.jarvis.app.brain.PlanMoves.move(context.applicationContext, day, block.key, time)
        com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
        return "Moved ${block.title} to %02d:%02d".format(time.hour, time.minute)
    }

    /**
     * "remove the 16:40 reminder", "cancel wake up": the soonest reminder at
     * that time, or whose words contain his. Every cached instance of the
     * same rule goes with it, and the Dell is told once.
     */
    private suspend fun remove(capture: Capture, context: Context): String {
        val now = ZonedDateTime.now(zone)
        val rows =
            container.database.reminderDao().upcoming(now.toInstant().toEpochMilli()).filter { it.kind == "reminder" }
        val needle = capture.title.trim().lowercase(Locale.ROOT)
        // "Delete all my reminders" is a sweep, not a reminder called "all" — which matched "Call mum"
        // (the teacher's exam, 2026-10-11). And words match as words, never inside other words.
        if (SWEEP.containsMatchIn(needle)) return "I won't remove everything at once, sir — say which one."
        val words = needle.takeIf { it.isNotEmpty() }?.let { Regex("""\b${Regex.escape(it)}\b""") }
        val match =
            rows.firstOrNull { row ->
                val at = java.time.Instant.ofEpochMilli(row.fireAt).atZone(zone)
                val timeOk = capture.time == null || at.toLocalTime().withSecond(0).withNano(0) == capture.time
                val dateOk = capture.date == null || at.toLocalDate() == capture.date
                val wordsOk = words == null || words.containsMatchIn(row.title.lowercase(Locale.ROOT))
                timeOk && dateOk && wordsOk && (capture.time != null || needle.isNotEmpty())
            }
                ?: return when {
                    capture.time == null && needle.isEmpty() -> "Say which — a time, or its words."
                    capture.time != null -> "Nothing set for ${String.format(Locale.ROOT, "%02d:%02d", capture.time.hour, capture.time.minute)}."
                    else -> deleteTaskNamed(capture.title) ?: "No reminder or task says “${capture.title}”."
                }
        LocalReminders.remove(container, context, match)
        runCatching {
            val token = container.settings.token.first()
            if (token.isNotBlank()) container.outbox.drain(container.api(container.settings.baseUrl.first()), "Bearer $token")
        }
        return "Removed “${match.title}” — ${whenLabel(java.time.Instant.ofEpochMilli(match.fireAt).atZone(zone), now)}"
    }

    companion object {
        private val WAKE_WORDS = Regex("""\b(?:wake|alarm)\b""", RegexOption.IGNORE_CASE)

        /** A line about the gym session itself: "gym at 5", "move gym to 17:00", "I want gym tomorrow"; not "gym bag", "gym fees". */
        private val GYM_LINE = Regex("""(?i)\b(gym|workout|training)\b(?!\s+(bag|fees?|shoes|membership|clothes|card))""")

        /** "what's next", "next", "status": a command that is really a question. */
        private val NEXT_ASK = Regex("""^\s*(?:what'?s|whats)\s+(?:next|on|up)\b|^\s*(?:next|status|today|tomorrow)\s*\??\s*$""", RegexOption.IGNORE_CASE)
        private val STOP_LEAD = Regex("""^(?:reminding me to|reminding me about|reminding me|reminders? (?:to|for|about)|the|my)\s+""")

        /** "all", "every", "everything": a sweep, which no single edit carries out. */
        val SWEEP = Regex("""\b(?:all|every|everything)\b""")

        /**
         * A message pasted from a group rather than a line typed for Jarvis:
         * several lines, several clock times, or several unit codes. What he
         * types is one short thing; what a class rep posts is a paragraph.
         */
        fun looksPasted(text: String): Boolean {
            val lines = text.lines().count { it.isNotBlank() }
            val times = Regex("""\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)\b|\b(?:[01]?\d|2[0-3])[:.][0-5]\d\b""", RegexOption.IGNORE_CASE).findAll(text).count()
            val units = Regex("""\b[A-Za-z]{4}\s?-?\s?\d{3}\b""").findAll(text).count()
            return lines >= 3 || (times >= 2 && units >= 1) || (text.length > 160 && lines >= 2)
        }

        /** "05:30" today, "tomorrow 05:30", "Friday 07:00" — the label after a save. */
        fun whenLabel(at: ZonedDateTime, now: ZonedDateTime): String {
            val clock = String.format(Locale.ROOT, "%02d:%02d", at.hour, at.minute)
            val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
            return when {
                days == 0L -> clock
                days == 1L -> "tomorrow $clock"
                days < 7L -> "${at.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)} $clock"
                else -> "${at.dayOfMonth} ${at.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)} $clock"
            }
        }

        /**
         * When a reminder with no clock time fires — from what Jarvis knows,
         * not a fixed hour (2026-09-21: "wake me up tomorrow" landed at 09:00,
         * in the middle of a class).
         *
         *  - "Wake up": the routine's wake time for that day — earlier for a
         *    07:00 class or the gym.
         *  - "this evening" / "tonight" / "afternoon" / "morning": the part of
         *    the day, the morning being half an hour after he is up.
         *  - otherwise 09:00 — unless a class is running then, in which case
         *    five minutes after it ends.
         *
         * A time already past today, with no date said, is tomorrow's.
         */
        fun fireAt(capture: Capture, now: ZonedDateTime, routine: Routine = Routine(), slots: List<CachedSlot> = emptyList()): ZonedDateTime {
            fun on(date: LocalDate): ZonedDateTime {
                // A stated routine's wake time; else the one fact there is — the
                // first class that day, 75 minutes before it; else a plain 07:00,
                // which the saved label shows so it can be corrected.
                val wake =
                    RoutinePlanner.wakeTime(routine, slots, date, now.zone)
                        ?: ScheduleEngine.today(slots, date.atStartOfDay(now.zone).plusHours(12)).firstOrNull()?.start?.toLocalTime()?.minusMinutes(75)
                        ?: DEFAULT_WAKE
                val time =
                    capture.time
                        ?: when {
                            capture.title == "Wake up" -> wake
                            capture.daypart == "morning" -> wake.plusMinutes(30)
                            capture.daypart == "afternoon" -> LocalTime.of(14, 0)
                            capture.daypart == "evening" || capture.daypart == "night" -> LocalTime.of(20, 0)
                            else -> clearOfClasses(LocalTime.of(9, 0), date, slots, now.zone)
                        }
                return LocalDateTime.of(date, time).atZone(now.zone)
            }
            val date = capture.date ?: now.toLocalDate()
            var at = on(date)
            if (capture.date == null && !at.isAfter(now)) at = on(date.plusDays(1))
            return at
        }

        /** With no routine and no class that day, an alarm with no time is this. */
        val DEFAULT_WAKE: LocalTime = LocalTime.of(7, 0)

        /** [time], or five minutes after the class that would be running then. */
        private fun clearOfClasses(time: LocalTime, date: LocalDate, slots: List<CachedSlot>, zone: java.time.ZoneId): LocalTime {
            val busy =
                ScheduleEngine.today(slots, date.atTime(time).atZone(zone)).firstOrNull { !it.start.toLocalTime().isAfter(time) && it.end.toLocalTime().isAfter(time) }
                    ?: return time
            return busy.end.toLocalTime().plusMinutes(5)
        }
    }
}
