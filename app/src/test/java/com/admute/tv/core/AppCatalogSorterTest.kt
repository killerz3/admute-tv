package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogSorterTest {

    private fun app(pkg: String, label: String) = AppEntry(pkg, label)

    @Test
    fun streamingAppsFirstInListOrderThenAlphabetical() {
        val apps = listOf(
            app("com.example.zebra", "Zebra Player"),
            app("com.netflix.ninja", "Netflix"),
            app("com.example.alpha", "alpha tools"),
            app("com.google.android.youtube.tv", "YouTube"),
            app("in.startv.hotstar", "JioHotstar"),
            app("com.example.beta", "Beta"),
        )
        val sorted = AppCatalogSorter.sortApps(apps).map { it.packageName }
        assertEquals(
            listOf(
                "com.google.android.youtube.tv",
                "com.netflix.ninja",
                "in.startv.hotstar",
                "com.example.alpha",
                "com.example.beta",
                "com.example.zebra",
            ),
            sorted,
        )
    }

    @Test
    fun alphabeticalTieBreakIsCaseInsensitiveThenByPackage() {
        val apps = listOf(
            app("b.pkg", "Same"),
            app("a.pkg", "same"),
            app("c.pkg", "  Apple"),
            app("d.pkg", "banana"),
        )
        assertEquals(listOf("c.pkg", "d.pkg", "a.pkg", "b.pkg"), AppCatalogSorter.sortApps(apps, emptyList()).map { it.packageName })
    }

    @Test
    fun hidesSelfSystemAndLaunchersAndDropsDuplicates() {
        val apps = listOf(
            app("com.admute.tv", "AdMute TV"),
            app("com.android.tv.settings", "Settings"),
            app("com.google.android.apps.tv.launcherx", "Google TV Home"),
            app("com.graymatrix.did", "ZEE5"),
            app("com.graymatrix.did", "ZEE5 (dup)"),
            app("com.example.app", "Example"),
        )
        val sorted = AppCatalogSorter.sortApps(apps)
        assertEquals(listOf("com.graymatrix.did", "com.example.app"), sorted.map { it.packageName })
        assertEquals("ZEE5", sorted.first().label)
    }

    @Test
    fun customStreamingListIsRespected() {
        val apps = listOf(app("x", "X"), app("y", "Y"), app("z", "Z"))
        assertEquals(listOf("z", "x", "y"), AppCatalogSorter.sortApps(apps, listOf("z")).map { it.packageName })
        assertTrue(AppCatalogSorter.isStreaming("z", listOf("z")))
        assertFalse(AppCatalogSorter.isStreaming("x", listOf("z")))
    }

    @Test
    fun knownStreamingPackagesAreListed() {
        val required = listOf(
            "com.google.android.youtube.tv", "com.graymatrix.did", "in.startv.hotstar",
            "com.amazon.amazonvideo.livingroom", "com.netflix.ninja", "com.sonyliv",
            "com.mxtech.videoplayer.television",
        )
        for (p in required) assertTrue(p, AppCatalogSorter.isStreaming(p))
        assertEquals(AppCatalogSorter.STREAMING_PACKAGES.size, AppCatalogSorter.STREAMING_PACKAGES.toSet().size)
    }

    @Test
    fun emptyInputGivesEmptyList() {
        assertTrue(AppCatalogSorter.sortApps(emptyList()).isEmpty())
    }

    // ------------------------------------------------------------- AppFilter

    @Test
    fun builtInAndUserExcludedPackagesAreIgnored() {
        val excluded = setOf("com.netflix.ninja")
        assertTrue(AppFilter.isIgnored("com.admute.tv", emptySet()))
        assertTrue(AppFilter.isIgnored("com.google.android.tvlauncher", emptySet()))
        assertTrue(AppFilter.isIgnored("com.netflix.ninja", excluded))
        assertFalse(AppFilter.isIgnored("com.netflix.ninja", emptySet()))
        assertFalse(AppFilter.isIgnored("com.google.android.youtube.tv", excluded))
        assertFalse(AppFilter.isIgnored(null, excluded))
        assertFalse(AppFilter.isIgnored("  ", setOf("  ")))
    }

    @Test
    fun setMonitoredTogglesExclusion() {
        var excluded = emptySet<String>()
        excluded = AppFilter.setMonitored(excluded, "a", monitored = false)
        excluded = AppFilter.setMonitored(excluded, "b", monitored = false)
        assertEquals(setOf("a", "b"), excluded)
        excluded = AppFilter.setMonitored(excluded, "a", monitored = true)
        assertEquals(setOf("b"), excluded)
        assertEquals(setOf("b"), AppFilter.setMonitored(excluded, "a", monitored = true))
    }
}
