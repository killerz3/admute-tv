package com.admute.tv.core

/**
 * Which part of the screen the detectors look at.
 *
 * - [CORNERS_ONLY]: the four screen corners (subtitle-safe default). OCR only; the Accessibility
 *   detector reads text rather than pixels and is not restricted in this mode.
 * - [FULL_SCREEN]: everything. Catches badges anywhere, but subtitles can cause false mutes.
 * - [CUSTOM_BOXES]: only inside the user's own boxes (see [NormalizedBox]). Applies to OCR and to
 *   the Accessibility detector (via node bounds). With no boxes configured both detectors behave
 *   as in their defaults (OCR: corners, Accessibility: unrestricted) so nothing silently stops working.
 */
enum class ScanMode {
    CORNERS_ONLY,
    FULL_SCREEN,
    CUSTOM_BOXES;

    /** Next mode in the order shown by the Scan Mode card. */
    fun next(): ScanMode = values()[(ordinal + 1) % values().size]

    companion object {
        val DEFAULT = CORNERS_ONLY

        fun fromName(name: String?): ScanMode? = values().firstOrNull { it.name == name }
    }
}

/** Immutable snapshot of the scan-zone settings, shared with the detector services. */
data class ScanConfig(
    val mode: ScanMode = ScanMode.DEFAULT,
    val customBoxes: List<NormalizedBox> = emptyList()
) {
    /** True when custom boxes are selected AND at least one box exists. */
    val customBoxesActive: Boolean get() = mode == ScanMode.CUSTOM_BOXES && customBoxes.isNotEmpty()

    fun accepts(box: RegionFilter.Box?, frameWidth: Int, frameHeight: Int): Boolean =
        RegionFilter.isInScanZone(box, frameWidth, frameHeight, mode, customBoxes)
}
