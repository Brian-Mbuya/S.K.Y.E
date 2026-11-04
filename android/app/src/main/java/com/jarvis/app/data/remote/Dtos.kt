package com.jarvis.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// Two sources of truth and nothing else (v5): the commitments Brian typed —
// units, timetable, deadlines, reminders, tasks — and the signals the phone
// publishes plus what Jarvis decided about them.

@Serializable
data class HealthDto(val status: String, val version: String)

@Serializable
data class UnitNextClass(
    val weekday: Int = 0,
    @SerialName("start_time") val startTime: String = "",
    @SerialName("end_time") val endTime: String = "",
    val venue: String = "",
    @SerialName("starts_at") val startsAt: String = "",
)

@Serializable
data class UnitCardDto(
    val id: String,
    val code: String,
    val title: String,
    val semester: String = "",
    @SerialName("next_class") val nextClass: UnitNextClass? = null,
    @SerialName("materials_count") val materialsCount: Int = 0,
    @SerialName("questions_count") val questionsCount: Int = 0,
    @SerialName("verified_questions") val verifiedQuestions: Int = 0,
    val attempts: Int = 0,
    val accuracy: Double? = null,
)

@Serializable
data class TaskDto(
    val id: String,
    val title: String,
    val detail: String? = null,
    val status: String = "pending",
    /** When it is due, when he said (2026-10-07). */
    @SerialName("due_at") val dueAt: String? = null,
)

/** [eventId]: the outbox event id; a retried create is the same task on the Dell (2026-10-27). */
@Serializable
data class TaskCreate(val title: String, val detail: String? = null, @SerialName("due_at") val dueAt: String? = null, @SerialName("event_id") val eventId: String? = null)

/** What he changed on the task sheet (PATCH /tasks/{id}, 2026-10-13); null is left alone, [clearDue] takes the date off. */
@Serializable
data class TaskEdit(
    val title: String? = null,
    val detail: String? = null,
    @SerialName("due_at") val dueAt: String? = null,
    @SerialName("clear_due") val clearDue: Boolean = false,
)

/** An edit waiting in the outbox: by id, or by its old title for a task the Dell has not numbered yet. */
@Serializable
data class TaskEditOp(val id: String, @SerialName("match_title") val matchTitle: String, val edit: TaskEdit)

@Serializable
data class ProfileDto(
    val exists: Boolean,
    @SerialName("user_id") val userId: String,
    val tz: String? = null,
    @SerialName("display_name") val displayName: String? = null,
)

@Serializable
data class ProfileUpdate(val tz: String, @SerialName("display_name") val displayName: String? = null)

@Serializable
data class SemesterDto(
    val id: String,
    val label: String,
    @SerialName("starts_on") val startsOn: String? = null,
    @SerialName("ends_on") val endsOn: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
)

@Serializable
data class CourseDto(
    val id: String,
    val code: String,
    val title: String,
    val semester: String,
    @SerialName("credit_hours") val creditHours: Double? = null,
    val lecturer: String? = null,
)

/** What a timetable PDF did once read on the Dell. */
@Serializable
data class TimetableImportDto(
    val imported: Int,
    @SerialName("already_there") val alreadyThere: Int,
    @SerialName("units_created") val unitsCreated: List<String> = emptyList(),
    val reader: String = "",
    val unparsed: List<String> = emptyList(),
    val slots: List<TimetableSlotDto> = emptyList(),
)

@Serializable
data class TimetableSlotDto(
    val id: String,
    @SerialName("course_id") val courseId: String,
    @SerialName("course_code") val courseCode: String,
    @SerialName("course_title") val courseTitle: String,
    val weekday: Int,
    @SerialName("start_time") val startTime: String,
    @SerialName("end_time") val endTime: String,
    val venue: String? = null,
    val tz: String,
)

@Serializable
data class AssessmentDto(
    val id: String,
    @SerialName("course_id") val courseId: String,
    @SerialName("course_code") val courseCode: String,
    val kind: String,
    val title: String? = null,
    @SerialName("assessment_date") val assessmentDate: String,
    @SerialName("due_time") val dueTime: String? = null,
    val weight: Double? = null,
    val notes: String? = null,
)

@Serializable
data class AssessmentCreate(
    @SerialName("course_id") val courseId: String,
    val kind: String,
    val title: String? = null,
    @SerialName("assessment_date") val assessmentDate: String,
    @SerialName("due_time") val dueTime: String? = null,
    val weight: Double? = null,
    val notes: String? = null,
)

@Serializable
data class ReminderWindowDto(
    @SerialName("generated_at") val generatedAt: String,
    @SerialName("horizon_days") val horizonDays: Int,
    val timezone: String,
    val events: List<ReminderEventDto>,
)

@Serializable
data class ReminderEventDto(
    val id: String,
    @SerialName("alarm_id") val alarmId: Int,
    val kind: String,
    val channel: String,
    @SerialName("fire_at") val fireAt: String,
    val title: String,
    val body: String,
    val exact: Boolean,
    @SerialName("deep_link") val deepLink: String,
    /** The phone's event id when the phone typed it: its local row gives way to this one (device audit D2). */
    @SerialName("client_event_id") val clientEventId: String? = null,
)

@Serializable
data class OnboardingDto(
    val complete: Boolean,
    @SerialName("next_step") val nextStep: String? = null,
    @SerialName("has_profile") val hasProfile: Boolean = false,
    @SerialName("has_timezone") val hasTimezone: Boolean = false,
    @SerialName("has_semester") val hasSemester: Boolean = false,
    @SerialName("unit_count") val unitCount: Int = 0,
    @SerialName("slot_count") val slotCount: Int = 0,
    @SerialName("assessment_count") val assessmentCount: Int = 0,
)

@Serializable
data class CapabilityStateDto(
    val status: String = "unknown",
    val reason: String? = null,
    @SerialName("observed_at") val observedAt: String? = null,
)

@Serializable
data class CapabilitiesDto(val states: Map<String, CapabilityStateDto> = emptyMap())

/** What the server actually serves: its version and the routes it mounts. */
@Serializable
data class SelfStateDto(
    @SerialName("app_version") val appVersion: String = "",
    @SerialName("served_tools") val servedTools: List<String> = emptyList(),
    @SerialName("served_routes") val servedRoutes: List<String> = emptyList(),
)

/** An outbox payload: which reminder to delete on the Dell, by id or by the capture's event id. */
@Serializable
data class ReminderDelete(val id: String? = null, @SerialName("event_id") val eventId: String? = null)

@Serializable
data class ReminderCreate(
    val text: String,
    /** ISO 8601; a naive value is read in [tz]. */
    @SerialName("fire_at") val fireAt: String,
    val rrule: String? = null,
    val tz: String = "Africa/Nairobi",
    /** The outbox event id: a retry of the same capture is the same reminder. */
    @SerialName("event_id") val eventId: String? = null,
)

@Serializable
data class ReminderDto(
    val id: String,
    val text: String,
    val rrule: String? = null,
    val tz: String = "Africa/Nairobi",
    val dtstart: String,
    @SerialName("next_fire_at") val nextFireAt: String? = null,
    val active: Boolean = true,
    @SerialName("client_event_id") val clientEventId: String? = null,
)

/**
 * One observation for the context bus. [features] holds derived values only —
 * a battery percentage, a place category — never coordinates, names or text.
 */
@Serializable
data class ContextEventIn(
    @SerialName("event_id") val eventId: String,
    val source: String,
    val type: String = "observation",
    @SerialName("occurred_at") val occurredAt: String,
    @SerialName("privacy_class") val privacyClass: String = "behavioural",
    val features: JsonObject,
    /** Which app, for notification-shaped sources. `package` is a Kotlin keyword. */
    @SerialName("package") val packageName: String? = null,
    @SerialName("schema_version") val schemaVersion: Int = 1,
)

@Serializable
data class ContextBatchIn(
    // The real phone is "phone"; a debug build is "emulator", so the Dell can
    // always tell a simulation from his day (2026-09-23).
    @SerialName("device_id") val deviceId: String = if (com.jarvis.app.BuildConfig.DEBUG) "emulator" else "phone",
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val events: List<ContextEventIn>,
)

@Serializable
data class ContextIngestDto(
    // Lists of event ids, as the Dell sends them (2026-09-23: these were Ints,
    // so every response failed to parse and every row was dropped as
    // "rejected" — which hid the real rejections, like 'personal').
    val accepted: List<String> = emptyList(),
    val duplicates: List<String> = emptyList(),
    val rejected: List<ContextRejectDto> = emptyList(),
)

@Serializable
data class ContextRejectDto(
    @SerialName("event_id") val eventId: String = "",
    val reason: String = "",
)

@Serializable
data class ConsentIn(
    val source: String,
    val enabled: Boolean,
    val purpose: String = "",
    @SerialName("server_retention_days") val serverRetentionDays: Int = 90,
    @SerialName("on_device_retention_hours") val onDeviceRetentionHours: Int = 24,
    @SerialName("package_allowlist") val packageAllowlist: List<String> = emptyList(),
)

@Serializable
data class ConsentRowDto(
    val source: String,
    val enabled: Boolean,
    @SerialName("upload_mode") val uploadMode: String = "features_only",
)

@Serializable
data class ConsentGrantDto(
    val enabled: Boolean = false,
    val purpose: String = "",
    @SerialName("revoked_at") val revokedAt: String? = null,
)

@Serializable
data class ConsentStateDto(
    val sources: List<String> = emptyList(),
    val granted: Map<String, ConsentGrantDto> = emptyMap(),
)

/** One decision from the day's log — silences included, with the gate that made them. */
@Serializable
data class LearningLogDto(
    val id: String,
    val at: String,
    val action: String,
    @SerialName("withheld_action") val withheldAction: String? = null,
    val spoke: Boolean = false,
    @SerialName("suppressed_by") val suppressedBy: String? = null,
    val reasons: List<String> = emptyList(),
    val response: String? = null,
    val reward: Double? = null,
    val predicted: Double? = null,
)

/** The gates' thresholds, as the server reports them. The phone never sets these. */
@Serializable
data class LearningStatsDto(val thresholds: LearningThresholdsDto = LearningThresholdsDto())

@Serializable
data class LearningThresholdsDto(
    @SerialName("quiet_from") val quietFrom: String = "23:00",
    @SerialName("quiet_until") val quietUntil: String = "07:00",
    @SerialName("max_per_day") val maxPerDay: Int = 4,
)

@Serializable
data class NudgeFeedbackIn(
    /** accepted | dismissed | ignored | stop_this */
    val response: String,
)

@Serializable
data class NudgeFeedbackDto(val id: String, val response: String? = null, val reward: Double? = null)

/** One decision, as `/learning/evaluate` returns it. Usually DO_NOTHING. */
@Serializable
data class EvaluateDto(
    val action: String = "DO_NOTHING",
    val speaks: Boolean = false,
    val reasons: List<String> = emptyList(),
    @SerialName("suppressed_by") val suppressedBy: String? = null,
    @SerialName("recommendation_id") val recommendationId: String? = null,
)

@Serializable
data class ImportantMessageDto(
    val id: String,
    val at: String,
    val app: String = "",
    val sender: String = "",
    val group: String? = null,
    val text: String = "",
    val score: Int = 0,
    val reasons: List<String> = emptyList(),
    val unit: String? = null,
    val kind: String? = null,
    val `when`: String? = null,
    @SerialName("suggested_capture") val suggestedCapture: String? = null,
)

/** One of the phone's own decisions, for the Dell's log. */
@Serializable
data class DecisionIn(
    val id: String,
    val at: String,
    val action: String,
    val reasons: List<String> = emptyList(),
    val spoke: Boolean = false,
    @SerialName("suppressed_by") val suppressedBy: String? = null,
    val urgent: Boolean = false,
    val response: String? = null,
)

@Serializable
data class DecisionsBatchIn(val decisions: List<DecisionIn>)

@Serializable
data class DecisionsBatchOut(val accepted: Int = 0, val updated: Int = 0)

// --- a message for the model (2026-09-23) ---------------------------------------------------

@Serializable
data class UnderstandLine(val sender: String? = null, val text: String, val at: String)

@Serializable
data class UnderstandSlot(val code: String, val weekday: Int, val start: String, val end: String, val venue: String? = null)

/** One turn of the conversation, as the Dell's Jarvis reads it (POST /jarvis/talk). */
@Serializable
data class TalkTurn(val who: String, val text: String)

@Serializable
data class TalkIn(val text: String, val briefing: String, val history: List<TalkTurn> = emptyList(), val now: String, val next: String = "")

/** Jarvis's answer: a decision in the phone's closed contract, and whether Python on the Dell could vouch for it. */
@Serializable
data class TalkOut(val decision: JsonObject? = null, val checked: Boolean = false, val web: Boolean = false, val why: String? = null)

/** His answer to a card from the Dell's reading (POST /messages/labels): what it reads with next. */
@Serializable
data class LabelIn(
    @SerialName("message_id") val messageId: String,
    val text: String,
    val chat: String,
    val kind: String,
    val accepted: Boolean,
    val at: String,
)

@Serializable
data class UnderstandIn(
    val conversation: String,
    val group: Boolean,
    val sender: String? = null,
    val text: String,
    val at: String,
    val now: String,
    val history: List<UnderstandLine> = emptyList(),
    val timetable: List<UnderstandSlot> = emptyList(),
    val units: List<String> = emptyList(),
)

@Serializable
data class UnderstandOut(
    /** confirm / cancel / move / venue / event / task / ask / fyi / noise */
    val kind: String = "fyi",
    val summary: String = "",
    val unit: String? = null,
    val title: String? = null,
    val date: String? = null,
    val time: String? = null,
    val venue: String? = null,
    @SerialName("needs_reply") val needsReply: Boolean = false,
    val confidence: Double = 0.0,
    /** Why nothing was read: over budget, no model configured, … */
    val skipped: String? = null,
    /** "understand/1" (shared/contracts/understand.v1.json); absent from an older Dell. */
    val contract: String? = null,
)

/** Yesterday as the phone's sensors saw it, for the P4 to read back and learn from (POST /learning/reflect, 2026-10-13). */
@Serializable
data class ReflectStay(
    val place: String,
    val start: String,
    val end: String,
    val minutes: Int,
    val apps: Map<String, Int> = emptyMap(),
    /** His pulse at its highest there (2026-10-14: a field at 168 is training, not hanging out). */
    @SerialName("peak_pulse") val peakPulse: Int? = null,
)

@Serializable
data class ReflectHome(val key: String, val minutes: Int, val apps: Map<String, Int> = emptyMap())

@Serializable
data class ReflectIn(
    val day: String,
    val stays: List<ReflectStay> = emptyList(),
    val home: List<ReflectHome> = emptyList(),
    val steps: Int? = null,
    @SerialName("resting_pulse") val restingPulse: Int? = null,
    @SerialName("usual_resting") val usualResting: Int? = null,
    @SerialName("peak_pulse") val peakPulse: Int? = null,
    @SerialName("sleep_minutes") val sleepMinutes: Int? = null,
    val chats: Map<String, Int> = emptyMap(),
    val known: Map<String, String> = emptyMap(),
    val open: List<String> = emptyList(),
    /** When the phone took no readings ("02:10–06:40"): what the day cannot say (Brief v2, tick gaps). */
    val quiet: List<String> = emptyList(),
)

/** One finished day queued for the P4 through the outbox (POST /learning/digests, Brief v2 milestone 1). */
@Serializable
data class DigestIn(@SerialName("digest_id") val digestId: String, val digest: ReflectIn)

/** What the P4 made of a day (GET /learning/reflections), for the phone to keep. */
@Serializable
data class ReflectionOut(
    @SerialName("digest_id") val digestId: String,
    val day: String,
    val summary: String = "",
    val proposals: List<ReflectProposal> = emptyList(),
    @SerialName("processed_at") val processedAt: String,
    val model: String = "",
)

/** What the P4 proposes Skye learns: for an unexplained place or stretch, its guess and the fact behind it. */
/** One record the P4 proposes (Brief v2 milestone 3): a hypothesis until his answer. */
@Serializable
data class RecordOut(
    val id: String,
    val source: String,
    val key: String,
    val kind: String = "preference",
    val claim: String = "",
    val value: String? = null,
    val evidence: List<String> = emptyList(),
    val status: String = "proposed",
    val model: String = "",
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("review_at") val reviewAt: String,
)

/** A line from the chat before the one the P4 reads for a task (2026-11-04). */
@Serializable
data class TaskEarlier(
    val sender: String? = null,
    val text: String,
)

/** A message that may be a task, for the P4 to decide and name (2026-11-04). */
@Serializable
data class TaskReadIn(
    val text: String,
    val chat: String,
    val group: Boolean,
    val sender: String? = null,
    val history: List<TaskEarlier> = emptyList(),
)

/** [task] null: the P4 could not read it, ask again. */
@Serializable
data class TaskReadOut(
    val task: Boolean? = null,
    val title: String? = null,
    val why: String? = null,
)

/** A line the phone's model read, for the P4 to check (2026-10-15, the teacher). Idempotent on [lineId]. */
@Serializable
data class PhoneReadingIn(
    @SerialName("line_id") val lineId: String,
    val conversation: String,
    val group: Boolean,
    val sender: String? = null,
    val text: String,
    val at: String,
    val kind: String,
)

/** A brief for the P4 to write (2026-10-22, POST /learning/brief): the day's facts and what Skye recommends. */
@Serializable
data class BriefIn(val kind: String, val day: String, val facts: List<String>, val advice: List<String> = emptyList())

/** The P4's brief, or why there is none. */
@Serializable
data class BriefOut(val text: String? = null, val by: String? = null, val why: String? = null)

/** A headline the Dell found could change his day (2026-10-20, GET /world/news). */
@Serializable
data class WorldNewsItem(val title: String, val kind: String, val link: String? = null, val at: String? = null)

@Serializable
data class WorldNewsOut(@SerialName("fetched_at") val fetchedAt: String? = null, val items: List<WorldNewsItem> = emptyList())

/** A line the P4 read otherwise than the phone's model did: [kind] is the right one. */
@Serializable
data class LessonOut(
    @SerialName("line_id") val lineId: String,
    val conversation: String = "",
    val text: String,
    @SerialName("phone_kind") val phoneKind: String,
    val kind: String,
    @SerialName("checked_at") val checkedAt: String,
    /** Teacher v2 (roadmap M5): "candidate" (backed by the code's checks) or "silver" (only worth asking him). */
    val tier: String = "candidate",
)

/** His answer to Skye's question on [key], for the Dell's records. */
@Serializable
data class RecordAnswer(val key: String, val value: String)

@Serializable
data class ReflectProposal(val key: String, val value: String, val because: String = "")


/** A one-to-one chat's last lines, for the Dell's plan reader (2026-10-27, `POST /messages/plan`). */
@Serializable
data class PlanLine(val who: String, val text: String, val at: String)

@Serializable
data class PlanIn(val chat: String, val lines: List<PlanLine>, val now: String)

/** The model's reading (`read`) and, when Python vouched for it, the plan; the phone checks again either way. */
@Serializable
data class PlanResult(val plan: kotlinx.serialization.json.JsonObject? = null, val read: kotlinx.serialization.json.JsonObject? = null, val why: String? = null)

/** Names in his world for the Dell to look up on the web, the term alone (2026-11-03, POST /knowledge/terms). */
@Serializable
data class TermsIn(val terms: List<String>)

/** What a name is, with where it was read and until when it holds; an empty summary is "nothing found". */
@Serializable
data class TermOut(val term: String, val summary: String = "", val source: String = "", @SerialName("expires_at") val expiresAt: String = "")

/** His checklist's lines, titles only, and which title he meant where he was asked (2026-11-04). */
@Serializable
data class FilmListItem(val text: String, val done: Boolean = false)

@Serializable
data class FilmListIn(val items: List<FilmListItem>, val chosen: Map<String, String> = emptyMap())

@Serializable
data class FilmChoice(@SerialName("imdb_id") val imdbId: String, val label: String)

/** One line of his list against the bar: pass, below, ask, unknown or taste. */
@Serializable
data class FilmLine(
    val text: String,
    val done: Boolean = false,
    val status: String = "unknown",
    @SerialName("imdb_id") val imdbId: String? = null,
    val title: String? = null,
    val year: Int? = null,
    val kind: String? = null,
    val rating: Double? = null,
    val choices: List<FilmChoice> = emptyList(),
)

/** A title on the week's slate: IMDb's numbers, the P4's reading of its plot. */
@Serializable
data class FilmTitleOut(
    @SerialName("imdb_id") val imdbId: String,
    val kind: String,
    val title: String,
    val year: Int? = null,
    @SerialName("runtime_min") val runtimeMin: Int? = null,
    val genres: String = "",
    val rating: Double,
    val traits: Map<String, Int> = emptyMap(),
    val tone: String = "medium",
    val pitch: String = "",
    @SerialName("on_list") val onList: Boolean = false,
    val surprise: Boolean = false,
)

@Serializable
data class FilmStatus(val pool: Int = 0, val judged: Int = 0, @SerialName("ratings_at") val ratingsAt: String? = null)

/** The week's slate, kept on the phone so a pick works with the Dell off. */
@Serializable
data class FilmSlate(
    val week: String = "",
    val titles: List<FilmTitleOut> = emptyList(),
    val taste: Map<String, Double> = emptyMap(),
    val list: List<FilmLine> = emptyList(),
    val watched: List<String> = emptyList(),
    val status: FilmStatus = FilmStatus(),
)

/** What he said about a title: watching, loved, fine or nope. Idempotent on [eventId]. */
@Serializable
data class FilmFeedbackIn(
    @SerialName("event_id") val eventId: String,
    @SerialName("imdb_id") val imdbId: String,
    val verdict: String,
    val mood: String? = null,
)
