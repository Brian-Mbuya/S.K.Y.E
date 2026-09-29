package com.jarvis.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.NudgeFeedbackIn
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * `goAsync()` with a deadline Jarvis keeps (2026-09-29).
 *
 * A broadcast in the foreground queue has 10 seconds; Jarvis is the launcher, so its
 * process is always in the foreground. Four times on 28 Sep a swipe on a nudge ran the
 * Dell's round trips inside the receiver while the Dell was asleep, the connect timeouts
 * ran past the deadline, Android declared Jarvis not responding — and at 20:56 dropped it
 * as the home screen. Now the receiver says it is done at [deadlineMs] whatever happens;
 * the work itself carries on in the process (it is never cut half-written), and anything
 * that needs the network goes to WorkManager, not here.
 */
internal fun BroadcastReceiver.goAsyncBounded(tag: String, deadlineMs: Long = RECEIVER_DEADLINE_MS, block: suspend CoroutineScope.() -> Unit) {
    val pending = goAsync()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val work =
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(tag, "receiver work failed", e)
            }
        }
    scope.launch {
        if (withTimeoutOrNull(deadlineMs) { work.join() } == null) Log.w(tag, "receiver still busy at ${deadlineMs} ms; finishing the broadcast, the work carries on")
        runCatching { pending.finish() }
    }
}

/** Under the 10 s foreground broadcast limit, with room for a slow main thread. */
internal const val RECEIVER_DEADLINE_MS = 7_000L

/**
 * What a swipe or a button told Jarvis, taken to the Dell when there is a network — off the
 * receiver, retried with backoff, idempotent on the decision id there.
 */
class FeedbackSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        val token = container.settings.token.first()
        if (token.isBlank()) return Result.success()
        val api = container.api(container.settings.baseUrl.first())
        val auth = "Bearer $token"
        return try {
            com.jarvis.app.sensors.SensorWorker.syncDecisions(container, api, auth)
            val id = inputData.getString(KEY_ID)
            val response = inputData.getString(KEY_RESPONSE)
            // Decisions the Dell made itself (before the phone did) still take feedback there.
            if (id != null && response != null) runCatching { api.nudgeFeedback(auth, id, NudgeFeedbackIn(response)) }
            Result.success()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (runAttemptCount < 5) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_RESPONSE = "response"

        fun enqueue(context: Context, id: String? = null, response: String? = null) {
            val request =
                OneTimeWorkRequestBuilder<FeedbackSyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .setInputData(workDataOf(KEY_ID to id, KEY_RESPONSE to response))
                    .build()
            // One per decision: two quick swipes are two answers, each sent once.
            WorkManager.getInstance(context).enqueueUniqueWork("jarvis-feedback-${id ?: "sync"}", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
