package com.example

import android.content.Context
import android.widget.Button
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
    fun `main activity inflates native views layout`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(activity.findViewById<Button>(R.id.btnConnectToggle))
        assertNotNull(activity.findViewById<Button>(R.id.btnLeftClick))
        assertNotNull(activity.findViewById<Button>(R.id.btnRightClick))
        assertNotNull(activity.findViewById<com.example.ui.TrackpadView>(R.id.trackpadView))
    }
}
