package com.jarvis.app.ai

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * His corrections of what the models read (dual brain M4, 2026-10-09; v2, roadmap M1, 2026-10-22).
 *
 * v1 kept a label only for class-change and event cards, and only "accepted or ignored": tasks, questions, fyi and
 * noise readings, most of what the phone reads, never became labels, and an ignored card counted as "wrong" when it
 * often meant "not now". v2:
 *
 *  - **every** model reading waits as [Pending] under its message's id, with what the model saw: the line before,
 *    group or direct, the kinds the rules allowed, the taxonomy and prompt version, which model, what the teacher said;
 *  - an answer has four outcomes: [RIGHT]; [WRONG] with the kind it really was ([Label.correct]) or the kind it was not
 *    ([Label.notKind], "not a task" on a deleted task); [NOT_USEFUL] (an ignored card: no verdict on the kind); and
 *    unanswered, which is never a label (a pending one older than [PENDING_MS] is dropped);
 *  - he answers from a card's Accept/Ignore, a long-press on a line Skye read, or "Not a task" on a task.
 *
 * Nothing here goes in the repository. Only his verdicts on the Dell's own readings go back to the Dell, and only
 * while Settings → Privacy lets the Dell read his messages ([dellBound]).
 */
class LabelBook(private val file: File) {
    @Serializable
    data class Pending(
        /** The proposal card the reading made, when it made one (its Accept/Ignore settles it). */
        val changeId: Long? = null,
        val messageId: String,
        val text: String,
        val chat: String,
        val group: Boolean,
        val kind: String,
        val readBy: String,
        val at: Long,
        val before: String? = null,
        val choices: List<String> = emptyList(),
        val taxonomy: String = "",
        val prompt: String = "",
        val model: String? = null,
        val teacher: String? = null,
        /** The task it made, by title: "Not a task" on that task settles it. */
        val task: String? = null,
    )

    @Serializable
    data class Label(
        val messageId: String,
        val text: String,
        val chat: String,
        val group: Boolean,
        /** The kind the model gave. */
        val kind: String,
        /** "dell:<model string>" or "phone" — who read it. */
        val readBy: String,
        /** v1's answer, kept to read old files: true = right, false = an ignored card. */
        val accepted: Boolean? = null,
        val at: Long,
        /** Given back to the Dell, which read it ([dellBound]); a phone model's label never leaves. */
        val sent: Boolean = false,
        val outcome: String = "",
        /** WRONG: the kind it really was, when he said. */
        val correct: String? = null,
        /** WRONG: the kind it was not, when that is all he said ("Not a task"). */
        val notKind: String? = null,
        /** Where he answered: card, line or task. */
        val source: String = "",
        val before: String? = null,
        val choices: List<String> = emptyList(),
        val taxonomy: String = "",
        val prompt: String = "",
        val model: String? = null,
        val teacher: String? = null,
    ) {
        /** The outcome, for a v1 label as well. */
        val verdict: String get() = outcome.ifBlank { if (accepted == true) RIGHT else NOT_USEFUL }
    }

    @Serializable
    private data class Book(val pending: List<Pending> = emptyList(), val labels: List<Label> = emptyList())

    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun read(): Book =
        withContext(Dispatchers.IO) { runCatching { if (file.exists()) json.decodeFromString(Book.serializer(), file.readText()) else Book() }.getOrDefault(Book()) }

    private suspend fun write(b: Book) =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json.encodeToString(Book.serializer(), b))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }

    /** A model read a line: it waits for his answer, under its message (one waiting reading per message). */
    suspend fun reading(p: Pending, nowMs: Long = System.currentTimeMillis()) =
        lock.withLock { read().let { b -> write(b.copy(pending = waiting(b.pending, p, nowMs))) } }

    /** The reading of [messageId] made proposal card [changeId] (v1's entry point, kept for its callers). */
    suspend fun proposed(p: Pending) = reading(p)

    /** The reading of [messageId] made a task titled [title]. */
    suspend fun madeTask(messageId: String, title: String) =
        lock.withLock { read().let { b -> write(b.copy(pending = b.pending.map { if (it.messageId == messageId) it.copy(task = title) else it })) } }

    /** He answered proposal [changeId]: Accept says the reading was right, Ignore that it was not useful (not wrong). */
    suspend fun decided(changeId: Long, accepted: Boolean, nowMs: Long) {
        lock.withLock {
            val b = read()
            val p = b.pending.firstOrNull { it.changeId == changeId } ?: return@withLock
            val (pending, labels) = settle(b.pending, b.labels, p.messageId, if (accepted) RIGHT else NOT_USEFUL, null, null, SOURCE_CARD, nowMs)
            write(Book(pending, labels))
        }
    }

    /** His answer on a line Skye read: [outcome] is [RIGHT], [WRONG] (with [correct]) or [NOT_USEFUL]. False when no reading waits. */
    suspend fun answer(messageId: String, outcome: String, correct: String? = null, nowMs: Long = System.currentTimeMillis()): Boolean =
        lock.withLock {
            val b = read()
            if (b.pending.none { it.messageId == messageId } && b.labels.none { it.messageId == messageId }) return@withLock false
            val (pending, labels) = settle(b.pending, b.labels, messageId, outcome, correct, null, SOURCE_LINE, nowMs)
            write(Book(pending, labels))
            true
        }

    /**
     * "Not a task" on a task readings made: each reading that made it (the same words read twice make one task) was
     * wrong, and not a task. False when no reading made it.
     */
    suspend fun notATask(title: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        lock.withLock {
            val b = read()
            val made = b.pending.filter { it.task != null && MessageMind.sameWords(it.task, title) }
            if (made.isEmpty()) return@withLock false
            var book = Book(b.pending, b.labels)
            made.forEach { p -> settle(book.pending, book.labels, p.messageId, WRONG, null, "task", SOURCE_TASK, nowMs).let { (pending, labels) -> book = Book(pending, labels) } }
            write(book)
            true
        }

    /** Where a line Skye read stands: the kind the model gave, and his verdict once he gave one. */
    data class Status(val kind: String, val verdict: String? = null, val correct: String? = null, val notKind: String? = null)

    /** Every line a reading waits on or he answered, by message id (the long-press on a line reads it). */
    suspend fun status(): Map<String, Status> =
        lock.withLock { read().let { b -> b.pending.associate { it.messageId to Status(it.kind) } + b.labels.associate { it.messageId to Status(it.kind, it.verdict, it.correct, it.notKind) } } }

    suspend fun labels(): List<Label> = lock.withLock { read().labels }

    suspend fun waitingCount(): Int = lock.withLock { read().pending.size }

    /**
     * His verdicts on the Dell's own readings, not yet given back to it (2026-10-09: "training the p4 model") — none at
     * all while [dellMayRead] is off (roadmap M1: the upload obeys the privacy switch). A WRONG with a kind waits for the
     * Dell to take corrected kinds (M5); RIGHT and NOT_USEFUL go as accepted/ignored, as before.
     */
    suspend fun dellBound(dellMayRead: Boolean): List<Label> =
        if (!dellMayRead) emptyList()
        else lock.withLock { read().labels.filter { !it.sent && it.readBy.startsWith("dell") && it.verdict != WRONG } }

    suspend fun markSent(ids: Set<String>) =
        lock.withLock { read().let { b -> write(b.copy(labels = b.labels.map { if (it.messageId in ids) it.copy(sent = true) else it })) } }

    companion object {
        const val PENDING_MS = 7L * 24 * 60 * 60_000L
        const val MAX_LABELS = 2_000
        const val MAX_PENDING = 1_500

        const val RIGHT = "right"
        const val WRONG = "wrong"
        const val NOT_USEFUL = "not_useful"

        const val SOURCE_CARD = "card"
        const val SOURCE_LINE = "line"
        const val SOURCE_TASK = "task"

        /** The kinds he can say a line really was. */
        val KINDS = listOf("task", "ask", "event", "fyi", "noise", "move", "cancel", "venue", "confirm")

        /** Pure: the waiting list with [p] in it (one per message; old and surplus ones dropped). */
        fun waiting(pending: List<Pending>, p: Pending, nowMs: Long): List<Pending> {
            val earlier = pending.firstOrNull { it.messageId == p.messageId }
            // A card made after the reading keeps the reading's context; a later reading keeps the card's id.
            val merged = earlier?.let { e -> p.copy(
                    changeId = p.changeId ?: e.changeId, task = p.task ?: e.task, before = p.before ?: e.before, choices = p.choices.ifEmpty { e.choices },
                    taxonomy = p.taxonomy.ifBlank { e.taxonomy }, prompt = p.prompt.ifBlank { e.prompt }, model = p.model ?: e.model, teacher = p.teacher ?: e.teacher,
                ) } ?: p
            return (pending.filter { it.messageId != p.messageId && nowMs - it.at < PENDING_MS } + merged).takeLast(MAX_PENDING)
        }

        /**
         * Pure: the waiting list and labels after an answer on [messageId]. An answer to a line already labelled replaces
         * that label (he changed his mind); an unknown line changes nothing.
         */
        fun settle(
            pending: List<Pending>,
            labels: List<Label>,
            messageId: String,
            outcome: String,
            correct: String?,
            notKind: String?,
            source: String,
            nowMs: Long,
        ): Pair<List<Pending>, List<Label>> {
            require(outcome in setOf(RIGHT, WRONG, NOT_USEFUL)) { "an outcome is right, wrong or not useful" }
            val kept = pending.filter { it.messageId != messageId && nowMs - it.at < PENDING_MS }
            val p = pending.firstOrNull { it.messageId == messageId }
            val old = labels.lastOrNull { it.messageId == messageId }
            val fixed = correct?.lowercase()?.takeIf { outcome == WRONG && it in KINDS }
            val label =
                when {
                    p != null ->
                        Label(
                            p.messageId, p.text, p.chat, p.group, p.kind, p.readBy, accepted = outcome == RIGHT, at = nowMs, outcome = outcome,
                            correct = fixed, notKind = notKind.takeIf { outcome == WRONG }, source = source, before = p.before, choices = p.choices,
                            taxonomy = p.taxonomy, prompt = p.prompt, model = p.model, teacher = p.teacher,
                        )
                    old != null -> old.copy(accepted = outcome == RIGHT, outcome = outcome, correct = fixed, notKind = notKind.takeIf { outcome == WRONG }, source = source, at = nowMs, sent = false)
                    else -> return kept to labels
                }
            return kept to (labels.filterNot { it.messageId == messageId } + label).takeLast(MAX_LABELS)
        }
    }
}
