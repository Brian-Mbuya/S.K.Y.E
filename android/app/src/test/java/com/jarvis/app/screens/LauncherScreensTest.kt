package com.jarvis.app.screens

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.launcher.AppActions
import com.jarvis.app.launcher.AppDrawer
import com.jarvis.app.launcher.AppEntry
import com.jarvis.app.launcher.AppCatalog
import com.jarvis.app.launcher.DrawerPages
import com.jarvis.app.launcher.Guide
import com.jarvis.app.launcher.HomeBottom
import com.jarvis.app.launcher.HomeOptions
import com.jarvis.app.launcher.HomePage
import com.jarvis.app.launcher.TellLine
import com.jarvis.app.launcher.homeScrim
import com.jarvis.app.ui.Alert
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.NextUp
import com.jarvis.app.ui.Ring
import com.jarvis.app.ui.SystemItem
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import java.io.File
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The launcher, v8 (2026-09-25), drawn on the JVM — pictures, not checks, like
 * [ScreensTest]. The wallpaper is a stand-in gradient (a real one is drawn by
 * the phone behind the window); the apps are samples with made-up icons; the
 * states are samples in his shapes, not his data.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", application = android.app.Application::class)
class LauncherScreensTest {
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

    // --- sample apps: a coloured square and an initial each, as icons ------------------------

    private fun icon(color: Int, letter: String): androidx.compose.ui.graphics.ImageBitmap {
        val size = 144
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRoundRect(RectF(6f, 6f, size - 6f, size - 6f), 40f, 40f, fill)
        val text =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = 0xFFFFFFFF.toInt()
                textSize = 64f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
        canvas.drawText(letter, size / 2f, size / 2f + 22f, text)
        return bmp.asImageBitmap()
    }

    private fun app(label: String, pkg: String, color: Long, minutes: Long = 0) =
        AppEntry(label, pkg, ComponentName(pkg, "$pkg.Main"), android.os.Process.myUserHandle(), icon(color.toInt(), label.take(1)), minutes, 0L)

    private val apps by lazy {
        listOf(
            app("WhatsApp", "com.whatsapp", 0xFF25D366, 900),
            app("Chrome", "com.android.chrome", 0xFF4285F4, 260),
            app("Phone", "com.android.dialer", 0xFF2E7D32, 120),
            app("Messages", "com.google.android.apps.messaging", 0xFF1A73E8, 90),
            app("Camera", "com.transsion.camera", 0xFF455A64, 60),
            app("Classroom", "com.google.android.apps.classroom", 0xFF0F9D58, 140),
            app("Docs", "com.google.android.apps.docs.editors.docs", 0xFF4285F4, 110),
            app("Drive", "com.google.android.apps.docs", 0xFFF4B400, 70),
            app("Spotify", "com.spotify.music", 0xFF1DB954, 180),
            app("Notes", "com.transsion.notebook", 0xFFFFB300, 45),
            app("Gmail", "com.google.android.gm", 0xFFD93025, 80),
            app("YouTube", "com.google.android.youtube", 0xFFFF0000, 300),
            app("M-PESA", "com.safaricom.mpesa.lifestyle", 0xFF43A047, 40),
            app("Maps", "com.google.android.apps.maps", 0xFF34A853, 30),
            app("Telegram", "org.telegram.messenger", 0xFF2AABEE, 50),
            app("Instagram", "com.instagram.android", 0xFFC13584, 150),
            app("X", "com.twitter.android", 0xFF111111, 35),
            app("Calendar", "com.google.android.calendar", 0xFF1A73E8, 20),
            app("Clock", "com.transsion.deskclock", 0xFF37474F, 10),
            app("Calculator", "com.transsion.calculator", 0xFF546E7A, 5),
            app("Files", "com.transsion.filemanagerx", 0xFFFFA000),
            app("Gallery", "com.transsion.gallery", 0xFFE91E63, 25),
            app("Settings", "com.android.settings", 0xFF607D8B, 15),
            app("Play Store", "com.android.vending", 0xFF01875F),
            app("Photos", "com.google.android.apps.photos", 0xFFEA4335),
            app("Zoom", "us.zoom.videomeetings", 0xFF2D8CFF),
            app("Teams", "com.microsoft.teams", 0xFF6264A7),
            app("Outlook", "com.microsoft.office.outlook", 0xFF0078D4),
            app("Contacts", "com.android.contacts", 0xFF3949AB),
            app("oraimo health", "com.oraimo.health", 0xFF00BFA5, 12),
            app("Truecaller", "com.truecaller", 0xFF0087FF),
            app("Jarvis", "com.jarvis.app", 0xFFFF7A1A, 200),
            app("Carlcare", "com.transsion.carlcare", 0xFF1976D2),
            app("Canva", "com.canva.editor", 0xFF00C4CC),
            app("Meet", "com.google.android.apps.tachyon", 0xFF00897B),
            app("Keep", "com.google.android.keep", 0xFFFBBC04),
            app("Sheets", "com.google.android.apps.docs.editors.sheets", 0xFF0F9D58),
            app("Slides", "com.google.android.apps.docs.editors.slides", 0xFFF4B400),
            app("Bolt", "ee.mtakso.client", 0xFF34D186),
            app("Uber", "com.ubercab", 0xFF000000),
            app("Equity", "ke.co.equitybank.equitel", 0xFFA32A29),
            app("My Safaricom", "com.safaricom.mysafaricom", 0xFF4CAF50),
            app("TikTok", "com.zhiliaoapp.musically", 0xFF111111),
            app("LinkedIn", "com.linkedin.android", 0xFF0A66C2),
            app("Snapchat", "com.snapchat.android", 0xFFFFFC00),
            app("Duolingo", "com.duolingo", 0xFF58CC02),
            app("Netflix", "com.netflix.mediaclient", 0xFFE50914),
            app("Termux", "com.termux", 0xFF1E1E1E),
            app("Tecno Care", "com.transsion.phonemaster", 0xFF00A0E9),
        )
    }

    private fun byLabel(vararg labels: String) = labels.map { l -> apps.first { it.label == l } }

    private val badges = mapOf("com.whatsapp" to 3, "com.google.android.gm" to 12, "org.telegram.messenger" to 1)
    private val actions by lazy { AppActions(badge = { badges[it.packageName] ?: 0 }, pinned = { it.label in setOf("Phone", "Messages", "WhatsApp", "Camera", "Chrome") }) }
    private val dock by lazy { byLabel("Phone", "Messages", "WhatsApp", "Camera", "Chrome") }
    private val forNow by lazy { byLabel("Classroom", "Docs", "Drive", "Spotify", "Notes") }

    private val classSoon =
        HomeUiState(
            clock = "15:22",
            kicker = "TUE 06 OCT · HOSTEL · GETTING READY",
            battery = com.jarvis.app.sensors.BatteryReading(0, 60, false),
            watchHr = 71,
            nextUp =
                NextUp(
                    label = "GET READY",
                    title = "COSC 464",
                    whenText = "in 38 min",
                    meta = "SRP B01A · 16:00–18:00",
                    consequence = "Leave by 15:40 — 17 min to SRP B01A. You usually set off at 15:43.",
                    live = false,
                    kind = Commitment.Kind.CLASS,
                    actions = listOf(InterventionAction.GOING, InterventionAction.SKIP),
                ),
            ring = Ring(0.8f, "18", "MIN TO LEAVE"),
            alerts =
                listOf(
                    Alert("n1", "CHARGE_BEFORE_LEAVING", "Charge before you go — 60% won't last to 20:00", "", warn = false),
                    Alert("change:7", "CHANGE", "COSC 472 moves to Thu 10:00", "", warn = true, actions = listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE), intervention = true),
                ),
            status = ConnectionStatus(Reachability.ONLINE, staleForMillis = 0L, pendingWrites = 0),
        )

    private val quietEvening =
        HomeUiState(
            clock = "20:12",
            kicker = "TUE 06 OCT · HOSTEL · STUDYING",
            battery = com.jarvis.app.sensors.BatteryReading(0, 41, true),
            watchHr = 64,
            nextUp = NextUp("NOW", "Revision", "until 21:30", "COSC 472 · CAT Thu", "Seen in study apps since 20:02 — it counts. Then wind down at 21:30.", live = true, kind = Commitment.Kind.ROUTINE),
            ring = Ring(0.13f, "78", "MIN LEFT"),
            alerts = listOf(Alert("n2", "SLEEP", "Bed by 22:30 keeps 8 h before COSC 461", "", warn = false)),
            status = ConnectionStatus(Reachability.OFFLINE, staleForMillis = null, pendingWrites = 3),
        )

    private val calendarAsk = listOf(SystemItem("calendar", "Your calendars", "So your Google Calendar events count as commitments."))

    /** His wallpaper, as far as a picture here can stand in for it. */
    @Composable
    private fun Wallpaper(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF14233F), Color(0xFF3B2F63), Color(0xFF8A4A6B), Color(0xFFD9825B), Color(0xFF2A1B22))))) { content() }
    }

    @Composable
    private fun Home(state: HomeUiState, systems: List<SystemItem> = emptyList(), suggestions: List<AppEntry> = forNow) {
        Wallpaper {
            Column(Modifier.fillMaxSize().drawBehind { homeScrim(jarvis = 0f) }) {
                HomePage(state, systems, suggestions, actions, onAnswer = {}, onJarvis = {}, onOpenSettings = {}, modifier = Modifier.weight(1f).statusBarsPadding())
                HomeBottom(pages = 2, page = 1, dock = dock, actions = actions, onDrawer = {}, onSearch = {})
            }
        }
    }

    @Composable
    private fun Drawer(query: String = "", tell: TellLine? = null, order: DrawerPages.Order = DrawerPages.Order.BY_USE) {
        Wallpaper {
            AppDrawer(
                apps = AppCatalog.drawerApps(apps, emptySet(), order),
                hiddenApps = emptyList(),
                order = order,
                actions = actions,
                query = query,
                onQuery = {},
                tell = tell,
                saved = null,
                onTell = {},
                onOrder = {},
                onHomeOptions = {},
                focus = remember { FocusRequester() },
                onFocused = {},
                modifier = Modifier.fillMaxSize().background(JarvisColors.Background.copy(alpha = 0.94f)),
            )
        }
    }

    @Test
    fun `home, a class soon`() = render("launcher-home") { Home(classSoon, calendarAsk) }

    @Test
    fun `home, a quiet evening`() = render("launcher-home-quiet") { Home(quietEvening) }

    @Test
    fun `the drawer, by use`() = render("launcher-drawer") { Drawer() }

    @Test
    fun `the drawer, A to Z`() = render("launcher-drawer-az") { Drawer(order = DrawerPages.Order.A_TO_Z) }

    @Test
    fun `the drawer, searching`() = render("launcher-drawer-search") { Drawer(query = "ca") }

    @Test
    fun `the drawer, telling Jarvis`() {
        val line = "remind me to call mum at 5pm"
        val tell = TellLine.of(line, CaptureParser.parse(line, LocalDate.of(2026, 10, 6)), appsMatched = false)
        render("launcher-drawer-tell") { Drawer(query = line, tell = tell) }
    }

    @Test
    fun `hold the wallpaper`() =
        render("launcher-options") {
            Box(Modifier.fillMaxSize()) {
                Home(classSoon, calendarAsk)
                HomeOptions(DrawerPages.Order.BY_USE, {}, AppCatalog.SwipeDown.SHADE, {}, true, {}, onWallpaper = {}, onJarvisSettings = {}, onHomeApp = {}, onDismiss = {})
            }
        }

    @Test
    fun `the first time`() =
        render("launcher-guide") {
            Box(Modifier.fillMaxSize()) {
                Home(classSoon, calendarAsk)
                Guide(onDone = {})
            }
        }
}
