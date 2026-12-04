package com.example

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
