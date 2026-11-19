package com.jarvis.app.ai

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * What a line typed into the bar IS, read by a small model on the phone in a few milliseconds (2026-11-19, Brian: "the input
 * bar is stupid, why does it even take so long … even for gym … rather than understand what I type it just creates a task …
 * I also want to do other stuff then I tell Skye that I'm doing them so it learns from me").
 *
 * Gemma ([BarPlan]) takes ~17 s a line on his phone, and its list of kinds had no "I'm doing this" and no "I want a film", so
 * "gym" and "I want to watch a movie" both came back as tasks. This is a learned classifier (the hashed n-gram softmax head of
 * [StudentHead]) over two questions:
 *
 *  - [INTENTS]: is he telling Skye what he is doing (`doing`), asking for a film (`film`), asking a question (`question`), or
 *    anything else (`other`: tasks, reminders, events, facts — those go on to Gemma and the exact-time code as before);
 *  - [ACTIVITIES]: for `doing`, which kind of thing, so it lands where Skye already learns from it (the gym session, the
 *    "why are you home" answers that bend offers and become his habits, the event log).
 *
 * It is trained on the phone from [SEED] (lines in the shapes he types, English, Swahili and Sheng) plus every line he
 * corrected with Undo ([correct]), his answers counting over the seed. It only acts when it is sure ([SURE]); otherwise the
 * line goes on as before. No keyword list decides: the words are features of a model, and his corrections retrain it.
 */
object BarHead {
    val INTENTS = listOf("doing", "film", "question", "other")
    val ACTIVITIES = listOf("gym", "gaming", "resting", "studying", "unwell", "chores", "out", "other")

    /** How sure the head must be to act on its own. */
    const val SURE = 0.6

    private const val PREFS = "skye_bar_head"
    private const val KEY = "corrections"

    @Serializable
    data class Correction(val text: String, val intent: String, val activity: String? = null, val at: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Correction.serializer())

    data class Read(val intent: String, val sure: Double, val activity: String?, val activitySure: Double)

    @Volatile private var cached: Pair<Int, Pair<StudentHead.Head, StudentHead.Head>>? = null

    fun corrections(context: Context): List<Correction> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    /** He said Skye read [text] wrong ("that's a task", Undo): kept, and the heads train on it from the next line. */
    fun correct(context: Context, text: String, intent: String, activity: String? = null, nowMs: Long = System.currentTimeMillis()) {
        if (intent !in INTENTS) return
        val kept = corrections(context).filterNot { StudentHead.sameLine(it.text) == StudentHead.sameLine(text) }.takeLast(399) + Correction(text, intent, activity, nowMs)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(ser, kept)).apply()
        cached = null
    }

    /** The two heads, trained on the seed and his corrections (his win where a line reads the same). */
    fun heads(his: List<Correction>): Pair<StudentHead.Head, StudentHead.Head> {
        val mine = his.map { StudentHead.sameLine(it.text) }.toSet()
        val seed = SEED.filterNot { StudentHead.sameLine(it.first) in mine }
        fun ex(id: String, text: String, kind: String) = StudentHead.Example(id, text, false, kind)
        val intentSeed = seed.mapIndexed { i, (t, k) -> ex("s$i", t, k.substringBefore(':')) }
        val intentHis = his.mapIndexed { i, c -> ex("h$i", c.text, c.intent) }
        val actSeed = seed.filter { it.second.startsWith("doing:") }.mapIndexed { i, (t, k) -> ex("s$i", t, k.substringAfter(':')) }
        val actHis = his.filter { it.intent == "doing" && it.activity != null }.mapIndexed { i, c -> ex("h$i", c.text, c.activity!!) }
        // His corrections count three times: a few of his lines must outweigh a hundred made-up ones.
        val intent = StudentHead.train(intentHis + intentHis.map { it.copy(id = it.id + "b") } + intentHis.map { it.copy(id = it.id + "c") }, 0L, seed = intentSeed)!!
        val activity = StudentHead.train(actHis + actHis.map { it.copy(id = it.id + "b") }, 0L, seed = actSeed)!!
        return intent to activity
    }

    private fun current(context: Context): Pair<StudentHead.Head, StudentHead.Head> {
        val his = corrections(context)
        val key = his.size * 31 + (his.lastOrNull()?.at?.hashCode() ?: 0)
        cached?.takeIf { it.first == key }?.let { return it.second }
        return heads(his).also { cached = key to it }
    }

    /** What [text] is, by the heads. */
    fun read(context: Context, text: String): Read = read(current(context), text)

    fun read(heads: Pair<StudentHead.Head, StudentHead.Head>, text: String): Read {
        val (k, p) = StudentHead.predict(heads.first, text, false) ?: ("other" to 0.0)
        val (a, q) = if (k == "doing") StudentHead.predict(heads.second, text, false) ?: ("other" to 0.0) else (null to 0.0)
        return Read(k, p, a, q)
    }

    /** Warm the heads off the main thread, so the first line he types does not wait for training. */
    fun warm(context: Context) {
        runCatching { current(context) }
    }

    /**
     * The seed: "intent" or "doing:activity" for each line. Synthetic, in the shapes of what he types; never his real lines
     * with names in them. Tasks, reminders and facts are here only as `other`, so the head learns where its job ends.
     */
    val SEED: List<Pair<String, String>> =
        listOf(
            // doing: he is telling Skye what he is doing (or about to do, now)
            "gym" to "doing:gym", "gym now" to "doing:gym", "going to the gym" to "doing:gym", "off to the gym" to "doing:gym",
            "heading to gym" to "doing:gym", "workout time" to "doing:gym", "leg day" to "doing:gym", "doing chest today" to "doing:gym",
            "naenda gym" to "doing:gym", "training now" to "doing:gym", "at the gym" to "doing:gym", "going for a run" to "doing:gym",
            "morning run" to "doing:gym", "jogging" to "doing:gym", "I'm going jogging" to "doing:gym", "doing pushups" to "doing:gym",
            "I'm gaming" to "doing:gaming", "gaming" to "doing:gaming", "playing fifa" to "doing:gaming", "playing cod with the boys" to "doing:gaming",
            "game time" to "doing:gaming", "nacheza game" to "doing:gaming", "playing games" to "doing:gaming", "on the ps" to "doing:gaming",
            "playing pubg" to "doing:gaming", "few rounds of fortnite" to "doing:gaming",
            "chilling" to "doing:resting", "just chilling" to "doing:resting", "I'm resting" to "doing:resting", "taking a nap" to "doing:resting",
            "napping" to "doing:resting", "going to sleep" to "doing:resting", "relaxing" to "doing:resting", "lying down a bit" to "doing:resting",
            "niko tu" to "doing:resting", "nimelala" to "doing:resting", "taking a break" to "doing:resting", "watching youtube" to "doing:resting",
            "scrolling tiktok" to "doing:resting", "watching football" to "doing:resting", "watching the match" to "doing:resting",
            "studying" to "doing:studying", "I'm studying" to "doing:studying", "revising 464" to "doing:studying", "reading for the cat" to "doing:studying",
            "doing the 428 assignment now" to "doing:studying", "working on my project" to "doing:studying", "coding" to "doing:studying",
            "nasoma" to "doing:studying", "doing past papers" to "doing:studying", "at the library studying" to "doing:studying",
            "I'm sick" to "doing:unwell", "not feeling well" to "doing:unwell", "I have a headache" to "doing:unwell", "sijiskii poa" to "doing:unwell",
            "I'm unwell" to "doing:unwell", "feeling sick today" to "doing:unwell", "I have a fever" to "doing:unwell", "stomach ache" to "doing:unwell",
            "doing laundry" to "doing:chores", "cooking" to "doing:chores", "I'm cooking supper" to "doing:chores", "cleaning my room" to "doing:chores",
            "washing clothes" to "doing:chores", "napika" to "doing:chores", "doing dishes" to "doing:chores", "ironing" to "doing:chores",
            "out with friends" to "doing:out", "going out" to "doing:out", "hanging out with the guys" to "doing:out", "at church" to "doing:out",
            "in town" to "doing:out", "going to town" to "doing:out", "at a rotaract meeting" to "doing:out", "on a date" to "doing:out",
            "visiting home" to "doing:out", "nimetoka" to "doing:out",
            // film: he wants something to watch
            "I want to watch a movie" to "film", "movie" to "film", "watch a movie" to "film", "movie time" to "film", "suggest a movie" to "film",
            "recommend a film" to "film", "what should I watch" to "film", "something to watch" to "film", "nataka kuangalia movie" to "film",
            "give me a movie" to "film", "I feel like watching something" to "film", "movie tonight" to "film", "pick a movie for me" to "film",
            "any good series" to "film", "a sad movie" to "film", "something to make me cry" to "film", "a romcom please" to "film",
            "let's watch a film" to "film", "film" to "film", "what's a good movie" to "film", "I'm bored, movie?" to "film",
            // question: he asks Skye
            "what's next" to "question", "when is my next class" to "question", "how much did I spend today" to "question",
            "what do I have tomorrow" to "question", "is it going to rain" to "question", "how did I sleep" to "question",
            "what's due this week" to "question", "where is the cat" to "question", "how many steps today" to "question",
            "what time is it in london" to "question", "who won the match" to "question", "how much is left in mpesa" to "question",
            "when is the 464 cat" to "question", "what should I do now" to "question", "any messages i missed" to "question",
            // other: tasks, reminders, events, facts, notes (Gemma and the exact code read these)
            "buy airtime" to "other", "buy bread tomorrow" to "other", "call mum at 7pm" to "other", "remind me to pay rent on friday" to "other",
            "submit 435 assignment by thursday" to "other", "finish the 428 practical" to "other", "group meeting thursday 2pm" to "other",
            "wake me at 6" to "other", "alarm 5:30" to "other", "the gym closes at 9pm" to "other", "my locker is 214" to "other",
            "pay wifi" to "other", "email the lecturer" to "other", "print the report" to "other", "send stacy the notes" to "other",
            "watch the 464 lecture recording" to "other", "download the movie for stacy" to "other", "buy a new gym bag" to "other",
            "pick up laundry at 5" to "other", "rotaract on wednesday 7pm" to "other", "church on sunday at 10" to "other",
            "remind me to stretch after gym" to "other", "renew gym membership" to "other", "i never have lunch" to "other",
            "cat 2 for 428 is next week" to "other", "book the hall" to "other", "fix my laptop charger" to "other",
            "buy milk" to "other", "get eggs" to "other", "buy soap and toothpaste" to "other", "clean my shoes" to "other",
            "wash the car on saturday" to "other", "return the library book" to "other", "pay fuliza" to "other", "top up data" to "other",
            "get a haircut" to "other", "buy gas" to "other", "cook for the guys on sunday" to "other", "do laundry tomorrow" to "other",
            "study 464 tomorrow morning" to "other", "go to the gym at 5pm" to "other", "watch a movie on saturday at 8" to "other",
            "send the 434 slides" to "other", "register for exams" to "other", "collect my id" to "other",
            // more of what he does, so the head knows the kind
            "playing chess" to "doing:gaming", "on my switch" to "doing:gaming", "gaming with the boys" to "doing:gaming", "playing ea fc" to "doing:gaming",
            "cooking dinner" to "doing:chores", "making supper" to "doing:chores", "cooking ugali" to "doing:chores", "sweeping the house" to "doing:chores",
            "folding clothes" to "doing:chores", "fetching water" to "doing:chores", "shopping for food" to "doing:chores",
            "sleeping" to "doing:resting", "lazing around" to "doing:resting", "watching a series" to "doing:resting", "listening to music" to "doing:resting",
            "doing nothing" to "doing:resting", "watching a movie" to "doing:resting", "I'm tired so resting" to "doing:resting",
            "lifting" to "doing:gym", "doing cardio" to "doing:gym", "on a walk" to "doing:gym", "going for a walk" to "doing:gym", "stretching" to "doing:gym",
            "reading notes" to "doing:studying", "writing the report" to "doing:studying", "in a group discussion" to "doing:studying", "doing research" to "doing:studying",
            "I feel sick" to "doing:unwell", "flu" to "doing:unwell", "my back hurts" to "doing:unwell", "I'm not okay" to "doing:unwell",
            "at a party" to "doing:out", "with my girlfriend" to "doing:out", "at a friend's place" to "doing:out", "travelling home" to "doing:out", "in a matatu" to "doing:out",
            "I'm bored" to "film", "bored, entertain me" to "film", "what can I watch" to "film", "show me films" to "film",
        )
}
