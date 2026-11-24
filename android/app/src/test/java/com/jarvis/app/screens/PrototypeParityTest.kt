package com.jarvis.app.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jarvis.app.ui.skye.Look
import com.jarvis.app.ui.skye.PageInsets
import com.jarvis.app.ui.skye.SkyeBody
import com.jarvis.app.ui.skye.SkyeFrame
import com.jarvis.app.ui.skye.SkyeHome
import com.jarvis.app.ui.skye.SkyeMoney
import com.jarvis.app.ui.skye.SkyeMoneySetup
import com.jarvis.app.ui.skye.SkyePrefs
import com.jarvis.app.ui.skye.SkyeTasks
import com.jarvis.app.ui.skye.SkyeTheme
import com.jarvis.app.ui.skye.SkyeWelcome
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3 A3: every literal item of the prototype (docs/design/prototype-v3/prototype_items.json, read straight from the
 * kit) must be on screen. Each board is drawn at 390 × 844 dp with [PrototypeFixture], light and dark; every visible
 * text and content description is collected and each literal item looked for, with whitespace normalised and curly
 * and straight quotes treated alike. The render is saved under the reference's own file name in
 * docs/design/screens/v3/app/. A board is held to it (fails on any missing item) once it is in [FINISHED]; until then
 * the test prints what is missing, so the count is honest and visible.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", application = android.app.Application::class)
class PrototypeParityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Boards whose every literal item must be found; a board joins when its rows are done. */
    private val FINISHED = setOf<String>()

    private val out = File(System.getProperty("skye.parity.dir") ?: "../../docs/design/screens/v3/app").apply { mkdirs() }

    private val items by lazy {
        val text = javaClass.classLoader!!.getResource("prototype_items.json")!!.readText()
        Json.parseToJsonElement(text).jsonObject["items"]!!.jsonArray.map { it.jsonObject }
    }

    private val insets = PageInsets(top = 42.dp, bottom = 58.dp, side = 40.dp)

    private fun norm(s: String) = s.replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'').replace(Regex("""\s+"""), " ").trim()

    private fun collect(node: SemanticsNode, into: MutableList<String>) {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { into += it.text }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { into += it }
        node.config.getOrNull(SemanticsProperties.EditableText)?.let { into += it.text }
        node.children.forEach { collect(it, into) }
    }

    private fun draw(view: View): Bitmap {
        if (view.width == 0 || view.height == 0) {
            val m = view.resources.displayMetrics
            view.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /** Draw [board] light and dark, save both, and return every text seen. */
    private fun scene(board: String, dark: Boolean = false, file: String? = null, taps: List<String> = emptyList(), content: @Composable () -> Unit): List<String> {
        val ctx = compose.activity
        SkyePrefs.load(ctx)
        SkyePrefs.setLook(ctx, if (dark) Look.DARK else Look.LIGHT)
        compose.setContent { SkyeTheme { SkyeFrame(); content() } }
        compose.waitForIdle()
        // Replay the reference's taps (reference/INDEX.md), by the words on the control.
        taps.forEach { label -> compose.onNodeWithText(label, substring = true, useUnmergedTree = true).performClick(); compose.waitForIdle() }
        val seen = mutableListOf<String>()
        collect(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode(), seen)
        val bmp = draw(compose.activity.window.decorView)
        File(out, (file ?: board + (if (dark) "Dark" else "")) + ".png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return seen
    }

    private fun check(board: String, seen: List<String>, variant: String = "") {
        val text = norm(seen.joinToString("\n"))
        val literal = items.filter { it["board"]?.jsonPrimitive?.contentOrNull == board && it["literal"]?.jsonPrimitive?.booleanOrNull == true }
        // An SVG path in mustShow is drawing data, not text a person can see: reported apart, never counted found.
        val (paths, words) = literal.partition { Regex("""^M[\d.]+[ ,]""").containsMatchIn(it["mustShow"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
        val missing = words.filter { !text.contains(norm(it["mustShow"]?.jsonPrimitive?.contentOrNull.orEmpty())) }.map { it["id"]!!.jsonPrimitive.content + " " + it["mustShow"]!!.jsonPrimitive.content }
        val report = "$board: ${words.size - missing.size}/${words.size} literal items on screen" + (if (paths.isNotEmpty()) " (${paths.size} icon paths not text)" else "") + "\n" + missing.joinToString("\n") { "  missing $it" }
        println(report)
        File(out.parentFile, "parity-$board$variant.txt").writeText(report + "\n")
        if (board in FINISHED) assertTrue(report, missing.isEmpty())
    }

    @Test fun main() = check("Main", scene("Main") { PrototypeFixture.home(insets) })

    /** Main__02: PICK ONE opens the two choices; Main__15: one kept, with Undo. */
    @Test fun mainPickOne() = check("Main", scene("Main", file = "Main__02", taps = listOf("PICK ONE")) { PrototypeFixture.home(insets) }, "__02")

    @Test fun mainKept() = check("Main", scene("Main", file = "Main__09", taps = listOf("PICK ONE", "Go to “They GRADUATED")) { PrototypeFixture.home(insets) }, "__09")

    @Test fun mainWhy() = check("Main", scene("Main", file = "Main__04", taps = listOf("Why am I seeing this?")) { PrototypeFixture.home(insets) }, "__04")

    /** Main__11: the money heads-up, CAP AT 210/DAY → "Daily cap on", with Undo. */
    @Test fun mainCap() = check("Main", scene("Main", file = "Main__11", taps = listOf("CAP AT")) { PrototypeFixture.homeMoney(insets) }, "__11")

    @Test fun mainDark() = check("Main", scene("Main", dark = true) { PrototypeFixture.home(insets) }, "Dark")

    @Test fun body() = check("Body", scene("Body") { SkyeBody(PrototypeFixture.state, insets, {}, { _, _ -> }, {}) })

    @Test fun bodyDark() = check("Body", scene("Body", dark = true) { SkyeBody(PrototypeFixture.state, insets, {}, { _, _ -> }, {}) }, "Dark")

    @Test fun tasks() = check("Tasks", scene("Tasks") { PrototypeFixture.tasks(insets) })

    @Test fun tasksDark() = check("Tasks", scene("Tasks", dark = true) { PrototypeFixture.tasks(insets) }, "Dark")

    @Test fun money() = check("Money", scene("Money") { SkyeMoney(PrototypeFixture.state, PrototypeFixture.money, true, PrototypeFixture.now, insets, {}, {}, { _, _ -> }, { _, _ -> }) })

    @Test fun moneyDark() = check("Money", scene("Money", dark = true) { SkyeMoney(PrototypeFixture.state, PrototypeFixture.money, true, PrototypeFixture.now, insets, {}, {}, { _, _ -> }, { _, _ -> }) }, "Dark")

    @Test fun moneySetup() = check("MoneySetup", scene("MoneySetup") { SkyeMoneySetup(insets) {} })

    @Test fun moneySetupDark() = check("MoneySetup", scene("MoneySetup", dark = true) { SkyeMoneySetup(insets) {} }, "Dark")

    @Test fun welcome() = check("Welcome", scene("Welcome") { SkyeWelcome(insets, {}, {}, {}, {}) })

    @Test fun welcomeDark() = check("Welcome", scene("Welcome", dark = true) { SkyeWelcome(insets, {}, {}, {}, {}) }, "Dark")

    private val Int.dp get() = androidx.compose.ui.unit.Dp(this.toFloat())
}
