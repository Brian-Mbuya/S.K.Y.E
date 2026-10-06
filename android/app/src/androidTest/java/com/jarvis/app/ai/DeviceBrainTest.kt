package com.jarvis.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.jarvis.app.JarvisApp
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The on-phone brain on the phone itself (2026-10-07): loads the model the debug app holds
 * and times a turn. Runs in `com.jarvis.app.debug`, never his Jarvis. Skipped when the model
 * file is not on the phone (`adb push` it to the debug app's files/models first).
 */
@RunWith(AndroidJUnit4::class)
class DeviceBrainTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    @Test
    fun aRealSizedBriefingIsAnsweredOnThePhone(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        val briefing =
            """
            Now: Wed 7 Oct, 09:05. He is at home. Jarvis reads him as resting, available. Phone battery 64%. Screen on 41 min today.
            Next class: COSC 428 today at 10:00 in SRP B01C; leave by 09:40 (10 min walk).
            Plan for today (and reminders):
            - 09:00 Revision — COSC 435 CAT 1 (individual)
            - 10:00 COSC 428 (lecture hall)
            - 13:00 COSC 435 (lecture hall)
            - 16:00 COSC 464 (lecture hall)
            - 19:00 Rotaract (BSR 302)
            - 21:15 Supper
            - 23:45 Sleep
            - reminder Thu 19:50: Group meeting (online) at 20:00
            Deadlines and coursework:
            - COSC 435 — CAT 1 (individual) (no due date)
            - COSC 464 CAT/test Tuesday
            Open tasks:
            - how to send money to my kcb account
            Body: 7759 steps today, sleep: Tue 7 Oct 02:10-08:20 (6h10m), planned wake 06:30, planned bed 23:45.
            Money: M-Pesa balance KSh 616, spent today KSh 0 of 200, this week KSh 2492 of 1500.
            What Jarvis has learned about him:
            - likely next place: library (42% from 27 times)
            - home → campus takes about 6 min
            - He starts 5 of 6 planned gym sessions
            - Revision is seen on 8 of 12 planned days
            """.trimIndent()
        val t0 = System.currentTimeMillis()
        val answer =
            model.converse(ConversationConfig(systemInstruction = Contents.of("You are Jarvis, Brian's assistant on his phone. Answer in one or two short sentences.\n\n$briefing"))) { c ->
                c.sendMessage("When should I leave for my next class, and am I over budget?", mapOf<String, Any>("enable_thinking" to false)).toString()
            }
        Log.i("JarvisBrainTest", "raw turn ${System.currentTimeMillis() - t0} ms (load included) on ${model.backend}: $answer")
        val t1 = System.currentTimeMillis()
        val again =
            model.converse(ConversationConfig(systemInstruction = Contents.of("You are Jarvis, Brian's assistant on his phone. Answer in one or two short sentences.\n\n$briefing"))) { c ->
                c.sendMessage("What's my plan for this evening?", mapOf<String, Any>("enable_thinking" to false)).toString()
            }
        Log.i("JarvisBrainTest", "warm turn ${System.currentTimeMillis() - t1} ms: $again")
    }

    /** Where the time goes on his phone: threads, and a short prompt against a long one. */
    @Test
    fun speedProfile(): Unit = runBlocking {
        // -e model <file in files/models> -e backends gpu,cpu4
        val args = InstrumentationRegistry.getArguments()
        val file = args.getString("model")?.let { java.io.File(app.container.brainModel.file.parentFile, it) } ?: app.container.brainModel.file
        assumeTrue("no model on the phone", file.isFile)
        val longSystem = "You are Jarvis. " + "Brian has a class at 10:00 in SRP B01C and leaves at 09:40. ".repeat(40)
        for (b in (args.getString("backends") ?: "cpu4").split(",")) {
            val backend = if (b == "gpu") com.google.ai.edge.litertlm.Backend.GPU() else com.google.ai.edge.litertlm.Backend.CPU(numOfThreads = b.removePrefix("cpu").toIntOrNull() ?: 4)
            val threads = b
            val e = com.google.ai.edge.litertlm.Engine(com.google.ai.edge.litertlm.EngineConfig(modelPath = file.path, backend = backend, cacheDir = app.cacheDir.path))
            val tl = System.currentTimeMillis()
            try {
                e.initialize()
            } catch (t: Throwable) {
                Log.i("JarvisBrainTest", "${file.name} $b would not load: ${t.message?.take(300)}")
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
            Log.i("JarvisBrainTest", "${file.name} $threads load=$load ms short=$short long=$long")
            e.close()
        }
    }

    @Test
    fun theMindAnswersThroughTheSeam(): Unit = runBlocking {
        assumeTrue("no model on the phone", app.container.brainModel.present)
        for (q in listOf("who is the president of Kenya?", "remind me to call mum at 6pm today", "should I go to the gym this evening or revise?", "am I over budget this week?")) {
            val t0 = System.currentTimeMillis()
            val turn = app.container.mind.turn(q)
            Log.i("JarvisBrainTest", "mind '$q' in ${System.currentTimeMillis() - t0} ms: ${turn.decision} → ${turn.result?.status} ${turn.result?.message}")
        }
    }
}
