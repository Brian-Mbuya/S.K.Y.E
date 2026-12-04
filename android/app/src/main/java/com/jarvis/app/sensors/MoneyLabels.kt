package com.jarvis.app.sensors

import android.content.Context
import com.jarvis.app.data.local.LedgerRow

/**
 * What a payment was for (MONEY redesign 2026-11-19, "Help Skye learn"): a category per payment, from his own answers.
 * A rule says "this payee is always Food"; a one-off says "this payment was Bills". Airtime and cash out are known by their
 * kind; everything else he has not labelled stays "Unlabelled" — never guessed. Kept on the phone (SharedPreferences).
 */
object MoneyLabels {
    val CATEGORIES = listOf("Food", "Transport", "Airtime", "Shopping", "Bills", "People", "Other")

    private const val PREFS = "skye_money_labels"

    data class Book(val rules: Map<String, String> = emptyMap(), val once: Map<String, String> = emptyMap())

    fun key(counterparty: String?): String? = counterparty?.trim()?.lowercase()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotBlank() }

    fun load(context: Context): Book {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rules = HashMap<String, String>()
        val once = HashMap<String, String>()
        p.all.forEach { (k, v) ->
            val s = v as? String ?: return@forEach
            when {
                k.startsWith("rule:") -> rules[k.removePrefix("rule:")] = s
                k.startsWith("tx:") -> once[k.removePrefix("tx:")] = s
            }
        }
        return Book(rules, once)
    }

    /** His answer: this payment's category, and (when [always]) every payment to the same payee. */
    fun put(context: Context, code: String, counterparty: String?, category: String, always: Boolean) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        e.putString("tx:$code", category)
        if (always) key(counterparty)?.let { e.putString("rule:$it", category) }
        e.apply()
    }

    /** The category a payment counts under. Pure, for the JVM tests. */
    fun categoryOf(row: LedgerRow, book: Book): String =
        book.once[row.code]
            ?: key(row.counterparty)?.let { book.rules[it] }
            ?: when (row.kind) {
                "airtime" -> "Airtime"
                "withdraw" -> "Cash out"
                else -> "Unlabelled"
            }

    /** How many payments he has made a rule for, or labelled once, would change: "Applies to 3 earlier payments too". */
    fun sameRule(rows: List<LedgerRow>, row: LedgerRow): Int {
        val k = key(row.counterparty) ?: return 0
        return rows.count { it.code != row.code && key(it.counterparty) == k }
    }
}
