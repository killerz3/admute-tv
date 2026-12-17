package com.admute.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.MuteWords
import com.admute.tv.databinding.DialogMuteWordsBinding
import com.admute.tv.databinding.ItemMuteWordBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * TV-first manager for custom mute words. Every change is saved immediately (and the matcher
 * reloaded), so there is no "unsaved changes" state to lose with the Back button.
 *
 * @param onChanged called after every change so the caller can re-render its summary card.
 */
class MuteWordsDialog(
    private val activity: AppCompatActivity,
    private val onChanged: () -> Unit,
) {
    private val binding = DialogMuteWordsBinding.inflate(LayoutInflater.from(activity))
    private val chips = LinkedHashMap<String, TextView>()
    private var dialog: AlertDialog? = null

    fun show() {
        buildChips()
        binding.btnWordsDone.setOnClickListener { dialog?.dismiss() }
        binding.btnWordsAdd.setOnClickListener { promptForWord() }
        binding.btnWordsClear.setOnClickListener { confirmClearAll() }
        render(focusAfter = null)

        dialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .create()
            .also { d ->
                d.setOnShowListener { (chips.values.firstOrNull() ?: binding.btnWordsAdd).requestFocus() }
                d.show()
            }
    }

    private fun words(): Set<String> = AdMuteCoordinator.getPrefs(activity).customKeywords

    private fun save(words: Set<String>) {
        AdMuteCoordinator.getPrefs(activity).customKeywords = words
        AdMuteCoordinator.reloadConfig(activity)
        onChanged()
    }

    private fun buildChips() {
        binding.groupSuggestions.removeAllViews()
        chips.clear()
        for (suggestion in MuteWords.SUGGESTIONS) {
            val chip = activity.layoutInflater.inflate(R.layout.item_suggestion_chip, binding.groupSuggestions, false) as TextView
            chip.text = suggestion
            chip.setOnClickListener {
                save(MuteWords.toggle(words(), suggestion))
                render(focusAfter = chip)
            }
            binding.groupSuggestions.addView(chip)
            chips[suggestion] = chip
        }
    }

    /** Rebuilds the word list; [focusAfter] keeps focus somewhere sensible after a change. */
    private fun render(focusAfter: View?) {
        val words = MuteWords.sorted(words())
        for ((suggestion, chip) in chips) {
            val on = MuteWords.contains(words, suggestion)
            chip.isActivated = on
            chip.text = if (on) "✓ $suggestion" else "+ $suggestion"
        }

        val list = binding.listWords
        list.removeAllViews()
        val removeButtons = ArrayList<View>()
        for (word in words) {
            val row = ItemMuteWordBinding.inflate(activity.layoutInflater, list, false)
            row.tvWord.text = word
            row.btnRemove.contentDescription = activity.getString(R.string.words_remove_cd, word)
            val index = removeButtons.size
            row.btnRemove.setOnClickListener {
                save(MuteWords.remove(words(), word))
                render(focusAfter = null)
                focusRemoveButton(index)
            }
            list.addView(row.root)
            removeButtons.add(row.btnRemove)
        }
        binding.tvWordsEmpty.isVisible = words.isEmpty()
        binding.btnWordsClear.isEnabled = words.isNotEmpty()
        binding.btnWordsClear.alpha = if (words.isEmpty()) 0.45f else 1f

        focusAfter?.requestFocus()
    }

    /** After removing row [index], focus the row that took its place, the one above, or Add Word. */
    private fun focusRemoveButton(index: Int) {
        val list = binding.listWords
        val count = list.childCount
        val target = when {
            count == 0 -> binding.btnWordsAdd
            index < count -> list.getChildAt(index).findViewById<View>(R.id.btn_remove)
            else -> list.getChildAt(count - 1).findViewById<View>(R.id.btn_remove)
        }
        target.requestFocus()
    }

    private fun promptForWord() {
        TextPrompt.show(
            activity,
            title = R.string.words_add_title,
            message = R.string.words_add_message,
            hint = R.string.words_add_hint,
            onSubmit = ::addWord,
        )
    }

    private fun addWord(raw: String) {
        val (result, updated) = MuteWords.add(words(), raw)
        val tidy = MuteWords.tidy(raw)
        when (result) {
            MuteWords.AddResult.ADDED -> {
                save(updated)
                render(focusAfter = binding.btnWordsAdd)
                toast(activity.getString(R.string.toast_word_added, tidy))
            }
            MuteWords.AddResult.DUPLICATE -> toast(activity.getString(R.string.toast_word_duplicate, tidy))
            MuteWords.AddResult.LIMIT_REACHED -> toast(activity.getString(R.string.toast_word_limit, MuteWords.MAX_WORDS))
            MuteWords.AddResult.EMPTY -> Unit
        }
    }

    private fun confirmClearAll() {
        val count = words().size
        if (count == 0) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.words_clear_all)
            .setMessage(activity.getString(R.string.words_clear_confirm, count))
            .setPositiveButton(R.string.words_clear_all) { _, _ ->
                save(emptySet())
                render(focusAfter = binding.btnWordsAdd)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
