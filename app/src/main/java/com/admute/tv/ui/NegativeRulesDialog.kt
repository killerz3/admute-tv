package com.admute.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.IgnoreRules
import com.admute.tv.core.MuteWords
import com.admute.tv.databinding.DialogNegativeRulesBinding
import com.admute.tv.databinding.ItemMuteWordBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * TV-first manager for the "Never Mute" rules: negative words and negative full phrases
 * (see [IgnoreRules]). Like [MuteWordsDialog], every change is saved and applied immediately.
 *
 * A single word typed into "Add Full Phrase" is stored as a word (and vice versa): the toast says
 * where it went, so each rule always lives in the list that matches how it is matched.
 *
 * @param onChanged called after every change so the caller can re-render its summary card.
 */
class NegativeRulesDialog(
    private val activity: AppCompatActivity,
    private val onChanged: () -> Unit,
) {
    private val binding = DialogNegativeRulesBinding.inflate(LayoutInflater.from(activity))
    private val chips = LinkedHashMap<String, TextView>()
    private var dialog: AlertDialog? = null

    fun show() {
        buildChips()
        binding.btnNegativeDone.setOnClickListener { dialog?.dismiss() }
        binding.btnNegativeAddWord.setOnClickListener {
            TextPrompt.show(
                activity,
                title = R.string.negative_add_word_title,
                message = R.string.negative_add_word_message,
                hint = R.string.negative_add_hint,
                onSubmit = ::addRule,
            )
        }
        binding.btnNegativeAddPhrase.setOnClickListener {
            TextPrompt.show(
                activity,
                title = R.string.negative_add_phrase_title,
                message = R.string.negative_add_phrase_message,
                hint = R.string.negative_add_hint,
                onSubmit = ::addRule,
            )
        }
        binding.btnNegativeClear.setOnClickListener { confirmClearAll() }
        binding.btnNegativeScope.setOnClickListener {
            val prefs = AdMuteCoordinator.getPrefs(activity)
            prefs.ignoreScope = prefs.ignoreScope.next()
            AdMuteCoordinator.reloadConfig(activity)
            onChanged()
            render(focusAfter = binding.btnNegativeScope)
        }
        render(focusAfter = null)

        dialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .create()
            .also { d ->
                d.setOnShowListener { (chips.values.firstOrNull() ?: binding.btnNegativeAddWord).requestFocus() }
                d.show()
            }
    }

    private fun rules(): IgnoreRules.Rules = AdMuteCoordinator.getPrefs(activity).ignoreRules

    private fun save(rules: IgnoreRules.Rules) {
        AdMuteCoordinator.getPrefs(activity).ignoreRules = rules
        AdMuteCoordinator.reloadConfig(activity)
        onChanged()
    }

    private fun buildChips() {
        binding.groupNegativeSuggestions.removeAllViews()
        chips.clear()
        for (suggestion in IgnoreRules.SUGGESTIONS) {
            val chip = activity.layoutInflater.inflate(
                R.layout.item_suggestion_chip, binding.groupNegativeSuggestions, false,
            ) as TextView
            chip.text = suggestion
            chip.setOnClickListener {
                save(IgnoreRules.toggle(rules(), suggestion))
                render(focusAfter = chip)
            }
            binding.groupNegativeSuggestions.addView(chip)
            chips[suggestion] = chip
        }
    }

    /** Rebuilds both lists; [focusAfter] keeps focus somewhere sensible after a change. */
    private fun render(focusAfter: View?) {
        val rules = rules()
        for ((suggestion, chip) in chips) {
            val on = IgnoreRules.contains(rules, suggestion)
            chip.isActivated = on
            chip.text = if (on) "✓ $suggestion" else "+ $suggestion"
        }

        renderList(binding.listNegativeWords, IgnoreRules.words.sorted(rules.words), IgnoreRules.Kind.WORD)
        renderList(binding.listNegativePhrases, IgnoreRules.phrases.sorted(rules.phrases), IgnoreRules.Kind.PHRASE)
        binding.tvNegativeWordsEmpty.isVisible = rules.words.isEmpty()
        binding.tvNegativePhrasesEmpty.isVisible = rules.phrases.isEmpty()

        binding.btnNegativeClear.isEnabled = !rules.isEmpty()
        binding.btnNegativeClear.alpha = if (rules.isEmpty()) 0.45f else 1f

        val scope = AdMuteCoordinator.getPrefs(activity).ignoreScope
        binding.btnNegativeScope.setText(
            if (scope == IgnoreRules.Scope.WHOLE_SCREEN) R.string.negative_scope_screen else R.string.negative_scope_same,
        )

        focusAfter?.requestFocus()
    }

    private fun renderList(list: LinearLayout, items: List<String>, kind: IgnoreRules.Kind) {
        list.removeAllViews()
        items.forEachIndexed { index, item ->
            val row = ItemMuteWordBinding.inflate(activity.layoutInflater, list, false)
            row.tvWord.text = item
            row.btnRemove.contentDescription = activity.getString(R.string.words_remove_cd, item)
            row.btnRemove.setOnClickListener {
                save(IgnoreRules.remove(rules(), item))
                render(focusAfter = null)
                focusAfterRemoval(kind, index)
            }
            list.addView(row.root)
        }
    }

    /**
     * After removing row [index] of a list, focus the row that took its place, the one above, the
     * other list's last row, or finally Add Word.
     */
    private fun focusAfterRemoval(kind: IgnoreRules.Kind, index: Int) {
        val same = if (kind == IgnoreRules.Kind.WORD) binding.listNegativeWords else binding.listNegativePhrases
        val other = if (kind == IgnoreRules.Kind.WORD) binding.listNegativePhrases else binding.listNegativeWords
        val target: View = when {
            same.childCount > 0 -> same.getChildAt(index.coerceAtMost(same.childCount - 1)).findViewById(R.id.btn_remove)
            other.childCount > 0 -> other.getChildAt(other.childCount - 1).findViewById(R.id.btn_remove)
            else -> binding.btnNegativeAddWord
        }
        target.requestFocus()
    }

    private fun addRule(raw: String) {
        val added = IgnoreRules.add(rules(), raw)
        val tidy = IgnoreRules.phrases.tidy(raw)
        when (added.result) {
            MuteWords.AddResult.ADDED -> {
                save(added.rules)
                render(focusAfter = binding.btnNegativeAddWord)
                val msg = if (added.kind == IgnoreRules.Kind.PHRASE) R.string.toast_negative_added_phrase else R.string.toast_negative_added_word
                toast(activity.getString(msg, tidy))
            }
            MuteWords.AddResult.DUPLICATE -> toast(activity.getString(R.string.toast_word_duplicate, tidy))
            MuteWords.AddResult.LIMIT_REACHED -> toast(activity.getString(R.string.toast_negative_limit, IgnoreRules.MAX_WORDS))
            MuteWords.AddResult.EMPTY -> Unit
        }
    }

    private fun confirmClearAll() {
        val count = rules().size
        if (count == 0) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.words_clear_all)
            .setMessage(activity.getString(R.string.negative_clear_confirm, count))
            .setPositiveButton(R.string.words_clear_all) { _, _ ->
                save(IgnoreRules.Rules())
                render(focusAfter = binding.btnNegativeAddWord)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
