package com.jarvis.app.ai

import android.content.Context

/**
 * The P4 checking what the phone made, not only what its model read (2026-10-19, Brian: "the p4 reads the messages and
 * tasks created by the local model tries to correct them"). A task the phone's rules make from a chat line goes to the
 * P4 as a reading of kind "task", with the task's title kept here by the line's id. When the P4's checked reading of
 * that line is plain information (fyi) or chatter (noise), it is a doubt: one card asks him to keep the task or undo it.
 * The P4 never deletes anything itself; his answer is final for that line.
 */
object TeacherDoubts {
    private const val PREFS = "teacher_doubts"
    private const val KEEP_MS = 14L * 24 * 60 * 60_000L

    /** A task the P4 doubts: the line it came from, what the P4 read, and the task titles made from it. */
    data class Doubt(val lineId: String, val chat: String, val text: String, val teacherKind: String, val tasks: List<String>)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Tasks [titles] were made from line [lineId]. */
    fun made(context: Context, lineId: String, titles: List<String>, now: Long = System.currentTimeMillis()) {
        if (titles.isEmpty()) return
        val p = prefs(context)
        val edit = p.edit().putString("made:$lineId", now.toString() + "\u001f" + titles.joinToString("\u001f"))
        p.all.forEach { (k, v) -> if (k.startsWith("made:") && now - ((v as? String)?.substringBefore('\u001f')?.toLongOrNull() ?: 0L) > KEEP_MS) edit.remove(k) }
        edit.apply()
    }

    fun madeFrom(context: Context, lineId: String): List<String> = prefs(context).getString("made:$lineId", null)?.split('\u001f')?.drop(1).orEmpty()

    fun answered(context: Context, lineId: String) = prefs(context).edit().putBoolean("answered:$lineId", true).apply()

    /**
     * The doubts worth a card: a lesson on a line the phone made a task from, where the P4 reads it as fyi or noise,
     * not answered yet, with at least one of those tasks still open ([open] are the open task titles).
     */
    fun doubts(lessons: List<LessonBook.Lesson>, made: (String) -> List<String>, answered: (String) -> Boolean, open: Set<String>): List<Doubt> =
        lessons.filter { it.phoneKind == "task" && it.kind in setOf("fyi", "noise") && !answered(it.lineId) }
            .mapNotNull { l -> made(l.lineId).filter { t -> open.any { it.equals(t, ignoreCase = true) } }.takeIf { it.isNotEmpty() }?.let { Doubt(l.lineId, l.chat, l.text, l.kind, it) } }

    fun doubts(context: Context, lessons: List<LessonBook.Lesson>, open: Set<String>): List<Doubt> =
        doubts(lessons, { madeFrom(context, it) }, { prefs(context).getBoolean("answered:$it", false) }, open)
}
