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
