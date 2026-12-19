package com.admute.tv.core

/**
 * Picks which system Settings screen to open, skipping placeholder "stub" activities.
 *
 * On Android TV 11+ (verified on a Xiaomi MiTV-AXSO2), `android.settings.ACCESSIBILITY_SETTINGS`
 * resolves to Google's `com.google.android.tv.frameworkpackagestubs/.Stubs$SettingsStub`. That
 * stub matches the intent, so `startActivity()` succeeds without throwing, flashes and finishes
 * straight away: the user lands back in AdMute with no error. The real TV Settings screens live
 * behind other actions (`ACCESSIBILITY_TV_OEM_LINK`, `SETTINGS`), so every candidate is resolved
 * first and stub targets are skipped.
 *
 * The same TV's `ACCESSIBILITY_TV_OEM_LINK` resolves to
 * `com.android.tv.settings/.oemlink.AccessibilitySettingsActivity`, a trampoline that closes itself
 * after ~0.5 s and bounces back to AdMute, so `.oemlink.` activities are treated as stubs too and
 * the Settings home (with navigation guidance) is opened instead.
 *
 * Pure Kotlin (no Android types) so the whole decision is JVM unit-testable. The Android side
 * turns an [IntentSpec] into an `Intent`, resolves it with `PackageManager.resolveActivity` into a
 * [ResolvedTarget], and launches the chosen one.
 */
object SettingsIntentResolver {

    const val ACTION_ACCESSIBILITY_SETTINGS = "android.settings.ACCESSIBILITY_SETTINGS"
    const val ACTION_ACCESSIBILITY_TV_OEM_LINK = "android.settings.ACCESSIBILITY_TV_OEM_LINK"
    const val ACTION_SETTINGS = "android.settings.SETTINGS"
    const val ACTION_MANAGE_OVERLAY_PERMISSION = "android.settings.action.MANAGE_OVERLAY_PERMISSION"
    const val ACTION_NOTIFICATION_LISTENER_SETTINGS = "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"

    /** Package substring of Google's placeholder activities (`frameworkpackagestubs`). */
    private const val STUB_PACKAGE_MARKER = "frameworkpackagestubs"

    /** Class-name marker of placeholder activities (`Stubs$SettingsStub`, `EmptyStubActivity`…). */
    private const val STUB_CLASS_MARKER = "Stub"

    /** Package segment of self-closing OEM trampoline activities (`….oemlink.…Activity`). */
    private const val OEM_LINK_MARKER = ".oemlink."

    /** An intent to try: an action plus an optional data URI (e.g. `package:com.admute.tv`). */
    data class IntentSpec(val action: String, val dataUri: String? = null)

    /** Where an [IntentSpec] resolved to on this device (from `ResolveInfo.activityInfo`). */
    data class ResolvedTarget(
        val packageName: String?,
        val className: String?,
        val exported: Boolean = true,
    )

    /**
     * One entry of an ordered candidate list. [fallbackGuidance] means the screen is only a
     * general starting point (e.g. the Settings home), so the caller should tell the user where
     * to navigate from there.
     */
    data class Candidate(val spec: IntentSpec, val fallbackGuidance: Boolean = false)

    sealed class Result {
        /** [candidate] was launched (or, from the `resolve*` functions, is the one to launch). */
        data class Open(val candidate: Candidate) : Result() {
            val spec: IntentSpec get() = candidate.spec
            val fallbackGuidance: Boolean get() = candidate.fallbackGuidance
        }

        /** No usable, non-stub screen exists (or every launch failed): show the ADB hint. */
        object Unavailable : Result()
    }

    /**
     * True when [target] must not be launched: nothing resolved, the activity isn't exported, or
     * it is a placeholder stub (a `frameworkpackagestubs` package or a class named `…Stub…`), or a
     * self-closing `.oemlink.` trampoline. Real Settings activities (`com.android.settings`,
     * `com.android.tv.settings`) never use "Stub" in their class names.
     */
    fun isStubTarget(target: ResolvedTarget?): Boolean {
        if (target == null) return true
        val pkg = target.packageName?.trim().orEmpty()
        val cls = target.className?.trim().orEmpty()
        if (pkg.isEmpty() || cls.isEmpty() || !target.exported) return true
        if (pkg.contains(STUB_PACKAGE_MARKER, ignoreCase = true)) return true
        if (cls.contains(OEM_LINK_MARKER, ignoreCase = true)) return true
        // Only the simple class name, so a package segment like ".stubs." can't false-match.
        val simpleName = cls.substringAfterLast('.')
        return simpleName.contains(STUB_CLASS_MARKER)
    }

    /** Ordered candidates for the Accessibility screen. */
    fun accessibilityCandidates(): List<Candidate> = listOf(
        Candidate(IntentSpec(ACTION_ACCESSIBILITY_SETTINGS)),
        Candidate(IntentSpec(ACTION_ACCESSIBILITY_TV_OEM_LINK)),
        Candidate(IntentSpec(ACTION_SETTINGS), fallbackGuidance = true),
    )

    /**
     * Ordered candidates for "Display over other apps". The bare action is the fallback for TV
     * ROMs whose `SystemAlertActivity` intent filter has no `package:` scheme.
     */
    fun overlayCandidates(packageName: String): List<Candidate> = listOf(
        Candidate(IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName")),
        Candidate(IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION)),
    )

    /**
     * Ordered candidates for "Notification access" (needed by the MediaSession detector). Verified
     * on MiTV-AXSO2 to resolve to `com.android.tv.settings/.privacy.NotificationAccessActivity`.
     */
    fun notificationListenerCandidates(): List<Candidate> = listOf(
        Candidate(IntentSpec(ACTION_NOTIFICATION_LISTENER_SETTINGS)),
        Candidate(IntentSpec(ACTION_SETTINGS), fallbackGuidance = true),
    )

    /** [candidates] whose intent resolves to a real (non-stub) activity, order preserved. */
    fun usableCandidates(
        candidates: List<Candidate>,
        resolver: (IntentSpec) -> ResolvedTarget?,
    ): List<Candidate> = candidates.filter { !isStubTarget(resolver(it.spec)) }

    /** First usable Accessibility screen, without launching anything. */
    fun resolveAccessibility(resolver: (IntentSpec) -> ResolvedTarget?): Result =
        firstUsable(accessibilityCandidates(), resolver)

    /** First usable Notification access screen, without launching anything. */
    fun resolveNotificationListener(resolver: (IntentSpec) -> ResolvedTarget?): Result =
        firstUsable(notificationListenerCandidates(), resolver)

    /** First usable overlay-permission screen, without launching anything. */
    fun resolveOverlayPermission(
        packageName: String,
        resolver: (IntentSpec) -> ResolvedTarget?,
    ): Result = firstUsable(overlayCandidates(packageName), resolver)

    /**
     * Launches the first usable candidate. [launch] returns false (or throws [SecurityException])
     * when starting it failed at runtime, e.g. a ROM-specific permission guard; the next usable
     * candidate is then tried. Returns the candidate that opened, or [Result.Unavailable].
     */
    fun launchFirst(
        candidates: List<Candidate>,
        resolver: (IntentSpec) -> ResolvedTarget?,
        launch: (IntentSpec) -> Boolean,
    ): Result {
        for (candidate in usableCandidates(candidates, resolver)) {
            val started = try {
                launch(candidate.spec)
            } catch (_: SecurityException) {
                false
            }
            if (started) return Result.Open(candidate)
        }
        return Result.Unavailable
    }

    private fun firstUsable(
        candidates: List<Candidate>,
        resolver: (IntentSpec) -> ResolvedTarget?,
    ): Result = usableCandidates(candidates, resolver).firstOrNull()
        ?.let { Result.Open(it) }
        ?: Result.Unavailable
}
