package com.jarvis.app.data.sync

/**
 * What this build of the app expects the server to be able to do.
 *
 * Jarvis once described a Phase 5 toolset while the repository was on Phase 7,
 * because the phone updates itself over the air and the Dell does not. Nothing
 * reported the mismatch: the app called endpoints that did not exist, took the
 * failures as ordinary network errors, and Jarvis answered questions about his
 * own abilities from an outdated registry with complete confidence.
 *
 * The fix is the same one the update checker needed. A failure that has no
 * distinct state to be reported in gets reported as health, so the mismatch is
 * given a name and a number: this list is what the app needs, the server says
 * what it serves, and the difference is shown rather than inferred.
 *
 * Compared against the *live* registry the server returns, not its capabilities
 * table — that table is a synced copy and can be stale or empty, which would
 * make this check answer a question nobody asked.
 */
object ServerFeatures {

    /**
     * Routes whose absence means the phone is talking to an older server.
     *
     * Routes rather than tools since v5: the tool registry describes what a
     * model could call, and nothing on the phone waits on a model any more.
     */
    val REQUIRED: Set<String> =
        setOf(
            "/reminders",
            "/reminders/{reminder_id}",
            "/tasks",
            "/tasks/{task_id}/complete",
            "/academics/timetable/import-pdf",
            "/context/events:batch",
            "/learning/log",
            "/learning/stats",
            "/learning/recommendations/{recommendation_id}/feedback",
        )

    /** Which expected routes this server does not serve. Empty means current. */
    fun missing(served: List<String>): List<String> =
        // An empty list means the server did not report at all — an old build
        // with no `served_tools` field. That is itself the answer, but it is not
        // evidence about *which* tools are missing, so it is reported as
        // unknown rather than as "all of them".
        if (served.isEmpty()) emptyList() else (REQUIRED - served.toSet()).sorted()

    /**
     * How to say it.
     *
     * Names the count and one example rather than listing eight tool ids: the
     * user needs to know the Dell needs a deploy, not to audit a registry.
     */
    fun describe(missing: List<String>): String =
        when {
            missing.isEmpty() -> ""
            missing.size == 1 ->
                "Your server does not serve ${missing.first()} — it needs a deploy."
            else ->
                "Your server is behind this app: ${missing.size} expected features are " +
                    "missing, including ${missing.first()}. Run scripts/deploy-dell.sh " +
                    "on the Dell."
        }
}
