package com.admute.tv.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.admute.tv.R

/**
 * shadcn-style pill switch, drawn on a canvas (no Material switch, no focus of its own: the
 * [SettingRow] around it takes D-pad focus and OK). Off: zinc-800 track with a hairline border and
 * a zinc-400 thumb. On: zinc-50 track with a zinc-950 thumb.
 */
class PillSwitch(context: Context) : View(context) {

    private val dp = resources.displayMetrics.density
    private val trackOff = ContextCompat.getColor(context, R.color.zinc_800)
    private val trackOn = ContextCompat.getColor(context, R.color.zinc_50)
    private val thumbOff = ContextCompat.getColor(context, R.color.zinc_400)
    private val thumbOn = ContextCompat.getColor(context, R.color.zinc_950)
    private val border = ContextCompat.getColor(context, R.color.zinc_700)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp
    }
    private val rect = RectF()

    /** 0 = off, 1 = on (animated in between). */
    private var position = 0f
    private var animator: ValueAnimator? = null

    var isOn: Boolean = false
        private set

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Sets the state; animates only when it changes while the view is on screen. */
    fun setOn(on: Boolean, animate: Boolean = true) {
        if (on == isOn && animator == null) {
            position = if (on) 1f else 0f
            invalidate()
            return
        }
        isOn = on
        animator?.cancel()
        animator = null
        val target = if (on) 1f else 0f
        if (!animate || !isAttachedToWindow) {
            position = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(position, target).apply {
            duration = ANIM_MS
            addUpdateListener {
                position = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        position = if (isOn) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((WIDTH_DP * dp).toInt(), (HEIGHT_DP * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        val half = stroke.strokeWidth / 2f
        rect.set(half, half, w - half, h - half)

        fill.color = ColorUtils.blendARGB(trackOff, trackOn, position)
        canvas.drawRoundRect(rect, r, r, fill)
        if (position < 1f) {
            stroke.color = ColorUtils.setAlphaComponent(border, ((1f - position) * 255).toInt())
            canvas.drawRoundRect(rect, r, r, stroke)
        }

        val thumbR = r - 3f * dp
        val cx = r + position * (w - 2f * r)
        fill.color = ColorUtils.blendARGB(thumbOff, thumbOn, position)
        canvas.drawCircle(cx, h / 2f, thumbR, fill)
    }

    private companion object {
        const val WIDTH_DP = 40f
        const val HEIGHT_DP = 22f
        const val ANIM_MS = 140L
    }
}
