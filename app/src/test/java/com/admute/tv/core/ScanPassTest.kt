package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPassTest {

    private val matcher = AdMatcher(negativeWords = setOf("Trailer"), negativePhrases = setOf("Ad Astra"))

    @Test
    fun sameTextScopeOnlyBlocksTheTextWithTheRule() {
        val pass = ScanPass(matcher, IgnoreRules.Scope.SAME_TEXT)
        assertFalse(pass.offer("Ad Astra"))
        assertTrue("first real match decides the pass", pass.offer("Ad 1 of 2"))
        val r = pass.result()
        assertTrue(r.matched)
        assertEquals("Ad 1 of 2", r.matchedText)
    }

    @Test
    fun sameTextScopeReportsSuppressionWhenNothingMatched() {
        val pass = ScanPass(matcher)
        pass.offer("Ad\nAstra")
        pass.offer("Episode 4")
        val r = pass.result()
        assertFalse(r.matched)
        assertEquals("ad astra", r.suppressedBy)
    }

    @Test
    fun wholeScreenScopeVetoesTheEntirePass() {
        val pass = ScanPass(matcher, IgnoreRules.Scope.WHOLE_SCREEN)
        assertFalse("a match alone can't decide: a rule may still follow", pass.offer("Ad 1 of 2"))
        assertTrue(pass.offer("Official Trailer"))
        assertTrue(pass.offer("Skip Ad")) // already decided
        val r = pass.result()
        assertFalse(r.matched)
        assertEquals("trailer", r.suppressedBy)
    }

    @Test
    fun wholeScreenScopeMatchesWhenNoRuleSeen() {
        val pass = ScanPass(matcher, IgnoreRules.Scope.WHOLE_SCREEN)
        pass.offer("Ad 1 of 2")
        pass.offer("Episode 4")
        assertTrue(pass.result().matched)
        assertNull(pass.result().suppressedBy)
    }

    @Test
    fun blankTextsAreIgnoredAndEmptyPassIsNoMatch() {
        val pass = ScanPass(matcher)
        assertFalse(pass.offer(null))
        assertFalse(pass.offer("   "))
        assertEquals(MatchResult.NO_MATCH, pass.result())
    }
}
