package com.admute.tv.core

import java.util.Locale
import kotlin.math.round

/**
 * A user-defined scan box in screen percentages (`0f..100f` on both axes), so the same box works
 * on 720p, 1080p and 4K screens and on downscaled OCR frames.
 *
 * Instances built through [of] / [normalized] are always valid: left < right, top < bottom, inside
 * the screen, at least [MIN_SIZE] wide and tall, and rounded to 0.01 % so repeated D-pad steps do
 * not accumulate float drift. Pure Kotlin: no Android dependencies.
 */
data class NormalizedBox(
    val leftPct: Float,
    val topPct: Float,
    val rightPct: Float,
    val bottomPct: Float,
    val label: String = ""
) {
    val widthPct: Float get() = rightPct - leftPct
    val heightPct: Float get() = bottomPct - topPct
    val centerXPct: Float get() = (leftPct + rightPct) / 2f
    val centerYPct: Float get() = (topPct + bottomPct) / 2f

    /** Inclusive containment test for a point given in percentages. */
    fun containsPoint(xPct: Double, yPct: Double): Boolean =
        xPct >= leftPct && xPct <= rightPct && yPct >= topPct && yPct <= bottomPct

    /** Sorted, clamped to the screen, at least [MIN_SIZE] in each direction, rounded. */
    fun normalized(): NormalizedBox {
        val (l, r) = axis(leftPct, rightPct)
        val (t, b) = axis(topPct, bottomPct)
        return NormalizedBox(l, t, r, b, sanitizeLabel(label))
    }

    /** Moves the box keeping its size; it stops at the screen edges. */
    fun moveBy(dxPct: Float, dyPct: Float): NormalizedBox {
        val n = normalized()
        val w = n.widthPct
        val h = n.heightPct
        val l = (n.leftPct + finite(dxPct)).coerceIn(0f, MAX - w)
        val t = (n.topPct + finite(dyPct)).coerceIn(0f, MAX - h)
        return NormalizedBox(round2(l), round2(t), round2(l + w), round2(t + h), n.label).normalized()
    }

    /** Grows / shrinks the box from its top-left anchor (right and bottom edges move). */
    fun resizeBy(dwPct: Float, dhPct: Float): NormalizedBox {
        val n = normalized()
        val r = (n.rightPct + finite(dwPct)).coerceIn(n.leftPct + MIN_SIZE, MAX)
        val b = (n.bottomPct + finite(dhPct)).coerceIn(n.topPct + MIN_SIZE, MAX)
        return NormalizedBox(n.leftPct, n.topPct, round2(r), round2(b), n.label).normalized()
    }

    companion object {
        const val MIN = 0f
        const val MAX = 100f
        /** Smallest allowed width / height, in percent. */
        const val MIN_SIZE = 4f
        /** Hard limit on how many custom boxes can be stored. */
        const val MAX_BOXES = 6
        const val MAX_LABEL_LENGTH = 24

        fun of(left: Float, top: Float, right: Float, bottom: Float, label: String = ""): NormalizedBox =
            NormalizedBox(left, top, right, bottom, label).normalized()

        /**
         * Starter boxes offered by "Add Box", in order: the four corners where streaming apps put
         * ad badges, then the top and bottom centre strips.
         */
        val STARTER_BOXES: List<NormalizedBox> = listOf(
            of(2f, 3f, 24f, 13f),   // top-left: "Ad 1 of 2"
            of(76f, 3f, 98f, 13f),  // top-right
            of(76f, 85f, 98f, 95f), // bottom-right: "Skip Ad"
            of(2f, 85f, 24f, 95f),  // bottom-left: "Ad · 0:15"
            of(38f, 3f, 62f, 13f),  // top-centre
            of(38f, 72f, 62f, 82f)  // above the subtitle line
        )

        /**
         * The first starter box whose centre is not already covered by an existing box, or the
         * first starter box if every spot is taken. Returns null when [MAX_BOXES] is reached.
         */
        fun nextStarterBox(existing: List<NormalizedBox>): NormalizedBox? {
            if (existing.size >= MAX_BOXES) return null
            return STARTER_BOXES.firstOrNull { starter ->
                existing.none { it.containsPoint(starter.centerXPct.toDouble(), starter.centerYPct.toDouble()) }
            } ?: STARTER_BOXES.first()
        }

        fun sanitizeLabel(raw: String): String =
            raw.replace(Regex("[;,|\\r\\n\\t]"), " ")
                .replace(Regex(" +"), " ")
                .trim()
                .take(MAX_LABEL_LENGTH)

        private fun finite(v: Float): Float = if (v.isNaN() || v.isInfinite()) 0f else v

        private fun clamp(v: Float): Float = finite(v).coerceIn(MIN, MAX)

        internal fun round2(v: Float): Float = (round(v.toDouble() * 100.0) / 100.0).toFloat()

        /** Sorts, clamps and widens one axis so that hi - lo >= MIN_SIZE inside 0..100. */
        private fun axis(a: Float, b: Float): Pair<Float, Float> {
            var lo = round2(minOf(clamp(a), clamp(b)))
            var hi = round2(maxOf(clamp(a), clamp(b)))
            if (hi - lo < MIN_SIZE) {
                hi = lo + MIN_SIZE
                if (hi > MAX) {
                    hi = MAX
                    lo = MAX - MIN_SIZE
                }
            }
            return round2(lo) to round2(hi)
        }
    }
}

/**
 * Compact, locale-independent text format for persisting custom boxes in SharedPreferences:
 *
 *     v1;12.5,3,30,13,Top left;76,85,98,95,
 *
 * One `;`-separated entry per box: `left,top,right,bottom,label` (label optional). Decimals always
 * use `.` regardless of the device locale. [decode] is tolerant: malformed entries are skipped,
 * values are normalised and at most [NormalizedBox.MAX_BOXES] boxes are returned. Pure Kotlin so it
 * is fully covered by JVM unit tests (no org.json, which is stubbed in local unit tests).
 */
object CustomBoxCodec {
    private const val VERSION = "v1"

    fun encode(boxes: List<NormalizedBox>): String {
        val sb = StringBuilder(VERSION)
        for (box in boxes.take(NormalizedBox.MAX_BOXES)) {
            val n = box.normalized()
            sb.append(';')
                .append(num(n.leftPct)).append(',')
                .append(num(n.topPct)).append(',')
                .append(num(n.rightPct)).append(',')
                .append(num(n.bottomPct)).append(',')
                .append(n.label)
        }
        return sb.toString()
    }

    fun decode(raw: String?): List<NormalizedBox> {
        if (raw.isNullOrBlank()) return emptyList()
        val entries = raw.trim().split(';')
        val body = if (entries.firstOrNull()?.trim()?.startsWith("v") == true) entries.drop(1) else entries
        val out = ArrayList<NormalizedBox>()
        for (entry in body) {
            if (out.size >= NormalizedBox.MAX_BOXES) break
            val parts = entry.split(',')
            if (parts.size < 4) continue
            val nums = parts.take(4).map { it.trim().toFloatOrNull() }
            if (nums.any { it == null || it.isNaN() || it.isInfinite() }) continue
            val label = if (parts.size > 4) parts.drop(4).joinToString(" ") else ""
            out.add(NormalizedBox.of(nums[0]!!, nums[1]!!, nums[2]!!, nums[3]!!, label))
        }
        return out
    }

    /** "12.5", "3", "99.99": never a locale decimal comma, never exponent notation. */
    private fun num(v: Float): String {
        if (v == 0f) return "0" // also folds -0.0
        val s = String.format(Locale.ROOT, "%.2f", v)
        return s.trimEnd('0').trimEnd('.')
    }
}
