package com.admute.tv.ui.widget

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat

/** Small 8dp status dot (green = active, amber = setup needed / paused, zinc-500 = off). */
class StatusDot(context: Context) : View(context) {

    private val shape = GradientDrawable().apply { shape = GradientDrawable.OVAL }

    init {
        background = shape
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setColorRes(@ColorRes color: Int) {
        shape.setColor(ContextCompat.getColor(context, color))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (SIZE_DP * resources.displayMetrics.density).toInt()
        setMeasuredDimension(size, size)
    }

    private companion object {
        const val SIZE_DP = 8f
    }
}
