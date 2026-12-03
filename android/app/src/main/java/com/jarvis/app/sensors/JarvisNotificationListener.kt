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
 * Two kinds of notification are read (v5, widened 2026-09-20); the rest are
 * ignored entirely — beyond being counted, per app, for the numbers on the
 * launcher's icons (v8, [com.jarvis.app.launcher.Badges]), which are never kept.
 *
 * An M-Pesa message becomes one `finance` row — the parsed transaction,
 * idempotent on its code, never the text. A message from a messaging app
 * (WhatsApp, SMS, Telegram) becomes one `notifications` row with the sender
 * and the text, so the Dell's triage rules can say which ones matter; that
 * is behind the Messages signal. Nothing is decided here: rows are queued on
 * the outbox and sent by the sensor worker like every other reading.
 */
class JarvisNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        badges()
        val app = applicationContext as? JarvisApp ?: return
        if (sbn.packageName == app.packageName) return
        // A chat's reply box, kept so "reply to Kevin: …" can answer through it on his yes (2026-10-11).
        if (sbn.packageName in MESSAGING_PACKAGES) runCatching { com.jarvis.app.control.Replies.heard(sbn) }
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text =
            (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()
                .orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val money = Mpesa.parse(sbn.packageName, title, text)
        val messaging = sbn.packageName in MESSAGING_PACKAGES
        if (money == null && !messaging) return
        scope.launch {
            val store = app.container.sensors
            if (money != null && store.isEnabled(Sensor.MPESA)) {
                val existed = app.container.database.ledgerDao().byCode(money.code) != null
                // A second message under the same code (the purchase after its
                // Fuliza notice) merges into the row instead of being dropped.
                if (!app.container.database.ledgerDao().record(Money.row(money, sbn.postTime))) return@launch
                // His daily cap (v3 T5): passed today, one private note — the amount only after unlocking.
                runCatching { com.jarvis.app.notifications.CapWatch.check(app) }
                com.jarvis.app.brain.EventLog.record(
                    app.container.database,
                    com.jarvis.app.brain.EventType.MONEY_TRANSACTION,
                    money.code,
                    mapOf("kind" to money.kind, "direction" to money.direction, "amount" to money.amountKes),
                )
                app.container.outbox.queueContext(
                    ContextEventIn(
                        eventId = if (existed) "mpesa-${money.code}-merged" else "mpesa-${money.code}",
                        source = "finance",
                        type = "mpesa",
                        occurredAt = Mpesa.occurredAt(money, sbn.postTime).toString(),
                        privacyClass = "financial",
                        features = money.features(),
                        packageName = sbn.packageName,
                    )
                )
            } else if (messaging && store.isEnabled(Sensor.MESSAGES) && !isSummary(sbn, title, text)) {
                // The class group, read as it arrives: reschedules, CATs,
                // assignments, online classes, group work, deadlines — each
                // becomes the right thing (§ message intelligence). WhatsApp's
                // own conversation structure says the group, the sender and each
                // message's time; the last few lines are read in order, so a
                // "(2 messages)" post is two lines of one conversation.
                read(app, sbn, title, text)
                com.jarvis.app.brain.EventLog.record(
                    app.container.database,
                    com.jarvis.app.brain.EventType.NOTIFICATION_RECEIVED,
                    sbn.packageName,
                    mapOf("package" to sbn.packageName),
                    at = sbn.postTime,
                )
                app.container.outbox.queueContext(
                    ContextEventIn(
                        eventId = UUID.randomUUID().toString(),
                        source = "notifications",
                        type = "message",
                        occurredAt = Instant.ofEpochMilli(sbn.postTime).toString(),
                        privacyClass = "sensitive",
                        features =
                            JsonObject(
                                mapOf(
                                    "package" to JsonPrimitive(sbn.packageName),
                                    "title" to JsonPrimitive(title.take(120)),
                                    "text" to JsonPrimitive(text.take(1000)),
                                )
                            ),
                        packageName = sbn.packageName,
                    )
                )
            } else {
                return@launch
            }
            // Money moved is looked at now. A chat line that changed something has already asked for its own run
            // (MessageIntake); the rest can share one run in a few minutes (2026-11-12, battery).
            if (money != null) SensorWorker.enqueue(app) else SensorWorker.enqueueSoon(app, app.container.ticks.value)
        }
    }

    private data class StyledLine(val sender: String?, val text: String, val at: Long)

    private data class Styled(val title: String?, val group: Boolean?, val messages: List<StyledLine>)

    /**
     * The notification's MessagingStyle, when the app provides one: the
     * conversation's name, whether it is a group, and the last few messages
     * with who sent each. His own messages (no person) are left out.
     */
    private fun conversation(sbn: StatusBarNotification): Styled? =
        runCatching {
            val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(sbn.notification) ?: return null
            val lines =
                style.messages.takeLast(6).mapNotNull { m ->
                    val body = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    @Suppress("DEPRECATION")
                    // No person is his own line (a reply he sent from the notification): kept as his now (2026-10-27),
                    // so a plan he made is read with the chat — it used to be dropped here.
                    val who = m.person?.name?.toString() ?: m.sender?.toString() ?: com.jarvis.app.brain.MessageIntake.MINE
                    StyledLine(who, body, m.timestamp)
                }
            Styled(style.conversationTitle?.toString(), if (style.conversationTitle != null) style.isGroupConversation else null, lines)
        }.getOrNull()

    /**
     * WhatsApp's "5 new messages" roll-ups and group summaries carry nothing to read — and nor
     * does a call (2026-09-29: "Osborne: Calling…" and "Ringing…" were filed in HEARD as messages).
     */
    private fun isSummary(sbn: StatusBarNotification, title: String, text: String): Boolean {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return true
        // A call, ringing or missed, and anything ongoing (a call in progress, "checking for messages").
        if (n.category == Notification.CATEGORY_CALL || n.category == CATEGORY_MISSED_CALL || sbn.isOngoing) return true
        return NotificationText.nothingToRead(text)
    }

    // --- the launcher's badges: what waits in the shade, counted per app, never kept ----------

    override fun onListenerConnected() {
        super.onListenerConnected()
        badges()
        val waiting = runCatching { activeNotifications?.filter { it.packageName in MESSAGING_PACKAGES }?.sortedBy { it.postTime } }.getOrNull().orEmpty()
        waiting.forEach { runCatching { com.jarvis.app.control.Replies.heard(it) } }
        // Catch-up (15 Oct brief): messages that arrived while the listener was down (a restart, an update) and are still
        // in the shade are read now. Each line's id is stable, so one already read is skipped, never doubled. What
        // Android no longer shows cannot be recovered, and is not claimed.
        val app = applicationContext as? JarvisApp ?: return
        // Money that came while it was down and is still in the shade: read now; the ledger keeps each code once.
        val moneyWaiting = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
        scope.launch {
            if (!app.container.sensors.isEnabled(Sensor.MPESA)) return@launch
            var n = 0
            for (sbn in moneyWaiting) {
                val extras = sbn.notification.extras ?: continue
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
                val money = Mpesa.parse(sbn.packageName, title, text) ?: continue
                if (app.container.database.ledgerDao().byCode(money.code) == null && app.container.database.ledgerDao().record(Money.row(money, sbn.postTime))) n++
            }
            if (n > 0) runCatching { com.jarvis.app.notifications.CapWatch.check(app) }
            android.util.Log.i("jarvis.listener", "reconnected: $n M-Pesa messages caught up")
        }
        scope.launch {
            if (!app.container.sensors.isEnabled(Sensor.MESSAGES)) return@launch
            for (sbn in waiting) {
                val extras = sbn.notification.extras ?: continue
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
                if ((title.isBlank() && text.isBlank()) || isSummary(sbn, title, text)) continue
                read(app, sbn, title, text)
            }
            android.util.Log.i("jarvis.listener", "reconnected: ${waiting.size} chat notifications looked at")
        }
    }

    /**
     * One notification's lines into intake, each with an outcome ([com.jarvis.app.brain.MessageIntake.handleSafely]).
     * A line's time is the app's own (MessagingStyle) or, without one, the notification's "when": the same message
     * re-posted keeps it, so it is not read twice, and the same words sent again later get a new one, so they are not
     * dropped as a duplicate (15 Oct brief).
     */
    private suspend fun read(app: JarvisApp, sbn: StatusBarNotification, title: String, text: String) {
        val lines = conversation(sbn)
        if (lines != null && lines.messages.isNotEmpty()) {
            for (m in lines.messages) {
                // His own: kept for the chat's plan, never read as something asked of him.
                if (m.sender == com.jarvis.app.brain.MessageIntake.MINE) {
                    if (lines.group != true) com.jarvis.app.brain.MessageIntake.heardMine(app, lines.title ?: title, m.text, m.at, sbn.packageName)
                    continue
                }
                com.jarvis.app.brain.MessageIntake.handleSafely(app, title, m.text, conversationTitle = lines.title, isGroup = lines.group, sender = m.sender, stamp = m.at, pkg = sbn.packageName)
            }
        } else {
            val stamp = sbn.notification.`when`.takeIf { it > 0 }
            com.jarvis.app.brain.MessageIntake.handleSafely(app, title, text, stamp = stamp, pkg = sbn.packageName)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        badges()
    }

    override fun onListenerDisconnected() {
        com.jarvis.app.launcher.Badges.clear()
        super.onListenerDisconnected()
        // Ask Android to bind it again at once (v3 T2, 2026-11-24: no M-Pesa read since Thu 19 while he spent): a
        // disconnected listener hears nothing, and TECNO's battery manager does not always bring it back by itself.
        rebind(applicationContext)
    }

    private fun badges() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        com.jarvis.app.launcher.Badges.publish(
            active.map {
                com.jarvis.app.launcher.Badges.Posted(
                    packageName = it.packageName,
                    groupSummary = it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                    ongoing = it.isOngoing,
                    clearable = it.isClearable,
                    number = it.notification.number,
                )
            },
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Ask Android to bind the listener again; harmless when it is bound or access is off. */
        fun rebind(context: android.content.Context) {
            runCatching { requestRebind(android.content.ComponentName(context, JarvisNotificationListener::class.java)) }
        }

        /** The same list the Dell's triage reads. */
        val MESSAGING_PACKAGES =
            setOf(
                "com.whatsapp",
                "com.whatsapp.w4b",
                "org.telegram.messenger",
                "com.google.android.apps.messaging",
                "com.android.mms",
                "com.samsung.android.messaging",
                "com.transsion.smsmms",
            )

        /** `Notification.CATEGORY_MISSED_CALL`, API 30; spelled out so it reads on 26 too. */
        private const val CATEGORY_MISSED_CALL = "missed_call"
    }
}
