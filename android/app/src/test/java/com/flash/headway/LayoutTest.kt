package com.flash.headway

import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import com.flash.headway.ui.theme.LocalHw
import com.flash.headway.ui.theme.HeadwayTheme
import com.flash.headway.ui.TripList
import com.flash.headway.ui.Read
import com.flash.headway.ui.NfcState
import com.flash.headway.ui.BalanceCard
import com.flash.headway.app.NcmcReader
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.activity.compose.setContent
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.flash.headway.app.ActiveTrip
import com.flash.headway.app.Coach
import com.flash.headway.app.Prefs
import com.flash.headway.app.PrefsStore
import com.flash.headway.app.Reminder
import com.flash.headway.app.SavedRoute
import com.flash.headway.app.ThemeMode
import com.flash.headway.engine.IST
import com.flash.headway.engine.MINUTE
import com.flash.headway.engine.Schedule
import com.flash.headway.engine.lineDirKey
import java.io.File
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Runs the real app at phone sizes and opens its screens and sheets, failing when a text is
 * broken mid-word or cut off. Each step is saved as a picture in app/build/screens.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LayoutTest(private val size: String, private val fontScale: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1}")
        fun sizes() = listOf(
            arrayOf<Any>("w411dp-h914dp", 1f),
            arrayOf<Any>("w360dp-h740dp", 1.15f),
        )
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val problems = LinkedHashSet<String>()
    private var scenario: ActivityScenario<MainActivity>? = null

    private val trip = SavedRoute("poonamallee-bypass", "airport")
    private val direct = SavedRoute("guindy", "airport")
    private val long = SavedRoute("wimco-nagar-depot", "theagaraya-college")
    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 22, h, m).atZone(IST).toInstant().toEpochMilli()

    private fun start(now: Long, prefs: Prefs) {
        RuntimeEnvironment.setQualifiers("$size-night-420dpi")
        RuntimeEnvironment.setFontScale(fontScale)
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
        runBlocking {
            PrefsStore(app).update { prefs.copy(theme = if (prefs.theme == ThemeMode.LIGHT) ThemeMode.LIGHT else ThemeMode.DARK, mockAt = 1, mockOffset = now - System.currentTimeMillis()) }
        }
        rule.mainClock.autoAdvance = false
        scenario = ActivityScenario.launch(MainActivity::class.java)
        settle(40)
    }

    private fun settle(steps: Int = 14) = repeat(steps) {
        rule.mainClock.advanceTimeBy(100)
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(8)
    }

    private fun texts(n: SemanticsNode, out: MutableList<Pair<SemanticsNode, TextLayoutResult>>) {
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get ->
            val r = ArrayList<TextLayoutResult>()
            if (get(r)) r.forEach { out += n to it }
        }
        n.children.forEach { texts(it, out) }
    }

    /** Saves the screen as a picture and notes any broken text. */
    private fun shot(name: String) {
        scenario!!.onActivity { a ->
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            val f = File("build/screens/$size-$fontScale/$name.png").apply { parentFile!!.mkdirs() }
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val all = ArrayList<Pair<SemanticsNode, TextLayoutResult>>()
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { texts(it, all) }
        for ((_, r) in all) {
            val t = r.layoutInput.text.text
            for (i in 0 until r.lineCount - 1) {
                val e = r.getLineEnd(i)
                if (e in 1 until t.length && t[e - 1].isLetterOrDigit() && t[e].isLetterOrDigit()) problems += "$name: broken mid-word: \"$t\""
            }
            if ((0 until r.lineCount).any { r.isLineEllipsized(it) || r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 2 }) problems += "$name: cut off: \"$t\""
        }
    }

    private fun node(label: String): SemanticsNodeInteraction {
        val m = hasContentDescription(label) or hasText(label)
        return rule.onAllNodes(m)[0]
    }

    private fun tap(label: String) {
        node(label).performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun scroll(px: Float) {
        rule.onAllNodes(hasScrollAction()).let { it[it.fetchSemanticsNodes().lastIndex] }
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, px) }
        settle()
    }

    private fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun done() {
        scenario?.close()
        assertTrue(problems.joinToString("\n", "Broken text:\n"), problems.isEmpty())
    }

    private val coaches = mapOf(trip.id to Coach.FRONT, direct.id to Coach.MIDDLE)

    private fun following(first: Long): ActiveTrip {
        val j = Schedule().plan(trip.from, trip.to, first)!!
        return ActiveTrip(trip.id, j.legs.first().trip.lineDirKey, j.dep)
    }

    @Test
    fun routes() {
        start(at(9, 17), Prefs(routes = listOf(trip, direct, long), coaches = coaches, lineDelays = mapOf("YELLOW:REV" to -5, "YELLOW:FWD" to -5)))
        shot("routes")
        scroll(900f); shot("routes-2")
        scroll(1500f); shot("routes-3")
        scroll(-4000f)
        tap("Show trip details"); shot("details")
        scroll(500f); shot("details-2")
        tap("Already on board?"); shot("on-board")
        tap("Start from another station"); shot("join")
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("aland")
        settle(); shot("join-search")
        assertEquals("Alandur listed once", 1, rule.onAllNodes(hasText("Arignar Anna Alandur") and hasClickAction()).fetchSemanticsNodes().size)
        done()
    }

    @Test
    fun countdown() {
        val dep = Schedule().journeys(direct.from, direct.to, at(9, 17), 1).first().dep
        start(at(9, 17), Prefs(routes = listOf(direct, trip), coaches = coaches, reminder = Reminder(direct.id, dep)))
        shot("countdown")
        done()
    }

    @Test
    fun menu() {
        start(at(9, 17), Prefs(routes = listOf(trip, direct), coaches = coaches))
        tap("Route options"); shot("menu")
        scroll(1500f); shot("menu-2")
        tap("Plan a trip"); shot("when")
        tap("Arrive by"); shot("when-arrive")
        done()
    }

    @Test
    fun tripStages() {
        val t = following(at(8, 45))
        val j = Schedule().plan(trip.from, trip.to, at(8, 45))!!
        start(j.dep - 4 * MINUTE, Prefs(routes = listOf(trip), coaches = coaches, trip = t))
        shot("trip-board")
        tap("Other trains"); shot("trip-other")
        done()
    }

    @Test
    fun tripRiding() {
        val j = Schedule().plan(trip.from, trip.to, at(8, 45))!!
        start(j.legs.first().arr - 3 * MINUTE, Prefs(routes = listOf(trip), coaches = coaches, trip = following(at(8, 45))))
        shot("trip-riding")
        scroll(420f); shot("trip-riding-2")
        scroll(500f); shot("trip-riding-3")
        tap("Other trains"); shot("trip-riding-other")
        done()
    }

    @Test
    fun tripChangeAndLast() {
        val j = Schedule().plan(trip.from, trip.to, at(8, 45))!!
        start(j.legs.last().dep + 2 * MINUTE, Prefs(routes = listOf(trip), coaches = coaches, trip = following(at(8, 45))))
        shot("trip-last")
        done()
    }

    @Test
    fun lateNight() {
        start(at(22, 25), Prefs(routes = listOf(trip, direct, long)))
        shot("late")
        scroll(900f); shot("late-2")
        done()
    }

    @Test
    fun closed() {
        start(at(23, 50), Prefs(routes = listOf(trip, direct)))
        shot("closed")
        done()
    }

    @Test
    fun tabs() {
        start(at(9, 17), Prefs(routes = listOf(trip, direct), lineDelays = mapOf("BLUE:FWD" to 3, "GREEN:REV" to -4)))
        tap("Lines"); shot("lines")
        scroll(1300f); shot("lines-2")
        scroll(3000f); shot("lines-3")
        scroll(-9000f)
        tap("Timetable"); shot("lines-timetable")
        tap("Delay, 3 min late. Edit"); shot("line-delay")
        back()
        tap("Map"); settle(); shot("map")
        tap("Metro card"); shot("card")
        scroll(1500f); shot("card-2")
        tap("Settings"); shot("settings")
        scroll(1500f); shot("settings-2")
        tap("Developer"); scroll(3000f); shot("settings-3")
        done()
    }

    @Test
    fun picker() {
        start(at(9, 17), Prefs())
        shot("empty")
        tap("Add route"); shot("picker")
        tap("Tollgate"); shot("picker-to")
        scroll(3000f); shot("picker-to-2")
        done()
    }

    /** The Metro card after a read; needs NFC on a phone, so its parts are shown on their own. */
    @Test
    fun cardRead() {
        start(at(9, 17), Prefs())
        fun t(h: Int, station: String?, kind: NcmcReader.Kind, fare: Long, bus: Int? = null) =
            NcmcReader.Trip(System.currentTimeMillis() - h * 60 * MINUTE, station, kind, fare, 123_400, station != null, bus)
        val trips = listOf(
            t(1, null, NcmcReader.Kind.OTHER, 4000, 0x0252),
            t(3, "poonamallee-bypass", NcmcReader.Kind.EXIT, 4000),
            t(4, "theagaraya-college", NcmcReader.Kind.ENTRY, 0),
            t(30, null, NcmcReader.Kind.OTHER, 1900, 0x7777),
        )
        scenario!!.onActivity { a ->
            a.setContent {
                HeadwayTheme(true) {
                    Column(Modifier.background(LocalHw.current.bg).padding(horizontal = 16.dp, vertical = 48.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        BalanceCard(Read.Done(123_450, System.currentTimeMillis(), trips, listOf("x")), true, false, NfcState.ON) {}
                        TripList(trips)
                        BalanceCard(Read.Failed("Hold the card still until it's read.", listOf("x")), true, false, NfcState.OFF) {}
                    }
                }
            }
        }
        settle(30)
        shot("card-read")
        done()
    }

    @Test
    fun light() {
        start(at(22, 25), Prefs(routes = listOf(direct, trip), theme = ThemeMode.LIGHT, lineDelays = mapOf("BLUE:FWD" to 3)))
        shot("light")
        tap("Route options"); shot("light-menu")
        back()
        tap("Lines"); shot("light-lines")
        tap("Map"); shot("light-map")
        done()
    }

    @Test
    fun station() {
        start(at(9, 17), Prefs(routes = listOf(direct)))
        tap("Map")
        // The map opens centred; try taps down the middle until a station's sheet opens.
        for (y in 45..80 step 2) for (x in 40..80 step 4) {
            if (rule.onAllNodes(hasText("Next trains", substring = true) or hasText("Route from here")).fetchSemanticsNodes().isNotEmpty()) break
            rule.onAllNodes(isRoot())[0].performTouchInput { click(percentOffset(x / 100f, y / 100f)) }
            settle(3)
        }
        settle(); shot("station")
        done()
    }
}
