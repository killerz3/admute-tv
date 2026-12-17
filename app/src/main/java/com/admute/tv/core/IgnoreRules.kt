package com.admute.tv.core

/**
 * "Never Mute" rules: text that must never be treated as an ad, even if it also looks like one.
 *
 * - **Negative words** are single words ("Trailer", "Recap"), matched as whole words.
 * - **Negative full phrases** are multi-word phrases ("Ad Astra", "Skip Intro"), matched as a
 *   contiguous, boundary-aware phrase; the words may be separated by any whitespace, line breaks,
 *   dashes or middle dots ("Mad\nMen", "Mad-Men").
 *
 * Both are case-insensitive. Matching itself lives in [AdMatcher]; this object only normalises,
 * classifies and edits the two lists, and holds the quick-add suggestions.
 */
object IgnoreRules {

    const val MAX_WORDS = 30
    const val MAX_PHRASES = 30
    const val MAX_WORD_LENGTH = 40
    const val MAX_PHRASE_LENGTH = 60

    val words: WordList = WordList(MAX_WORDS, MAX_WORD_LENGTH)
    val phrases: WordList = WordList(MAX_PHRASES, MAX_PHRASE_LENGTH)

    enum class Kind { WORD, PHRASE }

    /** Where a rule hit suppresses matching. */
    enum class Scope {
        /** Only the same accessibility node / OCR text block is ignored (default, safest). */
        SAME_TEXT,

        /** Any rule hit anywhere in a scan pass ignores the whole pass. */
        WHOLE_SCREEN;

        fun next(): Scope = if (this == SAME_TEXT) WHOLE_SCREEN else SAME_TEXT

        companion object {
            val DEFAULT = SAME_TEXT
            fun fromName(name: String?): Scope? = values().firstOrNull { it.name == name }
        }
    }

    /** Quick-add suggestions; [kindOf] decides which list each one goes to. */
    val SUGGESTIONS: List<String> = listOf(
        "Skip Intro", "Next Episode", "Skip Recap", "Recap", "Trailer", "Live", "Ad Astra", "Mad Men"
    )

    /** WORD for one word, PHRASE for two or more, null for blank input. */
    fun kindOf(raw: String): Kind? {
        val t = phrases.tidy(raw)
        if (t.isEmpty()) return null
        return if (t.split(' ').filter { it.isNotEmpty() }.size == 1) Kind.WORD else Kind.PHRASE
    }

    fun listFor(kind: Kind): WordList = if (kind == Kind.WORD) words else phrases

    /** Current rules, one value per list. */
    data class Rules(val words: Set<String> = emptySet(), val phrases: Set<String> = emptySet()) {
        val size: Int get() = words.size + phrases.size
        fun isEmpty(): Boolean = size == 0
    }

    /** Outcome of [add]: what happened, which list it went to, and the updated rules. */
    data class Added(val result: MuteWords.AddResult, val kind: Kind?, val rules: Rules)

    /**
     * Adds [raw] to the list that fits it: a single word goes to words, anything longer to phrases,
     * regardless of which "Add" button the user pressed (the caller can tell them via [Added.kind]).
     */
    fun add(rules: Rules, raw: String): Added {
        val kind = kindOf(raw) ?: return Added(MuteWords.AddResult.EMPTY, null, rules)
        if (contains(rules, raw)) return Added(MuteWords.AddResult.DUPLICATE, kind, rules)
        return when (kind) {
            Kind.WORD -> {
                val (r, updated) = words.add(rules.words, raw)
                Added(r, kind, rules.copy(words = updated))
            }
            Kind.PHRASE -> {
                val (r, updated) = phrases.add(rules.phrases, raw)
                Added(r, kind, rules.copy(phrases = updated))
            }
        }
    }

    fun contains(rules: Rules, raw: String): Boolean =
        words.contains(rules.words, raw) || phrases.contains(rules.phrases, raw)

    fun remove(rules: Rules, raw: String): Rules =
        Rules(words.remove(rules.words, raw), phrases.remove(rules.phrases, raw))

    /** Adds [raw] if absent (to the list that fits it), removes it from either list if present. */
    fun toggle(rules: Rules, raw: String): Rules =
        if (contains(rules, raw)) remove(rules, raw) else add(rules, raw).rules

    /**
     * Cleans stored lists: tidies, de-duplicates, caps, and moves misfiled entries (a multi-word
     * "word" becomes a phrase and vice versa) so every rule lives in the list that matches its kind.
     */
    fun normalize(rules: Rules): Rules {
        val all = rules.words + rules.phrases
        val w = all.filter { kindOf(it) == Kind.WORD }
        val p = all.filter { kindOf(it) == Kind.PHRASE }
        return Rules(words.clean(w), phrases.clean(p))
    }
}
