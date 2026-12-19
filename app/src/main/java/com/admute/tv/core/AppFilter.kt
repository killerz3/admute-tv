package com.admute.tv.core

/** An installed, launchable TV app as shown in Monitored Apps. */
data class AppEntry(val packageName: String, val label: String)

/**
 * Which packages AdMute never scans: this app, system UI / settings and TV launchers (built in),
 * plus the apps the user turned off in Monitored Apps. Pure Kotlin, JVM unit-tested.
 */
object AppFilter {

    const val SELF_PACKAGE = "com.admute.tv"

    val BUILT_IN_IGNORED: Set<String> = setOf(
        SELF_PACKAGE,
        // System UI / settings
        "com.android.systemui",
        "com.android.settings",
        "com.android.tv.settings",
        "com.google.android.tv.settings",
        // Android TV / Google TV launchers and home screens
        "com.google.android.tvlauncher",
        "com.google.android.leanbacklauncher",
        "com.google.android.apps.tv.launcherx",
        "com.android.tv.launcher",
        "com.android.launcher",
        "com.android.launcher3",
        "com.amazon.tv.launcher",
        "com.sony.dtv.sonysystemui",
        "com.sony.dtv.tvx",
        "com.mitv.tvhome",
        "com.nvidia.tegrazone.launcher"
    )

    /** True if [packageName] must not be scanned. A null / blank package is never ignored. */
    fun isIgnored(packageName: String?, userExcluded: Set<String>): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in BUILT_IN_IGNORED || packageName in userExcluded
    }

    /** True for packages that never appear in Monitored Apps (they are always ignored anyway). */
    fun isHiddenFromCatalog(packageName: String): Boolean = packageName in BUILT_IN_IGNORED

    /** [excluded] with [packageName] removed ([monitored] = true) or added. */
    fun setMonitored(excluded: Set<String>, packageName: String, monitored: Boolean): Set<String> =
        if (monitored) excluded - packageName else excluded + packageName
}

/** Orders the Monitored Apps list: known streaming apps first, then everything else A to Z. */
object AppCatalogSorter {

    /** Streaming apps that show ads, in the order they are listed when installed. */
    val STREAMING_PACKAGES: List<String> = listOf(
        "com.google.android.youtube.tv", // YouTube
        "com.google.android.youtube.tvunplugged", // YouTube TV
        "com.amazon.amazonvideo.livingroom", // Prime Video
        "com.netflix.ninja", // Netflix
        "in.startv.hotstar", // JioHotstar
        "in.startv.hotstaronly",
        "com.jio.media.stb.ondemand", // JioCinema
        "com.graymatrix.did", // ZEE5
        "com.sonyliv", // Sony LIV
        "com.mxtech.videoplayer.television", // MX Player
        "com.hulu.livingroomplus", // Hulu
        "com.peacocktv.peacockandroid", // Peacock
        "com.tubitv", // Tubi
        "com.tubitv.ott",
        "com.disney.disneyplus", // Disney+
        "com.wbd.stream", // Max
        "com.cbs.ott", // Paramount+
        "com.pluto.tv", // Pluto TV
        "tv.twitch.android.app", // Twitch
        "com.plexapp.android", // Plex
        "com.crunchyroll.crunchyroid", // Crunchyroll
        "com.spotify.tv.android" // Spotify
    )

    /**
     * Drops duplicates (by package) and catalog-hidden packages, then puts [streamingPackages] first
     * (in that list's order) followed by the rest sorted by label, case-insensitively, with the
     * package name as tie-break.
     */
    fun sortApps(apps: Collection<AppEntry>, streamingPackages: List<String> = STREAMING_PACKAGES): List<AppEntry> {
        val rank = HashMap<String, Int>(streamingPackages.size * 2)
        streamingPackages.forEachIndexed { i, p -> rank.putIfAbsent(p, i) }
        return apps
            .filterNot { AppFilter.isHiddenFromCatalog(it.packageName) }
            .distinctBy { it.packageName }
            .sortedWith(
                compareBy<AppEntry> { rank[it.packageName] ?: Int.MAX_VALUE }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label.trim() }
                    .thenBy { it.packageName }
            )
    }

    fun isStreaming(packageName: String, streamingPackages: List<String> = STREAMING_PACKAGES): Boolean =
        packageName in streamingPackages
}
