package com.admute.tv.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import com.admute.tv.R

/**
 * Stepped slider drawn as `◀ [█████●──────] 3s ▶`. Purely visual: the [SettingRow] that hosts it
 * handles D-pad Left / Right / OK and calls [setStep]. Arrows dim at the ends of the range.
 *
 * The current value label ("3s", "20%") is mirrored into [getContentDescription] for UI-tree
 * inspection; the focusable host row announces it to TalkBack (see [SettingRow.setValueDescription]),
 * so the slider itself stays out of the accessibility focus order.
 */
class StepSliderView(context: Context) : View(context) {

    private val dp = resources.displayMetrics.density
    private val active = ContextCompat.getColor(context, R.color.zinc_50)
    private val track = ContextCompat.getColor(context, R.color.zinc_800)
    private val tick = ContextCompat.getColor(context, R.color.zinc_600)
    private val dim = ContextCompat.getColor(context, R.color.zinc_700)
    private val knobRing = ContextCompat.getColor(context, R.color.zinc_950)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
    }
    private val rect = RectF()
    private val arrow = Path()

    /** Current stop, 0..[steps]. */
    var step: Int = 0
        private set

    /** Number of intervals: [steps] + 1 stops. */
    var steps: Int = 1
        private set

    var label: String = ""
        private set

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setStep(step: Int, steps: Int, label: String) {
        this.steps = steps.coerceAtLeast(1)
        this.step = step.coerceIn(0, this.steps)
        this.label = label
        contentDescription = label
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((WIDTH_DP * dp).toInt(), (HEIGHT_DP * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val cy = height / 2f
        val arrowW = 7f * dp
        val labelW = LABEL_DP * dp

        // Left arrow.
        paint.color = if (step > 0) active else dim
        triangle(canvas, 0f, cy, arrowW, pointLeft = true)
        // Right arrow.
        paint.color = if (step < steps) active else dim
        triangle(canvas, w - arrowW, cy, arrowW, pointLeft = false)

        val barLeft = arrowW + 10f * dp
        val barRight = w - arrowW - 10f * dp - labelW - 8f * dp
        val barH = 4f * dp
        val knobX = barLeft + (barRight - barLeft) * step / steps

        paint.color = track
        rect.set(barLeft, cy - barH / 2f, barRight, cy + barH / 2f)
        canvas.drawRoundRect(rect, barH, barH, paint)

        // Step ticks on the unfilled part.
        paint.color = tick
        for (i in step + 1 until steps) {
            val x = barLeft + (barRight - barLeft) * i / steps
            canvas.drawCircle(x, cy, 1.2f * dp, paint)
        }

        paint.color = active
        rect.set(barLeft, cy - barH / 2f, knobX, cy + barH / 2f)
        if (knobX > barLeft) canvas.drawRoundRect(rect, barH, barH, paint)

        paint.color = knobRing
        canvas.drawCircle(knobX, cy, 8f * dp, paint)
        paint.color = active
        canvas.drawCircle(knobX, cy, 6f * dp, paint)

        textPaint.color = active
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, w - arrowW - 8f * dp, baseline, textPaint)
    }

    private fun triangle(canvas: Canvas, left: Float, cy: Float, size: Float, pointLeft: Boolean) {
        arrow.reset()
        val half = size * 0.85f
        if (pointLeft) {
            arrow.moveTo(left, cy)
            arrow.lineTo(left + size, cy - half)
            arrow.lineTo(left + size, cy + half)
        } else {
            arrow.moveTo(left + size, cy)
            arrow.lineTo(left, cy - half)
            arrow.lineTo(left, cy + half)
        }
        arrow.close()
        canvas.drawPath(arrow, paint)
    }

    private companion object {
        const val WIDTH_DP = 260f
        const val HEIGHT_DP = 24f
        const val LABEL_DP = 40f
    }
}
