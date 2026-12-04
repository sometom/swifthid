package com.example.ui

import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes

object ThemeColors {
    fun resolveColor(context: Context, @AttrRes attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) context.getColor(tv.resourceId) else tv.data
        } else {
            fallback
        }
    }
}
