package com.jarvis.app.sensors

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Safaricom's M-Pesa messages, read as a ledger (v5 3d, widened 2026-09-20).
 *
 * There is no API a person can use; the messages are the record. Every
 * "Confirmed." message becomes one [Transaction] — the code, the amount,
 * which way the money went and what kind of movement it was, the other
 * party, the fee, and the balance when the message said it. Fuliza is read
 * as what it is, an overdraft: a draw sets the balance to nothing and says
 * what is owed and when.
 *
 * Pure Kotlin so every shape can be pinned on the JVM. The message text goes
 * no further than this object.
 */
data class Transaction(
    val code: String,
    val kind: String,
    /** "in" or "out". */
    val direction: String,
    val amountKes: Double,
    val counterparty: String?,
    val feeKes: Double?,
    val balanceKes: Double?,
    val fulizaOutstandingKes: Double?,
    /** ISO date, when a Fuliza message named one. */
    val fulizaDue: String?,
    /** When the message said it happened, in the phone's zone, or null. */
    val at: LocalDateTime?,
) {
    /** The feature map the context bus stores. Numbers, a kind, a name — never the text. */
    fun features(): JsonObject {
        val map =
            mutableMapOf<String, JsonPrimitive>(
                "amount_kes" to JsonPrimitive(amountKes),
                "direction" to JsonPrimitive(direction),
                "kind" to JsonPrimitive(kind),
                "txn_code" to JsonPrimitive(code),
            )
        counterparty?.let { map["counterparty"] = JsonPrimitive(it) }
        feeKes?.let { map["fee_kes"] = JsonPrimitive(it) }
        balanceKes?.let { map["balance_kes"] = JsonPrimitive(it) }
        fulizaOutstandingKes?.let { map["fuliza_outstanding_kes"] = JsonPrimitive(it) }
        fulizaDue?.let { map["fuliza_due"] = JsonPrimitive(it) }
        return JsonObject(map)
    }
}

object Mpesa {
    private const val KSH = """Ksh\.?\s?([\d,]+(?:\.\d{1,2})?)"""
    private val CODE = Regex("""^\s*([A-Z0-9]{6,12})\s+confirmed""", RegexOption.IGNORE_CASE)
    private val AMOUNT = Regex(KSH, RegexOption.IGNORE_CASE)
    // "New M-PESA balance is Ksh500.00", and the Fuliza repayment's "Your
    // M-PESA balance is 463.03." — the same number, once without the Ksh.
    private val BALANCE =
        Regex("""M-PESA balance (?:is|was) (?:Ksh\.?\s?)?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val COST = Regex("""Transaction cost,?\s*$KSH""", RegexOption.IGNORE_CASE)
    private val ACCESS_FEE = Regex("""Access Fee charged $KSH""", RegexOption.IGNORE_CASE)
    private val FULIZA_AMOUNT = Regex("""Fuliza M-PESA amount is $KSH""", RegexOption.IGNORE_CASE)
    private val FULIZA_OUTSTANDING =
        Regex("""outstanding amount is $KSH(?:\s+due on\s+(\d{1,2}/\d{1,2}/\d{2,4}))?""", RegexOption.IGNORE_CASE)
    private val FULIZA_REPAY = Regex("""$KSH from your M-PESA has been used to (?:fully|partially) pay""", RegexOption.IGNORE_CASE)
    private val WHEN = Regex("""on\s+(\d{1,2}/\d{1,2}/\d{2,4})\s+at\s+(\d{1,2}:\d{2}\s*(?:AM|PM))""", RegexOption.IGNORE_CASE)
    private val SENT_TO = Regex("""sent to (.+?)(?: for account (.+?))?(?: on \d|\.|$)""", RegexOption.IGNORE_CASE)
    private val PAID_TO = Regex("""paid to (.+?)(?:\.| on \d|$)""", RegexOption.IGNORE_CASE)
    private val RECEIVED_FROM = Regex("""received $KSH from (.+?)(?: on \d|\.|$)""", RegexOption.IGNORE_CASE)
    private val WITHDRAW = Regex("""Withdraw $KSH from (.+?)(?: New| on \d|\.|$)""", RegexOption.IGNORE_CASE)
    private val DEPOSIT = Regex("""Give $KSH cash to (.+?)(?: New| on \d|\.|$)""", RegexOption.IGNORE_CASE)
    private val AIRTIME = Regex("""bought $KSH of airtime""", RegexOption.IGNORE_CASE)
    private val MSHWARI_TO = Regex("""$KSH transferred to M-Shwari""", RegexOption.IGNORE_CASE)
    private val MSHWARI_FROM = Regex("""$KSH transferred from M-Shwari""", RegexOption.IGNORE_CASE)
    private val REVERSAL = Regex("""Reversal of transaction""", RegexOption.IGNORE_CASE)
    // Case-sensitive on purpose: a code is capitals and digits with at least one
    // digit, so "Reversal of transaction successfully…" never reads as a code.
    private val REVERSED_CODE = Regex("""(?:Reversal of transaction|Transaction)\s+([A-Z0-9]*[0-9][A-Z0-9]*)\b""")
    private val MARKERS = listOf("m-pesa", "mpesa", "fuliza", "m-shwari")

    private val DATE_FORMATS = listOf("d/M/yy", "d/M/yyyy")

    /** Whether this came from Safaricom about money at all. */
    fun looksLikeMpesa(packageName: String, title: String, text: String): Boolean {
        val hay = "$packageName $title $text".lowercase(Locale.ROOT)
        return MARKERS.any { hay.contains(it) } && AMOUNT.containsMatchIn(text)
    }

    /**
     * One message → one transaction, or null when it is not a confirmed
     * movement of money (a promotion, a failed attempt, a balance query).
     */
    fun parse(packageName: String, title: String, text: String): Transaction? {
        if (!looksLikeMpesa(packageName, title, text)) return null
        val body = text.replace('\n', ' ').replace(Regex("""\s+"""), " ").trim()
        val code = CODE.find(body)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: return null
        val balance = BALANCE.find(body)?.let { money(it.groupValues[1]) }
        val fee = COST.find(body)?.let { money(it.groupValues[1]) } ?: ACCESS_FEE.find(body)?.let { money(it.groupValues[1]) }
        val at = WHEN.find(body)?.let { parseWhen(it.groupValues[1], it.groupValues[2]) }

        // Fuliza covers a shortfall — read the liability once, up front. A Fuliza
        // notice that ALSO names a purchase ("paid to"/"sent to") is a funded
        // *purchase*: the purchase must count as spending (Fuliza is only how it
        // was funded), so we let it fall through to the purchase patterns and
        // attach the liability there. A bare Fuliza notice, with no purchase in
        // the same message, is the drawdown itself.
        val fulizaMatch = FULIZA_AMOUNT.find(body)
        val fulizaOutstanding = FULIZA_OUTSTANDING.find(body)
        val fulizaOutstandingKes = fulizaOutstanding?.let { money(it.groupValues[1]) }
        val fulizaDue = fulizaOutstanding?.groupValues?.get(2)?.takeIf { it.isNotBlank() }?.let { isoDate(it) }
        val purchaseInBody = PAID_TO.containsMatchIn(body) || SENT_TO.containsMatchIn(body)
        if (fulizaMatch != null && !purchaseInBody) {
            return Transaction(
                code = code,
                kind = "fuliza",
                direction = "out",
                amountKes = money(fulizaMatch.groupValues[1]),
                counterparty = "Fuliza",
                feeKes = fee,
                balanceKes = 0.0,
                fulizaOutstandingKes = fulizaOutstandingKes,
                fulizaDue = fulizaDue,
                at = at,
            )
        }
        FULIZA_REPAY.find(body)?.let { m ->
            return Transaction(
                code = code,
                kind = "fuliza_repay",
                direction = "out",
                amountKes = money(m.groupValues[1]),
                counterparty = "Fuliza",
                feeKes = fee,
                balanceKes = balance,
                fulizaOutstandingKes = if (body.contains("fully pay", ignoreCase = true)) 0.0 else null,
                fulizaDue = null,
                at = at,
            )
        }
        if (REVERSAL.containsMatchIn(body)) {
            val amount = AMOUNT.find(body.substringAfter("Reversal"))?.let { money(it.groupValues[1]) } ?: return null
            // The reversed transaction's own code, when the message names it —
            // kept as the counterparty so Money can cancel that spend exactly.
            val original = REVERSED_CODE.findAll(body).map { it.groupValues[1] }.firstOrNull { it != code && it.length in 6..12 }
            return Transaction(code, "reversal", "in", amount, original, fee, balance, null, null, at)
        }
        RECEIVED_FROM.find(body)?.let { m ->
            return Transaction(code, "receive", "in", money(m.groupValues[1]), clean(m.groupValues[2]), fee, balance, null, null, at)
        }
        DEPOSIT.find(body)?.let { m ->
            return Transaction(code, "deposit", "in", money(m.groupValues[1]), clean(m.groupValues[2]), fee, balance, null, null, at)
        }
        MSHWARI_FROM.find(body)?.let { m ->
            return Transaction(code, "mshwari", "in", money(m.groupValues[1]), "M-Shwari", fee, balance, null, null, at)
        }
        MSHWARI_TO.find(body)?.let { m ->
            return Transaction(code, "mshwari", "out", money(m.groupValues[1]), "M-Shwari", fee, balance, null, null, at)
        }
        AIRTIME.find(body)?.let { m ->
            return Transaction(code, "airtime", "out", money(m.groupValues[1]), "Safaricom", fee, balance, null, null, at)
        }
        WITHDRAW.find(body)?.let { m ->
            return Transaction(code, "withdraw", "out", money(m.groupValues[1]), clean(m.groupValues[2]), fee, balance, null, null, at)
        }
        val amount = AMOUNT.find(body)?.let { money(it.groupValues[1]) } ?: return null
        // A purchase carries the Fuliza liability when the same message named one
        // (a funded purchase). balanceKes falls to 0 in that case, so the position
        // reads "balance 0, owes the outstanding".
        val purchaseBalance = if (fulizaMatch != null) balance ?: 0.0 else balance
        PAID_TO.find(body)?.let { m ->
            return Transaction(code, "buygoods", "out", amount, clean(m.groupValues[1]), fee, purchaseBalance, fulizaOutstandingKes, fulizaDue, at)
        }
        SENT_TO.find(body)?.let { m ->
            val kind = if (m.groupValues[2].isNotBlank()) "paybill" else "send"
            return Transaction(code, kind, "out", amount, clean(m.groupValues[1]), fee, purchaseBalance, fulizaOutstandingKes, fulizaDue, at)
        }
        // "Confirmed" and an amount, but no shape this knows: keep the money,
        // say the kind is unknown, and let the direction follow the balance.
        return Transaction(code, "unknown", "out", amount, null, fee, balance, null, null, at)
    }

    private fun money(raw: String): Double = raw.replace(",", "").toDouble()

    /** Names as printed, minus the phone number Safaricom appends to a person. */
    private fun clean(raw: String): String =
        raw.replace(Regex("""\s*\d{9,12}\s*$"""), "").trim(' ', '.', ',').take(60)

    private fun parseWhen(date: String, clock: String): LocalDateTime? {
        val day = isoDate(date)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val time =
            runCatching {
                    LocalTime.parse(clock.uppercase(Locale.ROOT).replace(Regex("""\s+"""), " "), DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))
                }
                .getOrNull() ?: return null
        return LocalDateTime.of(day, time)
    }

    /** "20/10/26" → "2026-10-20". */
    fun isoDate(raw: String): String? {
        for (pattern in DATE_FORMATS) {
            val parsed = runCatching { LocalDate.parse(raw, DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)) }.getOrNull()
            if (parsed != null) return parsed.toString()
        }
        return null
    }

    /** The instant a transaction is filed under, for the context bus. */
    fun occurredAt(transaction: Transaction, fallbackMillis: Long, zone: ZoneId = ZoneId.systemDefault()): java.time.Instant =
        transaction.at?.atZone(zone)?.toInstant() ?: java.time.Instant.ofEpochMilli(fallbackMillis)
}
