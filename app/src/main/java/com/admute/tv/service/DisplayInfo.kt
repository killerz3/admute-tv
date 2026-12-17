package com.admute.tv.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display

/** Logical size of the default display, in the same pixel space as accessibility bounds. */
internal data class ScreenSize(val width: Int, val height: Int, val densityDpi: Int) {
    val isValid: Boolean get() = width > 0 && height > 0
}

internal object DisplayInfo {

    /**
     * Uses DisplayManager rather than WindowManager.currentWindowMetrics: services are not visual
     * contexts, and on Android 11+ asking a Service's WindowManager for window metrics is an
     * incorrect-context use (StrictMode violation, possibly wrong bounds). getRealMetrics is
     * deprecated from API 31 but still returns the real logical display size on API 26-35.
     */
    fun screenSize(context: Context): ScreenSize {
        val fallback = context.resources.displayMetrics
        return try {
            val dm = context.getSystemService(DisplayManager::class.java)
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display == null) {
                ScreenSize(fallback.widthPixels, fallback.heightPixels, fallback.densityDpi)
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
                ScreenSize(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            }
        } catch (_: RuntimeException) {
            ScreenSize(fallback.widthPixels, fallback.heightPixels, fallback.densityDpi)
        }
    }
}
