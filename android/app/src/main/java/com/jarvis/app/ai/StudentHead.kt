package com.jarvis.app.ai

import android.content.Context
import java.io.File
import java.util.Locale
import kotlin.math.exp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The student head (roadmap M4, 2026-10-22): a small classifier the phone trains itself, from his own answers, every
 * night — no Kaggle, no conversion, no Dell. A line becomes a few thousand hashed features (its sounds, its words, and
 * what the rules see: a question mark, a time, a unit code, his name, group or direct); one weight row per kind gives
 * the kind and how sure.
 *
 * It starts in shadow: it reads every line the phone's model reads, and only the agreement is kept. It changes nothing
 * until it has [LIVE_MIN_LABELS] answers behind it and beats the model on lines it never trained on — then it may be
 * switched live (a later step, his call). Agreement with the model is not accuracy (both can be wrong the same way), so
 * the score that counts is [beatsModel]: the head and the model judged on the same held-out answers of his, kind by
 * kind. Lines that read the same once spaces, case and punctuation are gone are one line: the same side of the split,
 * kept once (2026-10-22 review: near-identical lines on both sides made the held-out score look better than it was). Each trained head keeps a manifest (taxonomy, data fingerprint, score); the
 * last [KEEP_HEADS] are kept, so a worse one can be rolled back.
 */
object StudentHead {
    const val DIM = 4096
    const val TAXONOMY = "kinds-v1"
    const val KEEP_HEADS = 3
    const val MIN_LABELS = 20
    const val LIVE_MIN_LABELS = 150
    const val EPOCHS = 30
    const val RATE = 0.3
    const val L2 = 1e-4

    @Serializable
    data class Head(
        val kinds: List<String>,
        /** One row of [DIM] weights per kind, plus its bias as the last element. */
        val weights: List<List<Double>>,
        val manifest: Manifest,
    )

    @Serializable
    data class Manifest(
        val taxonomy: String,
        val trainedAt: Long,
        val labels: Int,
        val fingerprint: String,
        val heldOut: Int,
        val heldOutRight: Int,
        /** On the same held-out lines: how many the phone's model had right (his "right" on its reading). */
        val modelRight: Int = 0,
        /** Per kind he gave, held out: [lines, head right, model right]. */
        val perKind: Map<String, List<Int>> = emptyMap(),
        /** Synthetic seed lines trained on beneath his answers (0 before 2026-11-15's seed). */
        val seeded: Int = 0,
        /** Seed lines held out of training, and how many the head read right: its own proof it learned. */
        val seedHeldOut: Int = 0,
        val seedRight: Int = 0,
    )

    /** One labelled line: its words, whether it came in a group, the kind he said it was, and whether the model had it. */
    data class Example(val id: String, val text: String, val group: Boolean, val kind: String, val modelRight: Boolean = false)

    /** At least this many held-out answers before a head can be said to beat the model. */
    const val BEAT_MIN_HELD_OUT = 30

    const val SEED_ASSET = "head-seed.jsonl"

    /** The head's word replaces the model's only this sure (the 2026-10-27 research's override threshold). */
    const val OVERRIDE_MIN = 0.9

    /** …and only from a head that read at least this share of its own held-out seed lines right, over at least [SEED_MIN_HELD_OUT]. */
    const val SEED_PASS = 0.85
    const val SEED_MIN_HELD_OUT = 15

    /** How many lines the head may lose to the model on any one kind and still beat it. */
    const val KIND_SLACK = 1

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val WORD = Regex("""[\p{L}\p{N}]+""")
    private val TIME = Regex("""\b\d{1,2}[:.]\d{2}\b|\b\d{1,2}\s?(?:am|pm)\b|\bsaa\s+\w+""", RegexOption.IGNORE_CASE)
    private val UNIT = Regex("""\b[a-z]{3,4}\s?\d{3}\b""", RegexOption.IGNORE_CASE)

    /** A line's features as (bucket, value): hashed sounds and words, and the rules' cues. */
    fun features(text: String, group: Boolean): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        fun add(key: String, v: Double = 1.0) = out.merge(Math.floorMod(key.hashCode(), DIM), v, Double::plus)
        val low = text.lowercase(Locale.ROOT)
        for (w in WORD.findAll(low).map { it.value }) {
            add("w:$w")
            val s = "<$w>"
            for (i in 0..s.length - 3) add("g:" + s.substring(i, i + 3), 0.5)
        }
        if ('?' in text) add("cue:question")
        if (TIME.containsMatchIn(low)) add("cue:time")
        if (UNIT.containsMatchIn(low)) add("cue:unit")
        if (Regex("""\bbrian\b""").containsMatchIn(low)) add("cue:him")
        add(if (group) "cue:group" else "cue:direct")
        add("cue:len:" + (WORD.findAll(low).count() / 5).coerceAtMost(6))
        // One length for every line, so a long line does not shout.
        val norm = Math.sqrt(out.values.sumOf { it * it }).takeIf { it > 0 } ?: 1.0
        return out.mapValues { it.value / norm }
    }

    /** How likely each kind is for a line, by [head]. */
    fun scores(head: Head, text: String, group: Boolean): Map<String, Double> {
        val f = features(text, group)
        val logits = head.weights.map { row -> f.entries.sumOf { (i, v) -> row[i] * v } + row[DIM] }
        val max = logits.max()
        val e = logits.map { exp(it - max) }
        val sum = e.sum()
        return head.kinds.mapIndexed { i, k -> k to e[i] / sum }.toMap()
    }

    /** The kind and how sure, or null with no head yet. */
    fun predict(head: Head?, text: String, group: Boolean): Pair<String, Double>? = head?.let { scores(it, text, group).maxByOrNull { e -> e.value }?.toPair() }

    /**
     * His answers as examples: a reading he called right is its kind; one he corrected is the kind he gave. A line that
     * reads the same as an earlier one ([sameLine]) is kept once, his newest answer on it.
     */
    fun examples(labels: List<LabelBook.Label>): List<Example> =
        labels.mapNotNull { l ->
            val kind =
                when (l.verdict) {
                    LabelBook.RIGHT -> l.kind
                    LabelBook.WRONG -> l.correct
                    else -> null
                }?.takeIf { it in LabelBook.KINDS } ?: return@mapNotNull null
            l.at to Example(l.messageId, l.text, l.group, kind, modelRight = l.verdict == LabelBook.RIGHT)
        }.sortedBy { it.first }.associateBy { sameLine(it.second.text) }.values.map { it.second }.sortedBy { it.id }

    /** A line with case, spaces, punctuation and emoji gone: "Uko wapi bro??" and "uko wapi bro" are one line. */
    fun sameLine(text: String): String = WORD.findAll(text.lowercase(Locale.ROOT)).joinToString(" ") { it.value }

    /** Held out from training, by what the line says (never its id): about one in five, the same lines every night. */
    fun heldOut(text: String): Boolean = Math.floorMod(sameLine(text).hashCode(), 5) == 0

    /**
     * The head beats the model when, on the same held-out answers of his (at least [BEAT_MIN_HELD_OUT]), it has more
     * right and loses no kind by more than [KIND_SLACK] lines. Only then may it be offered to him to switch live.
     */
    fun beatsModel(m: Manifest): Boolean =
        m.heldOut >= BEAT_MIN_HELD_OUT && m.heldOutRight > m.modelRight && m.perKind.values.none { (_, head, model) -> model - head > KIND_SLACK }

    /**
     * A head trained on [examples] plus the [seed] (softmax regression by gradient descent, a fixed order, so the same
     * answers give the same head), scored on the held-out ones. Null with fewer than [MIN_LABELS] lines or a single kind.
     *
     * The seed (2026-11-15, Brian: "what about training the models … nothing has been trained"): a few hundred synthetic
     * lines in the shapes of his chats, shipped in the APK, so the first night trains a working head with no answers of
     * his yet — the 2026-10-27 research measured such a head at 126/148 on the message slice, above both small models.
     * His answers always win: a seed line that reads the same as one he answered is dropped before this is called
     * ([nightly]), and [Manifest.heldOut] scores only his. A fifth of the seed is held out too ([Manifest.seedHeldOut]),
     * the head's own proof it learned the synthetic lines it never saw; [mayOverride] reads that, never his count.
     */
    fun train(examples: List<Example>, nowMs: Long, seed: List<Example> = emptyList()): Head? {
        if (examples.size + seed.size < MIN_LABELS) return null
        val kinds = (examples + seed).map { it.kind }.distinct().sorted()
        if (kinds.size < 2) return null
        val seedTest = seed.filter { heldOut(it.text) }
        val train = (examples.filterNot { heldOut(it.text) } + seed.filterNot { heldOut(it.text) }).ifEmpty { examples + seed }
        val test = examples.filter { heldOut(it.text) }
        val w = Array(kinds.size) { DoubleArray(DIM + 1) }
        val data = train.sortedBy { it.id }.map { features(it.text, it.group) to kinds.indexOf(it.kind) }
        repeat(EPOCHS) { epoch ->
            val rate = RATE / (1 + epoch * 0.1)
            for ((f, y) in data) {
                val logits = w.map { row -> f.entries.sumOf { (i, v) -> row[i] * v } + row[DIM] }
                val max = logits.max()
                val e = logits.map { exp(it - max) }
                val sum = e.sum()
                for (k in kinds.indices) {
                    val g = e[k] / sum - if (k == y) 1.0 else 0.0
                    for ((i, v) in f) w[k][i] -= rate * (g * v + L2 * w[k][i])
                    w[k][DIM] -= rate * g
                }
            }
        }
        val head = Head(kinds, w.map { it.toList() }, Manifest(TAXONOMY, nowMs, examples.size, fingerprint(examples + seed), 0, 0))
        val hits = test.map { it to (predict(head, it.text, it.group)?.first == it.kind) }
        val perKind = hits.groupBy { it.first.kind }.mapValues { (_, l) -> listOf(l.size, l.count { it.second }, l.count { it.first.modelRight }) }
        val seedHits = seedTest.count { predict(head, it.text, it.group)?.first == it.kind }
        return head.copy(
            manifest =
                head.manifest.copy(
                    heldOut = test.size, heldOutRight = hits.count { it.second }, modelRight = test.count { it.modelRight }, perKind = perKind,
                    seeded = seed.size, seedHeldOut = seedTest.size, seedRight = seedHits,
                ),
        )
    }

    /** The data a head was trained on, as one short string: two heads with the same fingerprint saw the same answers. */
    fun fingerprint(examples: List<Example>): String = examples.sortedBy { it.id }.joinToString("|") { "${it.id}:${it.kind}" }.hashCode().toUInt().toString(16)

    // --- kept on the phone ------------------------------------------------------------------

    private fun dir(context: Context) = File(context.filesDir, "heads").apply { mkdirs() }

    /** The newest head, or null before the first night with enough answers. */
    fun current(context: Context): Head? =
        dir(context).listFiles { f -> f.name.startsWith("head-") && f.name.endsWith(".json") }?.maxByOrNull { it.name }
            ?.let { runCatching { json.decodeFromString(Head.serializer(), it.readText()) }.getOrNull() }

    /** The shipped seed: synthetic labelled lines in the shapes of his chats, read from the APK's assets. */
    fun seedExamples(context: Context): List<Example> =
        runCatching {
            context.assets.open(SEED_ASSET).bufferedReader().readLines().filter { it.isNotBlank() }.mapNotNull { l ->
                runCatching { json.decodeFromString(SeedLine.serializer(), l) }.getOrNull()
            }.filter { it.kind in LabelBook.KINDS }.map { Example("seed:${it.id}", it.text, it.group, it.kind) }
        }.getOrDefault(emptyList())

    @Serializable
    private data class SeedLine(val id: String, val text: String, val group: Boolean, val kind: String)

    /**
     * Trains tonight's head from his answers over the seed when either changed, keeps it beside the last [KEEP_HEADS].
     * A seed line he has answered himself (the same words, [sameLine]) is dropped: his word wins.
     */
    fun nightly(context: Context, labels: List<LabelBook.Label>, nowMs: Long): Manifest? {
        val ex = examples(labels)
        val his = ex.map { sameLine(it.text) }.toSet()
        val seed = seedExamples(context).filter { sameLine(it.text) !in his }
        val last = current(context)
        if (last != null && last.manifest.fingerprint == fingerprint(ex + seed)) return null
        val head = train(ex, nowMs, seed) ?: return null
        val d = dir(context)
        File(d, "head-$nowMs.json").writeText(json.encodeToString(Head.serializer(), head))
        d.listFiles { f -> f.name.startsWith("head-") }?.sortedBy { it.name }?.dropLast(KEEP_HEADS)?.forEach { it.delete() }
        return head.manifest
    }

    // --- the override: the head's word where it is sure and proven --------------------------

    /**
     * Whether [m]'s head may overrule the model (2026-11-15): it must have proven itself on seed lines it never
     * trained on ([SEED_PASS] of at least [SEED_MIN_HELD_OUT]), and, once he has answered enough himself
     * ([BEAT_MIN_HELD_OUT]), it must also beat the model on his answers — his verdicts outrank the synthetic proof.
     */
    fun mayOverride(m: Manifest): Boolean {
        val seedProven = m.seedHeldOut >= SEED_MIN_HELD_OUT && m.seedRight >= Math.ceil(m.seedHeldOut * SEED_PASS).toInt()
        return seedProven && (m.heldOut < BEAT_MIN_HELD_OUT || beatsModel(m))
    }

    /**
     * The kind the head would put over the model's for this line, or null: a different kind, read at [OVERRIDE_MIN]
     * or surer, by a head [mayOverride] trusts. The reading built from it still goes through the rules
     * ([MessageMind.reading]) — an acting kind the line does not back stays at 0.3 and acts on nothing.
     */
    fun overrides(head: Head?, text: String, group: Boolean, modelKind: String): String? {
        if (head == null || !mayOverride(head.manifest)) return null
        val (kind, sure) = predict(head, text, group) ?: return null
        return kind.takeIf { sure >= OVERRIDE_MIN && it != modelKind.lowercase(Locale.ROOT) }
    }

    // --- shadow: how often it agrees with the phone's model ---------------------------------

    private const val PREFS = "jarvis_student_head"

    /** The head read [text] too: kept only as agree/disagree with the model's [kind] (it changes nothing). */
    fun shadow(context: Context, messageId: String, text: String, group: Boolean, kind: String, nowMs: Long) {
        val guess = predict(current(context), text, group)?.first ?: return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val agree = guess == kind.lowercase(Locale.ROOT)
        val key = if (agree) "agree" else "disagree"
        p.edit().putInt(key, p.getInt(key, 0) + 1).apply()
        if (!agree) HeadAsks.note(context, HeadAsks.Disagreement(messageId, text, kind.lowercase(Locale.ROOT), guess, nowMs))
    }

    /** "agrees with the model on 41 of 52 lines", for the dump and Settings; null before it has read any. */
    fun agreement(context: Context): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val a = p.getInt("agree", 0)
        val total = a + p.getInt("disagree", 0)
        return if (total == 0) null else "agrees with the model on $a of $total lines"
    }
}

/**
 * Where the two readers disagree, Skye asks him (roadmap M4's active learning): the line, the model's kind and the
 * head's, at most [PER_DAY] a day, on HOME like any question. His answer is a label like a hold on the line.
 */
object HeadAsks {
    const val PER_DAY = 3
    const val PREFIX = "head:"
    const val ELSE = "Something else"
    private const val PREFS = "jarvis_head_asks"

    val WORDS =
        mapOf(
            "task" to "A task for me", "ask" to "A question to me", "event" to "An event", "move" to "Class moved", "cancel" to "Class off",
            "venue" to "Room change", "confirm" to "Class is on", "fyi" to "Just news", "noise" to "Noise",
        )

    @Serializable
    data class Disagreement(val messageId: String, val text: String, val model: String, val head: String, val at: Long, val full: Boolean = false)

    /**
     * What his answer comes to: a label ([outcome], with the [correct] kind when it was wrong), or no label yet —
     * [again] when he said "Something else" and is asked once more with every kind (2026-10-22: "Something else" had
     * saved "wrong" with nothing right, while the screen said both readers learn from it).
     */
    data class Answered(val outcome: String?, val correct: String?, val again: Boolean = false)

    private val json = Json { ignoreUnknownKeys = true }

    private fun list(context: Context): List<Disagreement> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("open", null)?.let { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Disagreement.serializer()), it) } }.getOrNull().orEmpty()

    private fun save(context: Context, l: List<Disagreement>) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("open", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Disagreement.serializer()), l.takeLast(10))).apply()

    fun note(context: Context, d: Disagreement) = save(context, list(context).filterNot { it.messageId == d.messageId } + d)

    /** The question for the newest disagreement of the last two days, or null (none, or [PER_DAY] asked today). */
    fun next(context: Context, now: java.time.ZonedDateTime): com.jarvis.app.brain.Questions.Question? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt("asked:${now.toLocalDate()}", 0) >= PER_DAY || now.hour !in 8..21) return null
        val d = list(context).lastOrNull { now.toInstant().toEpochMilli() - it.at < 2 * 86_400_000L } ?: return null
        return com.jarvis.app.brain.Questions.Question(
            PREFIX + d.messageId,
            "“${d.text.replace('\n', ' ').take(90)}” — what was it?",
            "Skye's two readers disagree on it. Your answer teaches both.",
            com.jarvis.app.brain.Questions.Kind.ONE,
            if (d.full) WORDS.values.toList() else listOfNotNull(WORDS[d.model], WORDS[d.head]).distinct() + ELSE,
        )
    }

    /**
     * His answer: which reading was right, as a label, and the question closed. "Something else" asks again with every
     * kind; "Doesn't apply" closes it with no label (an unresolved line teaches nothing). Null when no such question.
     */
    fun answered(context: Context, id: String, value: String, now: java.time.ZonedDateTime): Answered? {
        val messageId = id.removePrefix(PREFIX)
        val d = list(context).firstOrNull { it.messageId == messageId } ?: return null
        if (value == ELSE && !d.full) {
            save(context, list(context).map { if (it.messageId == messageId) it.copy(full = true) else it })
            return Answered(null, null, again = true)
        }
        save(context, list(context).filterNot { it.messageId == messageId })
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putInt("asked:${now.toLocalDate()}", p.getInt("asked:${now.toLocalDate()}", 0) + 1).apply()
        val kind = WORDS.entries.firstOrNull { it.value == value }?.key
        return when {
            kind == d.model -> Answered(LabelBook.RIGHT, null)
            kind != null -> Answered(LabelBook.WRONG, kind)
            else -> Answered(null, null)
        }
    }
}
