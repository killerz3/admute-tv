package com.admute.tv.core

import java.util.Locale

/**
 * Pure helpers for a capped, case-insensitively de-duplicated list of user words / phrases.
 * Used for custom mute words ([MuteWords]) and for the "Never Mute" rules ([IgnoreRules]).
 */
open class WordList(val maxItems: Int, val maxLength: Int) {

    /** Collapses whitespace and trims; "" when nothing usable is left. Keeps the user's casing. */
    fun tidy(raw: String): String =
        raw.replace(WHITESPACE, " ").trim().take(maxLength).trim()

    /** Tidies every entry, drops blanks and case-insensitive duplicates (first wins), caps the count. */
    fun clean(words: Collection<String>): Set<String> {
        val seen = HashSet<String>()
        val out = LinkedHashSet<String>()
        for (w in words) {
            if (out.size >= maxItems) break
            val t = tidy(w)
            if (t.isEmpty()) continue
            if (seen.add(key(t))) out.add(t)
        }
        return out
    }

    fun contains(words: Collection<String>, word: String): Boolean {
        val k = key(tidy(word))
        return words.any { key(tidy(it)) == k }
    }

    fun add(words: Set<String>, word: String): Pair<MuteWords.AddResult, Set<String>> {
        val t = tidy(word)
        return when {
            t.isEmpty() -> MuteWords.AddResult.EMPTY to words
            contains(words, t) -> MuteWords.AddResult.DUPLICATE to words
            words.size >= maxItems -> MuteWords.AddResult.LIMIT_REACHED to words
            else -> MuteWords.AddResult.ADDED to clean(words + t)
        }
    }

    fun remove(words: Set<String>, word: String): Set<String> {
        val k = key(tidy(word))
        return words.filterTo(LinkedHashSet()) { key(tidy(it)) != k }
    }

    /** Adds the word if absent, removes it (any casing) if present. */
    fun toggle(words: Set<String>, word: String): Set<String> =
        if (contains(words, word)) remove(words, word) else add(words, word).second

    /** Stable, case-insensitive display order. */
    fun sorted(words: Collection<String>): List<String> =
        words.sortedWith(compareBy<String> { key(it) }.thenBy { it })

    protected fun key(s: String): String = s.lowercase(Locale.ROOT)

    private companion object {
        val WHITESPACE = Regex("[\\s\\u00A0\\u2000-\\u200B\\u202F\\u205F\\u3000]+")
    }
}

/**
 * The user's custom mute words (stored in [Prefs.customKeywords] and matched by [AdMatcher] as
 * whole words / phrases).
 */
object MuteWords : WordList(maxItems = 30, maxLength = 40) {

    const val MAX_WORDS = 30
    const val MAX_LENGTH = 40

    /** One-click suggestions shown in the Custom Mute Words manager. */
    val SUGGESTIONS: List<String> = listOf("Promo", "Commercial", "Sponsor", "Paid Partnership", "Up Next")

    enum class AddResult { ADDED, EMPTY, DUPLICATE, LIMIT_REACHED }
}
