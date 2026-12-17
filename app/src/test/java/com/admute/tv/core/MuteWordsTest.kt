package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteWordsTest {

    @Test
    fun tidyCollapsesWhitespaceAndTrims() {
        assertEquals("Buy now", MuteWords.tidy("  Buy \t\n now  "))
        assertEquals("Up next", MuteWords.tidy("Up next"))
        assertEquals("", MuteWords.tidy("   "))
        assertEquals(MuteWords.MAX_LENGTH, MuteWords.tidy("x".repeat(100)).length)
    }

    @Test
    fun cleanDropsBlanksAndCaseInsensitiveDuplicates() {
        val cleaned = MuteWords.clean(listOf("Promo", "promo", " PROMO ", "", "  ", "Sponsor"))
        assertEquals(listOf("Promo", "Sponsor"), cleaned.toList())
    }

    @Test
    fun cleanCapsTheWordCount() {
        val many = (1..100).map { "word$it" }
        assertEquals(MuteWords.MAX_WORDS, MuteWords.clean(many).size)
    }

    @Test
    fun addReportsEveryOutcome() {
        val (added, words) = MuteWords.add(setOf("Promo"), "  Buy  now ")
        assertEquals(MuteWords.AddResult.ADDED, added)
        assertTrue("Buy now" in words)

        assertEquals(MuteWords.AddResult.DUPLICATE, MuteWords.add(words, "PROMO").first)
        assertEquals(MuteWords.AddResult.EMPTY, MuteWords.add(words, "   ").first)

        val full = (1..MuteWords.MAX_WORDS).map { "w$it" }.toSet()
        val (limit, unchanged) = MuteWords.add(full, "another")
        assertEquals(MuteWords.AddResult.LIMIT_REACHED, limit)
        assertEquals(full, unchanged)
    }

    @Test
    fun removeAndToggleIgnoreCase() {
        val words = setOf("Promo", "Up Next")
        assertEquals(setOf("Up Next"), MuteWords.remove(words, "PROMO"))
        assertEquals(setOf("Promo"), MuteWords.toggle(words, "up next"))
        assertEquals(setOf("Promo", "Up Next", "Sponsor"), MuteWords.toggle(words, "Sponsor"))
        assertTrue(MuteWords.contains(words, " promo "))
        assertFalse(MuteWords.contains(words, "promotion"))
    }

    @Test
    fun suggestionsAreDistinctAndValid() {
        assertEquals(MuteWords.SUGGESTIONS.size, MuteWords.clean(MuteWords.SUGGESTIONS).size)
        assertTrue(MuteWords.SUGGESTIONS.containsAll(listOf("Promo", "Commercial", "Sponsor", "Paid Partnership", "Up Next")))
    }

    @Test
    fun sortedIsCaseInsensitive() {
        assertEquals(listOf("apple", "Banana", "cherry"), MuteWords.sorted(setOf("cherry", "Banana", "apple")))
    }

    @Test
    fun suggestionsWorkWithTheMatcher() {
        val m = AdMatcher(customKeywords = MuteWords.SUGGESTIONS.toSet())
        assertTrue(m.match("Up Next: Evening News").matched)
        assertTrue(m.match("Includes Paid Partnership").matched)
        assertFalse(m.match("Promotional rates").matched)
        assertFalse(m.match("Sponsorship").matched)
    }
}
