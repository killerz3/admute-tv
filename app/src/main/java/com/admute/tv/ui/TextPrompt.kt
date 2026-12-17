package com.admute.tv.ui

import android.text.InputType
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import com.admute.tv.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * One-line text prompt for the TV (on-screen keyboard or a phone remote app). [onSubmit] runs on
 * Add or on the keyboard's Done key, never both.
 */
object TextPrompt {

    fun show(
        activity: AppCompatActivity,
        @StringRes title: Int,
        @StringRes message: Int,
        @StringRes hint: Int,
        onSubmit: (String) -> Unit,
    ) {
        val input = EditText(activity).apply {
            this.hint = activity.getString(hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            textSize = 20f
        }
        val container = FrameLayout(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 3, pad, 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val prompt = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setView(container)
            .setPositiveButton(R.string.btn_add) { _, _ -> onSubmit(input.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.btn_cancel, null)
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                prompt.dismiss()
                onSubmit(input.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        prompt.setOnShowListener { input.requestFocus() }
        prompt.show()
    }
}
