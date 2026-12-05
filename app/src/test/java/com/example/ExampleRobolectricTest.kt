package com.example

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("SwiftHID", appName)
    }

    @Test
    fun `main activity inflates 2-screen layout with 5 lower buttons and no disconnect button`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val flipper = activity.findViewById<ViewFlipper>(R.id.screenFlipper)
        assertNotNull(flipper)
        assertEquals(0, flipper.displayedChild)

        assertNotNull(activity.findViewById<Button>(R.id.btnDiscoverable))
        assertNotNull(activity.findViewById<Button>(R.id.btnBluetoothSettings))
        assertNotNull(activity.findViewById<TextView>(R.id.mouseConnectedHostTitle))
        assertNull(activity.findViewById<View>(com.example.R.id.mouseHeaderBar)?.findViewById<View>(
            activity.resources.getIdentifier("btnDisconnect", "id", activity.packageName)
        ))

        val trackpad = activity.findViewById<com.example.ui.TrackpadView>(R.id.trackpadView)
        assertNotNull(trackpad)
        assertFalse(trackpad.keepScreenOn)

        assertNotNull(activity.findViewById<Button>(R.id.btnScrollUp))
        assertNotNull(activity.findViewById<Button>(R.id.btnScrollDown))
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollLeft))
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollRight))
        assertNotNull(activity.findViewById<Button>(R.id.btnRightClick))
    }

    @Test
    fun `trackpad engages drag on long press and releases on up, without double tap drag`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackpad = com.example.ui.TrackpadView(context)
        trackpad.isInputActive = true

        val dragStates = mutableListOf<Boolean>()
        var tapCount = 0
        trackpad.onDragStateChanged = { dragStates.add(it) }
        trackpad.onPrimaryTap = { tapCount++ }

        val t0 = SystemClock.uptimeMillis()
        // Quick tap 1 -> tap 2 should click twice without engaging double-tap drag
        trackpad.onTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        trackpad.onTouchEvent(MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_UP, 100f, 100f, 0))
        trackpad.onTouchEvent(MotionEvent.obtain(t0 + 80, t0 + 80, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        assertTrue(dragStates.isEmpty())
        trackpad.onTouchEvent(MotionEvent.obtain(t0 + 80, t0 + 120, MotionEvent.ACTION_UP, 100f, 100f, 0))
        assertEquals(2, tapCount)
        assertTrue(dragStates.isEmpty())

        // Long press and hold engages drag, then releases on ACTION_UP
        val holdStart = t0 + 500
        trackpad.onTouchEvent(MotionEvent.obtain(holdStart, holdStart, MotionEvent.ACTION_DOWN, 150f, 150f, 0))
        val waitMs = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(300L, 400L) + 20L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(waitMs))
        assertEquals(listOf(true), dragStates)

        trackpad.onTouchEvent(MotionEvent.obtain(holdStart, holdStart + waitMs + 50, MotionEvent.ACTION_UP, 220f, 220f, 0))
        assertEquals(listOf(true, false), dragStates)
    }
}
