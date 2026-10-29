package com.jarvis.app.cognition

import com.jarvis.app.brain.AttentionState
import kotlinx.serialization.Serializable

/**
 * The silent brain's work, durable (dual brain M2, 2026-10-09). Background thinking used to be one
 * loop for one job — the phone model reading messages — with its state on the message itself. A
 * second kind of thinking (reviewing predictions that keep failing) makes it worth one small record:
 * what to think about, when it may start, until when it is worth doing, how often it was tried, and
 * how it ended. Nothing here acts: a job's executor goes through the same doors as everything else.
 */
@Serializable
data class Job(
    /** "<type>:<key>": the same thought is never queued twice. */
    val id: String,
    val type: String,
    val key: String,
    val createdAt: Long,
    /** Not before this (a message the Dell may still answer). */
    val notBefore: Long,
    /** Not worth doing after this. */
    val expiresAt: Long,
    /** Needs the phone's model: battery, heat and his hands on the phone gate it. */
    val needsModel: Boolean,
    val state: String = QUEUED,
    val tries: Int = 0,
    val maxTries: Int = 2,
    /** A line: what it found, or why it stopped. */
    val result: String? = null,
    val doneAt: Long? = null,
) {
    companion object {
        const val QUEUED = "queued"
        const val DONE = "done"
        const val FAILED = "failed"
        const val EXPIRED = "expired"

        /** A message line the rules could not place, for the phone's model ([com.jarvis.app.ai.MessageMind]). */
        const val MESSAGE_READ = "message_read"

        /** A kind of prediction wrong three times running ([com.jarvis.app.brain.PredictionReview]). */
        const val PREDICTION_REVIEW = "prediction_review"

        /** The morning brief in J.A.R.V.I.S.'s words, written before he wakes ([com.jarvis.app.ai.BriefWriter], roadmap M6). */
        const val BRIEF_WRITE = "brief_write"

        /** The morning brief written by the P4, with the day's suggestions ([com.jarvis.app.ai.BriefWriter.writeOnDell]). */
        const val BRIEF_DELL = "brief_dell"

        /** Saturday evening's weekly brief, written by the P4 ([com.jarvis.app.ai.WeeklyBrief]). */
        const val BRIEF_WEEK = "brief_week"

        /** Tonight's student head from his answers ([com.jarvis.app.ai.StudentHead], roadmap M4). */
        const val HEAD_TRAIN = "head_train"

        fun of(type: String, key: String, now: Long, notBefore: Long = now, expiresAt: Long, needsModel: Boolean, maxTries: Int = 2) =
            Job("$type:$key", type, key, now, notBefore, expiresAt, needsModel, maxTries = maxTries)
    }
}

/** What the phone can afford right now. */
data class Conditions(
    val nowMs: Long,
    val battery: Int? = null,
    val charging: Boolean = false,
    /** PowerManager's thermal status (0 none … 6 shutdown); null before Android 10. */
    val thermal: Int? = null,
    val attention: AttentionState = AttentionState.INTERRUPTIBLE,
    /** The model file is on the phone (15 Oct brief: a missing model is "unavailable", never a tried-and-failed job). */
    val modelPresent: Boolean = true,
)

/**
 * Whether a job may run now, and if not why (dual brain M2). Expired is final. A job that needs the
 * model also waits for: battery ≥ 30% or the charger; the phone not warm (thermal status below
 * moderate — inference heats a phone in a pocket); and his hands off it (not while he is using the
 * phone or looking at Jarvis, unless it is charging — the model competes with what he is doing for
 * the CPU). Pure.
 */
object Gate {
    const val MIN_BATTERY = 30
    /** PowerManager.THERMAL_STATUS_MODERATE. */
    const val WARM = 2

    sealed interface Verdict
    data object Run : Verdict
    data class Wait(val why: String) : Verdict
    data object Expire : Verdict

    fun check(job: Job, c: Conditions): Verdict {
        if (c.nowMs >= job.expiresAt) return Expire
        if (c.nowMs < job.notBefore) return Wait("not before ${job.notBefore}")
        if (!job.needsModel) return Run
        if (!c.modelPresent) return Wait("the model file is not on the phone")
        if (!c.charging && (c.battery ?: 100) < MIN_BATTERY) return Wait("battery ${c.battery}%")
        if ((c.thermal ?: 0) >= WARM) return Wait("phone warm (thermal ${c.thermal})")
        if (!c.charging && c.attention in setOf(AttentionState.AVAILABLE, AttentionState.EXPECTING_INTERACTION)) return Wait("he is using the phone")
        return Run
    }
}

/**
 * The queue as a list, pure: what to add, what to run next, what to forget. The store
 * ([JobStore]) keeps it on disk; this decides.
 */
object Queue {
    /** Kept this long after it ends, for the log and the screens. */
    const val KEEP_MS = 7L * 24 * 60 * 60_000L

    /** [jobs] with [new] added, unless a job with its id exists in any state. */
    fun add(jobs: List<Job>, new: List<Job>): List<Job> {
        val ids = jobs.map { it.id }.toMutableSet()
        return jobs + new.filter { ids.add(it.id) }
    }

    /** The queued jobs to try now, cheap ones first (no model), oldest first, at most [limit] model jobs. */
    fun next(jobs: List<Job>, c: Conditions, limit: Int): List<Job> {
        val ready = jobs.filter { it.state == Job.QUEUED && Gate.check(it, c) == Gate.Run }
        return ready.filter { !it.needsModel }.sortedBy { it.createdAt } + ready.filter { it.needsModel }.sortedBy { it.createdAt }.take(limit)
    }

    /** Why a queued job has not run, in words, from its own gate (15 Oct brief: "explain why a job has not run"). */
    fun why(job: Job, c: Conditions): String =
        when (job.state) {
            Job.QUEUED ->
                when (val v = Gate.check(job, c)) {
                    Gate.Run -> "ready: runs on the next tick"
                    Gate.Expire -> "past its time: expires on the next tick"
                    is Gate.Wait -> "waiting: ${v.why}"
                }
            else -> job.state + (job.result?.let { ": $it" } ?: "")
        }

    /** Queued jobs past their time, ended as expired. */
    fun expire(jobs: List<Job>, nowMs: Long): List<Job> =
        jobs.map { if (it.state == Job.QUEUED && nowMs >= it.expiresAt) it.copy(state = Job.EXPIRED, doneAt = nowMs, result = "not done in time") else it }

    /** A try begins: counted before the work, so a crash still uses it. */
    fun trying(job: Job): Job = job.copy(tries = job.tries + 1)

    /** A try ended: done with what it found, or failed — for good once out of tries. */
    fun ended(job: Job, ok: Boolean, result: String?, nowMs: Long): Job =
        when {
            ok -> job.copy(state = Job.DONE, result = result, doneAt = nowMs)
            job.tries >= job.maxTries -> job.copy(state = Job.FAILED, result = result, doneAt = nowMs)
            else -> job.copy(result = result)
        }

    /** Ended jobs older than [KEEP_MS] are let go. */
    fun prune(jobs: List<Job>, nowMs: Long): List<Job> = jobs.filter { it.state == Job.QUEUED || nowMs - (it.doneAt ?: it.createdAt) < KEEP_MS }
}
