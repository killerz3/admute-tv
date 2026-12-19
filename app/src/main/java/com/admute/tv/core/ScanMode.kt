package com.admute.tv.core

/**
 * Which part of the screen the detectors look at.
 *
 * - [CORNERS_ONLY] (default) and [FULL_SCREEN]: "All Screen" in the UI. The Accessibility detector
 *   reads ad labels anywhere on screen (it reads UI text, not pixels, and its "Ad" matching already
 *   ignores subtitles and prose). Both names are kept so saved settings load unchanged.
 * - [CUSTOM_BOXES]: only nodes whose on-screen bounds are centred inside the user's own boxes
 *   (see [NormalizedBox]). With no boxes configured nothing is restricted, so detection never
 *   silently stops working.
 */
enum class ScanMode {
    CORNERS_ONLY,
    FULL_SCREEN,
    CUSTOM_BOXES;

    /** Next mode in declaration order. */
    fun next(): ScanMode = values()[(ordinal + 1) % values().size]

    /** True for [CUSTOM_BOXES]; both other modes are "All Screen". */
    val isCustom: Boolean get() = this == CUSTOM_BOXES

    companion object {
        val DEFAULT = CORNERS_ONLY

        /** Mode written when the user picks "All Screen". */
        val ALL_SCREEN = FULL_SCREEN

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
