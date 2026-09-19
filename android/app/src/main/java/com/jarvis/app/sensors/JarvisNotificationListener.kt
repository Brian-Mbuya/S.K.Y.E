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
 * Notifications as they arrive (ambient pivot 3e, under Full Context Mode).
 *
 * Bound by the OS once the owner grants notification access. Every posted
 * notification becomes one row on the `notifications` source — package,
 * title, text — and an M-Pesa one becomes a `finance` row as well, with the
 * amount, the balance and the direction parsed out so the FINANCIAL_WARNING
 * rule has numbers to read. Nothing is decided here; it is queued on the
 * outbox and sent by the sensor worker like every other reading.
 */
class JarvisNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = applicationContext as? JarvisApp ?: return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text =
            (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()
                .orEmpty()
        if (title.isBlank() && text.isBlank()) return
        if (sbn.packageName == app.packageName) return
        val now = Instant.ofEpochMilli(sbn.postTime).toString()
        scope.launch {
            val store = app.container.sensors
            if (!store.isEnabled(Sensor.NOTIFICATIONS)) return@launch
            app.container.outbox.queueContext(
                ContextEventIn(
                    eventId = UUID.randomUUID().toString(),
                    source = "notifications",
                    type = "posted",
                    occurredAt = now,
                    features =
                        JsonObject(
                            mapOf(
                                "package" to JsonPrimitive(sbn.packageName),
                                "title" to JsonPrimitive(title.take(200)),
                                "text" to JsonPrimitive(text.take(1500)),
                                "category" to JsonPrimitive(sbn.notification.category ?: ""),
                            )
                        ),
                    packageName = sbn.packageName,
                )
            )
            Mpesa.parse(sbn.packageName, title, text)?.let { money ->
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
            }
            SensorWorker.enqueue(app)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** M-Pesa messages, parsed. Pure, so the shapes can be tested on the JVM. */
object Mpesa {
    private val AMOUNT = Regex("""Ksh\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val BALANCE = Regex("""balance is Ksh\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val MARKERS = listOf("m-pesa", "mpesa")

    fun looksLikeMpesa(packageName: String, title: String, text: String): Boolean {
        val hay = "$packageName $title $text".lowercase()
        return MARKERS.any { hay.contains(it) } && AMOUNT.containsMatchIn(text)
    }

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
                "text" to JsonPrimitive(text.take(500)),
            )
        if (balance != null) map["balance_kes"] = JsonPrimitive(balance)
        return JsonObject(map)
    }
}
