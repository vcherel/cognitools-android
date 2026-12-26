package com.example.myapp

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.Magnifier
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/** The text selection magnifier needs a real surface and crashes off a phone. */
@Implements(Magnifier::class)
class NoMagnifier {
    @Implementation
    fun show(sourceX: Float, sourceY: Float) = Unit

    @Implementation
    fun show(sourceX: Float, sourceY: Float, x: Float, y: Float) = Unit

    @Implementation
    fun update() = Unit

    @Implementation
    fun dismiss() = Unit
}

/**
 * Draws and touches composables on the laptop, at the phone's screen size. The plain Application keeps
 * MyApplication's alarms, database and network out, so a screen reaching for a repository cannot be shown.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h825dp-xhdpi", shadows = [NoMagnifier::class])
abstract class ScreenHarness {
    private var controller: ActivityController<ComponentActivity>? = null
    private val screen: View get() = controller!!.get().window.decorView

    init {
        // Unpaused, a frame asks for the next one at the same instant and the test never ends.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After
    fun close() {
        val open = controller ?: return
        open.close()
        controller = null
        // Compose's dispatcher outlives the test: with a wake up still queued, it would wait for it for good
        // once Robolectric empties the queue, and nothing in the next test would run.
        pass(300)
    }

    fun show(dark: Boolean = true, content: @Composable () -> Unit) {
        close()
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller!!.get().setContent {
            CompositionLocalProvider(LocalIsDarkMode provides dark) {
                AppTheme(isDarkMode = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
                }
            }
        }
        pass(1200)
    }

    /** Runs the interface's fake clock, and the real one along with it: coroutine delays, a long press among them, follow that one. */
    fun pass(millis: Long) {
        repeat((millis / STEP_MS).toInt().coerceAtLeast(1)) {
            Thread.sleep(STEP_MS)
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
        }
    }

    /** Presses at [x], [y] (pixels) for [hold] ms, slides down by [drag] pixels, lifts. */
    fun press(x: Float, y: Float, hold: Long = STEP_MS, drag: Float = 0f) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, atY: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, atY, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            screen.dispatchTouchEvent(event)
            event.recycle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        send(MotionEvent.ACTION_DOWN, y)
        pass(hold)
        if (drag != 0f) for (step in 1..5) send(MotionEvent.ACTION_MOVE, y + drag * step / 5)
        send(MotionEvent.ACTION_UP, y + drag)
        pass(400)
    }

    /** Writes app/build/screens/[name].png, of the dialog or bottom sheet on top when [dialog]. */
    fun save(name: String, dialog: Boolean = false) {
        val view = if (dialog) ShadowDialog.getLatestDialog().window!!.decorView else screen
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val file = File("build/screens/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val STEP_MS = 50L
    }
}
