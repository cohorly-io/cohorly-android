package com.cohorly.android.replay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.cohorly.android.replay.internal.drawInto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A canvas left attached to a bitmap keeps its pixels in the native heap
 * after `recycle()` until the garbage collector runs (VEL-2242): every canvas
 * the recorder draws with lets go of its bitmap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// Real canvases: the detached canvas reports no size.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawIntoTest {
    @Test
    fun `the canvas draws into the bitmap and lets go of it when the block returns`() {
        val bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
        var used: Canvas? = null

        val result = bitmap.drawInto { canvas ->
            used = canvas
            assertEquals(4, canvas.width)
            canvas.drawColor(Color.RED)
            "drawn"
        }

        assertEquals("drawn", result)
        assertEquals(Color.RED, bitmap.getPixel(2, 1))
        assertEquals(0, used!!.width)
        assertEquals(0, used!!.height)
    }

    @Test
    fun `the canvas lets go of the bitmap when the block throws`() {
        val bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
        var used: Canvas? = null

        try {
            bitmap.drawInto { canvas ->
                used = canvas
                throw IllegalStateException("draw failed")
            }
            fail("the block's exception must reach the caller")
        } catch (e: IllegalStateException) {
            assertEquals("draw failed", e.message)
        }

        assertEquals(0, used!!.width)
    }

    @Test
    fun `no recorder source builds a canvas over a bitmap outside drawInto`() {
        val sources = File("src/main/kotlin/com/cohorly/android/replay")
        assertTrue("run from the cohorly-replay module: ${sources.absolutePath}", sources.isDirectory)
        val constructor = Regex("""\bCanvas\(""")
        val canvases = sources.walk()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines()
                    .filter { line ->
                        val code = line.substringBefore("//").trimStart()
                        !code.startsWith("*") && constructor.containsMatchIn(code)
                    }
                    .map { line -> "${file.name}: ${line.trim()}" }
            }
            .toList()
        // The one canvas the recorder builds is drawInto's own.
        assertEquals(
            "draw through Bitmap.drawInto instead",
            listOf("ScreenshotScaling.kt: val canvas = Canvas(this)"),
            canvases,
        )
    }
}
