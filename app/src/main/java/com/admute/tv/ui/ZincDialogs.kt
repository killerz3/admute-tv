package com.admute.tv.ui

import android.content.Context
import androidx.core.content.ContextCompat
import com.admute.tv.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Alert dialogs in the app's Zinc-dark style: zinc-925 surface, zinc-800 hairline, zinc-50 actions. */
object ZincDialogs {
    fun builder(context: Context): MaterialAlertDialogBuilder =
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AdMuteTV_Dialog)
            .setBackground(ContextCompat.getDrawable(context, R.drawable.dialog_bg))
}
