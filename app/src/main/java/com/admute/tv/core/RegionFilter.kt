package com.admute.tv.core

/**
 * Decides whether a text box lies inside the part of the frame worth scanning.
 *
 * Streaming apps put ad badges ("Ad 1 of 2", "Ad · 0:15", "Skip Ad") in the corners of the player,
 * while the centre and bottom-centre are full of subtitles, titles and dialogue that would cause
 * false positives. See [ScanMode] for the available modes.
 *
 * Every mode uses the **centre** of the detected box: a text box counts as inside a zone when its
 * centre point is inside it (edges inclusive). That keeps the rule consistent between corners and
 * custom boxes, and stops a long subtitle line that merely touches a zone from triggering it.
 */
object RegionFilter {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Top / bottom band, as a percentage of frame height, that counts as "corner" vertically. */
    private const val VERTICAL_BAND_PERCENT = 25

    /** Left / right band, as a percentage of frame width, that counts as "corner" horizontally. */
    private const val HORIZONTAL_BAND_PERCENT = 30

    /**
     * @param box bounds of the text in frame pixels; `null` when unknown.
     * @param mode which zone to accept.
     * @param customBoxes the user's boxes, used only in [ScanMode.CUSTOM_BOXES]. When that list is
     *   empty the corner rule is used instead, so OCR keeps working with the safe default.
     *
     * [ScanMode.FULL_SCREEN] accepts everything, including unknown bounds. The other modes reject
     * unknown bounds and unusable frame sizes, since we cannot prove where the text is.
     */
    fun isInScanZone(
        box: Box?,
        frameWidth: Int,
        frameHeight: Int,
        mode: ScanMode,
        customBoxes: List<NormalizedBox> = emptyList()
    ): Boolean {
        if (mode == ScanMode.FULL_SCREEN) return true
        if (box == null || frameWidth <= 0 || frameHeight <= 0) return false
        return if (mode == ScanMode.CUSTOM_BOXES && customBoxes.isNotEmpty()) {
            inAnyCustomBox(box, frameWidth, frameHeight, customBoxes)
        } else {
            inCorner(box, frameWidth, frameHeight)
        }
    }

    /** Legacy boolean form: `cornerOnly = true` is [ScanMode.CORNERS_ONLY], false is full screen. */
    fun isInScanZone(box: Box?, frameWidth: Int, frameHeight: Int, cornerOnly: Boolean): Boolean =
        isInScanZone(box, frameWidth, frameHeight, if (cornerOnly) ScanMode.CORNERS_ONLY else ScanMode.FULL_SCREEN)

    private fun inAnyCustomBox(box: Box, frameWidth: Int, frameHeight: Int, boxes: List<NormalizedBox>): Boolean {
        val cx = (box.left.toDouble() + box.right.toDouble()) / 2.0
        val cy = (box.top.toDouble() + box.bottom.toDouble()) / 2.0
        val xPct = cx * 100.0 / frameWidth
        val yPct = cy * 100.0 / frameHeight
        return boxes.any { it.containsPoint(xPct, yPct) }
    }

    private fun inCorner(box: Box, frameWidth: Int, frameHeight: Int): Boolean {
        // Work with doubled centre coordinates and integer percentages to avoid rounding.
        val cx2 = box.left.toLong() + box.right.toLong()
        val cy2 = box.top.toLong() + box.bottom.toLong()
        val w = frameWidth.toLong()
        val h = frameHeight.toLong()

        val inTop = cy2 * 100 <= h * 2 * VERTICAL_BAND_PERCENT
        val inBottom = cy2 * 100 >= h * 2 * (100 - VERTICAL_BAND_PERCENT)
        val inLeft = cx2 * 100 <= w * 2 * HORIZONTAL_BAND_PERCENT
        val inRight = cx2 * 100 >= w * 2 * (100 - HORIZONTAL_BAND_PERCENT)

        return (inTop || inBottom) && (inLeft || inRight)
    }
}
