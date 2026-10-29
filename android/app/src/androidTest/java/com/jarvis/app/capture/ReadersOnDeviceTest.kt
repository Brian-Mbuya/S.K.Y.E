package com.jarvis.app.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.app.brain.ChatRead
import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.brain.SwahiliTime
import com.jarvis.app.launcher.TellLine
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every text reader, on Android's own regex engine (2026-10-12). OTA 393 crashed the moment he typed:
 * a pattern Java's engine (the JVM tests) accepts, Android's ICU engine rejects. This runs the readers
 * the bar uses, on the phone or the emulator, over his kind of lines — and loads every Kotlin object in
 * the app so each regex field is compiled here at least once.
 *
 *     ./gradlew connectedDebugAndroidTest   (with the emulator or his phone attached)
 */
@RunWith(AndroidJUnit4::class)
class ReadersOnDeviceTest {
    private val lines =
        listOf(
            "hello", "hey", "what's next", "browse the internet for information about chuka university", "look up Kenya",
            "I'm at the library", "we are going to church", "remind me to call mum kesho saa nane",
            "remind me to take vitamins every day at 8am", "wake me at 6:30 every weekday", "move my alarm to 6:30",
            "no alarm tomorrow", "cancel my 6am alarm", "my alarms", "CAT ya 434 ni Jumatano saa tatu asubuhi",
            "COSC 451 assignment due Friday 5pm", "delete all my tasks", "reply to Kevin: see you at 4pm",
            "tell me that story", "timer 20", "open whatsapp", "status", "why is revision at 15:00?",
            "Tukutane saa ngapi kesho?", "saa 8 asubuhi", "saa 3:30", "50% off pizza [promo] (today) {now} \\ / | ? * +",
            "434 lec ni saa nane badala ya saa saba", "Class moved to 2pm tomorrow in LH2", "read for 20 min every night at 21:00",
            "stop reading", "not today gym", "x", "", "😀", "/",
        )

    @Test
    fun theBarsReadersRunOnAndroidsRegexEngine() {
        val today = LocalDate.of(2026, 10, 12)
        val sent = LocalDateTime.of(2026, 10, 12, 9, 0)
        for (l in lines) {
            Bar.read(l, today)
            CaptureParser.parse(l, today, setOf("COSC 434", "COSC 451"))
            Commands.parse(l)
            Edits.parse(l, today)
            TellLine.of(l, CaptureParser.parse(l, today), appsMatched = false)
            SwahiliTime.find(l)
            SwahiliTime.day(l, today)
            ChatRead.clock(l, sent)
            ClassChanges.bare(l.lowercase())
        }
        assertEquals("Wake up", CaptureParser.parse("wake me at 7", today)?.title)
    }

    @Test
    fun everyObjectsPatternsCompileOnAndroid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val dex = dalvik.system.DexFile(context.packageCodePath)
        val broken = mutableListOf<String>()
        for (name in dex.entries().toList().filter { it.startsWith("com.jarvis.app.") }) {
            val cls = runCatching { Class.forName(name, false, context.classLoader) }.getOrNull() ?: continue
            // A Kotlin object or companion: touching INSTANCE compiles its Regex fields.
            val field = runCatching { cls.getDeclaredField("INSTANCE") }.getOrNull() ?: continue
            try {
                field.get(null)
            } catch (e: Throwable) {
                var c: Throwable? = e
                while (c != null) {
                    if (c is java.util.regex.PatternSyntaxException) {
                        broken += "$name: ${c.description} in ${c.pattern}"
                        break
                    }
                    c = c.cause
                }
            }
        }
        assertEquals(emptyList<String>(), broken)
    }
}
