package com.jarvis.app.reasoning

import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.capture.CommandRunner
import com.jarvis.app.notifications.InterventionReceiver
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.sensors.SensorWorker
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The tools' hands on the phone: each [ToolCall] as what the phone already does. The
 * closed commands go through [CommandRunner], reminders through [LocalReminders], and
 * timetable answers through the same door as the card's buttons ([InterventionReceiver]).
 * What it reports is what happened. Something that could not be done is never reported
 * as done.
 */
class AppToolEffects(private val app: JarvisApp) : ToolEffects {
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    override suspend fun perform(call: ToolCall): ToolResult {
        JarvisTools.command(call)?.let { command -> return CommandRunner.perform(app, command) }
        val container = app.container
        val db = container.database
        return when (call.tool) {
            "remind" -> {
                val at = OffsetDateTime.parse(call.args.getValue("at")).atZoneSameInstant(ZoneId.systemDefault())
                if (!at.isAfter(java.time.ZonedDateTime.now())) return ToolResult(ToolResult.Status.REFUSED, "That time has passed.")
                val row = LocalReminders.add(container, app, call.args.getValue("title"), at)
                ToolResult(ToolResult.Status.DONE, "Reminder set for ${at.format(clock)}.", undo = ToolCall("remove_reminder", mapOf("reminder_id" to row.id)))
            }
            "remove_reminder" -> {
                val row = db.reminderDao().byId(call.args.getValue("reminder_id")) ?: return ToolResult(ToolResult.Status.NO_OP, "No such reminder — already gone.")
                LocalReminders.remove(container, app, row)
                ToolResult(ToolResult.Status.DONE, "Removed.")
            }
            "accept_change", "ignore_change" -> {
                val id = call.args.getValue("change_id").removePrefix("change:").toLongOrNull() ?: return ToolResult(ToolResult.Status.REFUSED, "Not a change id.")
                val row = db.scheduleChangeDao().byId(id) ?: return ToolResult(ToolResult.Status.NO_OP, "No such change.")
                if (row.status != ScheduleChangeRow.PROPOSED) return ToolResult(ToolResult.Status.NO_OP, "Already ${row.status}.")
                val accept = call.tool == "accept_change"
                InterventionReceiver.respond(app, "change:$id", if (accept) com.jarvis.app.brain.InterventionAction.ACCEPT.response else com.jarvis.app.brain.InterventionAction.IGNORE.response)
                // Checked, not assumed: the row says what happened.
                val after = db.scheduleChangeDao().byId(id)?.status
                val wanted = if (accept) ScheduleChangeRow.ACCEPTED else ScheduleChangeRow.IGNORED
                if (after != wanted) ToolResult(ToolResult.Status.FAILED, "Could not record that.")
                else ToolResult(ToolResult.Status.DONE, if (accept) "Timetable changed for that day." else "Ignored.", undo = ToolCall("reopen_change", mapOf("change_id" to id.toString())))
            }
            "reopen_change" -> {
                val id = call.args.getValue("change_id").removePrefix("change:").toLongOrNull() ?: return ToolResult(ToolResult.Status.REFUSED, "Not a change id.")
                val row = db.scheduleChangeDao().byId(id) ?: return ToolResult(ToolResult.Status.NO_OP, "No such change.")
                // Only an answer can be taken back; a replaced or expired word stays history.
                if (row.status != ScheduleChangeRow.ACCEPTED && row.status != ScheduleChangeRow.IGNORED) return ToolResult(ToolResult.Status.NO_OP, "It is ${row.status}; nothing to take back.")
                db.scheduleChangeDao().decide(id, ScheduleChangeRow.PROPOSED, System.currentTimeMillis())
                SensorWorker.enqueue(app)
                ToolResult(ToolResult.Status.DONE, "Back to a question.")
            }
            "add_task", "complete_task", "remember", "forget", "search_messages", "web_lookup" ->
                com.jarvis.app.ai.BrainTools.perform(app, call)
            else -> ToolResult(ToolResult.Status.REFUSED, "Jarvis cannot do “${call.tool}” on this phone.")
        }
    }
}

/**
 * Every run in the event log, refused or not (CLAUDE.md N5: every dispatch writes an audit
 * row): the tool, its tier, who asked, whether the turn was tainted, and what came of it.
 * A text argument is logged by its length only, never its words.
 */
class AppAudit(private val db: JarvisDatabase) : Audit {
    override suspend fun record(spec: ToolSpec?, call: ToolCall, origin: Origin, result: ToolResult) {
        val args =
            call.args.mapValues { (k, v) ->
                val type = spec?.args?.firstOrNull { it.name == k }?.type
                if (type == ArgType.TEXT || type == null) "${v.length} chars" else v
            }
        EventLog.record(
            db,
            JarvisTools.AUDIT,
            call.tool,
            mapOf("tier" to (spec?.tier?.name ?: "UNKNOWN"), "actor" to origin.actor.name, "untrusted" to origin.untrusted, "status" to result.status.name, "args" to args.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifBlank { null }),
            outcome = result.status.name.lowercase(),
        )
    }
}
