package com.admute.tv.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.admute.tv.R
import com.admute.tv.core.ActivityEntry
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.AdMuteStatus
import com.admute.tv.core.DetectionSource
import com.admute.tv.core.MuteMode
import com.admute.tv.core.OverlayPosition
import com.admute.tv.core.Prefs
import com.admute.tv.core.ScanMode
import com.admute.tv.core.SettingsIntentResolver
import com.admute.tv.core.SnoozeController
import com.admute.tv.core.TestMuteResult
import com.admute.tv.core.VolumeMath
import com.admute.tv.databinding.ActivityMainBinding
import com.admute.tv.service.AdAccessibilityService
import com.admute.tv.service.AdMediaSessionListener
import com.admute.tv.service.SkipMuteOverlay
import com.admute.tv.ui.widget.PillSwitch
import com.admute.tv.ui.widget.SegmentedControl
import com.admute.tv.ui.widget.SettingRow
import com.admute.tv.ui.widget.StatusDot
import com.admute.tv.ui.widget.StepSliderView
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * AdMute TV settings, laid out like the Android TV Settings app: a compact header, a Left
 * Navigation Rail with four categories and a right pane of grouped rows.
 *
 * D-pad model: Up / Down move through the rail or through the visible rows of the active
 * category. Right on a rail item enters the pane; Left on any row returns to the active rail item
 * (sliders and segmented controls first use Left / Right to change their value, and hand focus
 * back to the rail at their minimum). All state lives in [AdMuteCoordinator] / [Prefs].
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var navItems: List<TextView>
    private lateinit var sections: List<LinearLayout>
    private var activeTab = TAB_PROTECTION

    /** Re-reads state into each row. */
    private val binders = ArrayList<() -> Unit>()
    /** Focusable rows per category, in D-pad order (Recent Activity rows are added at link time). */
    private val focusOrder = List(TAB_COUNT) { ArrayList<View>() }
    /** Row groups, so dividers can follow row visibility. */
    private val groups = ArrayList<LinearLayout>()

    private lateinit var rowReduce: SettingRow
    private lateinit var fixedVolumeNote: TextView
    private lateinit var rowOverlayCorner: SettingRow
    private lateinit var activityGroup: LinearLayout
    private lateinit var activityEmpty: TextView
    private lateinit var btnClearActivity: TextView
    private val activityRows = ArrayList<SettingRow>()
    private var renderedActivity: List<ActivityEntry>? = null

    private var lastStatus = AdMuteStatus()
    private var accessibilityOn = false
    private var mediaEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AdMuteCoordinator.init(applicationContext)
        SkipMuteOverlay.install(applicationContext)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        navItems = listOf(binding.navProtection, binding.navAudio, binding.navApps, binding.navSystem)
        sections = listOf(binding.sectionProtection, binding.sectionAudio, binding.sectionApps, binding.sectionSystem)

        setupHeader()
        setupRail()
        buildProtection()
        buildAudio()
        buildAppsAndRules()
        buildActivityAndSystem()

        val tab = savedInstanceState?.getInt(STATE_TAB, TAB_PROTECTION)?.coerceIn(0, TAB_COUNT - 1) ?: TAB_PROTECTION
        selectTab(tab, force = true)
        renderAll()
        if (savedInstanceState == null) navItems[tab].requestFocus()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AdMuteCoordinator.status.collect { renderAll(it) }
            }
        }
        // Keeps "Paused · 28m left" and ongoing Recent Activity entries fresh while visible.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(TICK_MS)
                    renderAll()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The user may have just toggled Accessibility, Notification access or the overlay
        // permission in system settings, or edited custom boxes.
        AdMuteCoordinator.reloadConfig(this)
        renderAll()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, activeTab)
    }

    // ------------------------------------------------------------------ header & rail

    private fun setupHeader() {
        binding.btnSkipMute.setOnClickListener { AdMuteCoordinator.skipCurrentMute(this) }
        binding.tvRailFooter.text = getString(R.string.rail_footer_fmt, versionName())
    }

    private fun setupRail() {
        navItems.forEachIndexed { i, nav ->
            nav.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) selectTab(i) }
            nav.setOnClickListener { focusPane() }
            nav.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        focusPane()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> true // nothing to the left of the rail
                    else -> false
                }
            }
        }
    }

    private fun selectTab(index: Int, force: Boolean = false) {
        if (index == activeTab && !force) return
        activeTab = index
        sections.forEachIndexed { i, s -> s.isVisible = i == index }
        navItems.forEachIndexed { i, n -> n.isSelected = i == index }
        binding.tvPaneTitle.setText(TAB_TITLES[index])
        binding.paneScroll.scrollTo(0, 0)
        linkFocus()
    }

    /** Moves focus from the rail into the first visible row of the active category. */
    private fun focusPane() {
        focusables(activeTab).firstOrNull()?.requestFocus()
    }

    // ------------------------------------------------------------------ Protection

    private fun buildProtection() {
        val t = TAB_PROTECTION
        val g = group(t)
        addRow(t, g, toggleRow(R.string.row_auto_mute, null, { masterEnabled }) { masterEnabled = it })
        addRow(t, g, statusRow(
            R.string.row_accessibility, R.string.row_accessibility_sub,
            onClick = ::openAccessibilitySettings,
            state = { if (accessibilityOn) Status.ACTIVE else Status.OFF },
        ))
        addRow(t, g, statusRow(
            R.string.row_media_session, R.string.row_media_session_sub,
            onClick = ::openNotificationAccessSettings,
            state = {
                when {
                    lastStatus.mediaSessionActive -> Status.ACTIVE
                    mediaEnabled -> Status.STARTING
                    else -> Status.OFF
                }
            },
        ))
        addRow(t, g, toggleRow(R.string.row_auto_skip, R.string.row_auto_skip_sub, { autoSkipAds }) { autoSkipAds = it })
        addRow(t, g, toggleRow(R.string.row_playback_guard, R.string.row_playback_guard_sub, { requireActivePlayback }) {
            requireActivePlayback = it
        })

        val pause = SettingRow(this)
        val dot = StatusDot(this).apply { setColorRes(R.color.status_amber) }
        val value = valueText()
        pause.trailing.addView(dot)
        pause.trailing.addView(value, marginStart(8))
        pause.setOnClickListener {
            if (snoozeRemainingMs() > 0L) {
                AdMuteCoordinator.resumeFromPause(this)
            } else {
                AdMuteCoordinator.pauseFor(this, SnoozeController.DEFAULT_PAUSE_MS)
            }
            renderAll()
        }
        binders += {
            val left = snoozeRemainingMs()
            if (left > 0L) {
                pause.setTitle(getString(R.string.row_resume_now))
                pause.setSubtitle(getString(R.string.paused_minutes_left_fmt, SnoozeController.remainingMinutes(left)))
                dot.isVisible = true
                value.text = getString(R.string.state_paused)
            } else {
                pause.setTitle(getString(R.string.row_pause))
                pause.setSubtitle(null)
                dot.isVisible = false
                value.text = ""
            }
        }
        addRow(t, g, pause)
    }

    // ------------------------------------------------------------------ Audio

    private fun buildAudio() {
        val t = TAB_AUDIO
        val g = group(t)
        addRow(t, g, segmentedRow(
            R.string.row_audio_action, null,
            listOf(getString(R.string.audio_mute), getString(R.string.audio_reduce)),
            get = { if (muteMode == MuteMode.REDUCE) 1 else 0 },
            set = { muteMode = if (it == 1) MuteMode.REDUCE else MuteMode.MUTE },
        ))

        fixedVolumeNote = TextView(this).apply {
            text = getString(R.string.audio_fixed_volume_note)
            setTextColor(ContextCompat.getColor(context, R.color.status_amber))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            val dp = resources.displayMetrics.density
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), (10 * dp).toInt())
            isVisible = false
        }
        g.addView(fixedVolumeNote)

        val reduceSteps = (VolumeMath.MAX_REDUCE_PERCENT - VolumeMath.MIN_REDUCE_PERCENT) / VolumeMath.REDUCE_PERCENT_STEP
        rowReduce = sliderRow(
            R.string.row_reduced_volume,
            steps = reduceSteps,
            getStep = { (reduceVolumePercent - VolumeMath.MIN_REDUCE_PERCENT) / VolumeMath.REDUCE_PERCENT_STEP },
            setStep = { reduceVolumePercent = VolumeMath.MIN_REDUCE_PERCENT + it * VolumeMath.REDUCE_PERCENT_STEP },
            label = { "${VolumeMath.MIN_REDUCE_PERCENT + it * VolumeMath.REDUCE_PERCENT_STEP}%" },
            subtitle = {
                val pct = VolumeMath.MIN_REDUCE_PERCENT + it * VolumeMath.REDUCE_PERCENT_STEP
                if (pct == 0) getString(R.string.reduce_caption_zero) else getString(R.string.reduce_caption_fmt, pct)
            },
        )
        addRow(t, g, rowReduce)

        val delaySteps = ((UNMUTE_SLIDER_MAX_MS - UNMUTE_SLIDER_MIN_MS) / 1000L).toInt()
        addRow(t, g, sliderRow(
            R.string.row_unmute_delay,
            steps = delaySteps,
            getStep = {
                val seconds = ((unmuteDelayMs + 500L) / 1000L).coerceIn(UNMUTE_SLIDER_MIN_MS / 1000L, UNMUTE_SLIDER_MAX_MS / 1000L)
                (seconds - UNMUTE_SLIDER_MIN_MS / 1000L).toInt()
            },
            setStep = { unmuteDelayMs = UNMUTE_SLIDER_MIN_MS + it * 1000L },
            label = { "${UNMUTE_SLIDER_MIN_MS / 1000L + it}s" },
            subtitle = { getString(R.string.row_unmute_delay_sub) },
        ))

        val test = SettingRow(this)
        test.setTitle(getString(R.string.row_test_mute))
        test.setSubtitle(getString(R.string.row_test_mute_sub))
        val testValue = valueText()
        test.trailing.addView(testValue)
        test.setOnClickListener {
            when (AdMuteCoordinator.runTestMute(this)) {
                TestMuteResult.STARTED -> Unit
                TestMuteResult.BUSY -> toast(R.string.toast_test_busy)
                TestMuteResult.UNCHANGED -> toast(R.string.toast_test_unchanged, Toast.LENGTH_LONG)
            }
            renderAll()
        }
        binders += {
            testValue.text = getString(if (lastStatus.testingAudio) R.string.test_running else R.string.test_run)
            testValue.setTextColor(color(if (lastStatus.testingAudio) R.color.zinc_50 else R.color.zinc_400))
        }
        addRow(t, g, test)
    }

    // ------------------------------------------------------------------ Apps & Rules

    private fun buildAppsAndRules() {
        val t = TAB_APPS
        val g = group(t)
        addRow(t, g, navRow(R.string.row_monitored_apps, null, onClick = {
            MonitoredAppsDialog(this) { renderAll() }.show()
        }) {
            val excluded = userExcludedPackages.size
            if (excluded == 0) getString(R.string.apps_all) else resources.getQuantityString(R.plurals.apps_excluded, excluded, excluded)
        })

        val scan = segmentedRow(
            R.string.row_scan_region, null,
            listOf(getString(R.string.scan_all_screen), getString(R.string.scan_custom_boxes)),
            get = { if (scanMode.isCustom) 1 else 0 },
            set = { i ->
                scanMode = when {
                    i == 1 -> ScanMode.CUSTOM_BOXES
                    scanMode.isCustom -> ScanMode.ALL_SCREEN
                    else -> scanMode
                }
            },
            after = { i -> if (i == 1 && prefs().customBoxes.isEmpty()) toast(R.string.toast_custom_needs_boxes, Toast.LENGTH_LONG) },
        )
        binders += {
            val p = prefs()
            scan.setSubtitle(if (p.scanMode.isCustom && p.customBoxes.isEmpty()) getString(R.string.scan_custom_empty) else null)
        }
        addRow(t, g, scan)

        addRow(t, g, navRow(R.string.row_custom_boxes, null, onClick = {
            startActivity(Intent(this, CustomBoxActivity::class.java))
        }) {
            val n = customBoxes.size
            if (n == 0) getString(R.string.value_none) else resources.getQuantityString(R.plurals.boxes_count, n, n)
        })
        addRow(t, g, navRow(R.string.row_mute_words, null, onClick = {
            MuteWordsDialog(this) { renderAll() }.show()
        }) {
            val n = customKeywords.size
            if (n == 0) getString(R.string.value_none) else resources.getQuantityString(R.plurals.words_count, n, n)
        })
        addRow(t, g, navRow(R.string.row_ignore_rules, null, onClick = {
            NegativeRulesDialog(this) { renderAll() }.show()
        }) {
            val n = ignoreRules.size
            if (n == 0) getString(R.string.value_none) else resources.getQuantityString(R.plurals.rules_count, n, n)
        })
        addRow(t, g, segmentedRow(
            R.string.row_match_mode, null,
            listOf(getString(R.string.match_smart), getString(R.string.match_any)),
            get = { if (matchStandaloneAnywhere) 1 else 0 },
            set = { matchStandaloneAnywhere = it == 1 },
        ))
        addRow(t, g, segmentedRow(
            R.string.row_sensitivity, null,
            (Prefs.MIN_HITS_TO_MUTE..Prefs.MAX_HITS_TO_MUTE).map { resources.getQuantityString(R.plurals.hits, it, it) },
            get = { hitsToMute - Prefs.MIN_HITS_TO_MUTE },
            set = { hitsToMute = Prefs.MIN_HITS_TO_MUTE + it },
        ))
    }

    // ------------------------------------------------------------------ Activity & System

    private fun buildActivityAndSystem() {
        val t = TAB_SYSTEM
        btnClearActivity = TextView(this, null, 0, R.style.Widget_AdMuteTV_ButtonZinc).apply {
            id = View.generateViewId()
            text = getString(R.string.btn_clear)
            minHeight = dp(32)
            minimumHeight = dp(32)
            setPadding(dp(12), dp(2), dp(12), dp(2))
            setOnClickListener {
                AdMuteCoordinator.clearActivityLog(this@MainActivity)
                renderAll()
                focusables(TAB_SYSTEM).firstOrNull()?.requestFocus()
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> navItems[activeTab].requestFocus()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    else -> false
                }
            }
        }
        activityGroup = group(t, R.string.group_recent_activity, btnClearActivity)
        activityEmpty = TextView(this).apply {
            text = getString(R.string.activity_empty)
            setTextColor(color(R.color.zinc_500))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        activityGroup.addView(activityEmpty)

        val g = group(t, R.string.group_system)
        val overlay = toggleRow(R.string.row_skip_overlay, null, { skipOverlayEnabled }) { skipOverlayEnabled = it }
        overlay.setOnClickListener {
            val enable = !prefs().skipOverlayEnabled
            edit { skipOverlayEnabled = enable }
            if (enable && !SkipMuteOverlay.canDraw(this)) requestOverlayPermission()
        }
        binders += {
            val p = prefs()
            overlay.setSubtitle(
                getString(
                    if (p.skipOverlayEnabled && !SkipMuteOverlay.canDraw(this)) R.string.row_skip_overlay_needs_permission
                    else R.string.row_skip_overlay_sub
                )
            )
        }
        addRow(t, g, overlay)

        rowOverlayCorner = segmentedRow(
            R.string.row_overlay_corner, null,
            CORNERS.map { getString(it.second) },
            get = { CORNERS.indexOfFirst { c -> c.first == overlayPosition }.coerceAtLeast(0) },
            set = { overlayPosition = CORNERS[it].first },
        )
        addRow(t, g, rowOverlayCorner)
        addRow(t, g, toggleRow(R.string.row_status_toasts, R.string.row_status_toasts_sub, { showStatusToast }) { showStatusToast = it })

        val version = SettingRow(this)
        version.setTitle(getString(R.string.row_version))
        version.trailing.addView(valueText().apply { text = getString(R.string.version_value_fmt, versionName()) })
        addRow(t, g, version)
    }

    private fun renderActivity(entries: List<ActivityEntry>) {
        if (entries == renderedActivity) return
        renderedActivity = entries
        val focused = activityRows.indexOfFirst { it.isFocused }

        activityGroup.removeAllViews()
        activityRows.clear()
        if (entries.isEmpty()) activityGroup.addView(activityEmpty)
        for (entry in entries) {
            if (activityRows.isNotEmpty()) activityGroup.addView(divider())
            val row = activityRow(entry)
            activityGroup.addView(row)
            activityRows += row
        }
        btnClearActivity.isVisible = entries.isNotEmpty()

        if (focused >= 0) {
            (activityRows.getOrNull(focused.coerceAtMost(activityRows.lastIndex)) ?: focusables(TAB_SYSTEM).firstOrNull())
                ?.requestFocus()
        }
    }

    private fun activityRow(e: ActivityEntry): SettingRow {
        val row = SettingRow(this)
        row.id = View.generateViewId()
        row.exitLeft = { navItems[activeTab] }
        val time = android.text.format.DateFormat.getTimeFormat(this).format(Date(e.startedAtMs))
        val app = e.appLabel ?: e.packageName ?: getString(R.string.activity_unknown_app)
        row.setTitle(getString(R.string.activity_title_fmt, time, app))
        row.setSubtitle(e.reason)
        row.trailing.addView(badge(getString(if (e.source == DetectionSource.MEDIA_SESSION) R.string.engine_media_session else R.string.engine_accessibility)))
        if (e.autoSkipped) row.trailing.addView(badge(getString(R.string.badge_skipped)), marginStart(6))
        val duration = when {
            e.isOngoing -> getString(R.string.activity_now)
            e.durationMs <= 0L -> "–"
            else -> formatDuration(e.durationMs)
        }
        row.trailing.addView(valueText().apply {
            text = duration
            minWidth = dp(48)
            gravity = Gravity.END
        }, marginStart(12))
        return row
    }

    // ------------------------------------------------------------------ rendering

    private fun renderAll(status: AdMuteStatus = AdMuteCoordinator.status.value) {
        lastStatus = status
        val prefs = prefs()
        accessibilityOn = AdAccessibilityService.isEnabledInSettings(this) || status.accessibilityActive
        mediaEnabled = AdMediaSessionListener.isEnabledInSettings(this)

        renderHeader(status, prefs)
        binders.forEach { it() }

        rowReduce.isVisible = prefs.muteMode == MuteMode.REDUCE
        fixedVolumeNote.isVisible = AdMuteCoordinator.isVolumeFixed(this)
        rowOverlayCorner.isVisible = prefs.skipOverlayEnabled
        renderActivity(status.recentActivity)

        updateDividers()
        linkFocus()
    }

    private fun renderHeader(status: AdMuteStatus, prefs: Prefs) {
        val anyEngine = accessibilityOn || status.mediaSessionActive
        val pausedLeft = snoozeRemainingMs()
        val (dot, label) = when {
            !anyEngine -> R.color.status_amber to getString(R.string.status_setup)
            pausedLeft > 0L -> R.color.status_amber to
                getString(R.string.status_paused_fmt, SnoozeController.remainingMinutes(pausedLeft))
            !prefs.masterEnabled -> R.color.zinc_500 to getString(R.string.status_off)
            status.testingAudio -> R.color.status_green to getString(R.string.status_testing)
            status.currentlyMuted -> R.color.status_green to withCounts(getString(R.string.status_muted), status)
            status.skipActive -> R.color.zinc_500 to withCounts(getString(R.string.status_sound_kept), status)
            else -> R.color.status_green to withCounts(getString(R.string.status_listening), status)
        }
        binding.statusDot.background.mutate().setTint(color(dot))
        binding.tvStatus.text = label
        binding.btnSkipMute.isVisible = status.currentlyMuted
    }

    private fun withCounts(base: String, s: AdMuteStatus): String {
        if (s.adsMutedCount == 0 && s.adsSkippedCount == 0) return base
        return getString(R.string.status_counts_fmt, base, s.adsMutedCount, s.adsSkippedCount)
    }

    /** Hides dividers next to hidden rows (and before the first visible row of each group). */
    private fun updateDividers() {
        for (g in groups) {
            var seenVisible = false
            for (i in 0 until g.childCount) {
                val child = g.getChildAt(i)
                if (child.tag == DIVIDER_TAG) {
                    val next = (i + 1 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it.tag != DIVIDER_TAG }
                    child.isVisible = seenVisible && next != null && next.isVisible
                } else if (child.isVisible) {
                    seenVisible = true
                }
            }
        }
    }

    /** Visible, focusable rows of [tab] in D-pad order. */
    private fun focusables(tab: Int): List<View> {
        val base: List<View> = if (tab == TAB_SYSTEM) {
            listOf<View>(btnClearActivity) + activityRows + focusOrder[tab]
        } else {
            focusOrder[tab]
        }
        return base.filter { it.isVisible && it.isFocusable }
    }

    /**
     * Explicit Up / Down chains so focus never leaks sideways into the rail: the first row's Up
     * goes to the header's Skip Mute (when shown), the last row's Down stays put.
     */
    private fun linkFocus() {
        if (!::btnClearActivity.isInitialized) return
        val skip = binding.btnSkipMute
        val skipShown = skip.isVisible
        for (tab in 0 until TAB_COUNT) {
            val views = focusables(tab)
            views.forEachIndexed { i, v ->
                v.nextFocusUpId = if (i == 0) (if (skipShown) skip.id else v.id) else views[i - 1].id
                v.nextFocusDownId = if (i == views.lastIndex) v.id else views[i + 1].id
            }
        }
        navItems.forEachIndexed { i, nav ->
            nav.nextFocusUpId = if (i == 0) (if (skipShown) skip.id else nav.id) else navItems[i - 1].id
            nav.nextFocusDownId = if (i == navItems.lastIndex) nav.id else navItems[i + 1].id
            nav.nextFocusLeftId = nav.id
        }
        skip.nextFocusDownId = navItems[activeTab].id
        skip.nextFocusLeftId = skip.id
        skip.nextFocusRightId = skip.id
    }

    // ------------------------------------------------------------------ row factories

    private enum class Status { ACTIVE, STARTING, OFF }

    private fun group(tab: Int, @StringRes label: Int? = null, action: View? = null): LinearLayout {
        val parent = sections[tab]
        val first = parent.childCount == 0
        if (label != null) {
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(36)
            }
            header.addView(TextView(this, null, 0, R.style.Text_AdMuteTV_SectionLabel).apply {
                text = getString(label).uppercase()
                setPadding(dp(4), 0, 0, 0)
            })
            header.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
            if (action != null) header.addView(action)
            parent.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (first) 0 else dp(20)
                bottomMargin = dp(6)
            })
        }
        val g = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_group)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        parent.addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (label == null && !first) topMargin = dp(16)
        })
        groups += g
        return g
    }

    private fun addRow(tab: Int, group: LinearLayout, row: SettingRow) {
        if (group.childCount > 0) group.addView(divider())
        if (row.id == View.NO_ID) row.id = View.generateViewId()
        row.exitLeft = { navItems[activeTab] }
        group.addView(row)
        focusOrder[tab] += row
    }

    private fun divider(): View = View(this).apply {
        tag = DIVIDER_TAG
        setBackgroundColor(color(R.color.zinc_800))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        }
    }

    private fun baseRow(@StringRes title: Int, @StringRes subtitle: Int?): SettingRow = SettingRow(this).apply {
        setTitle(getString(title))
        setSubtitle(subtitle?.let { getString(it) })
    }

    /** Title + pill switch; OK flips it. */
    private fun toggleRow(
        @StringRes title: Int,
        @StringRes subtitle: Int?,
        get: Prefs.() -> Boolean,
        set: Prefs.(Boolean) -> Unit,
    ): SettingRow {
        val row = baseRow(title, subtitle)
        val sw = PillSwitch(this)
        row.trailing.addView(sw)
        row.setOnClickListener {
            val next = !prefs().get()
            edit { set(next) }
        }
        binders += { sw.setOn(prefs().get()) }
        return row
    }

    /** Detector setup row: status dot + Active / Off + chevron; OK opens the system screen. */
    private fun statusRow(
        @StringRes title: Int,
        @StringRes subtitle: Int,
        onClick: () -> Unit,
        state: () -> Status,
    ): SettingRow {
        val row = baseRow(title, subtitle)
        val dot = StatusDot(this)
        val value = valueText()
        row.trailing.addView(dot)
        row.trailing.addView(value, marginStart(8))
        row.trailing.addView(chevron(), marginStart(10))
        row.setOnClickListener { onClick() }
        binders += {
            when (state()) {
                Status.ACTIVE -> {
                    dot.setColorRes(R.color.status_green)
                    value.setText(R.string.state_active)
                }
                Status.STARTING -> {
                    dot.setColorRes(R.color.status_amber)
                    value.setText(R.string.state_starting)
                }
                Status.OFF -> {
                    dot.setColorRes(R.color.zinc_500)
                    value.setText(R.string.state_off)
                }
            }
        }
        return row
    }

    /** Title + summary value + chevron; OK opens a screen or dialog. */
    private fun navRow(
        @StringRes title: Int,
        @StringRes subtitle: Int?,
        onClick: () -> Unit,
        value: Prefs.() -> String,
    ): SettingRow {
        val row = baseRow(title, subtitle)
        val tv = valueText()
        row.trailing.addView(tv)
        row.trailing.addView(chevron(), marginStart(10))
        row.setOnClickListener { onClick() }
        binders += { tv.text = prefs().value() }
        return row
    }

    /** Inline segmented control: Left / Right pick a segment, OK cycles. */
    private fun segmentedRow(
        @StringRes title: Int,
        @StringRes subtitle: Int?,
        labels: List<String>,
        get: Prefs.() -> Int,
        set: Prefs.(Int) -> Unit,
        after: ((Int) -> Unit)? = null,
    ): SettingRow {
        val row = baseRow(title, subtitle)
        val seg = SegmentedControl(this)
        seg.setOptions(labels)
        row.trailing.addView(seg)
        fun choose(i: Int) {
            edit { set(i) }
            after?.invoke(i)
        }
        row.onDpadLeft = {
            val i = prefs().get()
            if (i > 0) {
                choose(i - 1)
                true
            } else {
                false
            }
        }
        row.onDpadRight = {
            val i = prefs().get()
            if (i < labels.lastIndex) {
                choose(i + 1)
                true
            } else {
                false
            }
        }
        row.setOnClickListener { choose((prefs().get() + 1) % labels.size) }
        binders += { seg.select(prefs().get()) }
        return row
    }

    /** Stepped slider: Left / Right step (Left at the minimum returns to the rail), OK steps up and wraps. */
    private fun sliderRow(
        @StringRes title: Int,
        steps: Int,
        getStep: Prefs.() -> Int,
        setStep: Prefs.(Int) -> Unit,
        label: (Int) -> String,
        subtitle: (Int) -> String?,
    ): SettingRow {
        val row = SettingRow(this)
        row.setTitle(getString(title))
        val slider = StepSliderView(this)
        row.trailing.addView(slider)
        fun current() = prefs().getStep().coerceIn(0, steps)
        row.onDpadLeft = {
            val s = current()
            if (s > 0) {
                edit { setStep(s - 1) }
                true
            } else {
                false
            }
        }
        row.onDpadRight = {
            val s = current()
            if (s < steps) {
                edit { setStep(s + 1) }
                true
            } else {
                false
            }
        }
        row.setOnClickListener {
            val s = current()
            edit { setStep(if (s >= steps) 0 else s + 1) }
        }
        binders += {
            val s = current()
            val value = label(s)
            slider.setStep(s, steps, value)
            row.setValueDescription(value)
            row.setSubtitle(subtitle(s))
        }
        return row
    }

    private fun valueText(): TextView = TextView(this).apply {
        setTextColor(color(R.color.zinc_400))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        maxLines = 1
    }

    private fun chevron(): TextView = TextView(this).apply {
        text = "›"
        setTextColor(color(R.color.zinc_500))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        includeFontPadding = false
    }

    private fun badge(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color(R.color.zinc_400))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        background = ContextCompat.getDrawable(context, R.drawable.bg_badge)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        maxLines = 1
    }

    private fun marginStart(dpValue: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { marginStart = dp(dpValue) }

    // ------------------------------------------------------------------ actions

    /** Applies [change] to the prefs, tells the coordinator to reload, and re-renders. */
    private inline fun edit(change: Prefs.() -> Unit) {
        prefs().change()
        AdMuteCoordinator.reloadConfig(this)
        renderAll()
    }

    private fun prefs(): Prefs = AdMuteCoordinator.getPrefs(this)

    private fun snoozeRemainingMs(): Long {
        val until = lastStatus.snoozedUntilEpochMs
        return if (until <= 0L) 0L else (until - System.currentTimeMillis()).coerceAtLeast(0L)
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

    /**
     * Opens Accessibility settings. On Android TV 11+ the standard action can resolve to Google's
     * `frameworkpackagestubs` placeholder, which flashes and closes, and the TV-specific OEM link
     * can be a `.oemlink.` trampoline that closes itself too, so both are skipped and the Settings
     * home (with navigation guidance) is opened instead.
     */
    private fun openAccessibilitySettings() {
        when (val result = launchSettings(SettingsIntentResolver.accessibilityCandidates())) {
            is SettingsIntentResolver.Result.Open ->
                if (result.fallbackGuidance) toast(R.string.toast_a11y_settings_guidance, Toast.LENGTH_LONG)
            SettingsIntentResolver.Result.Unavailable ->
                toast(R.string.toast_a11y_unavailable, Toast.LENGTH_LONG)
        }
    }

    /** Opens Notification access (needed by the MediaSession detector), or explains how to grant it. */
    private fun openNotificationAccessSettings() {
        when (val result = launchSettings(SettingsIntentResolver.notificationListenerCandidates())) {
            is SettingsIntentResolver.Result.Open ->
                if (result.fallbackGuidance) toast(R.string.toast_media_settings_guidance, Toast.LENGTH_LONG)
            SettingsIntentResolver.Result.Unavailable ->
                toast(R.string.toast_media_unavailable, Toast.LENGTH_LONG)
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

    // ------------------------------------------------------------------ helpers

    private fun versionName(): String = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        info.versionName ?: "?"
    } catch (_: PackageManager.NameNotFoundException) {
        "?"
    }

    private fun toast(resId: Int, length: Int = Toast.LENGTH_SHORT) =
        Toast.makeText(this, resId, length).show()

    private fun color(@ColorRes res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun formatDuration(ms: Long): String {
        val total = (ms + 500L) / 1000L
        return if (total < 60L) "${total.coerceAtLeast(1L)}s" else "${total / 60L}m ${(total % 60L).toString().padStart(2, '0')}s"
    }

    private companion object {
        const val TAB_PROTECTION = 0
        const val TAB_AUDIO = 1
        const val TAB_APPS = 2
        const val TAB_SYSTEM = 3
        const val TAB_COUNT = 4
        val TAB_TITLES = intArrayOf(R.string.nav_protection, R.string.nav_audio, R.string.nav_apps, R.string.nav_system)

        const val STATE_TAB = "active_tab"
        const val TICK_MS = 15_000L
        const val DIVIDER_TAG = "divider"

        const val UNMUTE_SLIDER_MIN_MS = Prefs.MIN_UNMUTE_DELAY_MS
        const val UNMUTE_SLIDER_MAX_MS = Prefs.MAX_UNMUTE_DELAY_MS

        /** Overlay Corner segments, left to right. */
        val CORNERS: List<Pair<OverlayPosition, Int>> = listOf(
            OverlayPosition.TOP_LEFT to R.string.corner_tl,
            OverlayPosition.TOP_RIGHT to R.string.corner_tr,
            OverlayPosition.BOTTOM_LEFT to R.string.corner_bl,
            OverlayPosition.BOTTOM_RIGHT to R.string.corner_br,
        )
    }
}
