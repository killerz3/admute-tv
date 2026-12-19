package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdMatcherTest {

    private val matcher = AdMatcher()
    private val anywhereMatcher = AdMatcher(matchStandaloneAdAnywhere = true)

    private fun assertMatches(text: String, m: AdMatcher = matcher) {
        val result = m.match(text)
        assertTrue("Expected a match for \"$text\"", result.matched)
        assertNotNull("Match for \"$text\" should carry text", result.matchedText)
        assertNotNull("Match for \"$text\" should carry a reason", result.reason)
    }

    private fun assertNoMatch(text: String?, m: AdMatcher = matcher) {
        val result = m.match(text)
        assertFalse("Expected no match for \"$text\" but got ${result.matchedText}", result.matched)
        assertNull(result.matchedText)
        assertNull(result.reason)
    }

    // ---- standalone "Ad" ----

    @Test
    fun matchesStandaloneAdInAnyCase() {
        assertMatches("Ad")
        assertMatches("AD")
        assertMatches("ad")
        assertMatches("Ads")
        assertMatches("ADS")
    }

    @Test
    fun matchesStandaloneAdWithWhitespaceAndPunctuation() {
        assertMatches("  Ad  ")
        assertMatches("Ad.")
        assertMatches("Ad:")
        assertMatches("\tAd\n")
    }

    @Test
    fun matchedTextForStandaloneAdIsTheLine() {
        assertEquals("Ad", matcher.match("  Ad ").matchedText)
    }

    @Test
    fun matchesAdOnItsOwnLineInMultilineText() {
        assertMatches("Now playing\nAd\nSettings")
        assertMatches("Home\r\nAd 1 of 2\r\nSearch")
    }

    @Test
    fun matchesAdWithNonBreakingSpace() {
        assertMatches("Ad 1 of 2")
        assertMatches(" Ad ")
    }

    // ---- structured badges ----

    @Test
    fun matchesCounterBadges() {
        assertMatches("Ad 1 of 2")
        assertMatches("Ad 1/3")
        assertMatches("AD 2 OF 3")
        assertMatches("Ad 1 / 3")
        assertMatches("Ad1/3")
    }

    @Test
    fun matchesTimerBadges() {
        assertMatches("Ad · 0:15")
        assertMatches("Ad: 0:30")
        assertMatches("Ad • 0:15")
        assertMatches("Ad - 0:15")
        assertMatches("Ad | 1:05")
        assertMatches("Ad 0:15")
        assertMatches("Ad · 15s")
    }

    @Test
    fun matchesCounterPlusTimerBadge() {
        assertMatches("Ad 1 of 2 · 0:15")
    }

    @Test
    fun matchesReversedBadge() {
        assertMatches("1 of 2 · Ad")
        assertMatches("1/2 Ad")
        assertMatches("0:15 · Ad")
    }

    @Test
    fun badgeMatchedTextIsPreserved() {
        assertEquals("Ad 1 of 2", matcher.match("Ad 1 of 2").matchedText)
    }

    // ---- unambiguous phrases ----

    @Test
    fun matchesSponsored() {
        assertMatches("Sponsored")
        assertMatches("SPONSORED")
        assertMatches("Sponsored · Learn more")
    }

    @Test
    fun matchesSkipAd() {
        assertMatches("Skip Ad")
        assertMatches("Skip Ads")
        assertMatches("skip ad")
        assertMatches("SKIP ADS")
    }

    @Test
    fun matchesAdvertisement() {
        assertMatches("Advertisement")
        assertMatches("ADVERTISEMENT")
    }

    @Test
    fun matchesBreakPhrases() {
        assertMatches("Ad break")
        assertMatches("Ad Break")
        assertMatches("Commercial break")
        assertMatches("COMMERCIAL BREAK")
    }

    @Test
    fun matchesWhyThisAd() {
        assertMatches("Why this ad")
        assertMatches("Why this ad?")
    }

    @Test
    fun matchesVideoWillPlayAfterAd() {
        assertMatches("Video will play after ad")
        assertMatches("Your video will play after ads")
        assertMatches("Video will play after the ad")
    }

    @Test
    fun matchesVideoWillResume() {
        assertMatches("Your video will resume")
        assertMatches("Your video will resume after the break")
    }

    @Test
    fun matchesPaidPromotion() {
        assertMatches("Paid promotion")
        assertMatches("Includes paid promotion")
    }

    @Test
    fun matchesPhraseInsideLongerText() {
        assertMatches("Your video will resume in a moment, thanks for watching")
    }

    @Test
    fun phraseSplitAcrossLinesStillMatches() {
        assertMatches("Skip\nAd")
    }

    // ---- false positives that must be rejected ----

    @Test
    fun rejectsWordsContainingAd() {
        assertNoMatch("bad")
        assertNoMatch("glad")
        assertNoMatch("add")
        assertNoMatch("Add")
        assertNoMatch("made")
        assertNoMatch("administration")
        assertNoMatch("Shadow")
        assertNoMatch("400 A.D.")
    }

    @Test
    fun rejectsOtherWordsStartingWithAd() {
        assertNoMatch("Add to list")
        assertNoMatch("Adventure")
        assertNoMatch("Adele")
        assertNoMatch("Radio")
        assertNoMatch("Header")
        assertNoMatch("Download")
        assertNoMatch("Ad Astra")
    }

    @Test
    fun rejectsLongProseContainingAd() {
        assertNoMatch("I had a bad ad experience with the administration yesterday")
        assertNoMatch("The ad plays now")
        assertNoMatch("She said it was a glad day and made an ad hoc plan to add more")
    }

    @Test
    fun rejectsNearMissBreakPhrases() {
        assertNoMatch("Bad break")
        assertNoMatch("Radio break")
        assertNoMatch("Shadow break")
    }

    @Test
    fun rejectsPartialSkipAndOtherUiText() {
        assertNoMatch("Skip")
        assertNoMatch("Skip intro")
        assertNoMatch("Settings")
        assertNoMatch("Loading")
    }

    @Test
    fun rejectsNullEmptyAndBlank() {
        assertNoMatch(null)
        assertNoMatch("")
        assertNoMatch("   ")
        assertNoMatch("\n\t ")
    }

    // ---- matchStandaloneAdAnywhere ----

    @Test
    fun anywhereModeMatchesStandaloneAdTokenInProse() {
        assertMatches("The ad plays now", anywhereMatcher)
        assertMatches("I had a bad ad experience with the administration yesterday", anywhereMatcher)
        assertMatches("Watch this AD now", anywhereMatcher)
        assertMatches("This is an ad.", anywhereMatcher)
        assertMatches("Ads everywhere", anywhereMatcher)
    }

    @Test
    fun anywhereModeStillRejectsWordsContainingAd() {
        assertNoMatch("bad", anywhereMatcher)
        assertNoMatch("glad", anywhereMatcher)
        assertNoMatch("add", anywhereMatcher)
        assertNoMatch("made", anywhereMatcher)
        assertNoMatch("administration", anywhereMatcher)
        assertNoMatch("Shadow", anywhereMatcher)
        assertNoMatch("400 A.D.", anywhereMatcher)
        assertNoMatch("She was glad to add a Shadow made by the administration", anywhereMatcher)
    }

    @Test
    fun anywhereModeStillMatchesNormalCases() {
        assertMatches("Ad", anywhereMatcher)
        assertMatches("Ad 1 of 2", anywhereMatcher)
        assertMatches("Sponsored", anywhereMatcher)
    }

    // ---- custom keywords ----

    @Test
    fun customKeywordsMatchCaseInsensitively() {
        val m = AdMatcher(customKeywords = setOf("Promo", "buy now"))
        assertMatches("PROMO CODE", m)
        assertMatches("Hurry, Buy Now!", m)
        assertMatches("promo", m)
    }

    @Test
    fun customKeywordsAreTrimmedAndBlankOnesIgnored() {
        val m = AdMatcher(customKeywords = setOf("  Buy Now  ", "", "   "))
        assertMatches("buy now!", m)
        assertNoMatch("hello world", m)
        assertNoMatch("Settings", m)
    }

    @Test
    fun customKeywordMatchReportsKeywordAndReason() {
        val m = AdMatcher(customKeywords = setOf("Promo"))
        val result = m.match("Big PROMO today")
        assertTrue(result.matched)
        assertEquals("promo", result.matchedText)
        assertNotNull(result.reason)
    }

    @Test
    fun customKeywordsDoNotDisableBuiltInMatching() {
        val m = AdMatcher(customKeywords = setOf("promo"))
        assertMatches("Ad 1 of 2", m)
        assertMatches("Skip Ads", m)
        assertNoMatch("bad", m)
    }

    @Test
    fun noCustomKeywordsDoesNotMatchUnrelatedText() {
        assertNoMatch("promo")
        assertNoMatch("buy now")
    }

    // ---- custom keywords: whole-word / phrase boundaries ----

    @Test
    fun shortCustomKeywordsDoNotMatchInsideLongerWords() {
        val m = AdMatcher(customKeywords = setOf("ad", "spot", "buy", "promo"))
        assertNoMatch("Shadow", m)
        assertNoMatch("Spotlight on the city", m)
        assertNoMatch("Buying guide", m)
        assertNoMatch("Promotion ends soon", m)
        assertNoMatch("Hotspot", m)
        assertNoMatch("Nobuy", m)
    }

    @Test
    fun shortCustomKeywordsMatchAsWholeWords() {
        val m = AdMatcher(customKeywords = setOf("spot", "buy", "promo"))
        assertMatches("Our sponsor spot", m)
        assertMatches("BUY today", m)
        assertMatches("(promo)", m)
        assertMatches("Promo: 20% off", m)
        assertMatches("promo-code inside", m)
    }

    @Test
    fun multiWordPhrasesMatchWithFlexibleWhitespace() {
        val m = AdMatcher(customKeywords = setOf("Buy now", "Up next", "Paid Partnership"))
        assertMatches("Buy   now", m)
        assertMatches("UP NEXT: the news", m)
        assertMatches("Includes Paid\nPartnership", m)
        assertMatches("Buy\u00A0now", m)
        assertNoMatch("Buy nowhere", m)
        assertNoMatch("Setup next", m)
        assertNoMatch("Buy", m)
    }

    @Test
    fun customKeywordsWithRegexMetacharactersAreLiteral() {
        val m = AdMatcher(customKeywords = setOf("C++ deal", "(sponsor)", "50% off", "a.b"))
        assertMatches("Today's C++ deal!", m)
        assertMatches("Message (Sponsor) here", m)
        assertMatches("Now 50% off", m)
        assertMatches("a.b", m)
        assertNoMatch("axb", m)
        assertNoMatch("Cpp deal", m)
    }

    @Test
    fun customKeywordsMatchNonLatinLettersWithBoundaries() {
        val m = AdMatcher(customKeywords = setOf("Werbung", "реклама"))
        assertMatches("WERBUNG", m)
        assertMatches("Это РЕКЛАМА", m)
        assertNoMatch("Werbungen", m)
        assertNoMatch("рекламаx", m)
    }

    @Test
    fun customKeywordNextToDigitIsNotAWordBoundary() {
        val m = AdMatcher(customKeywords = setOf("spot"))
        assertNoMatch("spot2", m)
        assertNoMatch("2spot", m)
        assertMatches("spot 2", m)
    }

    @Test
    fun keywordRegexHelpersNormalise() {
        assertEquals("buy now", AdMatcher.normalizeKeyword("  Buy \t  NOW "))
        assertEquals("", AdMatcher.normalizeKeyword("   "))
        assertTrue(AdMatcher.keywordRegex("buy now").containsMatchIn("BUY NOW"))
        assertFalse(AdMatcher.keywordRegex("ad").containsMatchIn("shadow"))
    }

    @Test
    fun duplicateCustomKeywordsInDifferentCaseAreHarmless() {
        val m = AdMatcher(customKeywords = setOf("Promo", "PROMO", "promo "))
        assertEquals("promo", m.match("promo time").matchedText)
    }

    // ---- result shape ----

    @Test
    fun noMatchResultIsFullyNull() {
        val r = matcher.match("Settings")
        assertFalse(r.matched)
        assertNull(r.matchedText)
        assertNull(r.reason)
    }

    @Test
    fun matchedTextIsClippedForVeryLongPhraseHits() {
        val long = "Sponsored " + "x".repeat(500)
        val r = matcher.match(long)
        assertTrue(r.matched)
        assertTrue((r.matchedText ?: "").length <= 60)
    }

    @Test
    fun matchResultDefaultsAreNull() {
        val r = MatchResult(true)
        assertTrue(r.matched)
        assertNull(r.matchedText)
        assertNull(r.reason)
    }

    // ---- "Never Mute" rules: negative words & negative full phrases ----

    private val negative = AdMatcher(
        customKeywords = setOf("Promo", "Up Next"),
        negativeWords = setOf("Trailer", "Recap", "Live"),
        negativePhrases = setOf("Ad Astra", "Skip Intro", "Next Episode")
    )

    private fun assertSuppressed(text: String, rule: String, m: AdMatcher = negative) {
        val r = m.match(text)
        assertFalse("Expected \"$text\" to be suppressed", r.matched)
        assertNull(r.matchedText)
        assertEquals(rule, r.suppressedBy)
        assertTrue(m.isSuppressed(text))
    }

    @Test
    fun noNegativeRulesMeansNothingIsSuppressed() {
        assertFalse(matcher.hasNegativeRules)
        assertFalse(matcher.isSuppressed("Ad Astra"))
        assertNull(matcher.suppressionFor("Skip Intro"))
        assertNull(matcher.match("Ad").suppressedBy)
        assertTrue(negative.hasNegativeRules)
    }

    @Test
    fun negativePhraseBeatsStandaloneAdLine() {
        // Accessibility nodes often split a title over lines: "Ad" alone would otherwise mute.
        assertSuppressed("Ad\nAstra", "ad astra")
        assertSuppressed("Watch AD ASTRA tonight", "ad astra")
    }

    @Test
    fun negativeWordBeatsBuiltInBadgesAndPhrases() {
        assertSuppressed("Trailer\nAd 1 of 2", "trailer")
        assertSuppressed("Sponsored · Recap", "recap")
        assertSuppressed("LIVE\nSkip Ad", "live")
    }

    @Test
    fun negativeRulesBeatCustomMuteWords() {
        assertSuppressed("Promo trailer", "trailer")
        assertSuppressed("Up Next: Next Episode", "next episode")
        assertTrue(negative.match("Promo").matched)
        assertTrue(negative.match("Up next").matched)
    }

    @Test
    fun negativeWordsMatchWholeWordsOnly() {
        // "Live" must not block "Delivery", "Lively" or "Olive".
        assertTrue(negative.match("Delivery\nAd").matched)
        assertFalse(negative.isSuppressed("Lively"))
        assertTrue(negative.match("Olive Garden\nAd").matched)
        assertTrue(negative.match("Recapture\nAd").matched)
        assertFalse(negative.isSuppressed("Trailers"))
        assertTrue(negative.isSuppressed("trailer!"))
        assertTrue(negative.isSuppressed("(Live)"))
    }

    @Test
    fun negativePhrasesNeedTheWholePhrase() {
        assertTrue(negative.match("Skip\nAd").matched)
        assertTrue(negative.match("Astra\nAd").matched)
        assertFalse(negative.isSuppressed("Next ep"))
        assertFalse(negative.isSuppressed("Skip Introduction"))
        assertFalse(negative.isSuppressed("Bad Astra"))
    }

    @Test
    fun negativePhrasesTolerateWhitespaceLineBreaksAndSeparators() {
        assertSuppressed("Skip   Intro", "skip intro")
        assertSuppressed("SKIP\r\nINTRO", "skip intro")
        assertSuppressed("Skip\u00A0Intro", "skip intro")
        assertSuppressed("Next-Episode", "next episode")
        assertSuppressed("Next \u00B7 Episode", "next episode")
        assertSuppressed("Next\u2014Episode", "next episode")
    }

    @Test
    fun negativeRuleInputIsNormalised() {
        val m = AdMatcher(negativeWords = setOf("  TRAILER  ", ""), negativePhrases = setOf(" skip \n intro ", "   "))
        assertTrue(m.isSuppressed("Trailer"))
        assertTrue(m.isSuppressed("Skip Intro"))
        assertFalse(m.isSuppressed(""))
        assertFalse(m.isSuppressed(null))
        assertFalse(m.isSuppressed("   \n  "))
    }

    @Test
    fun negativeRulesWithRegexCharactersAreLiteral() {
        val m = AdMatcher(negativeWords = setOf("C++"), negativePhrases = setOf("Don't Skip (Live)"))
        assertTrue(m.isSuppressed("C++ Ad"))
        assertFalse(m.isSuppressed("C Ad"))
        assertTrue(m.isSuppressed("Don\u2019t skip (live)"))
        assertTrue(m.match("Ad").matched)
    }

    @Test
    fun unrelatedTextStillMatchesNormally() {
        assertTrue(negative.match("Ad 1 of 2").matched)
        assertTrue(negative.match("Skip Ads").matched)
        assertNull(negative.match("Ad 1 of 2").suppressedBy)
        assertNoMatch("Episode 3", negative)
    }
}
