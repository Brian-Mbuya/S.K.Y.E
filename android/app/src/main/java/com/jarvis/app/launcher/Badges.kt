package com.jarvis.app.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The numbers on the icons (2026-09-25), as every phone's launcher shows them:
 * how many notifications each app has waiting in the shade. The count only —
 * in memory, never stored, never sent. The notification listener Jarvis already
 * runs (M-Pesa, the groups) keeps it current; without notification access there
 * are simply no numbers.
 */
object Badges {
    /** One notification in the shade, as far as counting goes. */
    data class Posted(val packageName: String, val groupSummary: Boolean, val ongoing: Boolean, val clearable: Boolean, val number: Int = 0)

    private val _counts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val counts: StateFlow<Map<String, Int>> = _counts

    /**
     * Per app: each waiting notification counts once, or for the number it says
     * it stands for ("5 new messages"); a group's summary counts only when it is
     * all there is. Ongoing ones — music, navigation, Jarvis's own live line — are
     * not waiting on him, and neither is anything he cannot clear.
     */
    fun count(active: List<Posted>): Map<String, Int> =
        active
            .filter { !it.ongoing && it.clearable }
            .groupBy { it.packageName }
            .mapValues { (_, posted) ->
                val children = posted.filterNot { it.groupSummary }
                if (children.isEmpty()) posted.maxOf { it.number.coerceAtLeast(1) } else children.sumOf { it.number.coerceAtLeast(1) }
            }

    fun publish(active: List<Posted>) {
        _counts.value = count(active)
    }

    fun clear() {
        _counts.value = emptyMap()
    }

    /** "3", "99+" — or nothing at all. */
    fun label(n: Int): String =
        when {
            n <= 0 -> ""
            n > 99 -> "99+"
            else -> n.toString()
        }
}
