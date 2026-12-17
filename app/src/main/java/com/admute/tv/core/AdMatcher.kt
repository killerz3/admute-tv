package com.admute.tv.core

import java.util.Locale

/**
 * Result of running [AdMatcher.match] over a piece of on-screen text.
 */
data class MatchResult(
    val matched: Boolean,
    val matchedText: String? = null,
    val reason: String? = null,
    /** Set when the text looked like an ad (or was scanned) but a "Never Mute" rule blocked it. */
    val suppressedBy: String? = null
) {
    companion object {
        val NO_MATCH = MatchResult(matched = false)
    }
}

/**
 * Decides whether a piece of on-screen text (accessibility node text or an OCR block) looks like
 * an ad indicator.
 *
 * Matching is deliberately conservative: the bare word "ad" is only accepted when it makes up an
 * entire line (optionally with a counter / timer such as "Ad 1 of 2" or "Ad · 0:15"), never as a
 * substring of ordinary words ("bad", "glad", "add", "administration"...) or inside prose.
 * Set [matchStandaloneAdAnywhere] to also accept a free-standing "ad" token anywhere in the text.
 *
 * Custom keywords use the same boundary rule: they match as whole words or phrases, never as part
 * of a longer word (see [keywordRegex]).
 *
 * "Never Mute" rules ([IgnoreRules]) always win: if a negative word or negative full phrase appears
 * in the text, [match] returns no match (with [MatchResult.suppressedBy] set), even when the same
 * text also contains a built-in ad label or a custom mute word.
 */
class AdMatcher(
    customKeywords: Set<String> = emptySet(),
    private val matchStandaloneAdAnywhere: Boolean = false,
    negativeWords: Set<String> = emptySet(),
    negativePhrases: Set<String> = emptySet()
) {
    /** Normalised keyword (lower-case, single spaces) paired with its boundary-aware regex. */
    private val keywords: List<Pair<String, Regex>> = customKeywords
        .map { normalizeKeyword(it) }
        .filter { it.isNotEmpty() }
        .distinct()
        .map { it to keywordRegex(it) }

    /** Negative words and phrases (normalised) with their boundary-aware regexes, words first. */
    private val negatives: List<Pair<String, Regex>> =
        (negativeWords.map { normalizeKeyword(it) }.filter { it.isNotEmpty() }.distinct().map { it to phraseRegex(it) } +
            negativePhrases.map { normalizeKeyword(it) }.filter { it.isNotEmpty() }.distinct().map { it to phraseRegex(it) })
            .distinctBy { it.first }

    /** True when at least one "Never Mute" rule is configured. */
    val hasNegativeRules: Boolean get() = negatives.isNotEmpty()

    /** True if a negative word or negative full phrase appears anywhere in [rawText]. */
    fun isSuppressed(rawText: String?): Boolean = suppressionFor(rawText) != null

    /** The (normalised) negative rule found in [rawText], or null when none applies. */
    fun suppressionFor(rawText: String?): String? {
        if (negatives.isEmpty() || rawText.isNullOrBlank()) return null
        val lines = splitLines(rawText)
        if (lines.isEmpty()) return null
        return suppressionIn(lines.joinToString(" "))
    }

    private fun suppressionIn(joined: String): String? {
        if (negatives.isEmpty()) return null
        val text = joined.replace(APOSTROPHES, "'")
        return negatives.firstOrNull { (_, regex) -> regex.containsMatchIn(text) }?.first
    }

    fun match(rawText: String?): MatchResult {
        if (rawText.isNullOrBlank()) return MatchResult.NO_MATCH

        val lines = splitLines(rawText)
        if (lines.isEmpty()) return MatchResult.NO_MATCH
        val joined = lines.joinToString(" ")

        // 0. "Never Mute" rules are checked before anything can match.
        suppressionIn(joined)?.let { rule -> return MatchResult(matched = false, suppressedBy = rule) }

        // 1. User supplied keywords: whole words / phrases only, case-insensitive. "spot" does not
        //    match "spotlight", "buy now" matches "Buy  Now!" and a phrase split across lines.
        for ((keyword, regex) in keywords) {
            if (regex.containsMatchIn(joined)) {
                return MatchResult(true, keyword, REASON_CUSTOM)
            }
        }

        // 2. Unambiguous phrases, accepted anywhere in the text.
        for (phrase in PHRASES) {
            val found = phrase.regex.find(joined)
            if (found != null) {
                return MatchResult(true, clip(found.value), phrase.reason)
            }
        }

        // 3. Whole-line "Ad" / "Ads" and structured badges.
        for (line in lines) {
            if (STANDALONE_AD.matches(line)) {
                return MatchResult(true, clip(line), REASON_STANDALONE)
            }
            if (BADGES.any { it.matches(line) }) {
                return MatchResult(true, clip(line), REASON_BADGE)
            }
        }

        // 4. Optional: free-standing "ad" token anywhere (off by default, noisy in prose).
        if (matchStandaloneAdAnywhere) {
            val found = AD_TOKEN.find(joined)
            if (found != null) {
                return MatchResult(true, clip(found.value), REASON_ANYWHERE)
            }
        }

        return MatchResult.NO_MATCH
    }

    private fun splitLines(rawText: String): List<String> = rawText
        .replace(EXOTIC_SPACES, " ")
        .split(LINE_BREAKS)
        .map { it.replace(SPACE_RUNS, " ").trim() }
        .filter { it.isNotEmpty() }

    private fun clip(s: String): String = if (s.length <= MAX_MATCHED_TEXT) s else s.substring(0, MAX_MATCHED_TEXT)

    private class Phrase(val regex: Regex, val reason: String)

    companion object {
        private const val MAX_MATCHED_TEXT = 60

        /** Trims, lower-cases and collapses inner whitespace; "" for blank input. */
        fun normalizeKeyword(raw: String): String =
            raw.replace(EXOTIC_SPACES, " ").trim().replace(ANY_SPACE_RUN, " ").lowercase(Locale.ROOT)

        /**
         * Case-insensitive regex for a (normalised) custom keyword. The keyword is quoted, so regex
         * metacharacters like `+`, `(` or `$` are literal; words are joined by `\s+`; and the whole
         * phrase must not be glued to a letter or digit on either side:
         * `(?<![\p{L}\p{N}])<escaped words joined by \s+>(?![\p{L}\p{N}])`.
         */
        fun keywordRegex(keyword: String): Regex {
            val body = keyword.trim().split(ANY_SPACE_RUN).filter { it.isNotEmpty() }
                .joinToString("\\s+") { Regex.escape(it) }
            return Regex("(?<![\\p{L}\\p{N}])$body(?![\\p{L}\\p{N}])", IC)
        }

        /**
         * Case-insensitive regex for a (normalised) negative full phrase: like [keywordRegex], but
         * the words may be separated by whitespace / line breaks, dashes, middle dots or bullets,
         * and curly apostrophes are treated as straight ones.
         */
        fun phraseRegex(phrase: String): Regex {
            val body = phrase.replace(APOSTROPHES, "'").trim().split(ANY_SPACE_RUN).filter { it.isNotEmpty() }
                .joinToString(PHRASE_GAP) { Regex.escape(it) }
            return Regex("(?<![\\p{L}\\p{N}])$body(?![\\p{L}\\p{N}])", IC)
        }

        private const val PHRASE_GAP = "[\\s\\-\\u2013\\u2014\\u00B7\\u2022]+"
        private val APOSTROPHES = Regex("[\\u2018\\u2019\\u02BC\\u0060]")

        private const val REASON_CUSTOM = "custom keyword"
        private const val REASON_STANDALONE = "standalone ad label"
        private const val REASON_BADGE = "ad badge"
        private const val REASON_ANYWHERE = "ad token in text"

        private val IC = setOf(RegexOption.IGNORE_CASE)

        // NBSP, thin/zero-width spaces etc. -> plain space.
        private val EXOTIC_SPACES = Regex("[\\u00A0\\u2000-\\u200B\\u202F\\u205F\\u3000]")
        private val LINE_BREAKS = Regex("\\r\\n|\\r|\\n")
        private val SPACE_RUNS = Regex("[ \\t]+")
        private val ANY_SPACE_RUN = Regex("\\s+")

        // Separators seen between badge parts: : middle-dot bullet | hyphen en-dash em-dash
        private const val SEP = "[:\\u00B7\\u2022|\\-\\u2013\\u2014]"
        private const val TIME = "\\d{1,2}:\\d{2}"
        private const val COUNT = "\\d+\\s*(?:of|/)\\s*\\d+"

        private val PHRASES: List<Phrase> = listOf(
            Phrase(Regex("\\bsponsored\\b", IC), "sponsored label"),
            Phrase(Regex("\\bskip\\s+ads?\\b", IC), "skip ad button"),
            Phrase(Regex("\\badvertisements?\\b", IC), "advertisement label"),
            Phrase(Regex("\\bad\\s+break\\b", IC), "ad break"),
            Phrase(Regex("\\bcommercial\\s+break\\b", IC), "commercial break"),
            Phrase(Regex("\\bwhy\\s+this\\s+ad\\b", IC), "why this ad"),
            Phrase(Regex("\\bvideo\\s+will\\s+play\\s+after\\s+(?:the\\s+)?ads?\\b", IC), "video will play after ad"),
            Phrase(Regex("\\byour\\s+video\\s+will\\s+resume\\b", IC), "video will resume"),
            Phrase(Regex("\\bpaid\\s+promotion\\b", IC), "paid promotion")
        )

        // Entire line is just "Ad" / "Ads" (trailing punctuation tolerated).
        private val STANDALONE_AD = Regex("ads?[\\s.!:\\u00B7\\u2022|]*", IC)

        // Entire line is a structured ad badge. Each is matched with Regex.matches (full match).
        private val BADGES: List<Regex> = listOf(
            // "Ad 1 of 2", "Ad 1/3", "Ad 1 of 2 · 0:15"
            Regex("ads?\\s*$SEP?\\s*$COUNT(?:\\s*$SEP?\\s*$TIME)?", IC),
            // "Ad · 0:15", "Ad: 0:30", "Ad 0:15"
            Regex("ads?\\s*$SEP?\\s*$TIME", IC),
            // "Ad · 15s"
            Regex("ads?\\s*$SEP?\\s*\\d{1,3}\\s*(?:s|sec|secs|seconds)", IC),
            // "1 of 2 · Ad"
            Regex("$COUNT\\s*$SEP?\\s*ads?", IC),
            // "0:15 · Ad"
            Regex("$TIME\\s*$SEP\\s*ads?", IC)
        )

        // A free-standing ad/ads token (not glued to letters or digits; "A.D." has no such token).
        private val AD_TOKEN = Regex("(?<![\\p{L}\\p{N}])ads?(?![\\p{L}\\p{N}])", IC)
    }
}

/**
 * Collects the texts of one scan pass (accessibility nodes or OCR text blocks) and decides the
 * pass's single [MatchResult], honouring the "Never Mute" [scope]:
 *
 * - [IgnoreRules.Scope.SAME_TEXT]: a rule only blocks the text it appears in; the first other text
 *   that matches wins, and [offer] returns true as soon as the pass is decided.
 * - [IgnoreRules.Scope.WHOLE_SCREEN]: a rule anywhere blocks the whole pass, so the pass is only
 *   decided early by a rule hit (every text must be seen before a match can be trusted).
 */
class ScanPass(private val matcher: AdMatcher, private val scope: IgnoreRules.Scope = IgnoreRules.Scope.DEFAULT) {

    private var firstMatch: MatchResult? = null
    private var suppressedBy: String? = null

    /** Feeds one text; returns true once the result can no longer change (callers may stop). */
    fun offer(text: String?): Boolean {
        if (isDecided()) return true
        if (text.isNullOrBlank()) return false
        val r = matcher.match(text)
        if (r.suppressedBy != null && suppressedBy == null) suppressedBy = r.suppressedBy
        if (r.matched && firstMatch == null) firstMatch = r
        return isDecided()
    }

    fun isDecided(): Boolean = when (scope) {
        IgnoreRules.Scope.SAME_TEXT -> firstMatch != null
        IgnoreRules.Scope.WHOLE_SCREEN -> suppressedBy != null
    }

    fun result(): MatchResult {
        val match = firstMatch
        return when {
            scope == IgnoreRules.Scope.WHOLE_SCREEN && suppressedBy != null ->
                MatchResult(matched = false, suppressedBy = suppressedBy)
            match != null -> match
            else -> MatchResult(matched = false, suppressedBy = suppressedBy)
        }
    }
}
