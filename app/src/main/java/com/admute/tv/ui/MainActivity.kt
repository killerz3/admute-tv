package com.admute.tv.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.AdMuteStatus
import com.admute.tv.core.DetectionSource
import com.admute.tv.core.IgnoreRules
import com.admute.tv.core.MuteMode
import com.admute.tv.core.MuteWords
import com.admute.tv.core.OverlayPosition
import com.admute.tv.core.Prefs
import com.admute.tv.core.ScanMode
import com.admute.tv.core.SettingsIntentResolver
import com.admute.tv.core.VolumeMath
import com.admute.tv.databinding.ActivityMainBinding
import com.admute.tv.service.AdAccessibilityService
import com.admute.tv.service.ScreenOcrService
import com.admute.tv.service.SkipMuteOverlay
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Single-screen, D-pad friendly control panel for AdMute TV.
 * All state lives in [AdMuteCoordinator] / [Prefs]; this class only renders and edits it.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Proceed either way: the capture service still works if the notification is hidden.
            launchScreenCapturePrompt()
        }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ScreenOcrService.start(this, result.resultCode, data)
            } else {
                toast(R.string.toast_capture_denied)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AdMuteCoordinator.init(applicationContext)
        SkipMuteOverlay.install(applicationContext)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClickListeners()
        renderAll()

        // Sensible default focus for the remote: the master switch (not after rotation/recreate).
        if (savedInstanceState == null) binding.cardMaster.requestFocus()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AdMuteCoordinator.status.collect { renderAll(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Screen OCR ignores frames while AdMute's own UI is on screen (no self-muting).
        AdMuteCoordinator.onAppActivityResumed()
        // The user may have just toggled Accessibility / the overlay permission in system settings,
        // or edited custom boxes. reloadConfig also re-syncs the overlay with the new permission.
        AdMuteCoordinator.reloadConfig(this)
        renderAll()
    }

    override fun onPause() {
        AdMuteCoordinator.onAppActivityPaused()
        super.onPause()
    }

    // ---------------------------------------------------------------- actions

    private fun setupClickListeners() = with(binding) {
        // "Skip Mute": unmute now and stay unmuted for the rest of this ad break.
        btnUnmute.setOnClickListener { AdMuteCoordinator.skipCurrentMute(this@MainActivity) }

        cardMaster.setOnClickListener { edit { masterEnabled = !masterEnabled } }
        cardAccessibility.setOnClickListener { openAccessibilitySettings() }
        cardOcr.setOnClickListener { onOcrCardClicked() }

        cardScanMode.setOnClickListener {
            edit { scanMode = scanMode.next() }
            val p = prefs()
            if (p.scanMode == ScanMode.CUSTOM_BOXES && p.customBoxes.isEmpty()) {
                toast(R.string.toast_custom_needs_boxes, Toast.LENGTH_LONG)
            }
        }
        cardCustomBoxes.setOnClickListener {
            startActivity(Intent(this@MainActivity, CustomBoxActivity::class.java))
        }
        cardAudioAction.setOnClickListener { edit { muteMode = muteMode.next() } }
        cardReduceLevel.setOnClickListener {
            edit { reduceVolumePercent = VolumeMath.nextPercent(reduceVolumePercent) }
        }
        cardUnmuteDelay.setOnClickListener {
            edit { unmuteDelayMs = nextInCycle(UNMUTE_DELAYS_MS, unmuteDelayMs) }
        }
        cardScanSpeed.setOnClickListener {
            edit { scanIntervalMs = nextInCycle(SCAN_INTERVALS_MS, scanIntervalMs) }
        }
        cardStrictMatch.setOnClickListener {
            edit { matchStandaloneAnywhere = !matchStandaloneAnywhere }
        }
        cardSensitivity.setOnClickListener {
            edit { hitsToMute = if (hitsToMute >= Prefs.MAX_HITS_TO_MUTE) Prefs.MIN_HITS_TO_MUTE else hitsToMute + 1 }
        }
        cardKeywords.setOnClickListener {
            MuteWordsDialog(this@MainActivity) { renderAll() }.show()
        }
        cardNegative.setOnClickListener {
            NegativeRulesDialog(this@MainActivity) { renderAll() }.show()
        }
        cardSkipOverlay.setOnClickListener {
            val enable = !prefs().skipOverlayEnabled
            edit { skipOverlayEnabled = enable }
            if (enable && !SkipMuteOverlay.canDraw(this@MainActivity)) requestOverlayPermission()
        }
        cardOverlayCorner.setOnClickListener { edit { overlayPosition = overlayPosition.next() } }
        cardStatusToasts.setOnClickListener { edit { showStatusToast = !showStatusToast } }
    }

    /**
     * Opens "Display over other apps". Stub targets are skipped; when nothing real is reachable
     * (many TV ROMs hide it), show the ADB command instead.
     */
    private fun requestOverlayPermission() {
        val result = launchSettings(SettingsIntentResolver.overlayCandidates(packageName))
        if (result is SettingsIntentResolver.Result.Open) {
            toast(R.string.toast_overlay_permission, Toast.LENGTH_LONG)
        } else {
            toast(R.string.toast_overlay_unavailable, Toast.LENGTH_LONG)
        }
    }

    /** Applies [change] to the prefs, tells the coordinator to reload, and re-renders. */
    private inline fun edit(change: Prefs.() -> Unit) {
        prefs().change()
        AdMuteCoordinator.reloadConfig(this)
        renderAll()
    }

    private fun prefs(): Prefs = AdMuteCoordinator.getPrefs(this)

    /**
     * Opens Accessibility settings. On Android TV 11+ the standard action can resolve to Google's
     * `frameworkpackagestubs` placeholder, which flashes and closes, so stubs are skipped and the
     * TV-specific OEM link or the Settings home (with navigation guidance) are tried next.
     */
    private fun openAccessibilitySettings() {
        when (val result = launchSettings(SettingsIntentResolver.accessibilityCandidates())) {
            is SettingsIntentResolver.Result.Open ->
                if (result.fallbackGuidance) toast(R.string.toast_a11y_settings_guidance, Toast.LENGTH_LONG)
            SettingsIntentResolver.Result.Unavailable ->
                toast(R.string.toast_a11y_unavailable, Toast.LENGTH_LONG)
        }
    }

    /** Launches the first candidate that resolves to a real activity and starts without error. */
    private fun launchSettings(
        candidates: List<SettingsIntentResolver.Candidate>,
    ): SettingsIntentResolver.Result = SettingsIntentResolver.launchFirst(
        candidates,
        resolver = ::resolveSettingsTarget,
        launch = { spec ->
            try {
                startActivity(spec.toIntent())
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        },
    )

    private fun resolveSettingsTarget(spec: SettingsIntentResolver.IntentSpec): SettingsIntentResolver.ResolvedTarget? {
        val intent = spec.toIntent()
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: RuntimeException) {
            null
        }
        val activity = info?.activityInfo ?: return null
        return SettingsIntentResolver.ResolvedTarget(activity.packageName, activity.name, activity.exported)
    }

    private fun SettingsIntentResolver.IntentSpec.toIntent(): Intent =
        if (dataUri != null) Intent(action, Uri.parse(dataUri)) else Intent(action)

    private fun onOcrCardClicked() {
        if (AdMuteCoordinator.status.value.ocrActive) {
            ScreenOcrService.stop(this)
            return
        }
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchScreenCapturePrompt()
        }
    }

    private fun launchScreenCapturePrompt() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            toast(R.string.toast_capture_unavailable, Toast.LENGTH_LONG)
            return
        }
        try {
            screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
        } catch (_: ActivityNotFoundException) {
            toast(R.string.toast_capture_unavailable, Toast.LENGTH_LONG)
        } catch (_: SecurityException) {
            toast(R.string.toast_capture_unavailable, Toast.LENGTH_LONG)
        }
    }

    // -------------------------------------------------------------- rendering

    private fun renderAll(status: AdMuteStatus = AdMuteCoordinator.status.value) {
        val prefs = prefs()
        val accessibilityOn =
            AdAccessibilityService.isEnabledInSettings(this) || status.accessibilityActive
        val ocrOn = status.ocrActive

        renderBadge(prefs.masterEnabled, accessibilityOn || ocrOn, status.currentlyMuted, status.skipActive)
        renderLastMatch(status)

        with(binding) {
            btnUnmute.isVisible = status.currentlyMuted

            setState(valueMaster, getString(if (prefs.masterEnabled) R.string.state_on else R.string.state_off), prefs.masterEnabled)
            setState(valueAccessibility, getString(if (accessibilityOn) R.string.a11y_active else R.string.a11y_not_enabled), accessibilityOn)
            setState(valueOcr, getString(if (ocrOn) R.string.ocr_running else R.string.ocr_stopped), ocrOn)

            renderScanArea(prefs)
            renderAudio(prefs)
            valueUnmuteDelay.text = formatSeconds(prefs.unmuteDelayMs)
            valueScanSpeed.text = when (prefs.scanIntervalMs) {
                SCAN_INTERVALS_MS[0] -> getString(R.string.speed_fast)
                SCAN_INTERVALS_MS[1] -> getString(R.string.speed_balanced)
                SCAN_INTERVALS_MS[2] -> getString(R.string.speed_saver)
                else -> getString(R.string.speed_custom_fmt, prefs.scanIntervalMs / 1000.0)
            }
            valueStrictMatch.text = getString(if (prefs.matchStandaloneAnywhere) R.string.strict_any else R.string.strict_smart)
            valueSensitivity.text = getString(
                when (prefs.hitsToMute) {
                    1 -> R.string.sensitivity_instant
                    2 -> R.string.sensitivity_balanced
                    else -> R.string.sensitivity_strict
                }
            )
            renderNegative(prefs)
            renderOverlay(prefs)
            setState(valueStatusToasts, getString(if (prefs.showStatusToast) R.string.state_on else R.string.state_off), prefs.showStatusToast)
            val words = MuteWords.sorted(prefs.customKeywords)
            valueKeywords.text = if (words.isEmpty()) {
                getString(R.string.keywords_none)
            } else {
                resources.getQuantityString(R.plurals.keywords_count_fmt, words.size, words.size, words.joinToString(", "))
            }
        }
        linkFocusGrid()
    }

    private fun renderAudio(prefs: Prefs) = with(binding) {
        val mode = prefs.muteMode
        valueAudioAction.text = getString(
            when (mode) {
                MuteMode.MUTE -> R.string.audio_mute
                MuteMode.DUCK -> R.string.audio_duck
                MuteMode.REDUCE -> R.string.audio_reduce
            }
        )
        val desc = getString(
            when (mode) {
                MuteMode.MUTE -> R.string.audio_mute_desc
                MuteMode.DUCK -> R.string.audio_duck_desc
                MuteMode.REDUCE -> R.string.audio_reduce_desc
            }
        )
        // e.g. HDMI-CEC passthrough: Android ignores app volume changes, so say so honestly.
        descAudioAction.text = if (AdMuteCoordinator.isVolumeFixed(this@MainActivity)) {
            desc + "\n" + getString(R.string.audio_fixed_volume_note)
        } else {
            desc
        }
        cardReduceLevel.isVisible = mode == MuteMode.REDUCE
        valueReduceLevel.text = getString(R.string.reduce_level_fmt, prefs.reduceVolumePercent)
    }

    private fun renderNegative(prefs: Prefs) = with(binding) {
        val rules: IgnoreRules.Rules = prefs.ignoreRules
        valueNegative.text = if (rules.isEmpty()) {
            getString(R.string.negative_none)
        } else {
            getString(
                R.string.negative_summary_fmt,
                resources.getQuantityString(R.plurals.negative_words_count, rules.words.size, rules.words.size),
                resources.getQuantityString(R.plurals.negative_phrases_count, rules.phrases.size, rules.phrases.size),
            )
        }
    }

    private fun renderOverlay(prefs: Prefs) = with(binding) {
        val enabled = prefs.skipOverlayEnabled
        val label = when {
            !enabled -> getString(R.string.state_off)
            SkipMuteOverlay.canDraw(this@MainActivity) -> getString(R.string.state_on)
            else -> getString(R.string.skip_overlay_needs_permission)
        }
        setState(valueSkipOverlay, label, enabled)
        cardOverlayCorner.isVisible = enabled
        valueOverlayCorner.text = getString(
            when (prefs.overlayPosition) {
                OverlayPosition.BOTTOM_RIGHT -> R.string.corner_bottom_right
                OverlayPosition.TOP_RIGHT -> R.string.corner_top_right
                OverlayPosition.BOTTOM_LEFT -> R.string.corner_bottom_left
                OverlayPosition.TOP_LEFT -> R.string.corner_top_left
            }
        )
    }

    /**
     * Re-links D-pad focus across the card grid after conditional cards appear or hide: edges pin
     * Left/Right to themselves, and Up/Down go to the card at the same relative position in the
     * neighbouring row, so uneven rows (3 over 2, 2 over 3) never strand or skip focus.
     */
    private fun linkFocusGrid() = with(binding) {
        val rows: List<List<View>> = listOf(
            listOf(cardMaster, cardAccessibility, cardOcr),
            listOf(cardScanMode, cardCustomBoxes),
            listOf(cardKeywords, cardNegative),
            listOf(cardAudioAction, cardReduceLevel, cardUnmuteDelay),
            listOf(cardSensitivity, cardScanSpeed, cardStrictMatch),
            listOf(cardSkipOverlay, cardOverlayCorner, cardStatusToasts),
        ).map { row -> row.filter { it.visibility == View.VISIBLE } }.filter { it.isNotEmpty() }

        rows.forEachIndexed { r, row ->
            row.forEachIndexed { i, card ->
                card.nextFocusLeftId = (if (i == 0) card else row[i - 1]).id
                card.nextFocusRightId = (if (i == row.lastIndex) card else row[i + 1]).id
                // Top row: no explicit Up, so the remote can still reach Skip Mute above it.
                card.nextFocusUpId = if (r == 0) View.NO_ID else columnMatch(row, i, rows[r - 1]).id
                card.nextFocusDownId = (if (r == rows.lastIndex) card else columnMatch(row, i, rows[r + 1])).id
            }
        }
    }

    /** Card in [target] under the centre of card [index] of [row]. */
    private fun columnMatch(row: List<View>, index: Int, target: List<View>): View {
        val t = ((index + 0.5) * target.size / row.size).toInt().coerceIn(0, target.lastIndex)
        return target[t]
    }

    private fun renderScanArea(prefs: Prefs) = with(binding) {
        val mode = prefs.scanMode
        val boxes = prefs.customBoxes
        valueScanMode.text = getString(
            when (mode) {
                ScanMode.CORNERS_ONLY -> R.string.scan_mode_corners
                ScanMode.FULL_SCREEN -> R.string.scan_mode_full
                ScanMode.CUSTOM_BOXES -> R.string.scan_mode_custom
            }
        )
        descScanMode.text = getString(
            when {
                mode == ScanMode.CORNERS_ONLY -> R.string.scan_mode_corners_desc
                mode == ScanMode.FULL_SCREEN -> R.string.scan_mode_full_desc
                boxes.isEmpty() -> R.string.scan_mode_custom_empty_desc
                else -> R.string.scan_mode_custom_desc
            }
        )

        if (boxes.isEmpty()) {
            setState(valueCustomBoxes, getString(R.string.boxes_none), false)
        } else {
            val count = resources.getQuantityString(R.plurals.boxes_count, boxes.size, boxes.size)
            val inUse = mode == ScanMode.CUSTOM_BOXES
            val state = getString(if (inUse) R.string.boxes_in_use else R.string.boxes_not_in_use)
            setState(valueCustomBoxes, getString(R.string.boxes_value_fmt, count, state), inUse)
        }
    }

    private fun renderBadge(masterEnabled: Boolean, anyEngineOn: Boolean, muted: Boolean, skipped: Boolean) {
        val (labelRes, fill, textColor) = when {
            !anyEngineOn -> Triple(R.string.status_setup, R.color.red, R.color.white)
            !masterEnabled -> Triple(R.string.status_paused, R.color.slate, R.color.white)
            muted -> Triple(R.string.status_muted, R.color.amber, R.color.bg)
            skipped -> Triple(R.string.status_skipped, R.color.slate, R.color.white)
            else -> Triple(R.string.status_listening, R.color.emerald, R.color.bg)
        }
        binding.tvStatusBadge.apply {
            setText(labelRes)
            setTextColor(ContextCompat.getColor(context, textColor))
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, fill))
        }
    }

    private fun renderLastMatch(status: AdMuteStatus) {
        val text: String? = status.lastMatchedText
        val source: DetectionSource? = status.lastMatchSource
        val reason: String? = status.lastMatchReason

        binding.tvLastMatch.text = if (text.isNullOrBlank()) {
            getString(R.string.last_match_none)
        } else {
            val sourceLabel = when (source) {
                DetectionSource.OCR -> getString(R.string.source_ocr)
                DetectionSource.ACCESSIBILITY -> getString(R.string.source_accessibility)
                else -> getString(R.string.source_unknown)
            }
            getString(R.string.last_match_fmt, text, sourceLabel)
        }
        val ignored = status.lastIgnoredRule
        binding.tvLastReason.apply {
            val parts = ArrayList<String>(2)
            if (!text.isNullOrBlank() && !reason.isNullOrBlank()) parts += getString(R.string.last_match_reason_fmt, reason)
            if (!ignored.isNullOrBlank()) parts += getString(R.string.last_ignored_fmt, ignored)
            isVisible = parts.isNotEmpty()
            this.text = parts.joinToString(" · ")
        }
        binding.tvAdsMuted.text = getString(R.string.ads_muted_fmt, status.adsMutedCount)
    }

    private fun setState(view: TextView, label: String, on: Boolean) {
        view.text = label
        view.setTextColor(ContextCompat.getColor(this, if (on) R.color.emerald else R.color.text_secondary))
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(resId: Int, length: Int = Toast.LENGTH_SHORT) =
        Toast.makeText(this, resId, length).show()

    private fun formatSeconds(ms: Long): String =
        if (ms % 1000L == 0L) "${ms / 1000L}s" else String.format(Locale.US, "%.1fs", ms / 1000.0)

    /** Next value in [options] after [current]; starts at the first option if [current] isn't listed. */
    private fun nextInCycle(options: LongArray, current: Long): Long {
        val index = options.indexOf(current)
        return options[(index + 1) % options.size]
    }

    private companion object {
        val UNMUTE_DELAYS_MS = longArrayOf(2_000L, 3_000L, 5_000L, 8_000L)
        val SCAN_INTERVALS_MS = longArrayOf(800L, 1_200L, 2_000L)
    }
}
