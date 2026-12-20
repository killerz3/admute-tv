package com.admute.tv.ui.widget

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.admute.tv.R

/**
 * One focusable row of the TV settings pane: title, optional short subtitle and a trailing control
 * (switch, segmented control, slider, value + chevron...). The row owns D-pad focus and OK; the
 * trailing controls are never focusable, so focus can't get lost inside a row.
 *
 * D-pad handling:
 * - Left: [onDpadLeft] first (e.g. slider down / previous segment). If it doesn't consume the
 *   key, focus goes to [exitLeft] (the active Left Rail item), so the right pane never traps focus.
 * - Right: [onDpadRight] (slider up / next segment); otherwise swallowed (nothing lies to the right).
 */
class SettingRow(context: Context) : LinearLayout(context) {

    private val dp = resources.displayMetrics.density

    val titleView: TextView
    val subtitleView: TextView
    /** Trailing area for the row's control(s). */
    val trailing: LinearLayout

    var onDpadLeft: (() -> Boolean)? = null
    var onDpadRight: (() -> Boolean)? = null
    var exitLeft: (() -> View?)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (MIN_HEIGHT_DP * dp).toInt()
        setPadding((16 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        background = ContextCompat.getDrawable(context, R.drawable.bg_row)
        isFocusable = true
        isClickable = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        defaultFocusHighlightEnabled = false

        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.zinc_50))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        subtitleView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.zinc_400))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            isVisible = false
        }
        texts.addView(titleView)
        texts.addView(subtitleView)
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        trailing = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        addView(trailing, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = (16 * dp).toInt()
        })
    }

    fun setTitle(text: CharSequence) {
        titleView.text = text
        updateContentDescription()
    }

    /** Live value of the row's control ("3s", "20%"), announced with the title: "Unmute Delay, 3s". */
    private var valueDescription: CharSequence? = null

    /**
     * Sets the value read by TalkBack and UI-tree inspection as "<title>, <value>". Null or blank
     * clears it (the row then falls back to its children's text).
     */
    fun setValueDescription(value: CharSequence?) {
        valueDescription = value?.takeIf { it.isNotBlank() }
        updateContentDescription()
    }

    private fun updateContentDescription() {
        val value = valueDescription
        contentDescription = if (value == null) null else "${titleView.text}, $value"
    }

    /** Null or blank hides the subtitle line. */
    fun setSubtitle(text: CharSequence?) {
        subtitleView.text = text
        subtitleView.isVisible = !text.isNullOrBlank()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (onDpadLeft?.invoke() == true) return true
                val target = exitLeft?.invoke()
                if (target != null && target.isShown && target.requestFocus()) return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (onDpadRight?.invoke() == true) return true
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private companion object {
        const val MIN_HEIGHT_DP = 56f
    }
}
