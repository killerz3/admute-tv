package com.admute.tv.ui

import android.content.Context
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.admute.tv.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Alert dialogs in the app's Zinc-dark style: zinc-925 surface, zinc-800 hairline, zinc-50 actions,
 * over a dark backdrop scrim ([SCRIM_DIM_AMOUNT]) so the settings pane behind never shows at full
 * brightness. Every dialog built here (create() and show()) gets the scrim.
 */
object ZincDialogs {
    /** Backdrop dim behind every Zinc dialog (0 = none, 1 = black). */
    const val SCRIM_DIM_AMOUNT = 0.75f

    fun builder(context: Context): MaterialAlertDialogBuilder =
        ScrimDialogBuilder(context)
            .setBackground(ContextCompat.getDrawable(context, R.drawable.dialog_bg))

    /** Dims everything behind [dialog]; safe to call before or after show(). */
    fun applyScrim(dialog: AlertDialog) {
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(SCRIM_DIM_AMOUNT)
        }
    }

    /** `show()` goes through `create()`, so overriding create() covers both paths. */
    private class ScrimDialogBuilder(context: Context) :
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AdMuteTV_Dialog) {
        override fun create(): AlertDialog = super.create().also { applyScrim(it) }
    }
}
