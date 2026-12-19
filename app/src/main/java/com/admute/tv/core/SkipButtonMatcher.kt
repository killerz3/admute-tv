package com.admute.tv.core

import java.util.Locale

/**
 * Recognises a ready-to-press "Skip Ad" button from its text / content description (pure Kotlin,
 * JVM unit-testable). Used by the Auto-Skip feature of the Accessibility detector.
 *
 * Deliberately a short allow-list rather than "anything starting with Skip":
 * - [Kind.EXPLICIT]: "Skip Ad", "Skip Ads", "Skip Ad >", "Skip Ad in 0s"… The label itself says
 *   it skips an ad, so it is safe to press whenever playback is active.
 * - [Kind.GENERIC]: "Skip", "Skip >", "Skip in 0"… Many players (YouTube TV) label the ad skip
 *   button just "Skip", but so might other buttons, so these are only pressed when an ad is
 *   already detected on screen or by the MediaSession detector.
 *
 * Everything else is rejected: running countdowns ("Skip in 5", "Skip ad in 4s", "You can skip to
 * video in 3") and non-ad skips ("Skip Intro", "Skip Recap", "Skip Credits", "Skip 10s"…). A label
 * blocked by the user's "Never Mute" rules is never pressed either.
 */
object SkipButtonMatcher {

    enum class Kind { EXPLICIT, GENERIC }

    /** Trailing arrows / chevrons / play-next glyphs that decorate skip buttons. */
    private val DECORATION = Regex("[\\s>›»→▶▸►⏭❯|]+$")
    private val LEADING_DECORATION = Regex("^[\\s⏭▶▸►]+")
    private val EXOTIC_SPACES = Regex("[\\u00A0\\u2000-\\u200B\\u202F\\u205F\\u3000]")
    private val SPACE_RUN = Regex("\\s+")

    // "in 0", "in 0s", "in 0 sec", "in 0 seconds", "in 0:00"
    private const val ZERO = "\\s+in\\s+0+(?::0+)?\\s*(?:s|sec|secs|seconds)?"
    private val EXPLICIT = Regex("skip\\s+ads?(?:$ZERO)?")
    private val GENERIC = Regex("skip(?:$ZERO)?")

    /** Lower-case, single-spaced label with decorations removed ("" for blank input). */
    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.replace(EXOTIC_SPACES, " ")
            .replace(LEADING_DECORATION, "")
            .replace(DECORATION, "")
            .replace(SPACE_RUN, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    /** What kind of skip-ad button [label] is, or null when it must not be pressed. */
    fun classify(label: String?): Kind? {
        val text = normalize(label)
        if (text.isEmpty()) return null
        return when {
            EXPLICIT.matches(text) -> Kind.EXPLICIT
            GENERIC.matches(text) -> Kind.GENERIC
            else -> null
        }
    }

    /**
     * True if a button labelled [label] should be pressed now.
     *
     * @param adDetected an ad is already detected (this scan matched, the MediaSession detector
     *   reports an ad, or AdMute is muting one); required for [Kind.GENERIC] labels.
     * @param matcher applies the user's "Never Mute" rules to the label itself.
     * @param screenSuppressed a "Never Mute" rule with Whole Screen scope blocked this screen.
     */
    fun shouldClick(
        label: String?,
        adDetected: Boolean,
        matcher: AdMatcher? = null,
        screenSuppressed: Boolean = false
    ): Boolean {
        if (screenSuppressed) return false
        val kind = classify(label) ?: return false
        if (matcher != null && matcher.isSuppressed(label)) return false
        return when (kind) {
            Kind.EXPLICIT -> true
            Kind.GENERIC -> adDetected
        }
    }
}
