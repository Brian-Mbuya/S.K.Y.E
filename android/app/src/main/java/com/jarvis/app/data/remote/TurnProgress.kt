package com.jarvis.app.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * What Jarvis is doing, while he is doing it.
 *
 * "Jarvis is thinking…" was shown for a 300ms lookup and for a twenty-second
 * turn that ran six tools, so it told the user nothing — least of all whether
 * anything was still happening. The server records each stage as it begins;
 * this reads them back while the reply is still in flight.
 *
 * Display only, and it says so in its failure behaviour: a poll that fails is
 * swallowed and retried. The answer must never depend on this succeeding.
 */
suspend fun followTurn(
    api: JarvisApi,
    authorization: String,
    turnId: String,
    onUpdate: (List<String>) -> Unit,
) {
    // Long enough not to hammer the Dell, short enough that a stage change is
    // visible while it is still the current stage.
    val interval = 600L
    while (currentCoroutineContext().isActive) {
        delay(interval)
        val board =
            try {
                api.turnProgress(authorization, turnId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The board is missing, the server is older, the link blinked:
                // none of it is worth telling the user about while they are
                // waiting on an answer that is still coming.
                null
            }
        if (board != null) {
            onUpdate(board.steps.map { it.label })
            if (board.done) return
        }
    }
}

/**
 * Follow a durable job until it settles.
 *
 * A turn that outgrew its request comes back as an acknowledgement and a job
 * id. This watches that job so the answer lands in the conversation the user is
 * already looking at, rather than only appearing on the next sync.
 *
 * Slower than the turn poll on purpose: a job runs for minutes, and asking
 * every half-second says nothing new while costing the Dell a request each time.
 * Failures are swallowed and retried — losing the connection while a job runs
 * must not look like the job failing.
 */
suspend fun followJob(
    api: JarvisApi,
    authorization: String,
    jobId: String,
    onUpdate: (JobDto) -> Unit,
): JobDto? {
    val interval = 3_000L
    while (currentCoroutineContext().isActive) {
        delay(interval)
        val job =
            try {
                api.job(authorization, jobId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        if (job != null) {
            onUpdate(job)
            if (job.settled) return job
        }
    }
    return null
}
