package com.jarvis.app.sensors

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.di.AppContainer

/**
 * The M-Pesa messages already in the SMS inbox, read once into the ledger.
 *
 * Months of history sit on the phone; waiting weeks for the notification
 * listener to accumulate the same thing would be perverse. Each message
 * becomes one `finance` event idempotent on its transaction code, so the
 * inbox can be read again any time and nothing is counted twice, and the
 * text goes no further than the parser.
 */
object MpesaBackfill {
    private const val SENDER = "MPESA"
    private const val LOOKBACK_MILLIS = 180L * 24 * 60 * 60 * 1000
    private const val MAX_ROWS = 2000

    fun canRead(context: Context): Boolean = Sensors.has(context, Manifest.permission.READ_SMS)

    /** Queue every parseable M-Pesa SMS from the last six months. Returns how many. */
    suspend fun run(context: Context, container: AppContainer): Int {
        if (!canRead(context)) return 0
        val since = System.currentTimeMillis() - LOOKBACK_MILLIS
        val uri: Uri = Telephony.Sms.Inbox.CONTENT_URI
        val cursor =
            context.contentResolver.query(
                uri,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.DATE} >= ?",
                arrayOf(SENDER, since.toString()),
                "${Telephony.Sms.DATE} DESC",
            ) ?: return 0
        var queued = 0
        cursor.use {
            val bodyIndex = it.getColumnIndex(Telephony.Sms.BODY)
            val dateIndex = it.getColumnIndex(Telephony.Sms.DATE)
            while (it.moveToNext() && queued < MAX_ROWS) {
                val body = it.getString(bodyIndex) ?: continue
                val date = it.getLong(dateIndex)
                val money = Mpesa.parse("sms", SENDER, body) ?: continue
                container.database.ledgerDao().put(listOf(Money.row(money, date)))
                container.outbox.queueContext(
                    ContextEventIn(
                        eventId = "mpesa-${money.code}",
                        source = "finance",
                        type = "mpesa",
                        occurredAt = Mpesa.occurredAt(money, date).toString(),
                        privacyClass = "financial",
                        features = money.features(),
                        packageName = "sms",
                    )
                )
                queued += 1
            }
        }
        return queued
    }
}
