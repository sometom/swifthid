package com.example

import android.app.Application
import com.google.android.material.color.DynamicColors

class SwiftHidApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
