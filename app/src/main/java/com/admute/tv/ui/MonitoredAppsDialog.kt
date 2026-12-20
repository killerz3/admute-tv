package com.admute.tv.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.AppCatalogSorter
import com.admute.tv.core.AppEntry
import com.admute.tv.core.AppFilter
import com.admute.tv.ui.widget.PillSwitch
import com.admute.tv.ui.widget.SettingRow

/**
 * Monitored Apps: every launchable TV app with a switch (on = monitored). Switching an app off adds
 * it to [com.admute.tv.core.Prefs.userExcludedPackages], so neither the Accessibility nor the
 * MediaSession detector mutes or auto-skips in it. Changes apply immediately.
 *
 * Apps are discovered with `queryIntentActivities` for MAIN + LEANBACK_LAUNCHER / LAUNCHER, which the
 * manifest's `<queries>` makes visible on Android 11+ (no QUERY_ALL_PACKAGES).
 */
class MonitoredAppsDialog(
    private val activity: AppCompatActivity,
    private val onChanged: () -> Unit,
) {
    private val dp = activity.resources.displayMetrics.density
    private var dialog: AlertDialog? = null

    fun show() {
        val apps = AppCatalogSorter.sortApps(loadApps())
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(28), px(24), px(28), px(20))
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(activity).apply {
            setText(R.string.apps_title)
            setTextColor(color(R.color.zinc_50))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val done = TextView(activity, null, 0, R.style.Widget_AdMuteTV_ButtonZinc).apply {
            setText(R.string.words_done)
            setOnClickListener { dialog?.dismiss() }
        }
        header.addView(done)
        content.addView(header)

        content.addView(TextView(activity).apply {
            setText(R.string.apps_subtitle)
            setTextColor(color(R.color.zinc_400))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, px(6), 0, px(14))
        })

        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(activity, R.drawable.bg_group)
            setPadding(px(4), px(4), px(4), px(4))
        }
        if (apps.isEmpty()) {
            list.addView(TextView(activity).apply {
                setText(R.string.apps_empty)
                setTextColor(color(R.color.zinc_500))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(px(16), px(14), px(16), px(14))
            })
        }
        apps.forEachIndexed { i, app ->
            if (i > 0) list.addView(divider())
            list.addView(appRow(app))
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        content.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dialog = ZincDialogs.builder(activity)
            .setView(content)
            .create()
            .also { d ->
                // Builder already adds the scrim; explicit here because this full-height list dialog
                // covers most of the right pane and must never leave it at full brightness.
                ZincDialogs.applyScrim(d)
                d.setOnShowListener { (list.getChildAt(0)?.takeIf { it is SettingRow } ?: done).requestFocus() }
                d.show()
            }
    }

    private fun appRow(app: AppEntry): SettingRow {
        val row = SettingRow(activity)
        row.setTitle(app.label)
        if (AppCatalogSorter.isStreaming(app.packageName)) row.setSubtitle(activity.getString(R.string.apps_streaming))
        val sw = PillSwitch(activity)
        row.trailing.addView(sw)
        fun monitored() = app.packageName !in prefs().userExcludedPackages
        sw.setOn(monitored(), animate = false)
        row.setOnClickListener {
            val p = prefs()
            p.userExcludedPackages = AppFilter.setMonitored(p.userExcludedPackages, app.packageName, !monitored())
            AdMuteCoordinator.reloadConfig(activity)
            sw.setOn(monitored())
            onChanged()
        }
        return row
    }

    private fun prefs() = AdMuteCoordinator.getPrefs(activity)

    /** Launchable TV and phone-style apps, de-duplicated by package (labels resolved once). */
    private fun loadApps(): List<AppEntry> {
        val pm = activity.packageManager
        val found = LinkedHashMap<String, AppEntry>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (info in query(pm, intent)) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg in found || AppFilter.isHiddenFromCatalog(pkg)) continue
                val label = try {
                    info.loadLabel(pm).toString()
                } catch (_: RuntimeException) {
                    pkg
                }.ifBlank { pkg }
                found[pkg] = AppEntry(pkg, label)
            }
        }
        return found.values.toList()
    }

    private fun query(pm: PackageManager, intent: Intent): List<ResolveInfo> = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun divider() = android.view.View(activity).apply {
        setBackgroundColor(color(R.color.zinc_800))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)).apply {
            marginStart = px(12)
            marginEnd = px(12)
        }
    }

    private fun color(res: Int) = ContextCompat.getColor(activity, res)

    private fun px(value: Int) = (value * dp).toInt()
}
