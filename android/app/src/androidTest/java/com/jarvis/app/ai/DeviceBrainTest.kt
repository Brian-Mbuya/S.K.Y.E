package com.jarvis.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.HeardMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The on-phone model doing its one job on the phone itself (2026-10-08): reading the message lines
 * the rules could not place, in the background ([MessageMind]). Runs in `com.jarvis.app.debug`,
 * never his Jarvis. Skipped when the model file is not on the phone (`adb push` it to the debug
 * app's files/models first). The lines are made up in the shape of his groups; his own messages
 * never leave his phone or go in the repo.
 */
@RunWith(AndroidJUnit4::class)
class DeviceBrainTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    private data class Case(val chat: String, val sender: String, val text: String, val kinds: Set<String>)

    private val cases =
        listOf(
            // None of these is one of the prompt's own examples: what is measured is reading, not recall.
            Case("EB1/CS/23", "Isaac", "Guys the 434 lecturer says we meet at 2 instead of 1 tomorrow", setOf("move")),
            Case("EB1/CS/23", "Silvia", "472 imeahirishwa hadi wiki ijayo", setOf("cancel")),
            Case("EB1/CS/23", "Kevin", "COSC 428 will be held in SRP 101 today", setOf("venue")),
            Case("GDG Core Team 26/27", "Kelvin", "Hackathon briefing this Friday 5pm, Business Centre", setOf("event")),
            Case("COSC 434 Group 7", "Ann", "Mbuya please send me the report by tomorrow", setOf("task", "ask")),
            Case("Kevin", "Kevin", "Uko wapi bro?", setOf("ask")),
            Case("EB1/CS/23", "Davis", "Happy birthday Kevin 🎉🎉", setOf("noise", "fyi")),
            Case("EB1/CS/23", "Silvia", "The lecturer uploaded the CAT results", setOf("fyi")),
            Case("Rotaract Chuka", "Secretary", "Installation dinner Saturday 6pm at Chuka hotel", setOf("event")),
            Case("EB1/CS/23", "Osborne", "COSC 451 practical moved to 9am Friday", setOf("move")),
            Case("EB1/CS/23", "Silvia", "No 464 lecture this week, he is at a conference", setOf("cancel")),
            Case("COSC 434 Group 7", "Levi", "Brian can you share the slides?", setOf("ask", "task")),
            Case("EB1/CS/23", "Osborne", "Tomorrow's 435 class will be in the new lab", setOf("venue")),
            Case("CU Fellowship", "Grace", "Prayer meeting tonight at 7 in the chapel", setOf("event")),
            Case("Gamenights", "Japheth", "lol same", setOf("noise", "fyi")),
            Case("EB1/CS/23", "Silvia", "Fees deadline is next Monday", setOf("fyi")),
            Case("COSC 434 Group 7", "Osborne", "Brian check the repo and fix the login bug", setOf("task")),
            Case("Angie", "Angie", "Are you coming for the match today?", setOf("ask")),
            Case("EB1/CS/23", "Kevin", "The 1pm 434 class is now at 3pm", setOf("move")),
            Case("Wecncode", "Ann", "Webinar on cloud careers tomorrow 6pm via Zoom", setOf("event")),
        )

    @Test
    fun messagesTheRulesCannotPlaceAreReadInTheBackground(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val slots =
            listOf(
                com.jarvis.app.data.local.CachedSlot("a", "c", "COSC 434", "SE", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("b", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("d", "c", "COSC 464", "Cyber", 2, "16:00", "18:00", "BSR 302", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("e", "c", "COSC 435", "DS", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("f", "c", "COSC 472", "SE", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("g", "c", "COSC 428", "OS", 2, "10:00", "13:00", "SRP B01C", "Africa/Nairobi"),
            )
        var parsed = 0
        var right = 0
        val t0 = System.currentTimeMillis()
        for ((i, c) in cases.withIndex()) {
            val m = HeardMessage("t$i", c.chat.lowercase(), c.chat, c.sender, c.text, System.currentTimeMillis() - 60_000, c.chat != c.sender, "FYI", "")
            val t = System.currentTimeMillis()
            val out = MessageMind.read(model, m, null, slots)
            if (out != null) parsed++
            if (out?.kind in c.kinds) right++
            Log.i("JarvisMindTest", "${System.currentTimeMillis() - t} ms on ${model.backend}: '${c.text}' → ${out?.kind} ${out?.unit} ${out?.date} ${out?.time} (${out?.confidence}) from ${MessageMind.candidates(m, slots)} want ${c.kinds}")
        }
        Log.i("JarvisMindTest", "read ${cases.size} lines in ${System.currentTimeMillis() - t0} ms: $parsed parsed, $right of ${cases.size} the right kind")
        assertTrue("the model must give a label", parsed >= cases.size - 2)
    }

    /**
     * The shared golden set (`shared/evals/messages`, the same file the Dell's eval reads), scored as the
     * Dell is scored, split into the lines the rules decide alone and the lines the model decides. Logs
     * the numbers; asserts nothing new, so the device run stays steady.
     */
    @Test
    fun goldenSet(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val cases = GoldenSet.parse(assets.open("golden.jsonl").bufferedReader().readText())
        val slots = GoldenSet.slots(assets.open("timetable.json").bufferedReader().readText())
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        val rules = GoldenSet.Score()
        val byModel = GoldenSet.Score()
        val held = GoldenSet.Score()
        for (c in cases) {
            val m = c.heard()
            val decided = MessageMind.candidates(m, slots).size == 1
            val t = System.currentTimeMillis()
            val out = MessageMind.read(model, m, null, slots, zone)
            val ms = System.currentTimeMillis() - t
            val ok = GoldenSet.score(c, out, ms, if (decided) rules else byModel)
            if (c.split == "heldout") GoldenSet.score(c, out, ms, held)
            // Line by line: Transsion's memory manager can kill a long run, and what was read still counts.
            Log.i("JarvisGolden", "${c.id} ${c.split} ${if (decided) "rules" else "model"} ${out?.kind} (${out?.confidence}) ${if (ok) "ok" else "MISS"} ${ms}ms")
        }
        Log.i("JarvisGolden", "rules-decided: ${rules.line()}")
        Log.i("JarvisGolden", "model-decided: ${byModel.line()}")
        Log.i("JarvisGolden", "heldout (both): ${held.line()}")
        (rules.misses + byModel.misses).forEach { Log.i("JarvisGolden", "  miss $it") }
    }

    /**
     * Speech acts (2026-10-20): the kinds of line that became tasks on 20 Oct, and real requests, against
     * shared/evals/messages/acts.jsonl. The safety number is junk tasks: a task made where none was wanted.
     */
    @Test
    fun actsSet(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val cases = GoldenSet.parse(assets.open("acts.jsonl").bufferedReader().readText())
        val slots = GoldenSet.slots(assets.open("timetable.json").bufferedReader().readText())
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        val score = GoldenSet.Score()
        var tasks = 0
        var junk = 0
        var missed = 0
        for (c in cases) {
            val t = System.currentTimeMillis()
            val out = MessageMind.read(model, c.heard(), null, slots, zone)
            val ms = System.currentTimeMillis() - t
            val ok = GoldenSet.score(c, out, ms, score)
            val made = out?.kind == "task" && out.confidence >= 0.6
            if (made) tasks++
            if (made && "task" !in c.kinds) junk++
            if (!made && c.kinds.firstOrNull() == "task") missed++
            Log.i("JarvisActs", "${c.id} ${out?.kind} (${out?.confidence}) ${if (ok) "ok" else "MISS"} ${ms}ms title=${out?.title} '${c.text.take(50)}'")
        }
        Log.i("JarvisActs", "acts: ${score.line()} tasks=$tasks junk_tasks=$junk requests_missed=$missed")
        score.misses.forEach { Log.i("JarvisActs", "  miss $it") }
    }

    /**
     * Eval set v2 (R0, 2026-10-21): golden + acts + pack + v2 (270 lines). One JSON line per reading goes to
     * files/evals/v2-<tag>.jsonl in the app's external storage, and lines already there are skipped, so a run
     * the memory manager kills is resumed by running it again. Scored on the Dell: `python -m evals.messages.v2 score`.
     * `-e tag gemma` names the file.
     */
    @Test
    fun v2Set(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val cases = listOf("golden.jsonl", "acts.jsonl", "pack.jsonl", "v2.jsonl").flatMap { GoldenSet.parse(assets.open(it).bufferedReader().readText()) }
        val slots = GoldenSet.slots(assets.open("timetable.json").bufferedReader().readText())
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        val tag = InstrumentationRegistry.getArguments().getString("tag") ?: "model"
        val out = java.io.File(app.getExternalFilesDir("evals"), "v2-$tag.jsonl")
        val done = if (out.exists()) out.readLines().mapNotNull { runCatching { org.json.JSONObject(it).getString("id") }.getOrNull() }.toSet() else emptySet()
        for (c in cases) {
            if (c.id in done) continue
            val t = System.currentTimeMillis()
            val r = runCatching { MessageMind.read(model, c.heard(), null, slots, zone) }.getOrNull()
            val ms = System.currentTimeMillis() - t
            val o = org.json.JSONObject().put("id", c.id).put("ms", ms).put("confidence", r?.confidence ?: 0.0)
            listOf("kind" to r?.kind, "unit" to r?.unit, "date" to r?.date, "time" to r?.time, "venue" to r?.venue).forEach { (k, v) -> o.put(k, v ?: org.json.JSONObject.NULL) }
            out.appendText(o.toString() + "\n")
            Log.i("JarvisV2", "${c.id} ${r?.kind} (${r?.confidence}) ${ms}ms")
        }
        Log.i("JarvisV2", "done: ${cases.size} lines in ${out.path} on ${model.backend} from ${model.loadedFile}")
    }

    /**
     * The context pack, before and after (2026-11-03, Brian: "add a way for the ai to gain more context … to generate better
     * names and to know what exactly are tasks"): each line of shared/evals/messages/context.jsonl read alone (the line
     * before, as until now) and with its chat ([ChatContext]). Scored per split: task vs not-task right, and for the real
     * tasks whether the name holds the thing (title_words), carries no phone number and is not the line copied.
     * Logs `JarvisCtx`; asserts nothing, so the device run stays steady.
     */
    @Test
    fun contextSet(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val cases = GoldenSet.parse(assets.open("context.jsonl").bufferedReader().readText())
        val slots = GoldenSet.slots(assets.open("timetable.json").bufferedReader().readText())
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        data class Tally(var n: Int = 0, var taskRight: Int = 0, var tasks: Int = 0, var named: Int = 0, var kindRight: Int = 0)
        val tally = mutableMapOf<String, Tally>()
        for (c in cases) {
            for (withPack in listOf(false, true)) {
                val key = "${c.split} ${if (withPack) "after" else "before"}"
                val t = tally.getOrPut(key) { Tally() }
                val thread = c.threadHeard()
                val t0 = System.currentTimeMillis()
                val out = runCatching { MessageMind.read(model, c.heard(), thread.lastOrNull(), slots, zone, pack = if (withPack) c.pack(slots) else null) }.getOrNull()
                val wantTask = "task" in c.kinds && c.kinds.size == 1
                val gotTask = out?.kind == "task" && (out.title?.isNotBlank() == true) && out.confidence >= 0.6
                t.n++
                if (out?.kind in c.kinds || (out == null && c.abstainOk)) t.kindRight++
                if (wantTask == gotTask) t.taskRight++
                if (wantTask) {
                    t.tasks++
                    if (gotTask && c.titleOk(out?.title)) t.named++
                }
                Log.i("JarvisCtx", "$key ${c.id} ${System.currentTimeMillis() - t0}ms '${c.text}' → ${out?.kind} (${out?.confidence}) title='${out?.title}' want ${c.kinds} ${c.titleWords}")
            }
        }
        tally.toSortedMap().forEach { (k, t) -> Log.i("JarvisCtx", "$k: task/not-task ${t.taskRight}/${t.n} · kind ${t.kindRight}/${t.n} · good names ${t.named}/${t.tasks}") }
        Log.i("JarvisCtx", "done on ${model.backend} from ${model.loadedFile}")
    }

    /**
     * The bar, before and after (2026-11-04, Brian: "are the static rules still in place"): shared/evals/messages/bar_facts.jsonl.
     * Before: what the rules did with a line the old shortcut kept from the model (the class-group reader, then the parser).
     * After: the model's reading, vouched. Results in files/evals/bar_facts.txt and `JarvisBarFacts`; asserts nothing.
     */
    @Test
    fun barFactsSet(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val ctx = InstrumentationRegistry.getInstrumentation().context
        val lines = ctx.assets.open("bar_facts.jsonl").bufferedReader().readLines().filter { it.isNotBlank() }
        val slots = GoldenSet.slots(ctx.assets.open("timetable.json").bufferedReader().readText())
        val today = java.time.LocalDate.of(2026, 11, 4)
        val out = java.io.File(app.getExternalFilesDir("evals"), "bar_facts.txt").also { it.writeText("") }
        data class T(var n: Int = 0, var before: Int = 0, var after: Int = 0, var end: Int = 0, var skipped: Int = 0)
        val tally = mutableMapOf<String, T>()
        val times = mutableListOf<Long>()
        for (l in lines) {
            val o = org.json.JSONObject(l)
            val text = o.getString("text")
            val want = (0 until o.getJSONArray("want").length()).map { o.getJSONArray("want").getString(it) }
            val low = text.lowercase()
            // The shortcut as it was until today.
            val shortcut = BarPlan.timesIn(low).map { it.withHour(it.hour % 12) }.toSet().size <= 1 && !Regex("""\b(and|both|also|then|plus|two|three|four)\b|&|;""").containsMatchIn(low) && !BarMind.aboutHimself(low) && low.split(Regex("""\s+""")).size <= 10
            val rule = com.jarvis.app.brain.MessageIntel.read("capture", text, slots, today).firstOrNull()?.kind?.name?.lowercase() ?: com.jarvis.app.capture.CaptureParser.parse(text, today, emptySet())?.kind?.name?.lowercase() ?: "none"
            val t0 = System.currentTimeMillis()
            val plan = runCatching { BarPlan.read(model, text)?.let { BarPlan.vouch(text, it) } }.getOrNull()
            val ms = System.currentTimeMillis() - t0
            times += ms
            val kinds = plan?.map { it.kind }.orEmpty()
            val afterOk = kinds.isNotEmpty() && kinds.all { it in want }
            val beforeOk = if (shortcut) rule in want else afterOk
            // What he gets: the reading, else the rules, which reach the class-group reader no longer unless it is about a class.
            val fallback = (if (com.jarvis.app.brain.LifeFacts.forMessageReader(text, false)) rule else com.jarvis.app.capture.CaptureParser.parse(text, today, emptySet())?.kind?.name?.lowercase() ?: "none")
            val endOk = afterOk || (kinds.isEmpty() && fallback in want)
            val t = tally.getOrPut(o.getString("split")) { T() }
            t.n++
            if (beforeOk) t.before++
            if (afterOk) t.after++
            if (endOk) t.end++
            if (shortcut) t.skipped++
            val row = "${o.getString("id")} ${ms}ms '$text' before=${if (shortcut) "rules:$rule" else "model"} after=$kinds fallback=$fallback want=$want ${if (endOk) "ok" else "MISS"}"
            out.appendText(row + "\n")
            Log.i("JarvisBarFacts", row)
        }
        times.sort()
        tally.forEach { (k, t) -> val s = "$k: before ${t.before}/${t.n} (${t.skipped} kept from the model) · model ${t.after}/${t.n} · end ${t.end}/${t.n}"; out.appendText(s + "\n"); Log.i("JarvisBarFacts", s) }
        val s = "p50 ${times[times.size / 2]} ms · p90 ${times[times.size * 9 / 10]} ms · max ${times.last()} ms on ${model.backend} from ${model.loadedFile}"
        out.appendText(s + "\n")
        Log.i("JarvisBarFacts", s)
    }

    /** Where the time goes on his phone: threads, and a short prompt against a long one. */
    /** Typed lines (2026-10-20): what the phone's model says each is, against shared/evals/messages/bar.jsonl. */
    @Test
    fun barSet(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val lines = InstrumentationRegistry.getInstrumentation().context.assets.open("bar.jsonl").bufferedReader().readLines().filter { it.isNotBlank() }
        var right = 0
        val times = mutableListOf<Long>()
        for (l in lines) {
            val o = org.json.JSONObject(l)
            val want = (0 until o.getJSONArray("want").length()).map { o.getJSONArray("want").getString(it) }
            val t = System.currentTimeMillis()
            val got = BarMind.read(model, o.getString("text"), waitMs = 60_000L)
            val ms = System.currentTimeMillis() - t
            times += ms
            val ok = got in want
            if (ok) right++
            Log.i("JarvisBar", "${o.getString("id")} ${if (ok) "ok" else "MISS"} $got want $want ${ms}ms '${o.getString("text")}'")
        }
        times.sort()
        Log.i("JarvisBar", "bar set: $right/${lines.size} right · p50 ${times[times.size / 2]} ms · p95 ${times[(times.size * 95) / 100]} ms on ${model.backend} from ${model.loadedFile}")
    }

    @Test
    fun speedProfile(): Unit = runBlocking {
        // -e model <file in files/models> -e backends gpu,cpu4
        val args = InstrumentationRegistry.getArguments()
        val file = args.getString("model")?.let { java.io.File(app.container.brainModel.file.parentFile, it) } ?: app.container.brainModel.file
        assumeTrue("no model on the phone", file.isFile)
        val longSystem = "You are Jarvis. " + "Brian has a class at 10:00 in SRP B01C and leaves at 09:40. ".repeat(40)
        for (b in (args.getString("backends") ?: "cpu4").split(",")) {
            val backend = if (b == "gpu") com.google.ai.edge.litertlm.Backend.GPU() else com.google.ai.edge.litertlm.Backend.CPU(numOfThreads = b.removePrefix("cpu").toIntOrNull() ?: 4)
            val e = com.google.ai.edge.litertlm.Engine(com.google.ai.edge.litertlm.EngineConfig(modelPath = file.path, backend = backend, maxNumTokens = args.getString("tokens")?.toIntOrNull(), cacheDir = app.cacheDir.path))
            val tl = System.currentTimeMillis()
            try {
                e.initialize()
            } catch (t: Throwable) {
                (t.message ?: "").lines().forEachIndexed { i, l -> Log.i("JarvisBrainTest", "${file.name} $b would not load [$i]: $l") }
                continue
            }
            val load = System.currentTimeMillis() - tl
            fun time(system: String, q: String): String {
                val t = System.currentTimeMillis()
                val out = e.createConversation(ConversationConfig(systemInstruction = Contents.of(system))).use { c -> c.sendMessage(q, mapOf<String, Any>("enable_thinking" to false)).toString() }
                return "${System.currentTimeMillis() - t} ms (${out.length} chars)"
            }
            val short = time("You are Jarvis.", "Say hi in three words.")
            val long = time(longSystem, "When do I leave? Answer in five words.")
            Log.i("JarvisBrainTest", "${file.name} $b load=$load ms short=$short long=$long")
            e.close()
        }
    }
}
