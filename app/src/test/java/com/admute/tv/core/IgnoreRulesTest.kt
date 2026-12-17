package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IgnoreRulesTest {

    private val empty = IgnoreRules.Rules()

    // ---- classification ----

    @Test
    fun kindOfClassifiesWordsAndPhrases() {
        assertEquals(IgnoreRules.Kind.WORD, IgnoreRules.kindOf("Trailer"))
        assertEquals(IgnoreRules.Kind.WORD, IgnoreRules.kindOf("  Recap  "))
        assertEquals(IgnoreRules.Kind.PHRASE, IgnoreRules.kindOf("Skip Intro"))
        assertEquals(IgnoreRules.Kind.PHRASE, IgnoreRules.kindOf("Next\n  Episode"))
        assertEquals(IgnoreRules.Kind.PHRASE, IgnoreRules.kindOf("Ad Astra"))
        assertNull(IgnoreRules.kindOf(""))
        assertNull(IgnoreRules.kindOf(" \t\n "))
    }

    @Test
    fun suggestionsCoverTvPresetsAndAreValid() {
        for (s in listOf("Skip Intro", "Next Episode", "Recap", "Ad Astra", "Live")) {
            assertTrue(s, IgnoreRules.SUGGESTIONS.contains(s))
        }
        assertEquals(IgnoreRules.SUGGESTIONS.size, IgnoreRules.SUGGESTIONS.map { it.lowercase() }.toSet().size)
        IgnoreRules.SUGGESTIONS.forEach { assertTrue(it, IgnoreRules.kindOf(it) != null) }
    }

    // ---- add ----

    @Test
    fun addRoutesByKindRegardlessOfButton() {
        val a = IgnoreRules.add(empty, "Trailer")
        assertEquals(MuteWords.AddResult.ADDED, a.result)
        assertEquals(IgnoreRules.Kind.WORD, a.kind)
        assertEquals(setOf("Trailer"), a.rules.words)
        assertTrue(a.rules.phrases.isEmpty())

        val b = IgnoreRules.add(a.rules, "  Skip   Intro ")
        assertEquals(IgnoreRules.Kind.PHRASE, b.kind)
        assertEquals(setOf("Skip Intro"), b.rules.phrases)
        assertEquals(2, b.rules.size)
    }

    @Test
    fun addRejectsBlankAndDuplicatesAcrossCase() {
        assertEquals(MuteWords.AddResult.EMPTY, IgnoreRules.add(empty, "   ").result)
        val r = IgnoreRules.add(empty, "Skip Intro").rules
        val dup = IgnoreRules.add(r, "SKIP  intro")
        assertEquals(MuteWords.AddResult.DUPLICATE, dup.result)
        assertEquals(r, dup.rules)
    }

    @Test
    fun addEnforcesPerListLimits() {
        var r = empty
        for (i in 1..IgnoreRules.MAX_WORDS) r = IgnoreRules.add(r, "word$i").rules
        assertEquals(IgnoreRules.MAX_WORDS, r.words.size)
        assertEquals(MuteWords.AddResult.LIMIT_REACHED, IgnoreRules.add(r, "oneMore").result)
        // The phrase list has its own budget.
        assertEquals(MuteWords.AddResult.ADDED, IgnoreRules.add(r, "still fine").result)
    }

    @Test
    fun longEntriesAreCapped() {
        val longWord = "x".repeat(100)
        val w = IgnoreRules.add(empty, longWord).rules.words.single()
        assertEquals(IgnoreRules.MAX_WORD_LENGTH, w.length)
        val longPhrase = "abc ".repeat(40)
        val p = IgnoreRules.add(empty, longPhrase).rules.phrases.single()
        assertTrue(p.length <= IgnoreRules.MAX_PHRASE_LENGTH)
        assertEquals(p.trim(), p)
    }

    // ---- remove / toggle / contains ----

    @Test
    fun removeAndToggleAreCaseInsensitive() {
        var r = IgnoreRules.add(empty, "Recap").rules
        r = IgnoreRules.add(r, "Next Episode").rules
        assertTrue(IgnoreRules.contains(r, "recap"))
        assertTrue(IgnoreRules.contains(r, "next   EPISODE"))
        r = IgnoreRules.remove(r, "RECAP")
        assertFalse(IgnoreRules.contains(r, "Recap"))
        r = IgnoreRules.toggle(r, "next episode")
        assertTrue(r.isEmpty())
        r = IgnoreRules.toggle(r, "Live")
        assertEquals(setOf("Live"), r.words)
    }

    @Test
    fun removingUnknownRuleIsNoOp() {
        val r = IgnoreRules.add(empty, "Live").rules
        assertEquals(r, IgnoreRules.remove(r, "Trailer"))
    }

    // ---- normalize ----

    @Test
    fun normalizeMovesMisfiledEntriesAndDedups() {
        val dirty = IgnoreRules.Rules(
            words = setOf("Skip Intro", "  Recap ", "", "recap"),
            phrases = setOf("Trailer", "Next  Episode", "next episode")
        )
        val clean = IgnoreRules.normalize(dirty)
        assertEquals(setOf("Recap", "Trailer"), clean.words)
        assertEquals(setOf("Skip Intro", "Next Episode"), clean.phrases)
    }

    @Test
    fun normalizeIsIdempotent() {
        val r = IgnoreRules.Rules(setOf("A", "b c"), setOf("d", "E F"))
        val once = IgnoreRules.normalize(r)
        assertEquals(once, IgnoreRules.normalize(once))
    }

    // ---- scope ----

    @Test
    fun scopeCyclesAndParses() {
        assertEquals(IgnoreRules.Scope.SAME_TEXT, IgnoreRules.Scope.DEFAULT)
        assertEquals(IgnoreRules.Scope.WHOLE_SCREEN, IgnoreRules.Scope.SAME_TEXT.next())
        assertEquals(IgnoreRules.Scope.SAME_TEXT, IgnoreRules.Scope.WHOLE_SCREEN.next())
        assertEquals(IgnoreRules.Scope.WHOLE_SCREEN, IgnoreRules.Scope.fromName("WHOLE_SCREEN"))
        assertNull(IgnoreRules.Scope.fromName("bogus"))
        assertNull(IgnoreRules.Scope.fromName(null))
    }
}
