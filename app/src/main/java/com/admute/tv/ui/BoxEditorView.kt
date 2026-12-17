package com.admute.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import com.admute.tv.R
import com.admute.tv.core.NormalizedBox
import java.util.Locale

/**
 * Draws the Custom Box Editor canvas: a 16:9 screen guide (fills the whole view on a 16:9 TV, so
 * boxes are shown exactly where they will be scanned), a subtle 10 % grid, the title-safe area and
 * the bottom-centre subtitle zone as reference hints, and the user's boxes.
 *
 * Purely a renderer: it is not focusable and takes no input. [CustomBoxActivity] owns the state
 * and pushes it in with [setState].
 */
class BoxEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var boxes: List<NormalizedBox> = emptyList()
    private var selected = -1
    private var adjusting = false
    private var resizeMode = false

    private val screen = RectF()
    private val tmp = RectF()
    private val labelBg = RectF()

    private fun col(id: Int) = ContextCompat.getColor(context, id)
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col(R.color.editor_screen) }
    private val gridPaint = Paint().apply {
        color = col(R.color.editor_grid)
        strokeWidth = dp(1f)
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = col(R.color.editor_guide)
        strokeWidth = dp(1.5f)
        pathEffect = DashPathEffect(floatArrayOf(dp(8f), dp(6f)), 0f)
    }
    private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col(R.color.editor_subtitle_zone) }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = col(R.color.editor_guide)
        textSize = sp(14f)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(15f)
        typeface = Typeface.DEFAULT_BOLD
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
    }

    fun setState(boxes: List<NormalizedBox>, selected: Int, adjusting: Boolean, resizeMode: Boolean) {
        this.boxes = boxes
        this.selected = selected
        this.adjusting = adjusting
        this.resizeMode = resizeMode
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        computeScreenRect()
        if (screen.isEmpty) return

        canvas.drawRect(screen, screenPaint)
        drawGrid(canvas)
        drawReferenceHints(canvas)

        // Unselected first so the selected box is always on top.
        boxes.forEachIndexed { i, b -> if (i != selected) drawBox(canvas, b, i, isSelected = false) }
        boxes.getOrNull(selected)?.let { drawBox(canvas, it, selected, isSelected = true) }
    }

    /** Largest 16:9 rectangle centred in the view. */
    private fun computeScreenRect() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            screen.setEmpty()
            return
        }
        val target = 16f / 9f
        val (sw, sh) = if (w / h > target) h * target to h else w to w / target
        val left = (w - sw) / 2f
        val top = (h - sh) / 2f
        screen.set(left, top, left + sw, top + sh)
    }

    private fun x(pct: Float) = screen.left + screen.width() * pct / 100f
    private fun y(pct: Float) = screen.top + screen.height() * pct / 100f

    private fun drawGrid(canvas: Canvas) {
        for (i in 1..9) {
            val gx = x(i * 10f)
            val gy = y(i * 10f)
            canvas.drawLine(gx, screen.top, gx, screen.bottom, gridPaint)
            canvas.drawLine(screen.left, gy, screen.right, gy, gridPaint)
        }
    }

    private fun drawReferenceHints(canvas: Canvas) {
        // Title-safe area (5 % inset).
        tmp.set(x(5f), y(5f), x(95f), y(95f))
        canvas.drawRect(tmp, guidePaint)
        canvas.drawText(context.getString(R.string.editor_safe_area), tmp.left + dp(8f), tmp.bottom - dp(8f), hintTextPaint)

        // Where subtitles usually sit: avoid boxing this area.
        tmp.set(x(20f), y(76f), x(80f), y(93f))
        canvas.drawRoundRect(tmp, dp(10f), dp(10f), subtitlePaint)
        val label = context.getString(R.string.editor_subtitle_zone)
        val tw = hintTextPaint.measureText(label)
        canvas.drawText(label, tmp.centerX() - tw / 2f, tmp.centerY() + hintTextPaint.textSize / 3f, hintTextPaint)
    }

    private fun drawBox(canvas: Canvas, box: NormalizedBox, index: Int, isSelected: Boolean) {
        tmp.set(x(box.leftPct), y(box.topPct), x(box.rightPct), y(box.bottomPct))
        val accent = when {
            !isSelected -> col(R.color.editor_box_idle)
            adjusting && resizeMode -> col(R.color.amber)
            adjusting -> col(R.color.focus_blue)
            else -> col(R.color.text_primary)
        }
        fillPaint.color = when {
            !isSelected -> col(R.color.editor_box_idle_fill)
            adjusting && resizeMode -> col(R.color.editor_resize_fill)
            else -> col(R.color.editor_move_fill)
        }
        strokePaint.color = accent
        strokePaint.strokeWidth = if (isSelected) dp(if (adjusting) 4f else 3f) else dp(2f)

        val r = dp(6f)
        canvas.drawRoundRect(tmp, r, r, fillPaint)
        canvas.drawRoundRect(tmp, r, r, strokePaint)

        if (isSelected && adjusting) {
            handlePaint.color = accent
            if (resizeMode) {
                // Grab handle on the bottom-right corner: that is the edge that moves.
                val s = dp(14f)
                canvas.drawRect(tmp.right - s, tmp.bottom - s, tmp.right + s / 3f, tmp.bottom + s / 3f, handlePaint)
            } else {
                // Crosshair at the centre: the whole box moves.
                val s = dp(10f)
                handlePaint.strokeWidth = dp(3f)
                canvas.drawLine(tmp.centerX() - s, tmp.centerY(), tmp.centerX() + s, tmp.centerY(), handlePaint)
                canvas.drawLine(tmp.centerX(), tmp.centerY() - s, tmp.centerX(), tmp.centerY() + s, handlePaint)
            }
        }

        drawLabel(canvas, box, index, isSelected, accent)
    }

    /** "Box 2" (plus its percentages when selected) in a pill just outside the box. */
    private fun drawLabel(canvas: Canvas, box: NormalizedBox, index: Int, isSelected: Boolean, accent: Int) {
        val name = box.label.ifBlank { context.getString(R.string.editor_box_label_fmt, index + 1) }
        val text = if (isSelected) {
            String.format(
                Locale.ROOT, "%s  ·  x %.0f–%.0f%%  y %.0f–%.0f%%",
                name, box.leftPct, box.rightPct, box.topPct, box.bottomPct,
            )
        } else {
            name
        }
        val pad = dp(8f)
        val tw = labelPaint.measureText(text)
        val th = labelPaint.textSize
        val h = th + pad
        // Above the box if there is room, otherwise below it; clamp horizontally into the screen.
        var top = tmp.top - h - dp(4f)
        if (top < screen.top) top = tmp.bottom + dp(4f)
        if (top + h > screen.bottom) top = tmp.top + dp(4f)
        var left = tmp.left
        if (left + tw + 2 * pad > screen.right) left = screen.right - tw - 2 * pad
        if (left < screen.left) left = screen.left

        labelBg.set(left, top, left + tw + 2 * pad, top + h)
        labelBgPaint.color = if (isSelected) accent else col(R.color.card)
        canvas.drawRoundRect(labelBg, h / 2f, h / 2f, labelBgPaint)
        labelPaint.color = if (isSelected) col(R.color.bg) else col(R.color.text_primary)
        canvas.drawText(text, left + pad, top + pad / 2f + th * 0.82f, labelPaint)
    }
}
