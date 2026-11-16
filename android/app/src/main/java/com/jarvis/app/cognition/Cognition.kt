package com.jarvis.app.cognition

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.ai.MessageMind
import com.jarvis.app.ai.ReadState
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.PredictionReview

/**
 * The silent brain, one worker tick at a time (dual brain M2, 2026-10-09). It finds what is worth
 * thinking about — message lines the phone's model should read (the Dell first: a line is queued only
 * once [ReadState] says the Dell skipped it, failed, or never answered), and kinds of prediction wrong
 * three times running — queues each once, and runs what the [Gate] allows: the cheap reviews at
 * once, the model's reads a few a tick and only when the phone can afford them. Every job ends done,
 * failed (out of tries) or expired, and stays on the record a week.
 */
object Cognition {
    private const val TAG = "JarvisCognition"

    /** Model jobs per tick: a few seconds each on his phone. */
    const val MODEL_PER_TICK = 4

    /** A message is not news after a day; a review stays worth doing for two. */
    const val MESSAGE_TTL_MS = ReadState.MAX_AGE_MS
    const val REVIEW_TTL_MS = 2L * 24 * 60 * 60_000L

    /** What the phone can afford now, from the context and the system. */
    fun conditions(context: Context, ctx: JarvisContext, nowMs: Long): Conditions {
        val thermal =
            if (Build.VERSION.SDK_INT >= 29) runCatching { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus }.getOrNull() else null
        val present = runCatching { (context.applicationContext as com.jarvis.app.JarvisApp).container.brainModel.present }.getOrDefault(true)
        return Conditions(nowMs, ctx.battery?.pct, ctx.battery?.charging == true, thermal, ctx.attention.value, modelPresent = present)
    }

    /** One tick: queue what is new, run what may run. Returns how many jobs ended this tick. */
    suspend fun tick(app: JarvisApp, ctx: JarvisContext, nowMs: Long = System.currentTimeMillis()): Int {
        val c = app.container
        val db = c.database
        // 1. What is worth thinking about.
        val lines =
            if (c.brainModel.present) MessageMind.waiting(c.messages.since(nowMs - MESSAGE_TTL_MS), nowMs).map { m ->
                Job.of(Job.MESSAGE_READ, m.id, nowMs, expiresAt = m.at + MESSAGE_TTL_MS, needsModel = true, maxTries = ReadState.PHONE_TRIES)
            } else emptyList()
        val ledger =
            runCatching {
                val since = nowMs - 60L * 24 * 60 * 60_000L
                listOf(EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_WRONG, EventType.PREDICTION_REVIEWED).flatMap { db.eventDao().ofType(it, since) }
            }.getOrDefault(emptyList())
        val reviews = PredictionReview.due(ledger).map { (kind, since) -> Job.of(Job.PREDICTION_REVIEW, "$kind:$since", nowMs, expiresAt = nowMs + REVIEW_TTL_MS, needsModel = false, maxTries = 1) }
        // The morning brief in its own words, once a morning before noon, for the facts as they stand (roadmap M6).
        val brief =
            runCatching {
                val day = ctx.now.toLocalDate()
                val facts = com.jarvis.app.brain.Briefing.morningBody(ctx)
                val noon = day.atTime(12, 0).atZone(ctx.now.zone).toInstant().toEpochMilli()
                // The P4 first (2026-10-22: "make the p4 create the briefs"): no phone model needed, a few tries as the
                // Dell comes and goes; Gemma only for a morning the P4 has not written.
                val dell =
                    if (ctx.now.hour in 3..10 && !com.jarvis.app.ai.BriefWriter.askedDell(app, day, facts)) {
                        listOf(Job.of(Job.BRIEF_DELL, "$day:${facts.hashCode()}", nowMs, expiresAt = noon, needsModel = false, maxTries = 3))
                    } else emptyList()
                val gemma =
                    if (c.brainModel.present && ctx.now.hour in 3..10 && !com.jarvis.app.ai.BriefWriter.tried(app, day, facts) && com.jarvis.app.ai.BriefWriter.by(app, day, facts) != com.jarvis.app.ai.BriefWriter.BY_P4) {
                        listOf(Job.of(Job.BRIEF_WRITE, "$day:${facts.hashCode()}", nowMs, expiresAt = noon, needsModel = true, maxTries = 1))
                    } else emptyList()
                dell + gemma
            }.getOrDefault(emptyList())
        // Saturday evening's weekly brief, by the P4 (2026-10-22).
        val week =
            runCatching {
                val facts = com.jarvis.app.ai.WeeklyBrief.facts(ctx)
                val of = com.jarvis.app.ai.WeeklyBrief.weekOf(ctx.now)
                if (com.jarvis.app.ai.WeeklyBrief.due(ctx.now) && facts.isNotEmpty() && !com.jarvis.app.ai.WeeklyBrief.asked(app, of, facts)) {
                    val end = of.plusDays(7).atTime(23, 59).atZone(ctx.now.zone).toInstant().toEpochMilli()
                    listOf(Job.of(Job.BRIEF_WEEK, "$of:${facts.hashCode()}", nowMs, expiresAt = end, needsModel = false, maxTries = 3))
                } else emptyList()
            }.getOrDefault(emptyList())
        // The student head, trained once a night (00:00–05:00) on his answers (roadmap M4); no model needed.
        val head =
            if (ctx.now.hour in 0..4) listOf(Job.of(Job.HEAD_TRAIN, ctx.now.toLocalDate().toString(), nowMs, expiresAt = ctx.now.toLocalDate().atTime(6, 0).atZone(ctx.now.zone).toInstant().toEpochMilli(), needsModel = false, maxTries = 1))
            else emptyList()
        val jobs = c.jobs.change { Queue.prune(Queue.expire(Queue.add(it, reviews + brief + week + head + lines), nowMs), nowMs) }

        // 2. What may run now.
        val gate = conditions(app, ctx, nowMs)
        var ended = 0
        for (job in Queue.next(jobs, gate, MODEL_PER_TICK)) {
            c.jobs.update(job.id) { Queue.trying(it) }
            val (ok, result) =
                runCatching {
                    when (job.type) {
                        Job.PREDICTION_REVIEW -> {
                            val kind = job.key.substringBeforeLast(':')
                            val since = job.key.substringAfterLast(':').toLong()
                            val f = PredictionReview.review(ledger, kind, since)
                            EventLog.record(db, EventType.PREDICTION_REVIEWED, kind, PredictionReview.logged(f), outcome = "probation", at = nowMs)
                            true to "$kind on probation: ${f.text}"
                        }
                        Job.HEAD_TRAIN -> {
                            val m = com.jarvis.app.ai.StudentHead.nightly(app, c.labels.labels(), nowMs)
                            true to (m?.let { "head: ${it.labels} answers + ${it.seeded} seed, seed held out ${it.seedRight}/${it.seedHeldOut}, his held out head ${it.heldOutRight}/${it.heldOut} vs model ${it.modelRight}/${it.heldOut}" } ?: "no new head")
                        }
                        // A Dell that didn't answer is a try used; one that answered (written or refused) is done.
                        Job.BRIEF_DELL ->
                            if (com.jarvis.app.ai.BriefWriter.writeOnDell(app, ctx)) true to "written by the P4"
                            else (com.jarvis.app.ai.BriefWriter.askedDell(app, ctx.now.toLocalDate(), com.jarvis.app.brain.Briefing.morningBody(ctx))) to "P4: ${com.jarvis.app.ai.BriefWriter.lastNote(app)}"
                        Job.BRIEF_WEEK ->
                            if (com.jarvis.app.ai.WeeklyBrief.write(app, ctx)) true to "weekly written by the P4" else true to "weekly: the lines are the brief"
                        Job.BRIEF_WRITE ->
                            if (com.jarvis.app.ai.BriefWriter.write(app, ctx)) true to "written" else true to "template: ${com.jarvis.app.ai.BriefWriter.lastNote(app)}"
                        Job.MESSAGE_READ ->
                            when (MessageMind.readLine(app, job.key, nowMs)) {
                                true -> true to "read"
                                false -> false to "no reading"
                                // Read meanwhile (the Dell answered late), or gone: nothing left to do.
                                null -> true to "nothing to read"
                            }
                        else -> false to "unknown job type ${job.type}"
                    }
                }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message?.take(80)}" }
            val after = c.jobs.change { list -> list.map { if (it.id == job.id) Queue.ended(it, ok, result, nowMs) else it } }.firstOrNull { it.id == job.id }
            if (after?.state != Job.QUEUED) ended++
            Log.i(TAG, "${job.id}: ${after?.state} — $result")
        }
        return ended
    }
}
