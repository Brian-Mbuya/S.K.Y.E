package com.jarvis.app.ui.jarvis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.data.remote.DeviceContext
import com.jarvis.app.data.remote.followTurn
import com.jarvis.app.di.AppContainer
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** How complete an answer the user is actually getting. */
enum class AnswerMode {
    /** The server answered: tools, memory, retrieval, the lot. */
    FULL,

    /**
     * The server is unreachable and this was assembled from the phone's own
     * cache. Facts, not reasoning — and labelled as such, because an offline
     * paragraph that reads like a normal answer is a lie about what happened.
     */
    LOCAL,

    /** The question needs the server and there is nothing local worth saying. */
    NEEDS_SERVER,
}

data class OverlayTurn(
    val question: String,
    val answer: String,
    val mode: AnswerMode,
)

data class OverlayUiState(
    val open: Boolean = false,
    val sending: Boolean = false,
    val turns: List<OverlayTurn> = emptyList(),
    val error: String? = null,
    /** What the in-flight turn is doing, newest last. */
    val progress: List<String> = emptyList(),
)

/**
 * The assistant, asked from wherever the user happens to be standing.
 *
 * Deliberately not the Chat screen's ViewModel. Chat owns a durable, scrollable
 * conversation with history and retries; this owns a question asked in passing
 * about the thing on screen, and conflating them would drag conversation
 * management into every unit page for no benefit.
 *
 * Offline it degrades to facts rather than silence *or* pretence. Answering
 * "what's on today?" from the cache is genuinely useful; answering "why is this
 * wrong?" is not, and saying so is better than a confident paragraph produced
 * without the question in front of it.
 */
class JarvisOverlayViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(OverlayUiState())
    val state: StateFlow<OverlayUiState> = _state

    /**
     * Where the user currently is.
     *
     * Held here rather than in a CompositionLocal because the sheet is rendered
     * at the root, outside the composition of whichever screen the user is
     * actually looking at — a local provided three layers down would never
     * reach it. Screens publish into this with [PublishJarvisContext].
     */
    private val _context = MutableStateFlow(JarvisContext(screen = "today"))
    val context: StateFlow<JarvisContext> = _context

    fun setContext(context: JarvisContext) {
        if (_context.value != context) {
            _context.value = context
            // A new screen is a new subject. Keeping the previous answers would
            // put a reply about one question directly above an unrelated one.
            _state.value = _state.value.copy(turns = emptyList(), error = null)
        }
    }

    fun open() {
        _state.value = _state.value.copy(open = true, error = null)
    }

    fun close() {
        _state.value = _state.value.copy(open = false)
    }

    fun ask(question: String, context: JarvisContext) {
        val trimmed = question.trim()
        if (trimmed.isEmpty() || _state.value.sending) return
        _state.value = _state.value.copy(sending = true, error = null, progress = emptyList())
        val turnId = UUID.randomUUID().toString()
        viewModelScope.launch {
            var watcher: Job? = null
            val turn =
                try {
                    val token = container.settings.token.first()
                    val api = container.api(container.settings.baseUrl.first())
                    val auth = "Bearer $token"
                    // The same stage reporting the Chat screen uses. A question
                    // asked from a unit page waits exactly as long as one asked
                    // in chat, and deserves the same account of why.
                    watcher =
                        launch {
                            followTurn(api, auth, turnId) { labels ->
                                _state.value = _state.value.copy(progress = labels)
                            }
                        }
                    val response =
                        api.chat(
                            auth,
                            ChatRequest(
                                message = trimmed,
                                attachmentIds = emptyList(),
                                deviceContext = DeviceContext(ZoneId.systemDefault().id),
                                screenContext = context,
                                turnId = turnId,
                            ),
                        )
                    OverlayTurn(trimmed, response.reply, AnswerMode.FULL)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    localAnswer(trimmed)
                } finally {
                    watcher?.cancel()
                }
            _state.value =
                _state.value.copy(
                    sending = false,
                    turns = _state.value.turns + turn,
                    progress = emptyList(),
                )
        }
    }

    fun clear() {
        _state.value = _state.value.copy(turns = emptyList(), error = null)
    }

    /**
     * What the phone can say on its own.
     *
     * Assembled from Room, deterministically. It answers the situational
     * questions — what is on now, what is next, what is due — because those are
     * facts the phone already holds, and refuses everything else rather than
     * generating around the gap.
     */
    private suspend fun localAnswer(question: String): OverlayTurn {
        val now = ZonedDateTime.now()
        val zone = now.zone
        val facts = mutableListOf<String>()

        runCatching {
            val plan =
                container.database.planDao().itemsFor(now.toLocalDate().toString())
            val live =
                plan.firstOrNull {
                    val start = Instant.ofEpochMilli(it.startAt).atZone(zone)
                    val end = Instant.ofEpochMilli(it.endAt).atZone(zone)
                    it.status == "planned" && !now.isBefore(start) && now.isBefore(end)
                }
            val next =
                plan.firstOrNull {
                    it.status == "planned" &&
                        Instant.ofEpochMilli(it.startAt).atZone(zone).isAfter(now)
                }
            when {
                live != null ->
                    facts.add(
                        "You're in \"${live.title}\" until " +
                            Instant.ofEpochMilli(live.endAt).atZone(zone).format(HHMM) + "."
                    )
                next != null ->
                    facts.add(
                        "Next is \"${next.title}\" at " +
                            Instant.ofEpochMilli(next.startAt).atZone(zone).format(HHMM) + "."
                    )
            }
        }

        runCatching {
            val today = now.toLocalDate()
            val slots =
                container.database
                    .academicDao()
                    .slots()
                    .filter { it.weekday == today.dayOfWeek.value - 1 }
                    .sortedBy { it.startTime }
            slots.firstOrNull()?.let {
                facts.add("${it.courseCode} is at ${it.startTime.take(5)}.")
            }
        }

        runCatching {
            // `?.let` and its lambda stay on one line: a newline between them
            // makes Kotlin read `let` as a property reference and the block as
            // an unrelated lambda.
            val nextReminder =
                container.database.reminderDao().upcoming(System.currentTimeMillis()).firstOrNull()
            if (nextReminder != null) {
                facts.add(
                    "Your next reminder is " +
                        Instant.ofEpochMilli(nextReminder.fireAt).atZone(zone).format(HHMM) + "."
                )
            }
        }

        runCatching {
            val due =
                container.database
                    .academicDao()
                    .assessments()
                    .filter { it.assessmentDate >= now.toLocalDate().toString() }
                    .sortedBy { it.assessmentDate }
            due.firstOrNull()?.let {
                facts.add("${it.courseCode} ${it.kind} is on ${it.assessmentDate}.")
            }
        }

        val staleness =
            runCatching {
                    container.database.syncStateDao().all().maxOfOrNull { it.lastSuccessAt } ?: 0L
                }
                .getOrDefault(0L)
        val age =
            if (staleness > 0L) {
                val minutes = (System.currentTimeMillis() - staleness) / 60_000
                when {
                    minutes < 1 -> "synced just now"
                    minutes < 60 -> "synced $minutes min ago"
                    else -> "synced ${minutes / 60} h ago"
                }
            } else "never synced"

        return if (facts.isEmpty()) {
            OverlayTurn(
                question,
                "I can't reach the server, and I don't have anything cached that answers " +
                    "that. Reconnect and ask me again.",
                AnswerMode.NEEDS_SERVER,
            )
        } else {
            OverlayTurn(
                question,
                "The server is offline, so this is from what the phone last " +
                    "$age:\n\n" + facts.joinToString("\n"),
                AnswerMode.LOCAL,
            )
        }
    }

    private companion object {
        val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
