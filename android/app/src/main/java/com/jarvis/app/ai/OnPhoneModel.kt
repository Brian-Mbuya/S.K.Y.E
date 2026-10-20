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
        val tries = listOf("gpu" to Backend.GPU(), "cpu" to Backend.CPU())
        var last: Throwable? = null
        // The brain, then the one it replaced (2026-10-20: Gemma 4 E2B in, the Qwen3 0.6B kept beside it as
        // jarvis-brain-fallback.litertlm), so a model that will not load never leaves Skye without one.
        val files = listOf(file, File(file.parentFile, FALLBACK_NAME)).filter { it.isFile && it.length() > MIN_BYTES }
        for (f in files) for ((name, backend) in tries) {
            val e = Engine(EngineConfig(modelPath = f.path, backend = backend, maxNumTokens = MAX_TOKENS, cacheDir = cache))
            try {
                e.initialize()
                backendUsed = name
                loadedFile = f.name
                Log.i(TAG, "brain loaded on $name from ${f.name} (${f.length() / 1_000_000} MB)")
                return e
            } catch (t: Throwable) {
                last = t
                Log.w(TAG, "brain would not load on $name from ${f.name}", t)
                runCatching { e.close() }
            }
        }
        throw IllegalStateException("The Skye brain would not load.", last)
    }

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
        private const val MIN_BYTES = 50_000_000L
    }
}
