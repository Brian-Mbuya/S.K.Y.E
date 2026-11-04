package com.jarvis.app.data.remote

import okhttp3.MultipartBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * What the phone asks the Dell (v5). Two sources of truth and nothing else:
 * the commitments — timetable, deadlines, reminders, tasks — and the signals
 * the phone publishes plus what Jarvis decided about them. There is no chat
 * here and nothing that waits on a model.
 */
interface JarvisApi {
    @GET("healthz")
    suspend fun health(): HealthDto

    @GET("self/state")
    suspend fun selfState(@Header("Authorization") auth: String): SelfStateDto

    @GET("self/capabilities")
    suspend fun capabilities(@Header("Authorization") auth: String): CapabilitiesDto

    // --- commitments: tasks --------------------------------------------------------
    @GET("tasks")
    suspend fun listTasks(@Header("Authorization") auth: String): List<TaskDto>

    @POST("tasks")
    suspend fun createTask(
        @Header("Authorization") auth: String,
        @Body body: TaskCreate,
    ): TaskDto

    /** Renamed, re-dated, noted on the task sheet (2026-10-13). Idempotent. */
    @retrofit2.http.PATCH("tasks/{id}")
    suspend fun editTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: TaskEdit,
    ): TaskDto

    @POST("tasks/{id}/complete")
    suspend fun completeTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): TaskDto

    /** He skipped it: off the list on every device, for good (2026-10-07). Idempotent. */
    @POST("tasks/{id}/skip")
    suspend fun skipTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): TaskDto

    /** "Delete that task": gone on the Dell too. Idempotent (204 when already gone). */
    @retrofit2.http.DELETE("tasks/{id}")
    suspend fun deleteTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): retrofit2.Response<Unit>

    // --- commitments: the timetable and deadlines ------------------------------------
    @GET("academics/onboarding")
    suspend fun onboarding(@Header("Authorization") auth: String): OnboardingDto

    @GET("academics/profile")
    suspend fun profile(@Header("Authorization") auth: String): ProfileDto

    @PUT("academics/profile")
    suspend fun saveProfile(
        @Header("Authorization") auth: String,
        @Body body: ProfileUpdate,
    ): ProfileDto

    /** Brian's stated routine, as the Dell holds it — a JSON object, kept whole on the phone. */
    @GET("academics/routine")
    suspend fun routine(@Header("Authorization") auth: String): kotlinx.serialization.json.JsonObject

    @GET("academics/semesters")
    suspend fun semesters(@Header("Authorization") auth: String): List<SemesterDto>

    @GET("academics/courses")
    suspend fun courses(@Header("Authorization") auth: String): List<CourseDto>

    @GET("academics/units")
    suspend fun units(@Header("Authorization") auth: String): List<UnitCardDto>

    @GET("academics/timetable")
    suspend fun timetable(@Header("Authorization") auth: String): List<TimetableSlotDto>

    /** The university's timetable PDF, read on the Dell by geometry — no model, no typing. */
    @Multipart
    @POST("academics/timetable/import-pdf")
    suspend fun importTimetablePdf(
        @Header("Authorization") auth: String,
        @Part file: MultipartBody.Part,
    ): TimetableImportDto

    @DELETE("academics/timetable/{id}")
    suspend fun deleteSlot(@Header("Authorization") auth: String, @Path("id") id: String)

    @GET("academics/assessments")
    suspend fun assessments(@Header("Authorization") auth: String): List<AssessmentDto>

    @POST("academics/assessments")
    suspend fun createAssessment(
        @Header("Authorization") auth: String,
        @Body body: AssessmentCreate,
    ): AssessmentDto

    // --- commitments: reminders ------------------------------------------------------
    @GET("reminders/window")
    suspend fun reminderWindow(
        @Header("Authorization") auth: String,
        @Query("days") days: Int = 14,
    ): ReminderWindowDto

    @GET("reminders")
    suspend fun reminders(@Header("Authorization") auth: String): List<ReminderDto>

    @POST("reminders")
    suspend fun createReminder(
        @Header("Authorization") auth: String,
        @Body body: ReminderCreate,
    ): ReminderDto

    @DELETE("reminders/{id}")
    suspend fun deleteReminder(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): ReminderDto

    // --- signals: what the phone publishes, and what Jarvis decided ------------------
    @POST("context/events:batch")
    suspend fun publishContext(
        @Header("Authorization") auth: String,
        @Body body: ContextBatchIn,
    ): ContextIngestDto

    @GET("context/consent")
    suspend fun consent(@Header("Authorization") auth: String): ConsentStateDto

    @PUT("context/consent")
    suspend fun putConsent(
        @Header("Authorization") auth: String,
        @Body body: ConsentIn,
    ): ConsentRowDto

    /** The thresholds the gates run on — quiet hours, the daily cap. Read-only here. */
    @GET("learning/stats")
    suspend fun learningStats(@Header("Authorization") auth: String): LearningStatsDto

    /**
     * Ask whether there is anything worth saying now, over what the phone
     * just published. Takes no body — the phone can ask Jarvis to think,
     * never what to think. The answer is raised here, not pushed.
     */
    @POST("learning/evaluate")
    suspend fun evaluate(@Header("Authorization") auth: String): EvaluateDto

    /**
     * The phone's own decisions, silence included, into the Dell's log.
     * Idempotent on the decision id; a response on a known id updates it.
     */
    /** The phone's brain snapshot, for whoever is Jarvis's brain on the Dell (2026-09-23). */
    @PUT("self/phone")
    suspend fun putPhoneState(
        @Header("Authorization") auth: String,
        @Body body: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    /**
     * A message the phone's rules could not place, read by the Dell's model
     * (2026-09-23): Gemini on a small budget today, the P4 tomorrow. Never waited
     * on — the answer, when it comes, is a proposal like any other.
     */
    @POST("jarvis/talk")
    suspend fun talk(
        @Header("Authorization") auth: String,
        @Body body: TalkIn,
    ): TalkOut

    /** A finished day for the P4, stored by the Dell and read later (Brief v2 milestone 1). Idempotent on its id. */
    @POST("learning/digests")
    suspend fun putDigest(
        @Header("Authorization") auth: String,
        @Body body: DigestIn,
    ): kotlinx.serialization.json.JsonObject

    /** The P4's records changed since [since] (ISO), oldest change first (Brief v2 milestone 3). */
    @GET("learning/records")
    suspend fun records(
        @Header("Authorization") auth: String,
        @retrofit2.http.Query("since") since: String? = null,
    ): List<RecordOut>

    /** What the P4 is doing and why (read-only; never loads a model), for HOME's rail (2026-10-19). */
    @GET("learning/p4")
    suspend fun p4(@Header("Authorization") auth: String): kotlinx.serialization.json.JsonObject

    /** Is this message a task for him, and what is it called: the P4 decides (2026-11-04). */
    @POST("learning/task-read")
    suspend fun taskRead(
        @Header("Authorization") auth: String,
        @Body body: TaskReadIn,
    ): TaskReadOut

    /** The phone model's readings, for the P4 to check (the teacher, 2026-10-15). Idempotent on each line's id. */
    @POST("learning/phone-readings")
    suspend fun putPhoneReadings(
        @Header("Authorization") auth: String,
        @Body body: List<PhoneReadingIn>,
    ): kotlinx.serialization.json.JsonObject

    /** The Kenyan news that could change his day, sorted on the Dell (2026-10-20). */
    @GET("world/news")
    suspend fun worldNews(@Header("Authorization") auth: String): WorldNewsOut

    /** One part of what the phone learned, kept on the Dell for a reinstall (2026-10-27). */
    @retrofit2.http.PUT("phone-memory/{name}")
    suspend fun keepMemory(
        @Header("Authorization") auth: String,
        @retrofit2.http.Path("name") name: String,
        @Body body: kotlinx.serialization.json.JsonElement,
    ): kotlinx.serialization.json.JsonObject

    /** A one-to-one chat read for a plan he agreed, by the P4 (2026-10-27). */
    @retrofit2.http.POST("messages/plan")
    suspend fun planInChat(@Header("Authorization") auth: String, @Body body: PlanIn): PlanResult

    /** Every part the Dell keeps, by name: {saved_at, data}. */
    @GET("phone-memory")
    suspend fun phoneMemory(@Header("Authorization") auth: String): kotlinx.serialization.json.JsonObject

    /** The P4's words for a morning or weekly brief, vouched for on the Dell (2026-10-22); null text when it won't. */
    /** The films (2026-11-04): his list against the bar, the week's slate, his verdicts. */
    @POST("films/list")
    suspend fun putFilmList(@Header("Authorization") auth: String, @Body body: FilmListIn): List<FilmLine>

    @GET("films/slate")
    suspend fun filmSlate(@Header("Authorization") auth: String): FilmSlate

    @POST("films/feedback")
    suspend fun filmFeedback(@Header("Authorization") auth: String, @Body body: FilmFeedbackIn)

    /** What names in his world are, looked up on the Dell by the term alone (2026-11-03). */
    @POST("knowledge/terms")
    suspend fun lookUpTerms(
        @Header("Authorization") auth: String,
        @Body body: TermsIn,
    ): List<TermOut>

    @POST("learning/brief")
    suspend fun writeBrief(
        @Header("Authorization") auth: String,
        @Body body: BriefIn,
    ): BriefOut

    /** The P4's corrections of the phone model checked since [since] (ISO), oldest first. */
    @GET("learning/lessons")
    suspend fun lessons(
        @Header("Authorization") auth: String,
        @retrofit2.http.Query("since") since: String? = null,
    ): List<LessonOut>

    /** His answer to a question the P4 guessed on: confirms or rejects its records. Idempotent. */
    @POST("learning/records/answer")
    suspend fun answerRecord(
        @Header("Authorization") auth: String,
        @Body body: RecordAnswer,
    ): kotlinx.serialization.json.JsonObject

    /** What the P4 made of his days since [since] (ISO), oldest read first. */
    @GET("learning/reflections")
    suspend fun reflections(
        @Header("Authorization") auth: String,
        @retrofit2.http.Query("since") since: String? = null,
    ): List<ReflectionOut>

    @POST("messages/labels")
    suspend fun putLabels(
        @Header("Authorization") auth: String,
        @Body body: List<LabelIn>,
    ): kotlinx.serialization.json.JsonObject

    @POST("messages/understand")
    suspend fun understandMessage(
        @Header("Authorization") auth: String,
        @Body body: UnderstandIn,
    ): UnderstandOut

    @POST("learning/decisions:batch")
    suspend fun importDecisions(
        @Header("Authorization") auth: String,
        @Body body: DecisionsBatchIn,
    ): DecisionsBatchOut

    /** Today's messages a rule found worth a line, with the capture each suggests. */
    @GET("messages/important")
    suspend fun importantMessages(
        @Header("Authorization") auth: String,
        @Query("limit") limit: Int = 8,
    ): List<ImportantMessageDto>

    /** What the user did about a nudge. A dismissal is a signal; `stop_this` is an instruction. */
    @POST("learning/recommendations/{id}/feedback")
    suspend fun nudgeFeedback(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: NudgeFeedbackIn,
    ): NudgeFeedbackDto
}
