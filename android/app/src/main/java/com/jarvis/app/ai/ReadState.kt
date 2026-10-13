package com.jarvis.app.ai

import com.jarvis.app.data.local.HeardMessage

/**
 * Which brain has read a line, and which may (2026-10-09, dual-brain M1). The phone must be whole on
 * its own: a line the Dell could not read — off, unreachable, over its cap, a model error — is the
 * phone model's at once; one the Dell was asked about and never answered is the phone's after
 * [MessageMind.DELL_FIRST_MS]; one the Dell read is never read again. The phone tries a line at most
 * [PHONE_TRIES] times and leaves it "failed" after that: nothing vanishes silently, nothing retries
 * forever. Pure: the worker and the intake write the outcomes, this decides.
 */
object ReadState {
    const val ASKED = "asked"
    const val READ = "read"
    const val SKIPPED = "skipped"
    const val FAILED = "failed"

    /** The phone model's tries per line. */
    const val PHONE_TRIES = 2

    /** A day: older lines are not news any more. */
    const val MAX_AGE_MS = 24 * 60 * 60_000L

    /** Before the call to the Dell: asked, now. */
    fun dellAsked(h: HeardMessage, nowMs: Long): HeardMessage = h.copy(dellOutcome = ASKED, dellAt = nowMs)

    /**
     * After the call: [skipped] the Dell's reason when it read nothing, [error] when the call failed,
     * [applied] when its reading went through [com.jarvis.app.brain.MessageIntake.applyModel].
     */
    fun dellAnswered(h: HeardMessage, skipped: String?, error: Throwable?, applied: Boolean): HeardMessage =
        when {
            error != null -> h.copy(dellOutcome = FAILED)
            skipped != null -> h.copy(dellOutcome = SKIPPED)
            else -> h.copy(dellOutcome = READ, modelAsked = h.modelAsked || applied)
        }

    /**
     * The Dell reads it again now it is back (2026-10-13): it failed or never answered (asked over a quarter hour
     * ago), the line said something worth a read, and nothing has acted on it yet — the phone's model left it as
     * news, or never read it.
     */
    fun dellRetry(h: HeardMessage, nowMs: Long): Boolean {
        val missed = h.dellOutcome == FAILED || (h.dellOutcome == ASKED && nowMs - (h.dellAt ?: 0L) > 15 * 60_000L)
        val open = h.phoneOutcome != READ || h.kind in setOf("FYI", "NOISE")
        return missed && open && nowMs - h.at in 0..MAX_AGE_MS
    }

    /** Before the phone's model reads it: one more try. */
    fun phoneTrying(h: HeardMessage): HeardMessage = h.copy(phoneTries = h.phoneTries + 1)

    /** After: read (a reading landed) or failed (no label, or the model threw). */
    fun phoneAnswered(h: HeardMessage, read: Boolean): HeardMessage =
        if (read) h.copy(phoneOutcome = READ, modelAsked = true) else h.copy(phoneOutcome = FAILED)

    /** May the phone's model read [h] now? The rules' filters (kind, via, signal) are [MessageMind.waiting]'s. */
    fun phoneMayRead(h: HeardMessage, nowMs: Long): Boolean {
        val age = nowMs - h.at
        if (h.modelAsked || h.dellOutcome == READ || h.phoneOutcome == READ) return false
        if (h.phoneTries >= PHONE_TRIES || age !in 0..MAX_AGE_MS) return false
        return when (h.dellOutcome) {
            // The Dell could not read it: no reason to wait.
            SKIPPED, FAILED -> true
            // Asked and never answered: the Dell's time is up.
            ASKED -> h.dellAt?.let { nowMs - it >= MessageMind.DELL_FIRST_MS } ?: (age >= MessageMind.DELL_FIRST_MS)
            // Never sent (kept on the phone, no sign-in) — or about to be: the same window from the line's own time.
            else -> age >= MessageMind.DELL_FIRST_MS
        }
    }
}
