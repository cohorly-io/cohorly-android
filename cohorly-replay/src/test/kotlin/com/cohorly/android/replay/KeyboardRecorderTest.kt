package com.cohorly.android.replay

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** The `keyboard` custom events of the wireframe recorder (VEL-2174). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardRecorderTest {
    private val app = RuntimeEnvironment.getApplication()
    private val worker = TestExecutor()
    private val session = FakeSession()
    private val roots = FakeRootViews()
    private var now = 1_700_000_000_000L
    private lateinit var controller: ActivityController<Activity>
    private lateinit var activity: Activity
    private lateinit var content: LinearLayout
    private var recorder: ReplayRecorder? = null

    /** What the injected reader answers; the arguments of its last call. */
    private var keyboard = KeyboardState.CLOSED
    private var readRoots: List<View>? = null
    private var readDensity = 0f

    private fun startActivity() {
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        activity = controller.get()
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(content)
        idleMain()
        roots.add(activity.root)
    }

    private fun <T : View> add(view: T): T {
        content.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 80))
        idleMain()
        return view
    }

    private fun install(
        reader: (List<View>, Float) -> KeyboardState = { views, density ->
            readRoots = views
            readDensity = density
            keyboard
        },
    ) {
        recorder = ReplayRecorder(
            application = app,
            session = session,
            maskAllImages = true,
            worker = worker,
            clock = { now },
            uptimeMillis = { 0L },
            rootViewSource = roots,
            throttleDelayMs = 0,
            keyboardReader = reader,
        ).also { it.install() }
        idleMain()
    }

    private fun capture() {
        now += 1_000
        recorder!!.capture()
        idleMain()
    }

    private fun shipChunk() = worker.advance(10_000)

    private fun types(events: List<JSONObject>) = events.map { it.getInt("type") }

    /** The `keyboard` payloads of [events], in order. */
    private fun keyboardPayloads(events: List<JSONObject>): List<JSONObject> = events.filter {
        it.getInt("type") == 5 && it.getJSONObject("data").optString("tag") == "keyboard"
    }.map { it.getJSONObject("data").getJSONObject("payload") }

    private fun JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()

    @After
    fun tearDown() {
        recorder?.uninstall()
        idleMain()
    }

    @Test
    fun `the reader gets the captured windows and the wireframe's density, and a failing one reads closed`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        install()

        assertEquals(listOf<View>(activity.root), readRoots)
        assertEquals(app.resources.displayMetrics.density, readDensity)

        recorder!!.uninstall()
        recorder = null
        session.enqueued.clear()
        install { _, _ -> throw IllegalStateException("insets") }
        capture()
        shipChunk()

        // The capture still went out, with no keyboard.
        assertEquals(listOf(4, 2), types(session.events()))
    }

    @Test
    fun `opening the keyboard sends open with its height, closing sends open false alone`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        install()

        keyboard = KeyboardState(open = true, height = 300)
        capture()
        val openedAt = now
        keyboard = KeyboardState.CLOSED
        capture()
        val closedAt = now
        shipChunk()

        val events = session.events().filter { it.getInt("type") == 5 }
        assertEquals(2, events.size)
        val (opened, closed) = events
        assertEquals("keyboard", opened.getJSONObject("data").getString("tag"))
        assertEquals(openedAt, opened.getLong("timestamp"))
        val openPayload = opened.getJSONObject("data").getJSONObject("payload")
        assertEquals(setOf("open", "height"), openPayload.keyNames())
        assertEquals(true, openPayload.getBoolean("open"))
        assertEquals(300, openPayload.getInt("height"))
        assertEquals("keyboard", closed.getJSONObject("data").getString("tag"))
        assertEquals(closedAt, closed.getLong("timestamp"))
        val closePayload = closed.getJSONObject("data").getJSONObject("payload")
        assertEquals(setOf("open"), closePayload.keyNames())
        assertEquals(false, closePayload.getBoolean("open"))
    }

    @Test
    fun `a closed keyboard at the start and an unchanged one send nothing`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        install()
        capture()
        shipChunk()
        assertEquals(listOf(4, 2), types(session.events()))

        keyboard = KeyboardState(open = true, height = 300)
        capture()
        capture()
        capture()
        shipChunk()

        assertEquals(listOf(4, 2, 5), types(session.events()))
    }

    @Test
    fun `a new height while open is a close then an open, at the same timestamp`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        install()
        keyboard = KeyboardState(open = true, height = 300)
        capture()

        keyboard = KeyboardState(open = true, height = 340)
        capture()
        shipChunk()

        val events = session.events()
        assertEquals(listOf(4, 2, 5, 5, 5), types(events))
        val payloads = keyboardPayloads(events)
        assertEquals(listOf(true, false, true), payloads.map { it.getBoolean("open") })
        assertEquals(340, payloads[2].getInt("height"))
        assertEquals(events[3].getLong("timestamp"), events[4].getLong("timestamp"))
    }

    @Test
    fun `the keyboard follows the snapshot events of the same capture`() {
        startActivity()
        val label = add(TextView(activity).apply { text = "Total 10" })
        install()

        // One capture sees both the new text and the open keyboard.
        label.text = "Total 20"
        keyboard = KeyboardState(open = true, height = 300)
        idleMain()
        capture()
        shipChunk()

        val events = session.events()
        assertEquals(listOf(4, 2, 3, 5), types(events))
        assertEquals(events[2].getLong("timestamp"), events[3].getLong("timestamp"))
    }

    @Test
    fun `an open keyboard is sent again after every full snapshot, a closed one never`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        keyboard = KeyboardState(open = true, height = 300)
        // The session's first full snapshot, then a checkout's, then the new session's: each followed by the keyboard.
        install()
        recorder!!.checkout()
        idleMain()
        idleMain()
        session.rotate("session-2")
        idleMain()
        shipChunk()

        val bySession = session.enqueued.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.flatten() }
        assertEquals(listOf(4, 2, 5, 4, 2, 5), types(bySession.getValue("session-1")))
        assertEquals(listOf(4, 2, 5), types(bySession.getValue("session-2")))
        assertEquals(listOf(300, 300, 300), keyboardPayloads(session.events()).map { it.getInt("height") })

        keyboard = KeyboardState.CLOSED
        recorder!!.checkout()
        idleMain()
        idleMain()
        shipChunk()

        // A full snapshot already clears the player's keyboard: no close after it.
        assertEquals(listOf(4, 2), types(session.enqueued.last().second))
    }

    @Test
    fun `the return from background sends the open keyboard after its full snapshot, the background nothing`() {
        install()
        startActivity()
        idleMain()
        add(TextView(activity).apply { text = "Hello" })
        keyboard = KeyboardState(open = true, height = 300)
        capture()
        controller.pause().stop()
        idleMain()
        val beforeBackground = session.events().size

        capture()
        worker.advance(60_000)
        assertEquals(beforeBackground, session.events().size)

        controller.restart().resume()
        idleMain()
        capture()
        shipChunk()
        val back = session.enqueued.last().second
        assertEquals(listOf(4, 2, 5), types(back))
        assertEquals(listOf(true), keyboardPayloads(back).map { it.getBoolean("open") })
    }

    @Test
    fun `opt-out forgets the keyboard sent, the next recording sends it again from its full snapshot`() {
        startActivity()
        add(TextView(activity).apply { text = "Hello" })
        keyboard = KeyboardState(open = true, height = 300)
        install()
        shipChunk()

        session.rotate(null)
        idleMain()
        capture()
        session.rotate("session-2")
        idleMain()
        shipChunk()

        val (id, events) = session.enqueued.last()
        assertEquals("session-2", id)
        assertEquals(listOf(4, 2, 5), types(events))
    }

    /** Touches the center of [view]. */
    private fun touch(view: View, action: Int) {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val time = SystemClock.uptimeMillis()
        val x = location[0] + view.width / 2f
        val y = location[1] + view.height / 2f
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        activity.window.callback.dispatchTouchEvent(event)
        event.recycle()
        idleMain()
    }

    @Test
    fun `a touch that starts a new session with the keyboard open still follows its full snapshot`() {
        startActivity()
        val button = add(Button(activity).apply { text = "Pay" })
        keyboard = KeyboardState(open = true, height = 300)
        install()
        shipChunk()
        var rotated = false
        session.onActivity = {
            if (!rotated) {
                rotated = true
                session.rotate("session-2")
            }
        }

        touch(button, MotionEvent.ACTION_DOWN)
        shipChunk()

        val (id, events) = session.enqueued.last()
        assertEquals("session-2", id)
        assertEquals(listOf(4, 2, 5, 3), types(events))
        val buttonId = wireframes(events).single { it.optString("value") == "Pay" }.getInt("id")
        assertEquals(buttonId, touches(events).single().getInt("id"))
        assertTrue(keyboardPayloads(events).single().getBoolean("open"))
    }
}
