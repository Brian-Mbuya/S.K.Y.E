package com.jarvis.app.ai

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The language model that lives on the phone (2026-10-07): a LiteRT-LM engine over one
 * `.litertlm` file, loaded on first use and let go after [IDLE_MS] so its memory goes back
 * to the phone. One turn at a time ([lock]); nothing here runs on the main thread.
 *
 * Where the file is: [file] — the app's own external files dir, so `adb push` can put it
 * there and the in-app download ([ModelDownload]) writes to the same place.
 */
class OnPhoneModel(private val context: Context, private val scope: CoroutineScope) {
    private val lock = Mutex()
    private var engine: Engine? = null
    private var backendUsed: String? = null
    private var idle: Job? = null

    /** The model file, whether or not it is there yet. */
    val file: File
        get() = File(context.getExternalFilesDir(MODELS_DIR) ?: File(context.filesDir, MODELS_DIR), FILE_NAME)

    val present: Boolean
        get() = file.isFile && file.length() > MIN_BYTES

    /** Which file is loaded: the brain, or its fallback. */
    @Volatile var loadedFile: String? = null
        private set

    /** Which model, as a label keeps it (roadmap M1): the file, its size (Gemma's 2588 MB is not the 0.6B's 497) and backend. */
    @Volatile var modelId: String? = null
        private set

    /** "gpu" or "cpu" once loaded; null before. */
    val backend: String?
        get() = backendUsed

    /**
     * Run [block] with a live engine. Loads it first if needed (seconds), and keeps it
     * warm for [IDLE_MS] after. Throws when the file is missing or the engine will not load.
     */
    suspend fun <T> use(block: suspend (Engine) -> T): T =
        lock.withLock {
            idle?.cancel()
            val e = engine ?: withContext(Dispatchers.Default) { load() }.also { engine = it }
            try {
                withContext(Dispatchers.Default) { block(e) }
            } finally {
                idle = scope.launch {
                    delay(IDLE_MS)
                    lock.withLock { release() }
                }
            }
        }

    /** A conversation on [e] with [config], closed after [block]. */
    suspend fun <T> converse(config: ConversationConfig, block: suspend (Conversation) -> T): T =
        use { e -> e.createConversation(config).use { c -> block(c) } }

    private fun load(): Engine {
        check(present) { "The Skye brain file is not on the phone yet." }
        val cache = context.cacheDir.path
        // The GPU (Mali on his phone) prefills faster when its OpenCL driver is there; any
        // failure falls back to the CPU, which always works.
        var last: Throwable? = null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // The brain, then the one it replaced (2026-10-20: Gemma 4 E2B in, the Qwen3 0.6B kept beside it as
        // jarvis-brain-fallback.litertlm), so a model that will not load never leaves Skye without one.
        val files = listOf(file, File(file.parentFile, FALLBACK_NAME)).filter { it.isFile && it.length() > MIN_BYTES }
        for (f in files) for ((name, backend) in tries(f, prefs)) {
            val e = Engine(EngineConfig(modelPath = f.path, backend = backend, maxNumTokens = MAX_TOKENS, cacheDir = cache))
            // Marked before a GPU load and cleared after it: a mark still there at the next load means the GPU load killed
            // the app (2026-10-20: Gemma's first GPU load took 5.4 GB and the phone's low-memory killer shot it).
            if (name == "gpu") prefs.edit().putBoolean(gpuMark(f), true).commit()
            try {
                e.initialize()
                if (name == "gpu") prefs.edit().remove(gpuMark(f)).apply()
                backendUsed = name
                loadedFile = f.name
                modelId = "${f.name} ${f.length() / 1_000_000} MB $name"
                Log.i(TAG, "brain loaded on $name from ${f.name} (${f.length() / 1_000_000} MB)")
                return e
            } catch (t: Throwable) {
                if (name == "gpu") prefs.edit().remove(gpuMark(f)).apply()
                last = t
                Log.w(TAG, "brain would not load on $name from ${f.name}", t)
                runCatching { e.close() }
            }
        }
        throw IllegalStateException("The Skye brain would not load.", last)
    }

    /**
     * The backends to try for [f], in order. A big model (over [CPU_FIRST_BYTES], Gemma 4 E2B) goes to the CPU first: on
     * his TECNO it answered as fast there (4.6 s against 5.4 s for a short line) without the GPU's memory-hungry first
     * load. A GPU load that killed the app last time is not tried again.
     */
    private fun tries(f: File, prefs: android.content.SharedPreferences): List<Pair<String, Backend>> {
        if (prefs.getBoolean(gpuMark(f), false)) {
            Log.w(TAG, "the GPU load of ${f.name} killed the app last time: CPU only")
            prefs.edit().putBoolean(gpuNever(f), true).remove(gpuMark(f)).apply()
        }
        val cpu = "cpu" to Backend.CPU()
        if (prefs.getBoolean(gpuNever(f), false)) return listOf(cpu)
        val gpu = "gpu" to Backend.GPU()
        return if (f.length() > CPU_FIRST_BYTES) listOf(cpu, gpu) else listOf(gpu, cpu)
    }

    private fun gpuMark(f: File) = "gpu_loading:${f.name}:${f.length()}"

    private fun gpuNever(f: File) = "gpu_never:${f.name}:${f.length()}"

    private fun release() {
        engine?.let { runCatching { it.close() } }
        engine = null
        Log.i(TAG, "brain unloaded (idle)")
    }

    companion object {
        private const val TAG = "JarvisBrain"
        const val MODELS_DIR = "models"
        const val FILE_NAME = "jarvis-brain.litertlm"
        const val FALLBACK_NAME = "jarvis-brain-fallback.litertlm"
        const val IDLE_MS = 10 * 60_000L
        const val MAX_TOKENS = 2048
        private const val PREFS = "jarvis_brain"
        private const val CPU_FIRST_BYTES = 1_000_000_000L
        private const val MIN_BYTES = 50_000_000L
    }
}
