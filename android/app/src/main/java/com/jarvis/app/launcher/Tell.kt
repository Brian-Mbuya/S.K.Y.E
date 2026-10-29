package com.jarvis.app.launcher

import com.jarvis.app.capture.Capture
import com.jarvis.app.capture.CaptureKind
import com.jarvis.app.capture.Command
import com.jarvis.app.capture.Commands

/**
 * What Enter will do with a line typed into the drawer's search, said before he
 * presses it (v8): the search is also where he tells Jarvis things, so the row
 * under the apps reads "REMINDER · Tue · 17:00 · “call mum”" or "TIMER · 20 min".
 */
data class TellLine(val kind: String, val detail: String) {
    companion object {
        /**
         * The line as Jarvis would take it — a command ("timer 20", "open
         * whatsapp") first, else the capture parser's reading. A row is only
         * worth showing when it says what an app search cannot: nothing matched,
         * it is a command, or it carries a time, a day, a unit, or a reminder.
         * "wh" while he looks for WhatsApp stays an app search.
         */
        fun of(text: String, parse: Capture?, appsMatched: Boolean): TellLine? {
            val line = text.trim()
            if (line.isEmpty()) return null
            // What the bar reads first (2026-10-11): said before Enter, so he sees Jarvis understood.
            com.jarvis.app.capture.Bar.read(line, java.time.LocalDate.now())?.let { i ->
                return when (i) {
                    is com.jarvis.app.capture.Bar.Intent.Hello -> TellLine("HELLO", "Skye answers")
                    is com.jarvis.app.capture.Bar.Intent.Lookup -> TellLine("LOOK UP", "Skye searches the web for “${i.query}”")
                    is com.jarvis.app.capture.Bar.Intent.SaysPlace -> TellLine(if (i.going) "ON MY WAY" else "I'M HERE", i.place.lowercase().replace('_', ' '))
                    is com.jarvis.app.capture.Bar.Intent.Repeat -> TellLine(if (i.wake) "ALARM" else "REPEAT", "${com.jarvis.app.capture.Bar.days(i.days)} · %02d:%02d · “${i.title}”".format(i.at.hour, i.at.minute))
                    is com.jarvis.app.capture.Bar.Intent.AlarmMove -> TellLine("ALARM", "move to %02d:%02d".format(i.at.hour, i.at.minute))
                    is com.jarvis.app.capture.Bar.Intent.AlarmOff -> TellLine("ALARM", "off" + (i.date?.let { " · ${it.dayOfWeek.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() }}" } ?: ""))
                    com.jarvis.app.capture.Bar.Intent.Alarms -> TellLine("ALARMS", "what is set")
                }
            }
            val command = Commands.parse(line)
            if (command !is Command.Capture) return said(command)
            // An edit is said as the edit, never as a new reminder ("move tomorrow's game to today", 2026-10-08).
            edit(line)?.let { return it }
            // A question goes to the brain on the phone (2026-10-08): the row says so, not "TASK".
            val asking = line.endsWith("?") || line.split(Regex("""\s+""")).size >= 4
            if (com.jarvis.app.ai.Ask.isForBrain(line, parse) && (!appsMatched || asking)) return TellLine("ASK", "“$line” — Skye works it out")
            val p = parse ?: return null
            // An errand waits for a place or a window (2026-10-12: "buy bread when I'm in town" said TASK, then saved an errand).
            if (p.kind == CaptureKind.TASK || p.kind == CaptureKind.REMINDER && p.time == null) {
                com.jarvis.app.brain.Errands.parse(line, java.time.ZonedDateTime.now())?.let { e ->
                    val where = e.place?.let { pl -> if (pl.startsWith(com.jarvis.app.brain.Errands.LEAVE)) "when you leave " + pl.removePrefix(com.jarvis.app.brain.Errands.LEAVE).lowercase().replace('_', ' ') else "at " + pl.lowercase().replace('_', ' ') }
                    return TellLine("ERRAND", listOfNotNull("“${e.title}”", where, e.windowEnd?.let { "in its window" }).joinToString(" · "))
                }
            }
            val telling = p.time != null || p.date != null || p.unitCode != null || p.kind != CaptureKind.TASK
            if (appsMatched && !telling && line.split(Regex("""\s+""")).size < 3) return null
            val kind =
                when (p.kind) {
                    CaptureKind.DEADLINE -> "DEADLINE"
                    CaptureKind.REMINDER -> "REMINDER"
                    CaptureKind.TASK -> "TASK"
                    CaptureKind.REMOVE -> "REMOVE"
                }
            // A sweep is refused on Enter: the row says so before he presses it.
            if (p.kind == CaptureKind.REMOVE && com.jarvis.app.capture.CaptureViewModel.SWEEP.containsMatchIn(p.title.lowercase())) return TellLine("REMOVE", "not everything at once — name the one")
            // "pack for Nairobi: charger, ID, shirts" is one task with a checklist (2026-10-13).
            if (p.kind == CaptureKind.TASK) com.jarvis.app.capture.Checklists.parse(line)?.let { (t, items) -> return TellLine("CHECKLIST", "“$t” · ${items.size} items: ${items.take(3).joinToString(", ")}${if (items.size > 3) "…" else ""}") }
            val clock = p.time?.let { "%02d:%02d".format(it.hour, it.minute) }
            val title = p.title.ifBlank { line }
            return TellLine(kind, (listOfNotNull(p.unitCode, p.dayLabel, clock) + "“$title”").joinToString(" · "))
        }

        private fun edit(line: String): TellLine? =
            when (val e = com.jarvis.app.capture.Edits.parse(line, java.time.LocalDate.now())) {
                is com.jarvis.app.capture.Edits.Edit.MoveReminder ->
                    TellLine("MOVE", "“${e.needle.ifBlank { "the next reminder" }}” → " + listOfNotNull(e.date?.let { d -> if (d == java.time.LocalDate.now()) "today" else d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() } }, e.time?.let { "%02d:%02d".format(it.hour, it.minute) }).joinToString(" "))
                is com.jarvis.app.capture.Edits.Edit.DeleteTask -> TellLine("DELETE", "“${e.needle.ifBlank { "the last task" }}”")
                is com.jarvis.app.capture.Edits.Edit.DeleteReminder -> TellLine("DELETE REMINDER", "“${e.needle}”")
                is com.jarvis.app.capture.Edits.Edit.SkipClasses -> TellLine("SKIP CLASSES", "until " + e.to.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() })
                is com.jarvis.app.capture.Edits.Edit.ClassOn -> TellLine("CLASS ON", "${e.unit} · " + if (e.date == java.time.LocalDate.now()) "today" else e.date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() })
                is com.jarvis.app.capture.Edits.Edit.NotToday -> TellLine("NOT TODAY", e.what?.removePrefix("word:") ?: "the next block")
                is com.jarvis.app.capture.Edits.Edit.AddHabit -> TellLine("HABIT", "${e.name} · %02d:%02d".format(e.at.hour, e.at.minute))
                is com.jarvis.app.capture.Edits.Edit.StopHabit -> TellLine("STOP", "“${e.needle}”")
                is com.jarvis.app.capture.Edits.Edit.DoneTask -> TellLine("DONE", "tick off “${e.needle}”")
                is com.jarvis.app.capture.Edits.Edit.SkipClass -> TellLine("SKIP CLASS", "${e.unit} · " + if (e.date == java.time.LocalDate.now()) "today" else e.date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() })
                null -> null
            }

        private fun said(c: Command): TellLine =
            when (c) {
                Command.WhatsNext -> TellLine("ASK", "what's next")
                Command.Status -> TellLine("STATUS", "where the day stands")
                Command.Snooze -> TellLine("SNOOZE", "what's ringing or on show")
                Command.Done -> TellLine("DONE", "answer what's on show")
                Command.FindWatch -> TellLine("FIND WATCH", "buzz it")
                is Command.Timer -> TellLine("TIMER", "${c.minutes} min")
                is Command.Gym -> TellLine("GYM", if (c.start) "start today's session" else "finish today's session")
                is Command.OpenApp -> TellLine("OPEN", c.query)
                is Command.Navigate -> TellLine("DIRECTIONS", c.place)
                is Command.Media -> TellLine("MUSIC", c.key)
                is Command.Phone -> TellLine("PHONE", c.key.replace('_', ' '))
                is Command.Setting -> TellLine("SETTING", com.jarvis.app.control.PhoneSettings.label(c.key, c.value))
                is Command.Tap -> TellLine("TAP", "“${c.label}”")
                is Command.Type -> TellLine("TYPE", "“${c.text}”")
                is Command.Scroll -> TellLine("SCROLL", if (c.down) "down" else "up")
                Command.ReadScreen -> TellLine("READ", "the screen")
                is Command.Reply -> TellLine("REPLY", if (c.text.isBlank()) c.who else "${c.who}: “${c.text}”")
                is Command.Capture -> TellLine("TASK", "“${c.text}”")
            }
    }
}
