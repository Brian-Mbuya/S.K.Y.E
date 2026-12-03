package com.jarvis.app.data.sync

import android.content.Context
import android.util.Log
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.di.AppContainer
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * What the phone has learned, kept on the Dell too, so a reinstalled Skye starts where the old one was (2026-10-27,
 * Brian: "find a way to make Skye always learn so that when you just put it in the phone it can run autonomously").
 *
 * Once a day the phone sends its learning in parts (server `app/phone_memory.py`): his stated week and places, his
 * answers to Skye's questions and what the learners keep, the teacher's lessons and his verdicts, his notes and repeats,
 * and 90 days of the event log the forecasts and offers learn from. A fresh install — nothing learned yet — asks for them
 * back once and puts each one where it was, never over something he has set since.
 *
 * Message text and calendar titles are never sent: message events are left out of the log, and no part holds a
 * message or a calendar title. It goes only to his own Dell, over the tailnet.
 */
object PhoneMemory {
    private const val TAG = "jarvis.memory"
    private const val PREFS = "jarvis_phone_memory"

    /** The stores where Skye's learning and his answers live. */
    val LEARNING_PREFS =
        listOf(
            "skye_learner", "skye_questions", "jarvis_study_plan", "jarvis_learned", "holiday_answers", "skye_task_where",
            "jarvis_checkins", "teacher_doubts", "jarvis_student_head", "jarvis_auto_applied",
            // His choices (2026-10-27, the assessment he pasted: "a recovered installation retains both learned knowledge
            // and the user's privacy choices"): what the Dell may read, class mode, the morning voice.
            "jarvis_privacy", "jarvis_class_mode", "jarvis_voice",
        )

    /** Whether a fresh install has had its chance to take its memory back (or was not fresh): defaults may apply now. */
    fun settled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("restored", false)

    /** Files under the app's own folder: lessons, labels, his notes, his repeats. */
    val FILES = listOf("lessons.json", "labels.json", "brain/notes.json", "repeats.json")

    const val EVENT_DAYS = 90L

    /** Event types that carry a message's words, kept off the Dell (the log keeps them on the phone). */
    private val PRIVATE_EVENTS = Regex("""(?i)message|notification|heard""")

    /** Once a day is enough: learning moves slowly, and a reinstall loses at most a day. */
    const val EVERY_MS = 20 * 60 * 60_000L


    /** Send each part if a day has passed since the last; true when it was sent. */
    suspend fun backupIfDue(container: AppContainer, context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (nowMs - prefs.getLong("sent_at", 0L) < EVERY_MS) return false
        // A phone that has not been given back its memory yet must not send its empty one over the Dell's copy.
        if (!prefs.getBoolean("restored", false) && looksFresh(container)) return false
        val token = container.settings.token.first() ?: return false
        val api = container.api(container.settings.baseUrl.first())
        val auth = "Bearer $token"
        val parts = gather(container, context, nowMs).toMutableMap()
        // A phone that lost his week (a corrupt store starts fresh) must not send its empty week over the Dell's copy.
        if (container.sensors.memory()["routine"] == null) parts.remove("sensors")
        for ((name, body) in parts) api.keepMemory(auth, name, body)
        prefs.edit().putLong("sent_at", nowMs).apply()
        Log.i(TAG, "kept ${parts.size} part(s) on the Dell")
        return true
    }

    /**
     * A fresh install takes its memory back once: only when it has learned nothing yet, and only for what is empty here.
     * Returns how many parts were put back, or -1 when nothing was asked.
     */
    suspend fun restoreIfFresh(container: AppContainer, context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("restored", false)) return -1
        if (!looksFresh(container)) {
            prefs.edit().putBoolean("restored", true).apply()
            return -1
        }
        val token = container.settings.token.first() ?: return -1
        val saved = container.api(container.settings.baseUrl.first()).phoneMemory("Bearer $token")
        var n = 0
        saved["sensors"]?.dataOf()?.let { d ->
            container.sensors.restoreMemory(d.jsonObject.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap())
            n++
        }
        saved["answers"]?.dataOf()?.let { d -> restorePrefs(context, d.jsonObject); n++ }
        saved["lessons"]?.dataOf()?.let { d -> restoreFiles(context, d.jsonObject); n++ }
        saved["events"]?.dataOf()?.let { d ->
            val rows = d.jsonArray.mapNotNull { e -> runCatching { eventOf(e.jsonObject) }.getOrNull() }
            rows.forEach { container.database.eventDao().put(it) }
            n++
        }
        prefs.edit().putBoolean("restored", true).apply()
        Log.i(TAG, "a fresh install took back $n part(s) from the Dell")
        return n
    }

    /** The phone's own copy of what he told Skye (his week, places, budgets, signals), refreshed whenever his week is there. */
    private const val KEEP = "memory-keep.json"

    /**
     * His week went missing (2026-11-23: a store half-written when the phone died started fresh, and Skye said he was
     * "free at night"): put back what is empty, from the phone's own copy first, else from the Dell. Never over anything
     * set since. Asks the Dell at most every 6 hours. True when his week is back.
     */
    suspend fun restoreMissing(container: AppContainer, context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Once: the places lost with his week (home, gym, Hillside, church, Rotaract) come back from the Dell's saved copy.
        if (!prefs.getBoolean("places_merged_1125", false)) {
            val token = container.settings.token.first()
            if (token != null) {
                val saved = container.api(container.settings.baseUrl.first()).phoneMemory("Bearer $token")
                for (part in listOf("routine", "sensors")) {
                    val d = saved[part]?.dataOf() as? JsonObject ?: continue
                    val n = container.sensors.mergeMemory(d.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap())
                    Log.i(TAG, "merged $n lost place(s) back from the Dell's '$part'")
                }
                prefs.edit().putBoolean("places_merged_1125", true).apply()
            }
        }
        val mem = container.sensors.memory()
        val keep = File(context.filesDir, KEEP)
        if (mem["routine"] != null) {
            runCatching { keep.writeText(org.json.JSONObject(mem).toString()) }
            return false
        }
        val local = runCatching { org.json.JSONObject(keep.readText()) }.getOrNull()
        if (local != null && local.has("routine")) {
            container.sensors.restoreMemory(local.keys().asSequence().associateWith { local.getString(it) })
            Log.i(TAG, "his week was missing; put back from the phone's copy")
            return true
        }
        if (nowMs - prefs.getLong("missing_asked_at", 0L) < 6 * 60 * 60_000L) return false
        prefs.edit().putLong("missing_asked_at", nowMs).apply()
        val token = container.settings.token.first() ?: return false
        val saved = container.api(container.settings.baseUrl.first()).phoneMemory("Bearer $token")
        for (part in listOf("sensors", "routine")) {
            val d = saved[part]?.dataOf() as? JsonObject ?: continue
            if (d["routine"] == null) continue
            container.sensors.restoreMemory(d.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap())
            Log.i(TAG, "his week was missing; put back from the Dell's '$part'")
            return true
        }
        Log.i(TAG, "his week is missing here and on the Dell")
        return false
    }

    /** Nothing learned here yet: no stated week, no named places, next to no events. */
    private suspend fun looksFresh(container: AppContainer): Boolean {
        val mem = container.sensors.memory()
        val events = runCatching { container.database.eventDao().count() }.getOrDefault(0)
        return mem["routine"] == null && mem["spots"] == null && events < 200
    }

    private fun JsonElement.dataOf(): JsonElement? = (this as? JsonObject)?.get("data")?.takeIf { it !is JsonNull }

    // --- the parts ------------------------------------------------------------------------------

    /** Every part, by the name the Dell keeps it under. */
    suspend fun gather(container: AppContainer, context: Context, nowMs: Long): Map<String, JsonElement> =
        buildMap {
            put("sensors", buildJsonObject { container.sensors.memory().forEach { (k, v) -> put(k, v) } })
            put("answers", prefsOf(context))
            put("lessons", filesOf(context))
            val since = nowMs - EVENT_DAYS * 86_400_000L
            val rows = runCatching { container.database.eventDao().since(since) }.getOrDefault(emptyList()).filterNot { PRIVATE_EVENTS.containsMatchIn(it.type) }
            put("events", buildJsonArray { rows.forEach { add(eventJson(it)) } })
        }

    /** Each learning store as {store: {key: {t, v}}}, typed so it comes back as it was. */
    fun prefsOf(context: Context): JsonObject =
        buildJsonObject {
            for (name in LEARNING_PREFS) {
                val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                if (all.isEmpty()) continue
                put(
                    name,
                    buildJsonObject {
                        all.forEach { (k, v) ->
                            val typed: JsonObject? =
                                when (v) {
                                    is String -> buildJsonObject { put("t", "s"); put("v", v) }
                                    is Boolean -> buildJsonObject { put("t", "b"); put("v", v) }
                                    is Int -> buildJsonObject { put("t", "i"); put("v", v) }
                                    is Long -> buildJsonObject { put("t", "l"); put("v", v) }
                                    is Float -> buildJsonObject { put("t", "f"); put("v", v) }
                                    is Set<*> -> buildJsonObject { put("t", "set"); put("v", JsonArray(v.map { JsonPrimitive(it.toString()) })) }
                                    else -> null
                                }
                            if (typed != null) put(k, typed)
                        }
                    },
                )
            }
        }

    /** Put [saved] back into the stores, key by key, never over a key the phone already has. */
    fun restorePrefs(context: Context, saved: JsonObject) {
        for ((name, keys) in saved) {
            if (name !in LEARNING_PREFS) continue
            val p = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val e = p.edit()
            for ((k, typed) in keys.jsonObject) {
                if (p.contains(k)) continue
                val o = typed.jsonObject
                val v = o["v"] ?: continue
                when ((o["t"] as? JsonPrimitive)?.contentOrNull) {
                    "s" -> e.putString(k, (v as JsonPrimitive).contentOrNull)
                    "b" -> (v as JsonPrimitive).booleanOrNull?.let { e.putBoolean(k, it) }
                    "i" -> (v as JsonPrimitive).longOrNull?.let { e.putInt(k, it.toInt()) }
                    "l" -> (v as JsonPrimitive).longOrNull?.let { e.putLong(k, it) }
                    "f" -> (v as JsonPrimitive).contentOrNull?.toFloatOrNull()?.let { e.putFloat(k, it) }
                    "set" -> e.putStringSet(k, v.jsonArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet())
                }
            }
            e.apply()
        }
    }

    fun filesOf(context: Context): JsonObject =
        buildJsonObject {
            for (name in FILES) {
                val f = File(context.applicationContext.filesDir, name)
                if (f.isFile && f.length() in 1..1_500_000L) runCatching { put(name, f.readText()) }
            }
        }

    /** Each file back where it was, only when the phone has none. */
    fun restoreFiles(context: Context, saved: JsonObject) {
        for ((name, body) in saved) {
            if (name !in FILES) continue
            val text = (body as? JsonPrimitive)?.contentOrNull ?: continue
            val f = File(context.applicationContext.filesDir, name)
            if (f.exists() && f.length() > 0) continue
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(f)
            }
        }
    }

    fun eventJson(r: EventRow): JsonObject =
        buildJsonObject {
            put("at", r.at)
            put("type", r.type)
            r.refId?.let { put("ref", it) }
            r.context?.let { put("ctx", it) }
            r.outcome?.let { put("out", it) }
        }

    fun eventOf(o: JsonObject): EventRow =
        EventRow(
            at = (o["at"] as JsonPrimitive).longOrNull ?: error("no time"),
            type = (o["type"] as JsonPrimitive).contentOrNull ?: error("no type"),
            refId = (o["ref"] as? JsonPrimitive)?.contentOrNull,
            context = (o["ctx"] as? JsonPrimitive)?.contentOrNull,
            outcome = (o["out"] as? JsonPrimitive)?.contentOrNull,
        )
}
