package com.jarvis.app.reasoning

import com.jarvis.app.capture.Command

/**
 * What a tool may touch: the server's permission tiers (CLAUDE.md), on the phone.
 * [DEVICE] acts on the phone itself (opens an app, starts directions) and changes none
 * of his data.
 */
enum class Tier { READ, WRITE, DEVICE, SENSITIVE, RESTRICTED }

enum class ArgType { INT, TEXT, CHOICE, ID, TIME }

/** One argument a tool takes, and what makes a value of it valid. */
data class ArgSpec(
    val name: String,
    val type: ArgType,
    val description: String,
    val required: Boolean = true,
    /** TEXT: at most this many characters. */
    val maxLength: Int = 120,
    /** INT: the range allowed. */
    val range: IntRange? = null,
    /** CHOICE: the values allowed. */
    val choices: Set<String> = emptySet(),
)

/**
 * One thing Jarvis can do (pre-LLM hardening §9): named, described, typed, with its
 * tier, whether a model's call to it needs his confirmation, the event it writes, how
 * a repeat is recognised, and how it is taken back. The model sees these specs. It
 * never sees how they are carried out.
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val args: List<ArgSpec>,
    val tier: Tier,
    /**
     * When a model asks for it, he must say yes first. His own tap or typed command
     * already is that yes. READ tools never need confirming, and RESTRICTED ones never
     * run at all.
     */
    val confirm: Boolean,
    /** The event type its run is logged under. */
    val audit: String,
    /** Which arguments make two calls the same act: a repeat within [dedupeMs] is not done twice. */
    val idempotentOn: List<String> = emptyList(),
    val dedupeMs: Long = 0,
    /** The tool that takes it back, or null when it cannot be undone (said so, not hidden). */
    val undo: String? = null,
)

/** A request to run a tool. [id] is the caller's idempotency key when it has one. */
data class ToolCall(val tool: String, val args: Map<String, String> = emptyMap(), val id: String? = null)

/** What running a tool came to. */
data class ToolResult(
    val status: Status,
    /** The line to show him. */
    val message: String,
    /** How to take it back, when it can be. */
    val undo: ToolCall? = null,
    /** For [Status.NEEDS_CONFIRMATION]: what his yes spends ([ActionExecutor.confirm]). The model never holds one it can use. */
    val token: String? = null,
) {
    enum class Status {
        DONE,

        /** It waits for his yes: shown as a proposal; nothing happened yet. */
        NEEDS_CONFIRMATION,

        /** Not allowed, not a tool, bad arguments, or a tainted turn: nothing happened. */
        REFUSED,

        /** Allowed and tried, but the phone could not do it: said as a failure, never as done. */
        FAILED,

        /** The same act a moment ago: not done twice. */
        DUPLICATE,

        /** Allowed, but there was nothing for it to act on ("nothing to snooze"): said so, not claimed as done. */
        NO_OP,

        /** The deterministic path could not place it as a tool (a reminder or task in words): the capture parser takes it. */
        NOT_A_TOOL,
    }

    val done: Boolean
        get() = status == Status.DONE
}

/** The tools there are. A name not here cannot be called, whatever asks for it. */
interface ToolRegistry {
    fun tools(): List<ToolSpec>

    fun spec(name: String): ToolSpec? = tools().firstOrNull { it.name == name }
}

/**
 * Jarvis's tools today: the closed command list, reminders, and answers to a timetable
 * change. Each wraps something the phone already does. None of them sends a message,
 * spends money or deletes his data. Removing a reminder removes only one he set.
 */
object JarvisTools : ToolRegistry {
    /** Every run, whoever asked, is logged under this event type (it was the typed commands' alone). */
    const val AUDIT = com.jarvis.app.brain.EventType.COMMAND_RUN

    private val MEDIA_KEYS = setOf("pause", "play", "next", "previous")

    private val ALL =
        listOf(
            ToolSpec("whats_next", "What is next: the class, when to leave, or the next thing on the day.", emptyList(), Tier.READ, confirm = false, audit = AUDIT),
            ToolSpec("status", "Where things stand now, said out loud when he lets Skye speak.", emptyList(), Tier.READ, confirm = false, audit = AUDIT),
            ToolSpec(
                "timer", "A Skye alarm in so many minutes.",
                listOf(ArgSpec("minutes", ArgType.INT, "minutes from now", range = 1..24 * 60)),
                Tier.WRITE, confirm = false, audit = AUDIT, idempotentOn = listOf("minutes"), dedupeMs = 60_000L, undo = "remove_reminder",
            ),
            ToolSpec(
                "remind", "A reminder with his words at a time.",
                listOf(ArgSpec("title", ArgType.TEXT, "what to say", maxLength = 120), ArgSpec("at", ArgType.TIME, "when, ISO-8601 with offset")),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("title", "at"), dedupeMs = 10 * 60_000L, undo = "remove_reminder",
            ),
            ToolSpec(
                "remove_reminder", "Take back a reminder or timer Skye set.",
                listOf(ArgSpec("reminder_id", ArgType.ID, "the reminder's id")),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("reminder_id"), dedupeMs = 60_000L,
            ),
            ToolSpec("gym_start", "Start today's gym session.", emptyList(), Tier.WRITE, confirm = false, audit = AUDIT, idempotentOn = listOf(), dedupeMs = 60_000L),
            ToolSpec("gym_stop", "Finish today's gym session.", emptyList(), Tier.WRITE, confirm = false, audit = AUDIT, idempotentOn = listOf(), dedupeMs = 60_000L),
            ToolSpec(
                "open_app", "Open the app whose name matches.",
                listOf(ArgSpec("query", ArgType.TEXT, "the app's name, or part of it", maxLength = 60)),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("query"), dedupeMs = 5_000L,
            ),
            ToolSpec(
                "navigate", "Directions to a place he named on the map (never a guessed address).",
                listOf(ArgSpec("place", ArgType.TEXT, "a place he named", maxLength = 60)),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("place"), dedupeMs = 5_000L,
            ),
            ToolSpec(
                "media", "Pause, play, or skip what is playing.",
                listOf(ArgSpec("key", ArgType.CHOICE, "which", choices = MEDIA_KEYS)),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("key"), dedupeMs = 1_500L,
            ),
            ToolSpec("find_watch", "Buzz the watch so he can find it.", emptyList(), Tier.DEVICE, confirm = false, audit = AUDIT, dedupeMs = 3_000L),
            ToolSpec("snooze", "Snooze the reminder ringing, or the alert on show.", emptyList(), Tier.WRITE, confirm = false, audit = AUDIT, dedupeMs = 3_000L),
            // "I'm going" / "Done" speaks for him: a model may only propose it.
            ToolSpec("done", "Answer the alert on show with its yes (I'm going, Done).", emptyList(), Tier.SENSITIVE, confirm = true, audit = AUDIT, dedupeMs = 3_000L),
            ToolSpec(
                "accept_change", "Accept a timetable change read off a message: the day bends to it.",
                listOf(ArgSpec("change_id", ArgType.ID, "the change's id")),
                Tier.SENSITIVE, confirm = true, audit = AUDIT, idempotentOn = listOf("change_id"), dedupeMs = 60_000L, undo = "reopen_change",
            ),
            ToolSpec(
                "ignore_change", "Ignore a timetable change read off a message.",
                listOf(ArgSpec("change_id", ArgType.ID, "the change's id")),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("change_id"), dedupeMs = 60_000L, undo = "reopen_change",
            ),
            ToolSpec(
                "reopen_change", "Put an answered timetable change back as a question.",
                listOf(ArgSpec("change_id", ArgType.ID, "the change's id")),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("change_id"), dedupeMs = 60_000L,
            ),
            // The on-phone brain's tools (2026-10-07): what an assistant needs that the closed
            // command list never had — tasks, a notebook, his messages, and the web.
            ToolSpec(
                "add_task", "Add a task to his list (something to do, no fixed time).",
                listOf(ArgSpec("title", ArgType.TEXT, "the task, in a few words", maxLength = 120)),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("title"), dedupeMs = 10 * 60_000L,
            ),
            ToolSpec(
                "complete_task", "Tick off one of his open tasks.",
                listOf(ArgSpec("title", ArgType.TEXT, "words from the task's title", maxLength = 120)),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("title"), dedupeMs = 60_000L,
            ),
            ToolSpec(
                "remember", "Keep a fact or preference he states, so Skye knows it from now on.",
                listOf(ArgSpec("fact", ArgType.TEXT, "the fact, in his words", maxLength = 200)),
                Tier.WRITE, confirm = false, audit = AUDIT, idempotentOn = listOf("fact"), dedupeMs = 60_000L, undo = "forget",
            ),
            ToolSpec(
                "forget", "Drop a fact Skye was told to remember.",
                listOf(ArgSpec("what", ArgType.TEXT, "words from the fact", maxLength = 120)),
                Tier.WRITE, confirm = true, audit = AUDIT, idempotentOn = listOf("what"), dedupeMs = 60_000L,
            ),
            ToolSpec(
                "search_messages", "Read his recent WhatsApp/SMS/e-mail notifications that match some words (last 4 days).",
                listOf(ArgSpec("query", ArgType.TEXT, "a name, group or topic", maxLength = 60)),
                Tier.READ, confirm = false, audit = AUDIT,
            ),
            ToolSpec(
                "web_lookup", "Look something up on the internet (Wikipedia and DuckDuckGo). General knowledge only.",
                listOf(ArgSpec("query", ArgType.TEXT, "what to look up", maxLength = 80)),
                Tier.READ, confirm = false, audit = AUDIT,
            ),
            // His phone's settings, on his word only (2026-10-28): brightness, screen timeout, Do Not Disturb. Each needs
            // its Android grant (Modify system settings; Do Not Disturb access); without it the setting's page opens.
            ToolSpec(
                "setting", "Set one of the phone's settings he named: brightness (percent), timeout (seconds), dnd (1 on, 0 off).",
                listOf(ArgSpec("key", ArgType.CHOICE, "which", choices = com.jarvis.app.capture.Commands.SETTING_KEYS), ArgSpec("value", ArgType.INT, "the value", range = 0..30 * 60)),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("key", "value"), dedupeMs = 1_000L,
            ),
            // His hands on the phone (2026-10-11, the Accessibility service he approved on 10-10).
            ToolSpec(
                "phone", "Press one of the phone's own buttons: back, home, recents, notifications, quick settings, lock, screenshot.",
                listOf(ArgSpec("key", ArgType.CHOICE, "which", choices = com.jarvis.app.capture.Commands.PHONE_KEYS)),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("key"), dedupeMs = 1_000L,
            ),
            ToolSpec(
                "tap", "Press what is labelled so on the screen.",
                listOf(ArgSpec("label", ArgType.TEXT, "the button's words", maxLength = 60)),
                Tier.SENSITIVE, confirm = true, audit = AUDIT, idempotentOn = listOf("label"), dedupeMs = 1_500L,
            ),
            ToolSpec(
                "type_text", "Type words into the field with the cursor.",
                listOf(ArgSpec("text", ArgType.TEXT, "the words", maxLength = 500)),
                Tier.SENSITIVE, confirm = true, audit = AUDIT, idempotentOn = listOf("text"), dedupeMs = 3_000L,
            ),
            ToolSpec(
                "scroll", "Scroll the screen.",
                listOf(ArgSpec("direction", ArgType.CHOICE, "down or up", choices = setOf("down", "up"))),
                Tier.DEVICE, confirm = false, audit = AUDIT, idempotentOn = listOf("direction"), dedupeMs = 500L,
            ),
            ToolSpec("read_screen", "Read out the words on the screen.", emptyList(), Tier.READ, confirm = false, audit = AUDIT),
            // Sending speaks for him: asked every time, whoever asks (ALWAYS_ASK).
            ToolSpec(
                "reply", "Reply in a chat that wrote to him today, through its own reply box.",
                listOf(ArgSpec("who", ArgType.TEXT, "the chat's name", maxLength = 60), ArgSpec("text", ArgType.TEXT, "the words to send", maxLength = 500, required = false)),
                Tier.SENSITIVE, confirm = true, audit = AUDIT, idempotentOn = listOf("who", "text"), dedupeMs = 60_000L,
            ),
        )

    /** Never done straight from words, even his: each waits for a yes (a misheard reply is a sent message). */
    val ALWAYS_ASK = setOf("reply")

    /** The tools whose output is someone else's words: a turn that reads one is capped at READ (Rule of Two). */
    val UNTRUSTED_READS = setOf("search_messages", "web_lookup", "read_screen")

    override fun tools(): List<ToolSpec> = ALL

    /** A typed command as the tool call it is; null for words the capture parser owns. */
    fun of(command: Command): ToolCall? =
        when (command) {
            Command.WhatsNext -> ToolCall("whats_next")
            Command.Status -> ToolCall("status")
            Command.Snooze -> ToolCall("snooze")
            Command.Done -> ToolCall("done")
            Command.FindWatch -> ToolCall("find_watch")
            is Command.Timer -> ToolCall("timer", mapOf("minutes" to command.minutes.toString()))
            is Command.Gym -> ToolCall(if (command.start) "gym_start" else "gym_stop")
            is Command.OpenApp -> ToolCall("open_app", mapOf("query" to command.query))
            is Command.Navigate -> ToolCall("navigate", mapOf("place" to command.place))
            is Command.Media -> ToolCall("media", mapOf("key" to command.key))
            is Command.Phone -> ToolCall("phone", mapOf("key" to command.key))
            is Command.Setting -> ToolCall("setting", mapOf("key" to command.key, "value" to command.value.toString()))
            is Command.Tap -> ToolCall("tap", mapOf("label" to command.label))
            is Command.Type -> ToolCall("type_text", mapOf("text" to command.text))
            is Command.Scroll -> ToolCall("scroll", mapOf("direction" to if (command.down) "down" else "up"))
            Command.ReadScreen -> ToolCall("read_screen")
            is Command.Reply -> ToolCall("reply", mapOf("who" to command.who, "text" to command.text))
            is Command.Capture -> null
        }

    /** The command a tool call carries out, for the tools the command runner already does. */
    fun command(call: ToolCall): Command? =
        when (call.tool) {
            "whats_next" -> Command.WhatsNext
            "status" -> Command.Status
            "snooze" -> Command.Snooze
            "done" -> Command.Done
            "find_watch" -> Command.FindWatch
            "timer" -> call.args["minutes"]?.toIntOrNull()?.let { Command.Timer(it) }
            "gym_start" -> Command.Gym(true)
            "gym_stop" -> Command.Gym(false)
            "open_app" -> call.args["query"]?.let { Command.OpenApp(it) }
            "navigate" -> call.args["place"]?.let { Command.Navigate(it) }
            "media" -> call.args["key"]?.let { Command.Media(it) }
            "phone" -> call.args["key"]?.let { Command.Phone(it) }
            "setting" -> call.args["key"]?.let { k -> call.args["value"]?.toIntOrNull()?.takeIf { com.jarvis.app.capture.Commands.settingValid(k, it) }?.let { Command.Setting(k, it) } }
            "tap" -> call.args["label"]?.let { Command.Tap(it) }
            "type_text" -> call.args["text"]?.let { Command.Type(it) }
            "scroll" -> call.args["direction"]?.let { Command.Scroll(it != "up") }
            "read_screen" -> Command.ReadScreen
            "reply" -> call.args["who"]?.let { Command.Reply(it, call.args["text"].orEmpty()) }
            else -> null
        }

    /**
     * Why [call]'s arguments are not valid for [spec], or null when they are. Unknown
     * arguments are refused, not ignored: a model cannot smuggle "confirmed": "true" in.
     */
    fun invalid(spec: ToolSpec, call: ToolCall): String? {
        val known = spec.args.map { it.name }.toSet()
        call.args.keys.firstOrNull { it !in known }?.let { return "unknown argument “$it”" }
        for (a in spec.args) {
            val v = call.args[a.name]
            if (v == null || v.isBlank()) {
                if (a.required) return "missing ${a.name}"
                continue
            }
            when (a.type) {
                ArgType.INT -> {
                    val n = v.toIntOrNull() ?: return "${a.name} is not a number"
                    if (a.range != null && n !in a.range) return "${a.name} out of range"
                }
                ArgType.TEXT -> if (v.length > a.maxLength) return "${a.name} too long"
                ArgType.CHOICE -> if (v !in a.choices) return "${a.name} must be one of ${a.choices.joinToString()}"
                ArgType.ID -> if (!Regex("""[A-Za-z0-9:_.-]{1,80}""").matches(v)) return "${a.name} is not an id"
                ArgType.TIME -> if (runCatching { java.time.OffsetDateTime.parse(v) }.isFailure) return "${a.name} is not an ISO time"
            }
        }
        return null
    }
}
