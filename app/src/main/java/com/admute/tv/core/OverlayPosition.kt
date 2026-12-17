package com.admute.tv.core

/** Screen corner for the optional Skip-Mute overlay pill. */
enum class OverlayPosition(val top: Boolean, val left: Boolean) {
    BOTTOM_RIGHT(top = false, left = false),
    TOP_RIGHT(top = true, left = false),
    BOTTOM_LEFT(top = false, left = true),
    TOP_LEFT(top = true, left = true);

    fun next(): OverlayPosition = values()[(ordinal + 1) % values().size]

    companion object {
        val DEFAULT = BOTTOM_RIGHT
        fun fromName(name: String?): OverlayPosition? = values().firstOrNull { it.name == name }
    }
}
