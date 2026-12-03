package com.jarvis.app.brain

import com.jarvis.app.di.AppContainer
import java.io.PrintWriter
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first

/**
 * Everything Jarvis believes about his day, as text, for `adb shell dumpsys activity service
 * com.jarvis.app/.watch.WatchLinkService` (2026-10-09, the whole-system audit). It goes to the USB cable
 * and nowhere else: titles, places and messages may be in it, so it is never uploaded or logged. One
 * read of the same context every surface reads, so what it shows is what he sees.
 */
object Dump {
    private val CLOCK = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

    suspend fun write(c: AppContainer, out: PrintWriter, now: ZonedDateTime = ZonedDateTime.now()) {
        val zone = now.zone
        val nowMs = now.toInstant().toEpochMilli()
        val db = c.database
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(CLOCK)
        fun t(z: ZonedDateTime?) = z?.withZoneSameInstant(zone)?.format(CLOCK) ?: "—"
        fun section(name: String) = out.println("\n== $name")

        out.println("SKYE ${com.jarvis.app.AppVersion.name(c.appContext)} (${com.jarvis.app.BuildConfig.GIT_SHA.take(12)}) at ${t(now)}")
        // The watchdog's own record, read before the context so it prints even when the context build fails.
        com.jarvis.app.sensors.HealthRecord.read(c.appContext).let { r -> out.println("  health ${r?.let { "${t(it.at)} ${it.trigger} ok=${it.ok} failedRuns=${it.failedRuns} err=${it.error} findings=${it.findings} unknown=${it.unknownStreak} tried=${it.attempts}" } ?: "no record"}") }
        val ctx = runCatching { c.context.build(now) }.getOrElse { out.println("context failed: $it"); return }

        section("NOW")
        out.println("  state ${ctx.state} · place ${ctx.place} since ${ctx.placeAt?.let { t(it) }} · up ${ctx.upNow} · wake ${ctx.wake} · bed ${ctx.bedtime} · usual wake ${ctx.plan.usualWake} (late ${ctx.plan.lateWake})")
        out.println("  assessment sleep=${ctx.assessment.sleep.value} movement=${ctx.assessment.movement.value} activity=${ctx.assessment.activity.value} attention=${ctx.attention.value}")
        out.println("  fix ${ctx.fix?.let { "±${it.accuracyM} m ${it.provider} ${(nowMs - it.atMillis) / 60_000L} min old" }} · wifi ${ctx.wifi} · battery ${ctx.battery?.pct}% charging ${ctx.battery?.charging}")
        ctx.situation?.let { out.println("  situation occupiedBy=${it.occupiedBy} commitment=${it.commitment?.name} still=${it.stillThere}") }

        section("CLASSES TODAY (timetable with accepted changes)")
        safe(out, "classes") { ScheduleEngine.today(ClassChanges.apply(ctx.slots, now.toLocalDate(), ctx.changes), now) }?.forEach {
            out.println("  ${it.code} ${t(it.start)}–${it.end.toLocalTime()} ${it.venue}")
        }
        ctx.nextClass?.let { out.println("  NEXT ${it.id} ${it.state} leave ${t(it.leaveAt)} travel ${it.travel.minutes}m (${it.travel.basis}) from ${it.departurePlace}") }

        section("SCHEDULE CHANGES (last 7 days on)")
        safe(out, "changes") { db.scheduleChangeDao().from(now.toLocalDate().minusDays(7).toString()) }
            ?.forEach { out.println("  #${it.id} ${it.status} ${it.kind} ${it.unit} ${it.date} ${it.time ?: ""}–${it.endTime ?: ""} ${it.venue ?: ""} (${it.source}, ${"%.2f".format(it.confidence)}) «${it.excerpt.take(70)}»") }

        section("CALENDAR")
        ctx.calendar.forEach { out.println("  ${t(it.start)}–${it.end.toLocalTime()} busy=${it.busy} allDay=${it.allDay} «${it.title}» ${it.location ?: ""} [${it.calendar}]") }

        section("ROUTINE TODAY (as replanned)")
        ctx.routineToday.forEach { out.println("  ${it.key} ${t(it.start)}–${it.end?.toLocalTime()} «${it.title}» ${it.place ?: ""} · ${it.note ?: ""}") }

        section("HIS ROUTINE (as stored)")
        out.println("  " + ctx.routine.toJson().toString().take(3000))

        section("UPCOMING (what HOME reads)")
        safe(out, "upcoming") { com.jarvis.app.ui.Headlines.upcoming(ctx) }?.take(14)?.forEach { out.println("  ${it.kind} ${it.key ?: ""} ${t(it.start)}–${it.end?.toLocalTime()} «${it.title}» ${it.venue ?: ""}") }

        section("TODAY (Skye's plan)")
        safe(out, "today") { DayTick.build(c.appContext, ctx).plan.entries }?.forEach { e ->
            out.println("  ${e.start.toLocalTime()}–${e.end.toLocalTime()} ${e.kind} «${e.title}»${if (e.placed) " · Skye · ${e.why}" else ""}")
        }
        section("TOMORROW (Skye's plan, as Tasks shows it)")
        safe(out, "tomorrow") { DayTick.tomorrow(c.appContext, ctx).plan.entries }?.forEach { e ->
            out.println("  ${e.start.toLocalTime()}–${e.end.toLocalTime()} ${e.kind} «${e.title}»${if (e.placed) " · Skye · ${e.why}" else ""}")
        }
        section("AHEAD (two things that cannot both happen, next 72 h)")
        safe(out, "collisions") { Collisions.find(com.jarvis.app.ui.Headlines.upcoming(ctx), now) }?.let { found ->
            val noted = CollisionsNoted.ids(c.appContext)
            if (found.isEmpty()) out.println("  none")
            found.forEach { out.println("  ${it.kind} w${it.weight}${if (it.id in noted) " (noted)" else ""} «${it.title}» ${it.detail}") }
        }

        section("FILMS")
        safe(out, "films") { com.jarvis.app.ai.FilmBook.lines(c.appContext) }?.forEach { out.println("  $it") }
        section("OFFERS")
        ctx.suggestions.forEach { out.println("  ${it.id} ${t(it.start)}–${it.end.toLocalTime()} «${it.title}» ${it.place ?: ""} · ${it.why} (${"%.2f".format(it.score)})") }
        safe(out, "picks") { DayOptimizer.picks(c.appContext, now.toLocalDate()) }?.forEach { out.println("  taken: $it") }
        safe(out, "moves") { PlanMoves.moves(c.appContext, now.toLocalDate()) }?.forEach { (k, v) -> out.println("  moved by him: $k → $v") }

        section("INTERVENTIONS")
        ctx.interventions.forEach { out.println("  ${it.id} ${it.type}/${it.status} L${it.level} ${it.urgency} «${it.title}» ${it.body.take(120)}") }
        safe(out, "open") { db.interventionDao().open() }?.forEach { out.println("  open row ${it.id} ${it.status} L${it.level} response=${it.response} updated ${t(it.updatedAt)}") }

        section("REMINDERS ON THE PHONE")
        safe(out, "reminders") { db.reminderDao().all() }?.sortedBy { it.fireAt }?.forEach { out.println("  ${it.id.take(28)} ${it.kind} ${t(it.fireAt)} «${it.title.take(70)}» exact=${it.exact}") }
        // Each alarm's trail (2026-10-19): asked, armed and checked, fired, rang, answered.
        safe(out, "alarm trail") { com.jarvis.app.notifications.AlarmTrail.recent(c.appContext, nowMs - 48 * 60 * 60_000L) }?.take(10)
            ?.forEach { out.println("  trail ${com.jarvis.app.notifications.AlarmTrail.line(it, now.zone).take(220)}") }

        section("TASKS · COURSEWORK · DEADLINES")
        ctx.tasks.forEach { out.println("  task ${it.id.take(8)} ${it.status} «${it.title}»") }
        ctx.coursework.forEach { out.println("  coursework «${it.title}» ${CourseworkBook.meta(it, now.toLocalDateTime())}") }
        ctx.deadlines.forEach { out.println("  deadline ${it.assessmentDate} ${it.dueTime ?: ""} ${it.courseCode} ${it.kind} ${it.title ?: ""}") }
        safe(out, "errands") { db.errandDao().open() }?.forEach { out.println("  errand ${it.id.take(8)} «${it.title}» place=${it.place} window=${it.windowStart}–${it.windowEnd}") }

        section("ONE LEDGER (shadow: nothing reads it yet)")
        safe(out, "ledger") { ThingsShadow.build(c, c.appContext, ctx) }?.let { l ->
            out.println("  ${l.things.size} things · ${l.findings.size} disagreements · ${ThingsShadow.cleanSince(c.appContext)?.let { "clean since $it" } ?: "not clean yet"}")
            l.findings.forEach { out.println("  ! ${it.kind} ${it.line}") }
            l.things.forEach { th -> out.println("  ${th.type} ${th.status} ${th.at?.let { a -> t(a) } ?: "no time"} «${th.title.take(50)}» from=${th.from.sorted().joinToString("+")} alarms=${th.alarms.size}${if (th.slot != null) " slot" else ""}") }
        }

        section("PLACES (24 h of readings, changes only)")
        safe(out, "wifi prints") {
            val book = WifiPrints.read(c.appContext)
            val seen = com.jarvis.app.sensors.Sensors.wifiSeen(c.appContext)
            // Counts only: the identifiers themselves stay on the phone, unprinted.
            out.println("  wifi prints " + book.entries.joinToString { (p, m) -> "$p=${m.count { it.value >= WifiPrints.MIN_SEEN }}/${m.size}" } + " · around ${seen?.around?.size} joined ${seen?.connected != null} · says ${seen?.let { WifiPrints.match(book, it.connected, it.around) }} · motion ${c.sensors.motion.first()?.let { (m, at) -> "$m ${t(at)}" }}")
        }
        var last: String? = null
        safe(out, "readings") { db.readingDao().since("place", nowMs - 24 * 60 * 60_000L) }?.forEach { r ->
            val p = Regex(""""place"\s*:\s*"([^"]+)"""").find(r.json)?.groupValues?.get(1)
            if (p != last) out.println("  ${t(r.at)} $p  ${r.json.take(140)}")
            last = p
        }
        safe(out, "place events") { db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 24 * 60 * 60_000L) }?.forEach { out.println("  event ${t(it.at)} ${it.refId} ${it.context}") }

        section("SESSIONS")
        ctx.sessions.forEach { s -> out.println("  ${s.kind} ${t(s.start)}–${s.end?.let { t(it) } ?: "…"} ${s.place ?: ""} ${"%.2f".format(s.confidence)} ${s.why.joinToString("; ")}") }

        section("PREDICTION")
        out.println("  unusual day ${ctx.unusualDay}")
        out.println("  next place ${ctx.nextPlace?.let { "${it.place} ${"%.2f".format(it.confidence)} n=${it.samples} when=${it.when_} ${it.why.joinToString("; ")}" }}")
        out.println("  next activity ${ctx.nextActivity}")
        out.println("  accuracy ${ctx.predictionAccuracy.joinToString { "${it.kind} ${it.right}/${it.total}" }} · probation ${ctx.probation}")

        section("BODY")
        out.println("  steps ${ctx.bodySteps?.let { "${it.total} (${it.split})" }} · watch ctx ${ctx.watch.stepsToday} · resting ${ctx.restingPulse} usual ${ctx.usualResting} · home since ${ctx.homeSince?.let { t(it) }}")
        ctx.sleepNights.takeLast(4).forEach { out.println("  night ${it.date} ${it.bed}–${it.wake} ${it.minutes} min") }
        // Each source on its own, to judge them against each other (2026-10-12: phone over watch).
        for (src in listOf("phone", "watch")) {
            safe(out, "nights $src") { com.jarvis.app.sensors.BodyLog.nights(c.appContext, src) }?.takeLast(5)?.forEach { out.println("    $src ${it.date} ${it.bed}–${it.wake} ${it.minutes} min") }
        }
        safe(out, "pulse") { com.jarvis.app.sensors.BodyLog.pulse(c.appContext, now.toLocalDate()) }?.let { p ->
            out.println("  pulse log today: ${p.size} readings" + (p.takeIf { it.isNotEmpty() }?.let { l -> " · max ${l.maxOf { it.second }} at %02d:%02d".format(l.maxBy { it.second }.first / 60, l.maxBy { it.second }.first % 60) + " · last ${l.takeLast(6).joinToString { (m, b) -> "%02d:%02d %d".format(m / 60, m % 60, b) }}" } ?: ""))
            // The pulse at each place today, to judge a gym visit by (2026-10-14: was 12:55–13:23 at GYM training?).
            val startOfDay = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            val changes = safe(out, "stays") { db.eventDao().ofType(EventType.PLACE_CHANGED, startOfDay) }.orEmpty().filter { it.refId != null }.sortedBy { it.at }
            changes.forEachIndexed { i, e ->
                val until = changes.getOrNull(i + 1)?.at ?: nowMs
                fun minute(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }
                val inStay = p.filter { (m, _) -> m in minute(e.at)..minute(until) }.map { it.second }
                out.println("  stay ${e.refId} ${t(e.at)}–${t(until)} pulse " + (inStay.takeIf { it.isNotEmpty() }?.let { "${it.min()}–${it.max()} (${it.size} readings)" } ?: "none") + if (e.refId.equals("GYM", true)) " · training bar ${GymConfirm.trainingPulse(ctx.usualResting)}" else "")
            }
        }
        safe(out, "spots") { c.sensors.spots.first() }?.forEach { out.println("  spot «${it.label}» ${it.place} r=${it.radiusM}") }

        // Messages, by outcome (15 Oct brief: a notification counted is not a message understood).
        section("MESSAGES (24 h)")
        safe(out, "messages") { c.messages.since(nowMs - 24 * 60 * 60_000L) }?.let { ms ->
            out.println("  ${ms.size} lines · " + ms.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key} ${it.value}" })
            out.println("  model reads: dell ${ms.count { it.readBy == "dell" }} · phone ${ms.count { it.readBy == "phone" }} · waiting on a brain ${ms.count { !it.modelAsked && it.kind == "FYI" && it.dellOutcome == null }}")
            ms.filter { it.kind.startsWith("FAILED") }.takeLast(5).forEach { m -> out.println("  failed ${m.id} ${t(m.at)} ${m.pkg} try ${m.phoneTries}: ${m.summary}") }
        }

        // The background ticks (Brief v2: "log the gap between ticks and show it in diagnostics").
        section("TICKS (24 h)")
        safe(out, "ticks") { db.readingDao().since("extra", nowMs - 24 * 60 * 60_000L).map { it.at }.sorted() }?.let { ticks ->
            val gaps = ticks.zipWithNext().map { (a, b) -> b - a }
            out.println("  ${ticks.size} ticks · longest gap ${(gaps.maxOrNull() ?: 0L) / 60_000L} min · median ${(gaps.sorted().getOrNull(gaps.size / 2) ?: 0L) / 60_000L} min")
            com.jarvis.app.ai.Nightly.holes(ticks, nowMs - 24 * 60 * 60_000L, nowMs).forEach { (a, z) -> out.println("  quiet ${t(a)}–${t(z)} (${(z - a) / 60_000L} min)") }
        }

        section("WATCH")
        out.println("  connected ${ctx.watch.connected} battery ${ctx.watch.batteryPct} hr ${ctx.watch.heartRate} (${ctx.watch.heartRateSource}) seen ${ctx.watch.lastSeenAt?.let { t(it) }} lost ${ctx.watch.linkLostAt?.let { t(it) }} offWrist ${ctx.watch.offWristAt?.let { t(it) }}")
        c.watch.journal().takeLast(30).forEach { out.println("  $it") }

        section("MONEY")
        ctx.money?.let { m -> out.println("  today ${m.today.spentKes}/${m.today.budgetKes} · week ${m.week.spentKes}/${m.week.budgetKes} · balance ${m.position.balanceKes} · fuliza ${m.position.fulizaOutstandingKes}") }
        safe(out, "ledger") { db.ledgerDao().since(nowMs - 3 * 24 * 60 * 60_000L) }?.takeLast(15)?.forEach { out.println("  ${t(it.at)} $it") }

        section("BACKGROUND THINKING")
        // The voice and the P4 as the phone sees them (2026-10-19).
        out.println("  voice none · brief none (removed 2026-11-21)")
        out.println("  p4 " + (com.jarvis.app.ai.P4State.read(c.appContext)?.let { com.jarvis.app.ai.P4State.line(it) } ?: "not read yet"))
        // The phone's model: there or not, where it ran; each job with why it has or has not run (15 Oct brief).
        out.println("  model file " + (if (c.brainModel.present) "present (${c.brainModel.file.length() / 1_000_000} MB)" else "MISSING: model jobs wait, never fail") + (c.brainModel.backend?.let { " · loaded on $it from ${c.brainModel.loadedFile}" } ?: " · not loaded now"))
        val conditions = safe(out, "conditions") { com.jarvis.app.cognition.Cognition.conditions(c.appContext, ctx, nowMs) }
        safe(out, "jobs") { c.jobs.all() }?.takeLast(12)?.forEach { out.println("  job ${it.id.take(48)} tries=${it.tries} · " + (conditions?.let { k -> com.jarvis.app.cognition.Queue.why(it, k) } ?: it.state)) }
        safe(out, "labels") { c.labels.labels() }?.let { ls -> out.println("  labels ${ls.size} (" + ls.groupingBy { it.verdict }.eachCount().entries.joinToString { "${it.key} ${it.value}" } + ")" + (ls.lastOrNull { it.verdict == com.jarvis.app.ai.LabelBook.WRONG }?.let { " · newest wrong: ${it.kind} → ${it.correct ?: "not " + it.notKind}" } ?: "")) }
        safe(out, "label waiting") { c.labels.waitingCount() }?.let { out.println("  readings waiting for his answer $it") }
        safe(out, "student head") { com.jarvis.app.ai.StudentHead.current(c.appContext)?.manifest }.let { m ->
            out.println("  student head " + (m?.let { "${it.labels} answers + ${it.seeded} seed · seed held out ${it.seedRight}/${it.seedHeldOut} · his held out: head ${it.heldOutRight}/${it.heldOut}, model ${it.modelRight}/${it.heldOut}${if (com.jarvis.app.ai.StudentHead.mayOverride(it)) " (may override)" else ""} · " } ?: "not trained yet · ") + (com.jarvis.app.ai.StudentHead.agreement(c.appContext) ?: "no shadow reads"))
        }
        safe(out, "lessons") { c.lessons.all() }?.let { ls -> out.println("  lessons from the P4 ${ls.size}" + (ls.lastOrNull()?.let { " · newest ${it.checkedAt.take(16)}: ${it.phoneKind} → ${it.kind}" } ?: "")) }
        safe(out, "heard") { c.messages.since(nowMs - 24 * 60 * 60_000L) }?.filter { it.kind != "NOISE" }?.takeLast(25)
            ?.forEach { out.println("  heard ${t(it.at)} [${it.kind}/${it.via}] dell=${it.dellOutcome} phone=${it.phoneOutcome} ${it.summary.take(110)}") }

        section("EVENTS (24 h, by type)")
        safe(out, "events") { db.eventDao().since(nowMs - 24 * 60 * 60_000L) }?.groupingBy { it.type }?.eachCount()?.entries?.sortedByDescending { it.value }
            ?.forEach { (k, v) -> out.println("  $k $v") }
        safe(out, "cancels") { db.eventDao().ofType(EventType.REMINDER_CANCELLED, nowMs - 24 * 60 * 60_000L) }?.groupingBy { "${it.refId?.take(40)} ${it.context?.take(60)}" }?.eachCount()
            ?.entries?.sortedByDescending { it.value }?.take(8)?.forEach { (k, v) -> out.println("  cancelled ${v}x $k") }
        section("DECISIONS (24 h, spoken)")
        safe(out, "decisions") { db.decisionDao().since(nowMs - 24 * 60 * 60_000L) }?.filter { it.spoke }?.take(25)?.forEach { out.println("  ${t(it.at)} ${it.action} ${it.response ?: ""}: ${it.reasons.replace("\n", " ").take(120)}") }
        out.flush()
    }

    private inline fun <T> safe(out: PrintWriter, name: String, f: () -> T): T? =
        try {
            f()
        } catch (e: Exception) {
            out.println("  ($name failed: ${e.javaClass.simpleName} ${e.message})")
            null
        }
}
