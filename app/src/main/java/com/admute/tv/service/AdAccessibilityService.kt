package com.admute.tv.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.DetectionSource
import com.admute.tv.core.MatchResult
import com.admute.tv.core.RegionFilter
import com.admute.tv.core.ScanConfig
import com.admute.tv.core.ScanPass

/**
 * Detects ad overlays (e.g. "Ad", "Skip Ad", "Sponsored") by scanning the accessibility
 * node tree of the active window.
 *
 * Scans are triggered by accessibility events (throttled) and by a light 1s heartbeat so that
 * ads which vanish without emitting an event are still cleared (unmute) in a timely way.
 *
 * When the scan mode is Custom Boxes (and at least one box exists), only nodes whose on-screen
 * bounds have their centre inside a custom box are checked. Nodes with empty bounds are not visible
 * and are skipped in that mode; if the screen size can't be determined, filtering is skipped.
 * Corners Only / Full Screen do not restrict this detector, which reads text, not pixels.
 *
 * Each node's text and content description are fed to a [ScanPass], which applies the "Never
 * Mute" rules (negative words / full phrases) with the user's scope: same node only, or the whole
 * screen.
 */
class AdAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastScanUptime = 0L
    private var running = false

    private val periodicTick = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                scan(force = true)
                AdMuteCoordinator.checkTimeout(this@AdAccessibilityService)
            } catch (t: Throwable) {
                Log.w(TAG, "Periodic scan failed", t)
            } finally {
                if (running) handler.postDelayed(this, PERIODIC_INTERVAL_MS)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        SkipMuteOverlay.install(this)
        AdMuteCoordinator.setServiceActive(this, DetectionSource.ACCESSIBILITY, true)
        handler.removeCallbacks(periodicTick)
        handler.postDelayed(periodicTick, PERIODIC_INTERVAL_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!running || event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> scan(force = false)
            else -> Unit
        }
    }

    override fun onInterrupt() {
        stopWork()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopWork()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopWork()
        super.onDestroy()
    }

    private fun stopWork() {
        handler.removeCallbacksAndMessages(null)
        if (running) {
            running = false
            AdMuteCoordinator.setServiceActive(this, DetectionSource.ACCESSIBILITY, false)
        }
    }

    /** Scans the active window; [force] bypasses the event throttle (used by the heartbeat). */
    private fun scan(force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastScanUptime < MIN_SCAN_GAP_MS) return
        lastScanUptime = now

        val prefs = AdMuteCoordinator.getPrefs(this)
        if (!prefs.masterEnabled) {
            AdMuteCoordinator.reportScan(this, DetectionSource.ACCESSIBILITY, MatchResult(false))
            return
        }

        val root = try {
            rootInActiveWindow
        } catch (t: Throwable) {
            Log.w(TAG, "rootInActiveWindow failed", t)
            null
        } ?: return

        val result = try {
            if (prefs.isIgnoredPackage(root.packageName?.toString())) {
                MatchResult(false)
            } else {
                scanTree(root)
            }
        } finally {
            release(root)
        }
        AdMuteCoordinator.reportScan(this, DetectionSource.ACCESSIBILITY, result)
    }

    /**
     * Iterative depth-first walk, bounded by [MAX_NODES] and [MAX_DEPTH]. Takes ownership of
     * nothing: [root] is released by the caller; every child fetched here is released here.
     */
    private fun scanTree(root: AccessibilityNodeInfo): MatchResult {
        val pass = AdMuteCoordinator.newScanPass(this)
        val zone = zoneFilter()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        var visited = 0

        try {
            while (stack.isNotEmpty() && visited < MAX_NODES && !pass.isDecided()) {
                val (node, depth) = stack.removeLast()
                visited++

                checkNode(node, pass, zone)

                if (!pass.isDecided() && depth < MAX_DEPTH) {
                    val count = node.childCount
                    // Push in reverse so children are visited in natural order.
                    for (i in count - 1 downTo 0) {
                        val child = try {
                            node.getChild(i)
                        } catch (t: Throwable) {
                            null
                        } ?: continue
                        stack.addLast(child to depth + 1)
                    }
                }
                if (node !== root) release(node)
            }
        } finally {
            // Release anything left unvisited (early exit / limits hit).
            while (stack.isNotEmpty()) {
                val (n, _) = stack.removeLast()
                if (n !== root) release(n)
            }
        }
        return pass.result()
    }

    /** Custom-box filter for this scan, or null when nodes should not be filtered by position. */
    private fun zoneFilter(): ZoneFilter? {
        val config = AdMuteCoordinator.getScanConfig(this)
        if (!config.customBoxesActive) return null
        val screen = DisplayInfo.screenSize(this)
        if (!screen.isValid) return null
        return ZoneFilter(config, screen.width, screen.height)
    }

    private class ZoneFilter(val config: ScanConfig, val width: Int, val height: Int) {
        private val rect = Rect()

        fun accepts(node: AccessibilityNodeInfo): Boolean {
            try {
                node.getBoundsInScreen(rect)
            } catch (_: RuntimeException) {
                return false
            }
            if (rect.isEmpty) return false // not on screen
            return config.accepts(RegionFilter.Box(rect.left, rect.top, rect.right, rect.bottom), width, height)
        }
    }

    /** Feeds this node's text and content description (if inside the scan zone) to [pass]. */
    private fun checkNode(node: AccessibilityNodeInfo, pass: ScanPass, zone: ZoneFilter?) {
        val text = node.text?.toString()
        val desc = node.contentDescription?.toString()
        if (text.isNullOrBlank() && desc.isNullOrBlank()) return
        // Children are still traversed by the caller even if this node is outside every box.
        if (zone != null && !zone.accepts(node)) return
        if (pass.offer(text)) return
        // Skip a description that merely repeats the text.
        if (desc != text) pass.offer(desc)
    }

    /**
     * recycle() is deprecated and a no-op from API 33 (and misuse is harmless there), but it still
     * matters for pooling on API 26-32. Never touch a node after releasing it.
     */
    @Suppress("DEPRECATION")
    private fun release(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle()
            } catch (_: Throwable) {
                // Already recycled or otherwise invalid; ignore.
            }
        }
    }

    companion object {
        private const val TAG = "AdAccessibilityService"
        private const val MIN_SCAN_GAP_MS = 350L
        private const val PERIODIC_INTERVAL_MS = 1000L
        private const val MAX_NODES = 300
        private const val MAX_DEPTH = 24

        /** True if this service is listed in Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES. */
        fun isEnabledInSettings(context: Context): Boolean {
            val enabled = try {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            } catch (t: Throwable) {
                null
            }
            if (enabled.isNullOrEmpty()) return false
            val self = ComponentName(context.packageName, AdAccessibilityService::class.java.name)
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component != null && component == self) return true
            }
            return false
        }
    }
}
