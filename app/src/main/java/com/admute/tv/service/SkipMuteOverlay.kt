package com.admute.tv.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.MuteMode
import com.admute.tv.core.OverlayPosition

/**
 * Optional floating "Ad Muted · Skip" pill, shown only while AdMute is holding the audio down
 * for an ad (driven by [AdMuteCoordinator], always on the main thread).
 *
 * - Uses TYPE_APPLICATION_OVERLAY with FLAG_NOT_FOCUSABLE, so it never takes D-pad focus or key
 *   events away from the streaming app underneath. It can be clicked with touch / a pointer
 *   remote; D-pad users skip from the AdMute app (Skip Mute) or simply press Volume Up.
 * - Needs the "Display over other apps" permission (SYSTEM_ALERT_WINDOW). Without it, or on ROMs
 *   that refuse overlays, every call is a silent no-op: nothing here may crash the detectors.
 */
object SkipMuteOverlay : AdMuteCoordinator.SkipOverlayHost {

    private const val TAG = "SkipMuteOverlay"

    private var view: TextView? = null
    private var windowManager: WindowManager? = null

    /** Registers this overlay with the coordinator. Safe to call repeatedly. */
    fun install(context: Context) {
        AdMuteCoordinator.installOverlayHost(context, this)
    }

    fun canDraw(context: Context): Boolean = try {
        Settings.canDrawOverlays(context)
    } catch (t: Throwable) {
        false
    }

    override fun show(context: Context, mode: MuteMode, position: OverlayPosition) {
        val app = context.applicationContext ?: context
        if (!canDraw(app)) {
            hide()
            return
        }
        try {
            val wm = windowManager ?: (app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: return
            windowManager = wm
            val existing = view
            val label = app.getString(if (mode == MuteMode.REDUCE) R.string.overlay_reduced else R.string.overlay_muted)
            if (existing != null) {
                existing.text = label
                wm.updateViewLayout(existing, layoutParams(app, position))
                return
            }
            val pill = createPill(app, label)
            wm.addView(pill, layoutParams(app, position))
            view = pill
        } catch (t: Throwable) {
            // BadTokenException / SecurityException / restricted TV ROMs: give up quietly.
            Log.w(TAG, "Could not show the skip overlay", t)
            view = null
        }
    }

    override fun hide() {
        val v = view ?: return
        view = null
        try {
            windowManager?.removeViewImmediate(v)
        } catch (t: Throwable) {
            Log.w(TAG, "Could not remove the skip overlay", t)
        }
    }

    private fun createPill(context: Context, label: String): TextView {
        val dp = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            // Zinc-dark pill matching the app: zinc-50 text on ~90% zinc-950, zinc-800 hairline.
            setTextColor(0xFFFAFAFA.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((18 * dp).toInt(), (8 * dp).toInt(), (18 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(0xE6121215.toInt())
                setStroke((1 * dp).toInt().coerceAtLeast(1), 0xFF27272A.toInt())
            }
            alpha = 0.95f
            isFocusable = false
            contentDescription = context.getString(R.string.overlay_skip_cd)
            setOnClickListener { v -> AdMuteCoordinator.skipCurrentMute(v.context) }
        }
    }

    private fun layoutParams(context: Context, position: OverlayPosition): WindowManager.LayoutParams {
        val margin = (40 * context.resources.displayMetrics.density).toInt()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, // minSdk 26
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = (if (position.top) Gravity.TOP else Gravity.BOTTOM) or
                (if (position.left) Gravity.LEFT else Gravity.RIGHT)
            x = margin
            y = margin
            title = "AdMute Skip"
        }
    }
}
