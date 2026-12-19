package com.admute.tv.ui.widget

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.admute.tv.R

/**
 * Inline segmented control: pill segments in a zinc-950 track with a zinc-800 hairline; the
 * selected segment is zinc-50 text on a zinc-700 fill. Not focusable: the hosting [SettingRow]
 * maps D-pad Left / Right and OK onto [selected].
 */
class SegmentedControl(context: Context) : LinearLayout(context) {

    private val dp = resources.displayMetrics.density
    private val segments = ArrayList<TextView>()

    var selected: Int = 0
        private set

    val count: Int get() = segments.size

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.bg_segment_track)
        val pad = (3 * dp).toInt()
        setPadding(pad, pad, pad, pad)
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun setOptions(labels: List<String>) {
        removeAllViews()
        segments.clear()
        for (label in labels) {
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                minWidth = (44 * dp).toInt()
                setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
                isFocusable = false
                maxLines = 1
            }
            addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            segments += tv
        }
        select(selected.coerceIn(0, (labels.size - 1).coerceAtLeast(0)))
    }

    fun select(index: Int) {
        if (segments.isEmpty()) return
        selected = index.coerceIn(0, segments.lastIndex)
        val on = ContextCompat.getColor(context, R.color.zinc_50)
        val off = ContextCompat.getColor(context, R.color.zinc_400)
        segments.forEachIndexed { i, tv ->
            val isSel = i == selected
            tv.setTextColor(if (isSel) on else off)
            tv.typeface = if (isSel) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
            tv.background = if (isSel) ContextCompat.getDrawable(context, R.drawable.bg_segment_active) else null
        }
    }

    fun labelAt(index: Int): String = segments.getOrNull(index)?.text?.toString().orEmpty()
}
