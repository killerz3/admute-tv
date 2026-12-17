package com.admute.tv.core

import android.content.Context
import android.content.SharedPreferences

/**
 * Typed wrapper over SharedPreferences holding every user setting for AdMute TV.
 * Numeric settings are clamped both when written and when read.
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    var masterEnabled: Boolean
        get() = sp.getBoolean(KEY_MASTER_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_MASTER_ENABLED, value).apply()

    /**
     * Where the detectors look. Migrates the legacy `corner_only_scan` boolean on first read:
     * true (the old default) becomes [ScanMode.CORNERS_ONLY], false becomes [ScanMode.FULL_SCREEN].
     */
    var scanMode: ScanMode
        get() {
            ScanMode.fromName(sp.getString(KEY_SCAN_MODE, null))?.let { return it }
            return if (sp.contains(KEY_CORNER_ONLY) && !sp.getBoolean(KEY_CORNER_ONLY, true)) {
                ScanMode.FULL_SCREEN
            } else {
                ScanMode.DEFAULT
            }
        }
        set(value) = sp.edit().putString(KEY_SCAN_MODE, value.name).remove(KEY_CORNER_ONLY).apply()

    /** User-drawn scan boxes (at most [NormalizedBox.MAX_BOXES]), persisted with [CustomBoxCodec]. */
    var customBoxes: List<NormalizedBox>
        get() = try {
            CustomBoxCodec.decode(sp.getString(KEY_CUSTOM_BOXES, null))
        } catch (_: ClassCastException) {
            emptyList()
        }
        set(value) = sp.edit().putString(KEY_CUSTOM_BOXES, CustomBoxCodec.encode(value)).apply()

    val scanConfig: ScanConfig
        get() = ScanConfig(scanMode, customBoxes)

    var matchStandaloneAnywhere: Boolean
        get() = sp.getBoolean(KEY_STANDALONE_ANYWHERE, false)
        set(value) = sp.edit().putBoolean(KEY_STANDALONE_ANYWHERE, value).apply()

    var scanIntervalMs: Long
        get() = sp.getLong(KEY_SCAN_INTERVAL, DEFAULT_SCAN_INTERVAL_MS).coerceIn(MIN_SCAN_INTERVAL_MS, MAX_SCAN_INTERVAL_MS)
        set(value) = sp.edit()
            .putLong(KEY_SCAN_INTERVAL, value.coerceIn(MIN_SCAN_INTERVAL_MS, MAX_SCAN_INTERVAL_MS))
            .apply()

    var unmuteDelayMs: Long
        get() = sp.getLong(KEY_UNMUTE_DELAY, DEFAULT_UNMUTE_DELAY_MS).coerceIn(MIN_UNMUTE_DELAY_MS, MAX_UNMUTE_DELAY_MS)
        set(value) = sp.edit()
            .putLong(KEY_UNMUTE_DELAY, value.coerceIn(MIN_UNMUTE_DELAY_MS, MAX_UNMUTE_DELAY_MS))
            .apply()

    var hitsToMute: Int
        get() = sp.getInt(KEY_HITS_TO_MUTE, DEFAULT_HITS_TO_MUTE).coerceIn(MIN_HITS_TO_MUTE, MAX_HITS_TO_MUTE)
        set(value) = sp.edit()
            .putInt(KEY_HITS_TO_MUTE, value.coerceIn(MIN_HITS_TO_MUTE, MAX_HITS_TO_MUTE))
            .apply()

    /** Stored by name; the legacy "DUCK" value maps to [MuteMode.DUCK] (Lower to 0) unchanged. */
    var muteMode: MuteMode
        get() = MuteMode.fromName(sp.getString(KEY_MUTE_MODE, null)) ?: MuteMode.DEFAULT
        set(value) = sp.edit().putString(KEY_MUTE_MODE, value.name).apply()

    /** [MuteMode.REDUCE] level, as a percentage of the volume before the ad. */
    var reduceVolumePercent: Int
        get() = VolumeMath.sanitizePercent(sp.getInt(KEY_REDUCE_PERCENT, VolumeMath.DEFAULT_REDUCE_PERCENT))
        set(value) = sp.edit().putInt(KEY_REDUCE_PERCENT, VolumeMath.sanitizePercent(value)).apply()

    /** Optional floating "Skip" pill while an ad is muted (needs the overlay permission). */
    var skipOverlayEnabled: Boolean
        get() = sp.getBoolean(KEY_SKIP_OVERLAY, false)
        set(value) = sp.edit().putBoolean(KEY_SKIP_OVERLAY, value).apply()

    var overlayPosition: OverlayPosition
        get() = OverlayPosition.fromName(sp.getString(KEY_OVERLAY_POSITION, null)) ?: OverlayPosition.DEFAULT
        set(value) = sp.edit().putString(KEY_OVERLAY_POSITION, value.name).apply()

    var showStatusToast: Boolean
        get() = sp.getBoolean(KEY_STATUS_TOAST, false)
        set(value) = sp.edit().putBoolean(KEY_STATUS_TOAST, value).apply()

    var customKeywords: Set<String>
        get() {
            // Copy: the set returned by getStringSet must never be modified or kept.
            val stored: Set<String>? = try {
                sp.getStringSet(KEY_CUSTOM_KEYWORDS, null)
            } catch (_: ClassCastException) {
                null
            }
            return stored?.toSet() ?: emptySet()
        }
        set(value) {
            sp.edit().putStringSet(KEY_CUSTOM_KEYWORDS, MuteWords.clean(value)).apply()
        }

    /** "Never Mute" single words (see [IgnoreRules]). */
    var negativeWords: Set<String>
        get() = readStringSet(KEY_NEGATIVE_WORDS)
        set(value) {
            sp.edit().putStringSet(KEY_NEGATIVE_WORDS, IgnoreRules.words.clean(value)).apply()
        }

    /** "Never Mute" full phrases (see [IgnoreRules]). */
    var negativePhrases: Set<String>
        get() = readStringSet(KEY_NEGATIVE_PHRASES)
        set(value) {
            sp.edit().putStringSet(KEY_NEGATIVE_PHRASES, IgnoreRules.phrases.clean(value)).apply()
        }

    /** Both negative lists, normalised so each rule sits in the list matching its kind. */
    var ignoreRules: IgnoreRules.Rules
        get() = IgnoreRules.normalize(IgnoreRules.Rules(negativeWords, negativePhrases))
        set(value) {
            val clean = IgnoreRules.normalize(value)
            sp.edit()
                .putStringSet(KEY_NEGATIVE_WORDS, clean.words)
                .putStringSet(KEY_NEGATIVE_PHRASES, clean.phrases)
                .apply()
        }

    var ignoreScope: IgnoreRules.Scope
        get() = IgnoreRules.Scope.fromName(sp.getString(KEY_IGNORE_SCOPE, null)) ?: IgnoreRules.Scope.DEFAULT
        set(value) = sp.edit().putString(KEY_IGNORE_SCOPE, value.name).apply()

    /**
     * Crash-recovery record of the mute AdMute is holding right now (see [MuteRecoveryStore]).
     * Written with commit() so it is on disk before the process could be killed mid-ad.
     */
    val muteRecoveryStore: MuteRecoveryStore = object : MuteRecoveryStore {
        override fun save(state: MuteRecoveryState) {
            sp.edit()
                .putString(KEY_ACTIVE_MUTE_MODE, state.mode.name)
                .putInt(KEY_SAVED_MUTE_VOLUME, state.savedVolume)
                .putInt(KEY_APPLIED_MUTE_VOLUME, state.appliedVolume)
                .putBoolean(KEY_MUTE_CONFIRMED, state.muteConfirmed)
                .commit()
        }

        override fun load(): MuteRecoveryState? {
            val mode = try {
                MuteMode.fromName(sp.getString(KEY_ACTIVE_MUTE_MODE, null))
            } catch (_: ClassCastException) {
                null
            } ?: return null
            return try {
                MuteRecoveryState(
                    mode = mode,
                    savedVolume = sp.getInt(KEY_SAVED_MUTE_VOLUME, 0),
                    appliedVolume = sp.getInt(KEY_APPLIED_MUTE_VOLUME, -1),
                    muteConfirmed = sp.getBoolean(KEY_MUTE_CONFIRMED, false)
                )
            } catch (_: ClassCastException) {
                null
            }
        }

        override fun clear() {
            if (!sp.contains(KEY_ACTIVE_MUTE_MODE)) return
            sp.edit()
                .remove(KEY_ACTIVE_MUTE_MODE)
                .remove(KEY_SAVED_MUTE_VOLUME)
                .remove(KEY_APPLIED_MUTE_VOLUME)
                .remove(KEY_MUTE_CONFIRMED)
                .commit()
        }
    }

    private fun readStringSet(key: String): Set<String> {
        // Copy: the set returned by getStringSet must never be modified or kept.
        val stored: Set<String>? = try {
            sp.getStringSet(key, null)
        } catch (_: ClassCastException) {
            null
        }
        return stored?.toSet() ?: emptySet()
    }

    /**
     * True for packages that must never be scanned: this app, Android TV launchers, SystemUI and
     * Settings. A null/blank package (unknown source) is not considered ignored.
     */
    fun isIgnoredPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in IGNORED_PACKAGES
    }

    companion object {
        private const val FILE_NAME = "admute_prefs"

        private const val KEY_MASTER_ENABLED = "master_enabled"
        private const val KEY_CORNER_ONLY = "corner_only_scan" // legacy, migrated to KEY_SCAN_MODE
        private const val KEY_SCAN_MODE = "scan_mode"
        private const val KEY_CUSTOM_BOXES = "custom_boxes"
        private const val KEY_STANDALONE_ANYWHERE = "match_standalone_anywhere"
        private const val KEY_SCAN_INTERVAL = "scan_interval_ms"
        private const val KEY_UNMUTE_DELAY = "unmute_delay_ms"
        private const val KEY_HITS_TO_MUTE = "hits_to_mute"
        private const val KEY_MUTE_MODE = "mute_mode"
        private const val KEY_STATUS_TOAST = "show_status_toast"
        private const val KEY_CUSTOM_KEYWORDS = "custom_keywords"
        private const val KEY_NEGATIVE_WORDS = "negative_words"
        private const val KEY_NEGATIVE_PHRASES = "negative_phrases"
        private const val KEY_IGNORE_SCOPE = "ignore_scope"
        private const val KEY_REDUCE_PERCENT = "reduce_volume_percent"
        private const val KEY_SKIP_OVERLAY = "skip_overlay_enabled"
        private const val KEY_OVERLAY_POSITION = "overlay_position"
        private const val KEY_ACTIVE_MUTE_MODE = "active_mute_mode"
        private const val KEY_SAVED_MUTE_VOLUME = "saved_mute_volume"
        private const val KEY_APPLIED_MUTE_VOLUME = "applied_mute_volume"
        private const val KEY_MUTE_CONFIRMED = "mute_confirmed"

        const val DEFAULT_SCAN_INTERVAL_MS = 1200L
        const val MIN_SCAN_INTERVAL_MS = 500L
        const val MAX_SCAN_INTERVAL_MS = 5000L

        const val DEFAULT_UNMUTE_DELAY_MS = 3000L
        const val MIN_UNMUTE_DELAY_MS = 1000L
        const val MAX_UNMUTE_DELAY_MS = 10000L

        const val DEFAULT_HITS_TO_MUTE = 1
        const val MIN_HITS_TO_MUTE = 1
        const val MAX_HITS_TO_MUTE = 3

        private val IGNORED_PACKAGES: Set<String> = setOf(
            "com.admute.tv",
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
    }
}
