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
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("SwiftHID", appName)
    }

    @Test
    fun `main activity inflates 2-screen layout with arrow scroll buttons and no text on trackpad or right click`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val flipper = activity.findViewById<ViewFlipper>(R.id.screenFlipper)
        assertNotNull(flipper)
        assertEquals(0, flipper.displayedChild)

        assertNull(
            activity.findViewById<View>(
                activity.resources.getIdentifier("btnDiscoverable", "id", activity.packageName)
            )
        )
        assertNull(
            activity.findViewById<View>(
                activity.resources.getIdentifier("btnBluetoothSettings", "id", activity.packageName)
            )
        )
        assertNull(
            activity.findViewById<View>(
                activity.resources.getIdentifier("connectStatusCard", "id", activity.packageName)
            )
        )
        assertNotNull(activity.findViewById<View>(R.id.windowsTipCard))
        assertNotNull(activity.findViewById<View>(R.id.connectHostsScroll))

        val headerBar = activity.findViewById<android.view.ViewGroup>(R.id.mouseHeaderBar)
        assertNotNull(headerBar)
        assertEquals(2, headerBar.childCount)
        assertFalse(headerBar.isClickable)
        assertNotNull(activity.findViewById<TextView>(R.id.mouseConnectedHostTitle))

        val trackpadContainer = activity.findViewById<android.view.ViewGroup>(R.id.trackpadContainer)
        assertEquals(1, trackpadContainer.childCount)
        val trackpad = activity.findViewById<com.example.ui.TrackpadView>(R.id.trackpadView)
        assertNotNull(trackpad)
        assertFalse(trackpad.keepScreenOn)

        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollUp))
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollDown))
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollLeft))
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnScrollRight))
        val rightClick = activity.findViewById<Button>(R.id.btnRightClick)
        assertNotNull(rightClick)
        assertEquals("", rightClick.text.toString())
    }

    @Test
    fun `main activity exits when bluetooth is turned off`() {
        val app = ApplicationProvider.getApplicationContext<SwiftHidApplication>()
        shadowOf(app).grantPermissions(android.Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(app.packageManager).setSystemFeature(
            android.content.pm.PackageManager.FEATURE_BLUETOOTH,
            true
        )
        val btManager = app.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
        val adapter = btManager.adapter
        assertNotNull(adapter)
        shadowOf(adapter).setEnabled(false)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `trackpad engages drag on long press, clicks cleanly, and starts moving without initial jump`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackpad = com.example.ui.TrackpadView(context)
        trackpad.isInputActive = true

        val dragStates = mutableListOf<Boolean>()
        val moves = mutableListOf<Pair<Float, Float>>()
        var tapCount = 0
        trackpad.onDragStateChanged = { dragStates.add(it) }
        trackpad.onPrimaryTap = { tapCount++ }
        trackpad.onMove = { dx, dy -> moves.add(dx to dy) }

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

        // First move past slop establishes clean baseline without jumping, subsequent moves emit smoothly
        moves.clear()
        val swipeStart = t0 + 1500
        trackpad.onTouchEvent(MotionEvent.obtain(swipeStart, swipeStart, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        trackpad.onTouchEvent(MotionEvent.obtain(swipeStart, swipeStart + 12, MotionEvent.ACTION_MOVE, 140f, 100f, 0))
        assertTrue(moves.isEmpty())
        trackpad.onTouchEvent(MotionEvent.obtain(swipeStart, swipeStart + 24, MotionEvent.ACTION_MOVE, 150f, 100f, 0))
        assertEquals(1, moves.size)
        assertTrue(moves[0].first > 0f && moves[0].first < 25f)
    }
}
