package com.jarvis.app.di

import android.content.Context
import androidx.room.Room
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.sync.Outbox
import com.jarvis.app.data.sync.RecoverySnapshot
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.brain.ContextEngine
import com.jarvis.app.data.sync.SurvivalSync
import com.jarvis.app.sensors.SensorStore
import com.jarvis.app.settings.SettingsStore
import com.jarvis.app.updates.UpdateManager
import com.jarvis.app.watch.BleWatchProvider
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Manual dependency container (no Hilt). Created once in [com.jarvis.app.JarvisApp].
 */
class AppContainer(context: Context) {

    /** Application context — safe to hold, needed to enqueue background work. */
    val appContext: Context = context.applicationContext

    val settings = SettingsStore(context.applicationContext)
    /** The toggles the user set on Signals and the last reading each sensor made. */
    val sensors = SensorStore(context.applicationContext)
    // The probe is a lambda, not a value: `api` is built below and the answer
    // must be fetched at check time anyway, against whatever base URL is
    // configured then.
    val updates =
        UpdateManager(
            context.applicationContext,
            settings,
            featureProbe = {
                val served = api(settings.baseUrl.first())
                    .selfState("Bearer " + settings.token.first())
                    .servedRoutes
                ServerFeatures.missing(served)
            },
        )

    val database: JarvisDatabase =
        Room.databaseBuilder(context.applicationContext, JarvisDatabase::class.java, "jarvis.db")
            // His learning lives only here: every step since FIRST_KEPT migrates (SchemaGuardTest).
            .addMigrations(*JarvisDatabase.MIGRATIONS)
            .fallbackToDestructiveMigrationFrom(*JarvisDatabase.wipedFrom())
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()

    /** Writes made while the server was unreachable, replayed when it is back. */
    val outbox: Outbox =
        Outbox(
            database.outboxDao(),
            onDrop = { type, why ->
                com.jarvis.app.brain.EventLog.record(database, com.jarvis.app.brain.EventType.OUTBOX_DROPPED, type, mapOf("why" to why))
            },
            onNumbered = { localId, serverId -> database.taskDao().renumber(localId, serverId) },
            // Every task queued is on his list at once, from the bar or a message alike (audit 2 N6: a task read from a
            // chat was only queued, so with the Dell off it never showed on the phone).
            onQueuedTask = { localId, title, detail ->
                database.taskDao().put(listOf(com.jarvis.app.data.local.CachedTask(localId, title, detail, "pending", System.currentTimeMillis())))
            },
            onTaskOrigin = { title, source -> taskSources.add(title, System.currentTimeMillis(), source) },
            onQueuedAssessment = { localId, body ->
                val academic = database.academicDao()
                academic.courses().firstOrNull { it.id == body.courseId }?.code?.let { code ->
                    academic.putAssessments(listOf(com.jarvis.app.data.local.CachedAssessment(localId, code, body.kind, body.title, body.assessmentDate, body.dueTime, body.weight)))
                }
            },
        )

    /** Tops up what the phone must still know once the server is gone. */
    val survival: SurvivalSync = SurvivalSync(database.survivalDao(), database.syncStateDao())

    /** The encrypted seed that survives the Dell's disk, not just its downtime. */
    val recovery: RecoverySnapshot = RecoverySnapshot(context.applicationContext)

    /** The watch, behind its seam: the phone talks MoYoung to it over BLE — reads
     *  heart rate/battery, buzzes it, pushes nudges — merged with Health Connect. */
    val watch: BleWatchProvider = BleWatchProvider(context.applicationContext, sensors)

    /** One read of everything Jarvis knows; every consumer renders from it (§1). */
    val context: ContextEngine = ContextEngine(this, context.applicationContext)

    /** Work that lives as long as the process — the watch's button events. */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    init {
        // A phone with a saved sign-in is linked to the home server; one without runs on its own (2026-12-01).
        scope.launch { runCatching { com.jarvis.app.settings.ServerLink.set(appContext, settings.token.first().isNotBlank()) } }
        // A fresh install reads every signal until he turns one off (2026-10-27); this was written and never called, so a
        // new phone read nothing (2026-12-01, fresh-phone run).
        scope.launch { runCatching { sensors.signalsOnByDefault() } }
    }

    /** The wrist as Jarvis's: status line, buttons, the alarm's second voice. */
    val wrist: com.jarvis.app.watch.WatchBridge by lazy { com.jarvis.app.watch.WatchBridge(appContext as com.jarvis.app.JarvisApp) }

    /** The conversations Jarvis read, with his reading of each line (2026-09-23). */
    val messages = com.jarvis.app.data.local.MessageMemory(java.io.File(context.applicationContext.filesDir, "messages.json"))
    /** The silent brain's jobs (dual brain M2, 2026-10-09): what to think about in the background, and how it ended. */
    /** His answers to model readings, as labels for a better phone model (dual brain M4); never leaves the phone. */
    val labels = com.jarvis.app.ai.LabelBook(java.io.File(context.applicationContext.filesDir, "labels.json"))
    /** What the P4 taught the phone's model (2026-10-15). */
    val lessons = com.jarvis.app.ai.LessonBook(java.io.File(context.applicationContext.filesDir, "lessons.json"))
    val jobs = com.jarvis.app.cognition.JobStore(java.io.File(context.applicationContext.filesDir, "cognition_jobs.json"))

    /** The moment the worker last decided, so an open screen re-renders at once. */
    val ticks = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /**
     * The one door every requested action goes through (pre-LLM hardening §8–§9): typed
     * commands today, a model's calls if one is ever plugged in. Policy, repeats and the
     * audit live here, in code.
     */
    val executor: com.jarvis.app.reasoning.ActionExecutor by lazy {
        com.jarvis.app.reasoning.DeterministicExecutor(
            com.jarvis.app.reasoning.JarvisTools,
            com.jarvis.app.reasoning.AppToolEffects(appContext as com.jarvis.app.JarvisApp),
            com.jarvis.app.reasoning.AppAudit(database),
        )
    }

    /**
     * The LLM seam with no model in it: [com.jarvis.app.reasoning.Reasoning] runs the rules,
     * then the executor. A provider would read only [com.jarvis.app.reasoning.Boundary]'s
     * view. None is plugged in, and Jarvis is whole without one.
     */
    val reasoning: com.jarvis.app.reasoning.Reasoning by lazy {
        com.jarvis.app.reasoning.Reasoning(
            context = { grant -> com.jarvis.app.reasoning.Boundary.view(this.context.build(), grant, secrets = listOf(settings.token.first())) },
            registry = com.jarvis.app.reasoning.JarvisTools,
            executor = executor,
            provider = null,
            asking = com.jarvis.app.control.Replies::asking,
        )
    }

    /** Where each reminder read off a message came from: chat, sender, words (2026-10-07). */
    val provenance = com.jarvis.app.notifications.ProvenanceBook(java.io.File(context.applicationContext.filesDir, "provenance.json"))

    /** Where each task read off a message came from (2026-10-27), kept 60 days. */
    val taskSources by lazy { com.jarvis.app.notifications.ProvenanceBook(java.io.File(context.applicationContext.filesDir, "task_sources.json"), keepMs = 60L * 24 * 60 * 60_000L) }

    /** What the on-phone brain keeps: the facts he told it, and the last exchanges (2026-10-07). */
    val notebook = com.jarvis.app.ai.Notebook(java.io.File(context.applicationContext.filesDir, "brain"))

    /** The small language model on the phone, loaded on first question, let go when idle. */
    val brainModel: com.jarvis.app.ai.OnPhoneModel by lazy { com.jarvis.app.ai.OnPhoneModel(appContext, scope) }

    /**
     * The same seam for his questions and free-form asks, answered on the phone by [com.jarvis.app.ai.Direct]
     * (2026-10-08: no model on any path he waits on). Commands still go to the rules first, and every act still goes through
     * [executor]. [reasoning] stays model-free for the capture bar's ordinary saves.
     */
    val mind: com.jarvis.app.reasoning.Reasoning by lazy {
        com.jarvis.app.reasoning.Reasoning(
            context = { _ -> kotlinx.serialization.json.JsonObject(emptyMap()) },
            registry = com.jarvis.app.reasoning.JarvisTools,
            executor = executor,
            provider = com.jarvis.app.ai.PhoneMind(appContext as com.jarvis.app.JarvisApp),
            asking = com.jarvis.app.control.Replies::asking,
        )
    }

    private val json = Json { ignoreUnknownKeys = true }

    // Nothing here waits on a model any more, but a timetable PDF upload over
    // the tailnet can still take a while; give the socket room to wait.
    private val okHttp =
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(
                HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }
            )
            .build()

    /** Build an API bound to the user-configured base URL (runtime configurable). */
    fun api(baseUrl: String): JarvisApi {
        // No server set (a public build, 2026-12-01): calls fail as "unreachable", never as a crash on a blank address.
        val url = baseUrl.ifBlank { "http://no-server.invalid/" }
        val normalized = if (url.endsWith("/")) url else "$url/"
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(JarvisApi::class.java)
    }
}
