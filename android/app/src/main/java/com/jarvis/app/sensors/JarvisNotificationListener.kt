package com.jarvis.app.sensors

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ContextEventIn
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * M-Pesa, and only M-Pesa (v5 3d).
 *
 * Bound by the OS once the owner grants notification access and turns the
 * M-Pesa signal on (off by default). A notification that parses as an M-Pesa
 * message becomes one `finance` row — the amount, the direction and, when
 * the message carried one, the balance. The message text is read here and
 * goes no further; every other app's notification is ignored entirely.
 * Nothing is decided here: the row is queued on the outbox and sent by the
 * sensor worker like every other reading.
 */
class JarvisNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = applicationContext as? JarvisApp ?: return
        if (sbn.packageName == app.packageName) return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text =
            (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()
                .orEmpty()
        val money = Mpesa.parse(sbn.packageName, title, text) ?: return
        val now = Instant.ofEpochMilli(sbn.postTime).toString()
        scope.launch {
            val store = app.container.sensors
            if (!store.isEnabled(Sensor.MPESA)) return@launch
            app.container.outbox.queueContext(
                ContextEventIn(
                    eventId = UUID.randomUUID().toString(),
                    source = "finance",
                    type = "mpesa",
                    occurredAt = now,
                    privacyClass = "financial",
                    features = money,
                    packageName = sbn.packageName,
                )
            )
            SensorWorker.enqueue(app)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** M-Pesa messages, parsed to totals. Pure, so the shapes can be tested on the JVM. */
object Mpesa {
    private val AMOUNT = Regex("""Ksh\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val BALANCE = Regex("""balance is Ksh\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MARKERS = listOf("m-pesa", "mpesa")

    fun looksLikeMpesa(packageName: String, title: String, text: String): Boolean {
        val hay = "$packageName $title $text".lowercase()
        return MARKERS.any { hay.contains(it) } && AMOUNT.containsMatchIn(text)
    }

    /** Amount, direction and balance — numbers only. The text never leaves this function. */
    fun parse(packageName: String, title: String, text: String): JsonObject? {
        if (!looksLikeMpesa(packageName, title, text)) return null
        val amount = AMOUNT.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: return null
        val balance = BALANCE.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        val low = text.lowercase()
        val direction =
            when {
                low.contains("received") || low.contains("you have received") -> "in"
                low.contains("sent to") || low.contains("paid to") || low.contains("withdraw") ||
                    low.contains("bought") || low.contains("airtime") -> "out"
                else -> "unknown"
            }
        val map =
            mutableMapOf<String, JsonPrimitive>(
                "amount_kes" to JsonPrimitive(amount),
                "direction" to JsonPrimitive(direction),
            )
        if (balance != null) map["balance_kes"] = JsonPrimitive(balance)
        return JsonObject(map)
    }
}
