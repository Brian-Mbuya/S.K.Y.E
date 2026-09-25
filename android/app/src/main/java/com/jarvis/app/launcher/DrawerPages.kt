package com.jarvis.app.launcher

/**
 * How the drawer orders, pages and searches his apps (v8, 2026-09-25) — pure,
 * so it is tested rather than eyeballed. The drawer is One UI's: pages side to
 * side, a dot per page.
 */
object DrawerPages {
    enum class Order {
        /** What he opened most in the last fortnight first, then the rest A–Z. */
        BY_USE,

        /** By name, as One UI sorts it. */
        A_TO_Z,
    }

    /**
     * BY_USE puts the apps he lives in on the first page and the ones he never
     * opens on the last, so the drawer tidies itself; A_TO_Z is for finding by
     * name. Ties go by name, so the order never shuffles between opens.
     */
    fun <T> order(apps: List<T>, order: Order, label: (T) -> String, minutes: (T) -> Long): List<T> {
        val byName = compareBy(String.CASE_INSENSITIVE_ORDER, label)
        return when (order) {
            Order.A_TO_Z -> apps.sortedWith(byName)
            Order.BY_USE -> {
                val (used, rest) = apps.partition { minutes(it) > 0 }
                used.sortedWith(compareByDescending(minutes).then(byName)) + rest.sortedWith(byName)
            }
        }
    }

    /** Pages of [perPage]; never zero pages — an empty drawer is one empty page. */
    fun <T> pages(items: List<T>, perPage: Int): List<List<T>> = if (items.isEmpty()) listOf(emptyList()) else items.chunked(perPage.coerceAtLeast(1))

    /** The page an app is on, or -1. */
    fun <T> pageOf(items: List<T>, perPage: Int, item: T): Int = items.indexOf(item).let { if (it < 0) -1 else it / perPage.coerceAtLeast(1) }

    /**
     * The grid for the space it has, as (columns, rows): five across on a phone
     * (four on a narrow one), and as many rows of [cellHeightDp] as fit, three to seven.
     */
    fun grid(widthDp: Float, heightDp: Float, cellHeightDp: Float = CELL_HEIGHT_DP): Pair<Int, Int> {
        val columns = if (widthDp >= 360f) 5 else 4
        val rows = (heightDp / cellHeightDp).toInt().coerceIn(3, 7)
        return columns to rows
    }

    const val CELL_HEIGHT_DP = 94f

    /**
     * What a search finds, best first: the name starting with it, then a word in
     * the name starting with it, then the name containing it, then the package
     * ("com.whatsapp" for "whats"). Within each, the one he uses more first — so
     * "ca" opens his Camera before a Calculator he never touches.
     */
    fun <T> search(apps: List<T>, query: String, label: (T) -> String, pkg: (T) -> String, minutes: (T) -> Long = { 0L }): List<T> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        fun rank(app: T): Int {
            val name = label(app).lowercase()
            return when {
                name.startsWith(q) -> 0
                name.split(' ', '-', '.', '_').any { it.startsWith(q) } -> 1
                name.contains(q) -> 2
                pkg(app).lowercase().contains(q) -> 3
                else -> NO_MATCH
            }
        }
        return apps
            .map { it to rank(it) }
            .filter { it.second != NO_MATCH }
            .sortedWith(compareBy<Pair<T, Int>> { it.second }.thenByDescending { minutes(it.first) }.thenBy(String.CASE_INSENSITIVE_ORDER) { label(it.first) })
            .map { it.first }
    }

    private const val NO_MATCH = 9
}
