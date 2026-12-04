package com.example

import android.content.Context
import android.widget.Button
import android.widget.ViewFlipper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun `main activity inflates 2-screen layout with 5 lower buttons`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val flipper = activity.findViewById<ViewFlipper>(R.id.screenFlipper)
        assertNotNull(flipper)
        assertEquals(0, flipper.displayedChild)

        assertNotNull(activity.findViewById<Button>(R.id.btnDiscoverable))
        assertNotNull(activity.findViewById<Button>(R.id.btnBluetoothSettings))
        assertNotNull(activity.findViewById<com.example.ui.TrackpadView>(R.id.trackpadView))
        assertNotNull(activity.findViewById<Button>(R.id.btnScrollUp))
        assertNotNull(activity.findViewById<Button>(R.id.btnScrollDown))
        assertNotNull(activity.findViewById<Button>(R.id.btnScrollLeft))
        assertNotNull(activity.findViewById<Button>(R.id.btnScrollRight))
        assertNotNull(activity.findViewById<Button>(R.id.btnRightClick))
    }
}
