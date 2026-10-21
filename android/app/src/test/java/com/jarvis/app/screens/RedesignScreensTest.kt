package com.jarvis.app.screens

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.safeTop
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.launcher.AppActions
import com.jarvis.app.launcher.AppEntry
import com.jarvis.app.launcher.HomeBottom
import com.jarvis.app.launcher.HomePage
import com.jarvis.app.ui.Alert
import com.jarvis.app.ui.Body
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.HomeActions
import com.jarvis.app.ui.HomeContent
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Hud
import com.jarvis.app.ui.JarvisPage
import com.jarvis.app.ui.NextUp
import com.jarvis.app.ui.Person
import com.jarvis.app.ui.Ring
import com.jarvis.app.ui.theme.JarvisTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The redesign (2026-10-14, Brian's canvas "Skye Launcher Redesign"), drawn on the JVM beside the canvas's own
 * frames: the same 390-wide phone, the canvas's sample day in his shapes. Pictures, not checks — compared by eye with
 * the canvas before a build goes on his phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h895dp-xxhdpi", application = android.app.Application::class)
class RedesignScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val out = File(System.getProperty("jarvis.screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun render(name: String, content: @Composable () -> Unit) {
        compose.setContent { JarvisTheme { content() } }
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        if (view.width == 0 || view.height == 0) {
            val metrics = view.resources.displayMetrics
            view.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun icon(color: Int, letter: String): androidx.compose.ui.graphics.ImageBitmap {
        val size = 144
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawRoundRect(RectF(6f, 6f, size - 6f, size - 6f), 40f, 40f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        canvas.drawText(letter, size / 2f, size / 2f + 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFFFFFFFF.toInt(); textSize = 64f; textAlign = Paint.Align.CENTER })
        return bmp.asImageBitmap()
    }

    private fun app(label: String, pkg: String, color: Long) = AppEntry(label, pkg, ComponentName(pkg, "$pkg.Main"), android.os.Process.myUserHandle(), icon(color.toInt(), label.take(1)), 0L, 0L)

    private val dock by lazy { listOf(app("Instagram", "com.instagram.android", 0xFFC13584), app("TikTok", "com.zhiliaoapp.musically", 0xFF222222), app("ChatGPT", "com.openai.chatgpt", 0xFF10A37F), app("WhatsApp", "com.whatsapp", 0xFF25D366), app("Chrome", "com.android.chrome", 0xFF4285F4)) }
    private val forNow by lazy { listOf(app("Claude", "com.anthropic.claude", 0xFFD97757), app("Settings", "com.android.settings", 0xFF607D8B), app("Lotus Lantern", "com.lotus", 0xFF8E24AA), app("SIM Toolkit", "com.android.stk", 0xFF546E7A), app("Phone", "com.android.dialer", 0xFF2E7D32)) }
    private val actions by lazy { AppActions(badge = { if (it.packageName == "com.instagram.android") 1 else 0 }) }

    private val people =
        listOf(
            Person("lewis", "lewis.dev", 3, "10:18", false, "Wants the venue shown and this week's details", listOf("…nishoww NI wapy exactly plus nitumie ya week o", "Bado uko?"), "lewis.dev", 3L),
            Person("num", "+254 758 799823", 2, "10:11", false, "", listOf("Is the session in Hillside still on?", "Which floor"), "+254 758 799823", 2L),
            Person("isaack", "isaack205", 2, "YESTERDAY", true, "How many attended the online session?", listOf("…how many were in the meet??"), "GDG Core Team", 1L),
        )

    private val day =
        HomeUiState(
            clock = "11:13",
            kicker = "WED 14 OCT · HILLSIDE · STUDYING",
            battery = com.jarvis.app.sensors.BatteryReading(0, 6, false),
            nextUp =
                NextUp(
                    label = "NOW",
                    title = "COSC 428",
                    whenText = "to 13:00",
                    meta = "SRP B01C",
                    consequence = "",
                    live = true,
                    kind = Commitment.Kind.CLASS,
                    actions = listOf(InterventionAction.SKIP, InterventionAction.GOING),
                ),
            ring = Ring(0.4f, "107", "MIN LEFT"),
            thenAt = "13:00 COSC 435",
            thenLeave = "12:45",
            alerts =
                listOf(
                    Alert("battery", "BATTERY", "Charge now · 6%", "You're out until 21:00", warn = true, actions = listOf(InterventionAction.ACCEPT), intervention = true),
                    Alert("clash", "CHANGE", "Clash at 19:00", "Fellowship or Rotaract", warn = false, actions = listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE), intervention = true),
                ),
            waiting = people,
            heard = List(8) { com.jarvis.app.ui.Heard("h$it", "FYI", "line $it", "", "10:0$it", "", "rules") },
            body =
                Body(
                    steps = null,
                    heartRate = 80,
                    heartAge = "2 min ago",
                    pulseMin = 60,
                    pulseMax = 116,
                    sitting = 86,
                    slept = "6h43",
                    sleepFrom = 433,
                    sleepTo = 841,
                    sleepBed = "03:13",
                    sleepWake = "10:01",
                    sleepSource = "phone",
                    sleepVerdict = "Short and late",
                    watchLinked = true,
                    watchBattery = 35,
                    phoneBattery = 6,
                    screen = "3h54",
                    place = "Hillside",
                    temp = "24°",
                    sky = "clear · rain 96% · 3 h",
                ),
        )

    @Composable
    private fun Chrome(page: Int, content: @Composable () -> Unit) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Hud.Ground)) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(com.jarvis.app.R.drawable.skye_frame), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = com.jarvis.app.ui.SafeArea.FRAME_DIM)))
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).safeTop(own = 18.dp)) { content() }
            HomeBottom(dock = dock, actions = actions, onSearch = {})
        }
        }
    }

    @Test
    fun `home`() = render("redesign-home") { Chrome(1) { HomePage(day, emptyList(), forNow, actions, onAnswer = {}, onJarvis = {}, onOpenSettings = {}) } }

    /** HOME with six things waiting fits a 390x888 screen with no scrolling (redesign v2, item 4). */
    @Test
    fun `home full`() = render("redesign-home-full") { Chrome(1) { HomePage(day.copy(question = com.jarvis.app.brain.Questions.Question("learn.band.classday|LATE", "Late nights at home on class days: what is that time usually?", "So offers keep out of it.", com.jarvis.app.brain.Questions.Kind.ONE, listOf("Gaming", "Studying", "Resting"))), emptyList(), forNow, actions, onAnswer = {}, onJarvis = {}, onOpenSettings = {}) } }

    @Test
    fun `body`() = render("redesign-body") { Chrome(0) { HomeContent(day, emptyList(), HomeActions(), translucent = true, page = JarvisPage.BODY) } }

    private fun at(h: Int, m: Int = 0) = java.time.ZonedDateTime.now().withHour(h).withMinute(m).withSecond(0).withNano(0)

    private val schedule =
        listOf(
            com.jarvis.app.ui.Row("c1", "10:00", "COSC 428", "SRP B01C · until 13:00", "", true, at(10), live = true, classId = "class:COSC 428:x", end = at(13)),
            com.jarvis.app.ui.Row("c2", "13:00", "COSC 435", "BSL303 · until 16:00", "leave by 12:45", true, at(13), classId = "class:COSC 435:x", end = at(16)),
            com.jarvis.app.ui.Row("c3", "16:00", "COSC 464", "SRP B01A · until 19:00", "", true, at(16), classId = "class:COSC 464:x", end = at(19)),
            com.jarvis.app.ui.Row("e1", "19:00", "Fellowship", "BSR 302 · until 21:00", "", true, at(19), end = at(21)),
            com.jarvis.app.ui.Row("w1", "19:00", "Rotaract", "every Wed · until 21:00", "", true, at(19), routine = true, end = at(21)),
            com.jarvis.app.ui.Row("s1", "21:15", "Supper", "", "", true, at(21, 15), routine = true, end = at(21, 45)),
            com.jarvis.app.ui.Row("t1", "", "Prep for the GDG sessions", "from Isaac Kahura · GDG Core Team", "", false, null, taskId = "t1"),
            com.jarvis.app.ui.Row("t2", "", "Answer the setup-file question", "from @da.realvon", "", false, null, taskId = "t2"),
        )

    private val week =
        day.copy(
            kicker = "WED 14 OCT · HILLSIDE · STUDYING",
            today = schedule,
            coursework = listOf(com.jarvis.app.ui.Row("cw1", "", "COSC 434 CAT", "", "", false, null, taskId = "cw1", coursework = true)),
            money =
                com.jarvis.app.sensors.MoneySummary(
                    com.jarvis.app.sensors.Position(119.0, null, 0.0, null),
                    com.jarvis.app.sensors.Pace(0.0, 200.0, 0.5),
                    com.jarvis.app.sensors.Pace(1710.0, 1500.0, 0.6),
                    emptyList(), emptyMap(), 30,
                    com.jarvis.app.sensors.Runway(515.0, 119.0, 14),
                ),
            weekClasses =
                listOf(
                    com.jarvis.app.ui.WeekClassDay("TODAY · WED 14", true, listOf(com.jarvis.app.ui.WeekClass("10:00", "COSC 428", "SRP B01C", 0, 0), com.jarvis.app.ui.WeekClass("13:00", "COSC 435", "BSL303", 3, 3), com.jarvis.app.ui.WeekClass("16:00", "COSC 464", "SRP B01A", 2, 2))),
                    com.jarvis.app.ui.WeekClassDay("THU 15", false, emptyList(), "No classes"),
                    com.jarvis.app.ui.WeekClassDay("FRI 16", false, listOf(com.jarvis.app.ui.WeekClass("07:00", "COSC 451", "BSL303", 0, 1))),
                    com.jarvis.app.ui.WeekClassDay("SAT 17", false, emptyList(), "No classes"),
                ),
        )

    @Test
    fun `today`() = render("redesign-today") { Chrome(2) { HomeContent(week, emptyList(), HomeActions(), translucent = true, page = JarvisPage.TODAY) } }

    @Test
    fun `week`() = render("redesign-week") { Chrome(3) { HomeContent(week, emptyList(), HomeActions(), translucent = true, page = JarvisPage.WEEK) } }
}
