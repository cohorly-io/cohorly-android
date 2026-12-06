package com.cohorly.android.replay

import android.app.Activity
import android.content.Context
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The keyboard read from window insets, and the events a change of it becomes (VEL-2174). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** A window root whose insets and visibility the test sets. */
    private class InsetsRoot(context: Context, var insets: WindowInsets?, var windowShown: Int = View.VISIBLE) :
        View(context) {
        override fun getRootWindowInsets(): WindowInsets? = insets

        override fun getWindowVisibility(): Int = windowShown
    }

    private fun ime(bottomPx: Int, visible: Boolean = true): WindowInsets = WindowInsets.Builder()
        .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, bottomPx))
        .setVisible(WindowInsets.Type.ime(), visible)
        .build()

    private fun noIme(): WindowInsets = WindowInsets.Builder()
        .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 48))
        .build()

    @Test
    fun `the top window showing the IME gives the height in dp at the wireframe's density`() {
        val bottom = InsetsRoot(context, ime(1_000))
        val top = InsetsRoot(context, ime(600))

        assertEquals(KeyboardState(open = true, height = 300), KeyboardReader.read(listOf(bottom, top), density = 2f))
        // 601 px at 2 px/dp: truncated like every wireframe size.
        top.insets = ime(601)
        assertEquals(300, KeyboardReader.read(listOf(top), density = 2f).height)
    }

    @Test
    fun `windows without a visible IME, hidden windows and failing ones read as closed`() {
        val hiddenIme = InsetsRoot(context, ime(600, visible = false))
        val noInsets = InsetsRoot(context, null)
        val navOnly = InsetsRoot(context, noIme())
        val invisibleWindow = InsetsRoot(context, ime(600), windowShown = View.GONE)

        assertEquals(
            KeyboardState.CLOSED,
            KeyboardReader.read(listOf(invisibleWindow, hiddenIme, noInsets, navOnly), density = 1f),
        )
        // A window under the top one still counts when the top one has no keyboard.
        assertEquals(
            KeyboardState(open = true, height = 600),
            KeyboardReader.read(listOf(InsetsRoot(context, ime(600)), navOnly), density = 1f),
        )

        val failing = object : View(context) {
            override fun getWindowVisibility(): Int = View.VISIBLE

            override fun getRootWindowInsets(): WindowInsets = throw IllegalStateException("detached")
        }
        assertEquals(KeyboardState.CLOSED, KeyboardReader.read(listOf(failing), density = 1f))
        // A failing window on top never hides the keyboard of the window under it.
        assertEquals(
            KeyboardState(open = true, height = 600),
            KeyboardReader.read(listOf(InsetsRoot(context, ime(600)), failing), density = 1f),
        )
    }

    @Test
    fun `a visible keyboard that takes no bottom inset reads as closed`() {
        // A floating keyboard, or the first frame of the opening animation.
        assertEquals(KeyboardState.CLOSED, KeyboardReader.read(listOf(InsetsRoot(context, ime(0))), density = 1f))
    }

    @Test
    fun `a keyboard under 1 dp reads as closed, never open with height 0`() {
        // 2 px at 2.625 px/dp truncates to 0 dp.
        assertEquals(
            KeyboardState.CLOSED,
            KeyboardReader.read(listOf(InsetsRoot(context, ime(2))), density = 2.625f),
        )
        // The window under it still counts.
        assertEquals(
            KeyboardState(open = true, height = 300),
            KeyboardReader.read(listOf(InsetsRoot(context, ime(600)), InsetsRoot(context, ime(1))), density = 2f),
        )
        // Exactly 1 dp is open.
        assertEquals(
            KeyboardState(open = true, height = 1),
            KeyboardReader.read(listOf(InsetsRoot(context, ime(2))), density = 2f),
        )
    }

    @Test
    fun `a real Activity window with no keyboard reads as closed`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        idleMain()

        assertEquals(KeyboardState.CLOSED, KeyboardReader.read(listOf(activity.window.decorView), density = 1f))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `before API 30 the keyboard opens when the system window insets add to the stable ones at the bottom`() {
        val open = WindowInsets.Builder()
            .setSystemWindowInsets(Insets.of(0, 24, 0, 700))
            .setStableInsets(Insets.of(0, 24, 0, 100))
            .build()
        val closed = WindowInsets.Builder()
            .setSystemWindowInsets(Insets.of(0, 24, 0, 100))
            .setStableInsets(Insets.of(0, 24, 0, 100))
            .build()

        // The whole bottom inset, from the bottom of the screen like the IME inset on API 30+.
        assertEquals(700, KeyboardReader.imeHeightPxLegacy(open))
        assertNull(KeyboardReader.imeHeightPxLegacy(closed))
    }

    // MARK: tracker

    private fun payloads(events: List<JSONObject>) = events.map {
        assertEquals(5, it.getInt("type"))
        assertEquals("keyboard", it.getJSONObject("data").getString("tag"))
        it.getJSONObject("data").getJSONObject("payload")
    }

    @Test
    fun `the tracker sends only changes, and a height change as close then open`() {
        val tracker = KeyboardTracker()
        val open300 = KeyboardState(open = true, height = 300)

        assertTrue(tracker.events(KeyboardState.CLOSED, 1, afterFull = true).isEmpty())
        assertEquals(
            listOf(true),
            payloads(tracker.events(open300, 2, afterFull = false)).map {
                it.getBoolean("open")
            },
        )
        assertTrue(tracker.events(open300, 3, afterFull = false).isEmpty())

        val resized = tracker.events(KeyboardState(open = true, height = 280), 4, afterFull = false)
        assertEquals(listOf(false, true), payloads(resized).map { it.getBoolean("open") })
        assertEquals(listOf(4L, 4L), resized.map { it.getLong("timestamp") })
        assertEquals(280, payloads(resized)[1].getInt("height"))

        assertEquals(
            listOf(false),
            payloads(tracker.events(KeyboardState.CLOSED, 5, afterFull = false)).map { it.getBoolean("open") },
        )
        // A closed state with a stale height is still closed.
        assertTrue(tracker.events(KeyboardState(open = false, height = 120), 6, afterFull = false).isEmpty())
    }

    @Test
    fun `after a full snapshot an open keyboard is sent again, and reset forgets what was sent`() {
        val tracker = KeyboardTracker()
        val open = KeyboardState(open = true, height = 300)
        tracker.events(open, 1, afterFull = false)

        assertEquals(listOf(true), payloads(tracker.events(open, 2, afterFull = true)).map { it.getBoolean("open") })
        // Closed after a full snapshot: the player already shows none.
        assertTrue(tracker.events(KeyboardState.CLOSED, 3, afterFull = true).isEmpty())

        tracker.events(open, 4, afterFull = false)
        tracker.reset()
        assertEquals(listOf(true), payloads(tracker.events(open, 5, afterFull = false)).map { it.getBoolean("open") })
    }
}
