package com.admute.tv.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.CustomBoxCodec
import com.admute.tv.core.NormalizedBox
import com.admute.tv.core.ScanMode
import com.admute.tv.databinding.ActivityCustomBoxBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Full-screen, remote-only editor for custom scan boxes.
 *
 * Two input states:
 * - **Toolbar** (default): the D-pad moves focus between Adjust Box / Add Box / Next Box /
 *   Delete Box / Reset / Save & Done. Back leaves (asking to save if anything changed).
 * - **Adjust**: entered with OK on Adjust Box (or right after Add Box). Arrows move the selected
 *   box (Move) or resize it from its bottom-right corner (Resize); OK switches Move/Resize; Back
 *   returns to the toolbar. Nothing else can be reached in this state, and Back always exits it.
 */
class CustomBoxActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCustomBoxBinding

    private var original: List<NormalizedBox> = emptyList()
    private var boxes: MutableList<NormalizedBox> = ArrayList()
    private var selected = -1
    private var adjusting = false
    private var resizeMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomBoxBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = AdMuteCoordinator.getPrefs(this)
        if (savedInstanceState == null) {
            original = prefs.customBoxes
            boxes = original.toMutableList()
            selected = if (boxes.isEmpty()) -1 else 0
        } else {
            original = CustomBoxCodec.decode(savedInstanceState.getString(STATE_ORIGINAL))
            boxes = CustomBoxCodec.decode(savedInstanceState.getString(STATE_BOXES)).toMutableList()
            selected = savedInstanceState.getInt(STATE_SELECTED, 0).coerceIn(-1, boxes.size - 1)
            if (selected < 0 && boxes.isNotEmpty()) selected = 0
        }

        with(binding) {
            btnAdjust.setOnClickListener { enterAdjust() }
            btnAdd.setOnClickListener { addBox() }
            btnNext.setOnClickListener { selectNext() }
            btnDelete.setOnClickListener { deleteSelected() }
            btnReset.setOnClickListener { confirmReset() }
            btnSave.setOnClickListener { saveAndFinish() }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBack()
        })

        render()
        (if (boxes.isEmpty()) binding.btnAdd else binding.btnAdjust).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // Screen OCR must not read the editor (or the boxes being drawn) as on-screen ad text.
        AdMuteCoordinator.onAppActivityResumed()
    }

    override fun onPause() {
        AdMuteCoordinator.onAppActivityPaused()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ORIGINAL, CustomBoxCodec.encode(original))
        outState.putString(STATE_BOXES, CustomBoxCodec.encode(boxes))
        outState.putInt(STATE_SELECTED, selected)
    }

    // ------------------------------------------------------------------ input

    /**
     * In Adjust mode, arrows and OK are captured here before focus navigation sees them, so the
     * box moves instead of the focus. Back is left to [onBack] via the back dispatcher.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!adjusting) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val step = if (event.repeatCount >= FAST_REPEAT_AFTER) FAST_STEP_PCT else STEP_PCT
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) nudge(-step, 0f); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) nudge(step, 0f); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) nudge(0f, -step); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) nudge(0f, step); return true }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (down && event.repeatCount == 0) {
                    resizeMode = !resizeMode
                    render()
                }
                return true // swallow the UP too, so the focused button is not clicked
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun onBack() {
        when {
            adjusting -> exitAdjust()
            isDirty() -> confirmLeave()
            else -> finish()
        }
    }

    // ---------------------------------------------------------------- actions

    private fun enterAdjust() {
        if (selected !in boxes.indices) return
        adjusting = true
        resizeMode = false
        render()
    }

    private fun exitAdjust() {
        adjusting = false
        resizeMode = false
        render()
        binding.btnAdjust.requestFocus()
    }

    private fun nudge(dx: Float, dy: Float) {
        val box = boxes.getOrNull(selected) ?: return
        boxes[selected] = if (resizeMode) box.resizeBy(dx, dy) else box.moveBy(dx, dy)
        render()
    }

    private fun addBox() {
        val starter = NormalizedBox.nextStarterBox(boxes)
        if (starter == null) {
            Toast.makeText(this, getString(R.string.editor_limit, NormalizedBox.MAX_BOXES), Toast.LENGTH_SHORT).show()
            return
        }
        boxes.add(starter)
        selected = boxes.size - 1
        // Go straight to Move so the new box can be positioned immediately. Render (inside
        // enterAdjust) enables Adjust Box first, then focus parks there for when Back is pressed.
        enterAdjust()
        binding.btnAdjust.requestFocus()
    }

    private fun selectNext() {
        if (boxes.size < 2) return
        selected = (selected + 1).mod(boxes.size)
        render()
    }

    private fun deleteSelected() {
        if (selected !in boxes.indices) return
        boxes.removeAt(selected)
        selected = when {
            boxes.isEmpty() -> -1
            selected >= boxes.size -> boxes.size - 1
            else -> selected
        }
        render()
    }

    private fun confirmReset() {
        if (!isDirty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_reset_title)
            .setMessage(R.string.editor_reset_message)
            .setPositiveButton(R.string.editor_reset) { _, _ ->
                boxes = original.toMutableList()
                selected = if (boxes.isEmpty()) -1 else 0
                render()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun confirmLeave() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_discard_title)
            .setMessage(R.string.editor_discard_message)
            .setPositiveButton(R.string.btn_save) { _, _ -> saveAndFinish() }
            .setNegativeButton(R.string.editor_discard) { _, _ -> finish() }
            .setNeutralButton(R.string.editor_keep_editing, null)
            .show()
    }

    private fun saveAndFinish() {
        val prefs = AdMuteCoordinator.getPrefs(this)
        prefs.customBoxes = boxes
        val message = when {
            boxes.isNotEmpty() && prefs.scanMode != ScanMode.CUSTOM_BOXES -> {
                prefs.scanMode = ScanMode.CUSTOM_BOXES
                R.string.toast_boxes_saved_custom
            }
            boxes.isEmpty() && prefs.scanMode == ScanMode.CUSTOM_BOXES -> R.string.toast_boxes_empty_fallback
            else -> R.string.toast_boxes_saved
        }
        AdMuteCoordinator.reloadConfig(this)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun isDirty(): Boolean =
        CustomBoxCodec.encode(boxes) != CustomBoxCodec.encode(original)

    // -------------------------------------------------------------- rendering

    private fun render() = with(binding) {
        if (selected !in boxes.indices) selected = if (boxes.isEmpty()) -1 else 0
        if (selected < 0) adjusting = false

        boxEditor.setState(boxes.toList(), selected, adjusting, resizeMode)

        // Toolbar availability. Move focus off a button before it is disabled.
        val hasBox = selected >= 0
        setAvailable(btnAdjust, hasBox)
        setAvailable(btnNext, boxes.size > 1)
        setAvailable(btnDelete, hasBox)
        setAvailable(btnAdd, boxes.size < NormalizedBox.MAX_BOXES)
        setAvailable(btnReset, isDirty())
        toolbar.alpha = if (adjusting) 0.35f else 1f

        tvEditorStatus.text = if (hasBox) {
            val name = boxes[selected].label.ifBlank { getString(R.string.editor_box_label_fmt, selected + 1) }
            getString(R.string.editor_status_fmt, selected + 1, boxes.size, name)
        } else {
            getString(R.string.editor_status_empty)
        }

        tvModeChip.isVisible = adjusting
        if (adjusting) {
            tvModeChip.setText(if (resizeMode) R.string.editor_mode_resize else R.string.editor_mode_move)
            val chipColor = ContextCompat.getColor(this@CustomBoxActivity, if (resizeMode) R.color.amber else R.color.focus_blue)
            tvModeChip.backgroundTintList = ColorStateList.valueOf(chipColor)
        }

        tvHint.text = when {
            adjusting && resizeMode -> getString(R.string.editor_hint_resize)
            adjusting -> getString(R.string.editor_hint_move)
            !hasBox -> getString(R.string.editor_hint_empty)
            else -> getString(R.string.editor_hint_toolbar, NormalizedBox.MAX_BOXES)
        }
        tvHint.setTextColor(
            ContextCompat.getColor(
                this@CustomBoxActivity,
                when {
                    adjusting && resizeMode -> R.color.amber
                    adjusting -> R.color.focus_blue
                    else -> R.color.text_secondary
                },
            )
        )

        positionHud()
    }

    private fun setAvailable(view: View, available: Boolean) {
        if (!available && view.hasFocus()) {
            val fallback = listOf(binding.btnAdjust, binding.btnAdd, binding.btnSave)
                .firstOrNull { it !== view && it.isEnabled }
            fallback?.requestFocus()
        }
        view.isEnabled = available
        view.alpha = if (available) 1f else 0.4f
    }

    /** Keeps the HUD on the opposite half of the screen from the selected box. */
    private fun positionHud() {
        val box = boxes.getOrNull(selected)
        val atBottom = box != null && box.centerYPct < 50f
        val lp = binding.hud.layoutParams as FrameLayout.LayoutParams
        val gravity = (if (atBottom) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
        if (lp.gravity != gravity) {
            lp.gravity = gravity
            binding.hud.layoutParams = lp
        }
    }

    private companion object {
        const val STEP_PCT = 2f
        const val FAST_STEP_PCT = 5f
        const val FAST_REPEAT_AFTER = 6

        const val STATE_ORIGINAL = "original_boxes"
        const val STATE_BOXES = "boxes"
        const val STATE_SELECTED = "selected"
    }
}
