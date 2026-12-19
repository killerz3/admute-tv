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

    init {
        migrateLegacyMuteMode()
    }

    /**
     * v1.2.0 retired the separate "lower to 0" Audio Action (stored as `"DUCK"`): it becomes
     * [MuteMode.REDUCE] at 0%, which lowers the volume to 0 exactly as before.
     */
    private fun migrateLegacyMuteMode() {
        val stored = try {
            sp.getString(KEY_MUTE_MODE, null)
        } catch (_: ClassCastException) {
            null
        }
        if (stored != MuteMode.LEGACY_LOWER_TO_ZERO_NAME) return
        sp.edit()
            .putString(KEY_MUTE_MODE, MuteMode.REDUCE.name)
            .putInt(KEY_REDUCE_PERCENT, 0)
            .apply()
    }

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

    /**
     * Playback-Only Guard: Accessibility matches only mute while media is actually playing, so
     * "Ad" tiles on browse / home screens never silence the TV. On by default.
     */
    var requireActivePlayback: Boolean
        get() = sp.getBoolean(KEY_REQUIRE_PLAYBACK, true)
        set(value) = sp.edit().putBoolean(KEY_REQUIRE_PLAYBACK, value).apply()

    /** Auto-Skip: press a ready "Skip Ad" button through Accessibility. On by default. */
    var autoSkipAds: Boolean
        get() = sp.getBoolean(KEY_AUTO_SKIP, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_SKIP, value).apply()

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

    /** Stored by name; a legacy "DUCK" value reads as [MuteMode.REDUCE] (migrated to 0% on load). */
    var muteMode: MuteMode
        get() = try {
            MuteMode.fromName(sp.getString(KEY_MUTE_MODE, null))
        } catch (_: ClassCastException) {
            null
        } ?: MuteMode.DEFAULT
        set(value) = sp.edit().putString(KEY_MUTE_MODE, value.name).apply()

    /** [MuteMode.REDUCE] level, as a percentage of the volume before the ad (0..50, 5% steps; 0 = volume 0). */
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

    /** Packages the user switched off in Monitored Apps: neither detector mutes or skips there. */
    var userExcludedPackages: Set<String>
        get() = readStringSet(KEY_USER_EXCLUDED)
        set(value) {
            sp.edit().putStringSet(KEY_USER_EXCLUDED, value.filter { it.isNotBlank() }.toSet()).apply()
        }

    /** Wall-clock epoch ms until which protection is paused ("Pause for 30 min"); 0 = not paused. */
    var snoozeUntilEpochMs: Long
        get() = try {
            sp.getLong(KEY_SNOOZE_UNTIL, 0L)
        } catch (_: ClassCastException) {
            0L
        }
        set(value) = sp.edit().putLong(KEY_SNOOZE_UNTIL, value.coerceAtLeast(0L)).apply()

    /** [SnoozeStore] view of [snoozeUntilEpochMs]. */
    val snoozeStore: SnoozeStore = object : SnoozeStore {
        override var snoozeUntilEpochMs: Long
            get() = this@Prefs.snoozeUntilEpochMs
            set(value) {
                this@Prefs.snoozeUntilEpochMs = value
            }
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
     * Settings (see [AppFilter.BUILT_IN_IGNORED]), plus apps switched off in Monitored Apps
     * ([userExcludedPackages]). A null/blank package (unknown source) is not considered ignored.
     */
    fun isIgnoredPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in AppFilter.BUILT_IN_IGNORED) return true
        return AppFilter.isIgnored(packageName, userExcludedPackages)
    }

    companion object {
        private const val FILE_NAME = "admute_prefs"

        private const val KEY_MASTER_ENABLED = "master_enabled"
        private const val KEY_CORNER_ONLY = "corner_only_scan" // legacy, migrated to KEY_SCAN_MODE
        private const val KEY_SCAN_MODE = "scan_mode"
        private const val KEY_CUSTOM_BOXES = "custom_boxes"
        private const val KEY_STANDALONE_ANYWHERE = "match_standalone_anywhere"
        private const val KEY_REQUIRE_PLAYBACK = "require_active_playback"
        private const val KEY_AUTO_SKIP = "auto_skip_ads"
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
        private const val KEY_USER_EXCLUDED = "user_excluded_packages"
        private const val KEY_SNOOZE_UNTIL = "snooze_until_epoch_ms"

        const val DEFAULT_UNMUTE_DELAY_MS = 3000L
        const val MIN_UNMUTE_DELAY_MS = 1000L
        const val MAX_UNMUTE_DELAY_MS = 8000L

        const val DEFAULT_HITS_TO_MUTE = 1
        const val MIN_HITS_TO_MUTE = 1
        const val MAX_HITS_TO_MUTE = 3
    }
}
