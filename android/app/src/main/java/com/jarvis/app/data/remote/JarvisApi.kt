package com.jarvis.app.data.remote

import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

interface JarvisApi {
    @GET("healthz")
    suspend fun health(): HealthDto

    @POST("chat")
    suspend fun chat(
        @Header("Authorization") authorization: String,
        @Body body: ChatRequest,
    ): ChatResponse

    /** What the in-flight turn is doing. Polled while waiting on `chat`. */
    @GET("chat/progress/{id}")
    suspend fun turnProgress(
        @Header("Authorization") authorization: String,
        @Path("id") turnId: String,
    ): TurnProgressDto

    /** A durable job's state and its persisted progress. */
    @GET("jobs/{id}")
    suspend fun job(
        @Header("Authorization") authorization: String,
        @Path("id") jobId: String,
    ): JobDto

    @GET("conversations")
    suspend fun listConversations(
        @Header("Authorization") authorization: String,
    ): List<ConversationSummaryDto>

    @GET("conversations/{id}")
    suspend fun conversation(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
    ): ConversationDetailDto

    @DELETE("conversations/{id}")
    suspend fun archiveConversation(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
    )

    @Multipart
    @POST("documents/ingest")
    suspend fun ingestDocument(
        @Header("Authorization") authorization: String,
        @Part file: MultipartBody.Part,
        @Part("course_id") courseId: RequestBody? = null,
    ): IngestResponse

    @GET("documents/{id}")
    suspend fun documentStatus(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
    ): DocumentStatusResponse

    // --- study / academic ---
    @GET("documents")
    suspend fun listDocuments(
        @Header("Authorization") auth: String,
        @Query("course_id") courseId: String? = null,
    ): List<DocumentListItem>

    @GET("documents/{id}/questions")
    suspend fun listQuestions(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): List<QuestionDto>

    @POST("documents/{id}/questions/extract")
    suspend fun extractQuestions(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): ExtractResponseDto

    @PATCH("questions/{id}")
    suspend fun correctQuestion(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: QuestionCorrection,
    ): QuestionDto

    @POST("questions/{id}/attempts")
    suspend fun recordAttempt(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: AttemptRequest,
    ): AttemptDto

    @GET("analytics/summary")
    suspend fun analyticsSummary(@Header("Authorization") auth: String): AnalyticsSummaryDto

    /** Personal performance, per question. Not exam frequency — see the report. */
    @GET("analytics/weak-questions")
    suspend fun weakQuestions(@Header("Authorization") auth: String): List<WeakQuestionDto>

    /** Verification is what moves a question into the analytics the planner uses. */
    @POST("questions/{id}/verify")
    suspend fun verifyQuestion(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): QuestionDto

    /** A row the reader took for a question and was not. Rare; the deck's third button. */
    @DELETE("questions/{id}")
    suspend fun deleteQuestion(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): Map<String, String>

    /** The verification deck: every question still waiting for a human, with its unit and file. */
    @GET("questions/unverified")
    suspend fun unverifiedQuestions(
        @Header("Authorization") auth: String,
        @Query("limit") limit: Int = 60,
    ): List<DeckQuestionDto>

    /** Confirm what was swiped right, in one call. Repeating the same ids changes nothing. */
    @POST("questions/verify:batch")
    suspend fun verifyQuestions(
        @Header("Authorization") auth: String,
        @Body body: VerifyBatchIn,
    ): VerifyBatchOut

    @GET("analytics/topic-ratings")
    suspend fun topicRatings(@Header("Authorization") auth: String): TopicRatingsDto

    @GET("study/due")
    suspend fun dueReviews(@Header("Authorization") auth: String): List<DueReviewDto>

    @GET("actions/pending")
    suspend fun pendingActions(@Header("Authorization") auth: String): List<PendingActionDto>

    @POST("actions/{id}/approve")
    suspend fun approveAction(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): ActionResultDto

    @POST("actions/{id}/reject")
    suspend fun rejectAction(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): ActionResultDto

    @GET("self/state")
    suspend fun selfState(@Header("Authorization") auth: String): SelfStateDto

    @GET("self/capabilities")
    suspend fun capabilities(@Header("Authorization") auth: String): CapabilitiesDto

    // --- planner (Phase 7) ---------------------------------------------------
    // The deterministic planner has existed server-side since Phase 7 and the
    // app has never called it, so Full Today never reached the phone.

    @GET("planner/today")
    suspend fun plannerToday(@Header("Authorization") auth: String): TodayFocusDto

    @POST("planner/plan")
    suspend fun buildPlan(@Header("Authorization") auth: String): PlanDto

    @POST("planner/items/{id}/session")
    suspend fun recordBlock(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body feedback: SessionFeedbackDto,
    ): SessionResultDto

    // --- dashboard / units / tasks ---
    @GET("academics/overview")
    suspend fun overview(@Header("Authorization") auth: String): TodayOverviewDto

    @GET("academics/units")
    suspend fun units(@Header("Authorization") auth: String): List<UnitCardDto>

    @GET("tasks")
    suspend fun listTasks(@Header("Authorization") auth: String): List<TaskDto>

    @POST("tasks")
    suspend fun createTask(
        @Header("Authorization") auth: String,
        @Body body: TaskCreate,
    ): TaskDto

    @POST("tasks/{id}/complete")
    suspend fun completeTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): TaskDto

    /** Undo a completion. Idempotent, so a retry is safe. */
    @POST("tasks/{id}/reopen")
    suspend fun reopenTask(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): TaskDto

    @POST("academics/units/{id}/practice")
    suspend fun generatePractice(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("count") count: Int = 5,
    ): PracticePaperDto

    // --- Phase 2: manual semester setup ---
    @POST("academics/undo")
    suspend fun undo(
        @Header("Authorization") auth: String,
        @Body body: UndoRequest,
    ): ChangeDto

    @GET("academics/changes")
    suspend fun changes(
        @Header("Authorization") auth: String,
        @Query("limit") limit: Int = 20,
    ): List<ChangeDto>

    // --- documents: review queue and grounded answers ---
    @GET("documents/{id}/pages")
    suspend fun documentPages(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("review_only") reviewOnly: Boolean = false,
    ): List<PageDto>

    @PATCH("documents/{id}/pages/{page}")
    suspend fun correctPage(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Path("page") page: Int,
        @Body body: PageCorrection,
    ): PageDto

    @GET("documents/{id}/job")
    suspend fun ingestJob(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): IngestJobDto

    @DELETE("documents/{id}")
    suspend fun deleteDocument(@Header("Authorization") auth: String, @Path("id") id: String)

    @POST("qa")
    suspend fun ask(
        @Header("Authorization") auth: String,
        @Body body: QaRequest,
    ): QaResponse

    @POST("documents/reindex")
    suspend fun reindex(@Header("Authorization") auth: String): ReindexResult

    @GET("academics/onboarding")
    suspend fun onboarding(@Header("Authorization") auth: String): OnboardingDto

    @GET("academics/profile")
    suspend fun profile(@Header("Authorization") auth: String): ProfileDto

    @PUT("academics/profile")
    suspend fun saveProfile(
        @Header("Authorization") auth: String,
        @Body body: ProfileUpdate,
    ): ProfileDto

    @GET("academics/semesters")
    suspend fun semesters(@Header("Authorization") auth: String): List<SemesterDto>

    @POST("academics/semesters")
    suspend fun saveSemester(
        @Header("Authorization") auth: String,
        @Body body: SemesterCreate,
    ): SemesterDto

    @GET("academics/courses")
    suspend fun courses(@Header("Authorization") auth: String): List<CourseDto>

    @POST("academics/courses")
    suspend fun createCourse(
        @Header("Authorization") auth: String,
        @Body body: CourseCreate,
    ): CourseDto

    @PATCH("academics/courses/{id}")
    suspend fun updateCourse(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: CoursePatch,
    ): CourseDto

    @DELETE("academics/courses/{id}")
    suspend fun deleteCourse(@Header("Authorization") auth: String, @Path("id") id: String)

    @GET("academics/timetable")
    suspend fun timetable(@Header("Authorization") auth: String): List<TimetableSlotDto>

    /** The university's timetable PDF, read on the Dell by geometry — no model, no typing. */
    @Multipart
    @POST("academics/timetable/import-pdf")
    suspend fun importTimetablePdf(
        @Header("Authorization") auth: String,
        @Part file: MultipartBody.Part,
    ): TimetableImportDto

    @POST("academics/timetable")
    suspend fun createSlots(
        @Header("Authorization") auth: String,
        @Body body: TimetableCreate,
    ): List<TimetableSlotDto>

    @PATCH("academics/timetable/{id}")
    suspend fun updateSlot(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: TimetablePatch,
    ): TimetableSlotDto

    @DELETE("academics/timetable/{id}")
    suspend fun deleteSlot(@Header("Authorization") auth: String, @Path("id") id: String)

    @GET("academics/assessments")
    suspend fun assessments(@Header("Authorization") auth: String): List<AssessmentDto>

    @POST("academics/assessments")
    suspend fun createAssessment(
        @Header("Authorization") auth: String,
        @Body body: AssessmentCreate,
    ): AssessmentDto

    @DELETE("academics/assessments/{id}")
    suspend fun deleteAssessment(@Header("Authorization") auth: String, @Path("id") id: String)

    // --- Phase 3: reminder window ---
    @GET("reminders/window")
    suspend fun reminderWindow(
        @Header("Authorization") auth: String,
        @Query("days") days: Int = 14,
    ): ReminderWindowDto

    // --- Ambient pivot, phase 2: the write path. Until these existed nothing
    // but the model could create a reminder, which made chat the last thing
    // the app depended on.
    @GET("reminders")
    suspend fun reminders(@Header("Authorization") auth: String): List<ReminderDto>

    @POST("reminders")
    suspend fun createReminder(
        @Header("Authorization") auth: String,
        @Body body: ReminderCreate,
    ): ReminderDto

    @PATCH("reminders/{id}")
    suspend fun updateReminder(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: ReminderUpdate,
    ): ReminderDto

    @DELETE("reminders/{id}")
    suspend fun deleteReminder(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
    ): ReminderDto

    // --- Ambient pivot, phase 3: the phone publishes derived features to the
    // context bus. Categories and numbers only; the boundary is server-side
    // Python and refuses anything raw.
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

    @GET("learning/log")
    suspend fun learningLog(
        @Header("Authorization") auth: String,
        @Query("limit") limit: Int = 30,
    ): List<LearningLogDto>

    @GET("brief/today")
    suspend fun briefToday(@Header("Authorization") auth: String): BriefDto

    /** What the user did about a nudge. A dismissal is a signal, not a swipe. */
    @POST("learning/recommendations/{id}/feedback")
    suspend fun nudgeFeedback(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Body body: NudgeFeedbackIn,
    ): NudgeFeedbackDto
}
