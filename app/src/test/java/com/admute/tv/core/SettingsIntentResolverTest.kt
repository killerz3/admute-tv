package com.admute.tv.core

import com.admute.tv.core.SettingsIntentResolver.ACTION_ACCESSIBILITY_SETTINGS
import com.admute.tv.core.SettingsIntentResolver.ACTION_ACCESSIBILITY_TV_OEM_LINK
import com.admute.tv.core.SettingsIntentResolver.ACTION_MANAGE_OVERLAY_PERMISSION
import com.admute.tv.core.SettingsIntentResolver.ACTION_NOTIFICATION_LISTENER_SETTINGS
import com.admute.tv.core.SettingsIntentResolver.ACTION_SETTINGS
import com.admute.tv.core.SettingsIntentResolver.IntentSpec
import com.admute.tv.core.SettingsIntentResolver.ResolvedTarget
import com.admute.tv.core.SettingsIntentResolver.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIntentResolverTest {

    private val pkg = "com.admute.tv"
    private val overlayWithPackage = IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION, "package:$pkg")
    private val overlayBare = IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION)

    // Real-world targets.
    private val googleTvStub = ResolvedTarget(
        "com.google.android.tv.frameworkpackagestubs",
        "com.google.android.tv.frameworkpackagestubs.Stubs\$SettingsStub",
    )
    private val emptyStub = ResolvedTarget("com.android.tv.settings", "com.android.tv.settings.EmptyStubActivity")
    /** MiTV-AXSO2: resolves fine but closes itself after ~0.5 s (v1.1.2 regression). */
    private val tvOemA11y = ResolvedTarget(
        "com.android.tv.settings",
        "com.android.tv.settings.oemlink.AccessibilitySettingsActivity",
    )
    /** A real TV accessibility screen behind the OEM link on other ROMs. */
    private val tvRealA11y = ResolvedTarget(
        "com.android.tv.settings",
        "com.android.tv.settings.accessibility.AccessibilityActivity",
    )
    /** MiTV-AXSO2: ACTION_NOTIFICATION_LISTENER_SETTINGS (exported=true). */
    private val tvNotificationAccess = ResolvedTarget(
        "com.android.tv.settings",
        "com.android.tv.settings.privacy.NotificationAccessActivity",
    )
    private val notificationListener = IntentSpec(ACTION_NOTIFICATION_LISTENER_SETTINGS)
    private val tvMainSettings = ResolvedTarget("com.android.tv.settings", "com.android.tv.settings.MainSettings")
    private val phoneA11y = ResolvedTarget(
        "com.android.settings",
        "com.android.settings.Settings\$AccessibilitySettingsActivity",
    )
    private val tvSystemAlert = ResolvedTarget(
        "com.android.tv.settings",
        "com.android.tv.settings.device.apps.specialaccess.SystemAlertActivity",
    )

    private fun resolverOf(vararg pairs: Pair<IntentSpec, ResolvedTarget?>): (IntentSpec) -> ResolvedTarget? {
        val map = pairs.toMap()
        return { map[it] }
    }

    private fun a11y(action: String) = IntentSpec(action)

    private fun assertOpens(result: Result, spec: IntentSpec, guidance: Boolean) {
        assertTrue("expected Open but was $result", result is Result.Open)
        result as Result.Open
        assertEquals(spec, result.spec)
        assertEquals(guidance, result.fallbackGuidance)
    }

    // ------------------------------------------------------------------ isStubTarget

    @Test
    fun rejectsNullAndBlankTargets() {
        assertTrue(SettingsIntentResolver.isStubTarget(null))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget(null, "a.B")))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("a", null)))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget(" ", "a.B")))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("a", "")))
    }

    @Test
    fun rejectsFrameworkPackageStubsPackageCaseInsensitively() {
        assertTrue(SettingsIntentResolver.isStubTarget(googleTvStub))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.example.FrameworkPackageStubs", "x.RealName")))
    }

    @Test
    fun rejectsStubClassNames() {
        assertTrue(SettingsIntentResolver.isStubTarget(emptyStub))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem.settings", "com.oem.settings.StubActivity")))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem", "com.oem.Stubs\$SettingsStub")))
    }

    @Test
    fun rejectsUnexportedActivity() {
        assertTrue(SettingsIntentResolver.isStubTarget(tvRealA11y.copy(exported = false)))
    }

    @Test
    fun rejectsSelfClosingOemLinkTrampolines() {
        assertTrue(SettingsIntentResolver.isStubTarget(tvOemA11y))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem.settings", "com.oem.settings.OemLink.Foo")))
        assertTrue(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem.settings", "com.oem.settings.OEMLINK.A11y")))
        // "oemlink" only as part of a class name, not a package segment, is not a trampoline.
        assertFalse(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem", "com.oem.settings.OemLinkSettings")))
    }

    @Test
    fun acceptsRealSettingsActivities() {
        for (t in listOf(tvRealA11y, tvMainSettings, phoneA11y, tvSystemAlert, tvNotificationAccess)) {
            assertFalse("$t should be usable", SettingsIntentResolver.isStubTarget(t))
        }
        // "stubs" only in a package segment doesn't make a real class a stub.
        assertFalse(SettingsIntentResolver.isStubTarget(ResolvedTarget("com.oem", "com.oem.stubs.RealSettings")))
    }

    // ------------------------------------------------------------------ accessibility

    @Test
    fun xiaomiMiTvSkipsStubAndOemLinkAndOpensSettingsWithGuidance() {
        // Verified on MiTV-AXSO2: the standard action is a frameworkpackagestubs stub and the OEM
        // link is a .oemlink. trampoline that bounces straight back, so Settings home + toast.
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to googleTvStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvOemA11y,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(resolver), a11y(ACTION_SETTINGS), true)
    }

    @Test
    fun realOemLinkTargetIsStillUsed() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to googleTvStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvRealA11y,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(resolver), a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK), false)
    }

    @Test
    fun standardDeviceOpensAccessibilitySettingsDirectly() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to phoneA11y,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvOemA11y,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(resolver), a11y(ACTION_ACCESSIBILITY_SETTINGS), false)
    }

    @Test
    fun lockedRomFallsBackToSettingsHomeWithGuidance() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to googleTvStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to null,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(resolver), a11y(ACTION_SETTINGS), true)

        val bothStubbed = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to emptyStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to googleTvStub,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(bothStubbed), a11y(ACTION_SETTINGS), true)
    }

    @Test
    fun completelyLockedRomIsUnavailable() {
        val allStubs = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to googleTvStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to emptyStub,
            a11y(ACTION_SETTINGS) to googleTvStub,
        )
        assertSame(Result.Unavailable, SettingsIntentResolver.resolveAccessibility(allStubs))
        assertSame(Result.Unavailable, SettingsIntentResolver.resolveAccessibility { null })
    }

    @Test
    fun unexportedAccessibilityTargetIsSkipped() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to phoneA11y.copy(exported = false),
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvRealA11y,
        )
        assertOpens(SettingsIntentResolver.resolveAccessibility(resolver), a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK), false)
    }

    @Test
    fun accessibilityCandidateOrder() {
        val c = SettingsIntentResolver.accessibilityCandidates()
        assertEquals(
            listOf(ACTION_ACCESSIBILITY_SETTINGS, ACTION_ACCESSIBILITY_TV_OEM_LINK, ACTION_SETTINGS),
            c.map { it.spec.action },
        )
        assertEquals(listOf(false, false, true), c.map { it.fallbackGuidance })
        assertTrue(c.all { it.spec.dataUri == null })
    }

    // ------------------------------------------------------------------ overlay permission

    @Test
    fun overlayPrefersPackageUri() {
        val resolver = resolverOf(overlayWithPackage to tvSystemAlert, overlayBare to tvSystemAlert)
        assertOpens(SettingsIntentResolver.resolveOverlayPermission(pkg, resolver), overlayWithPackage, false)
        assertEquals("package:com.admute.tv", overlayWithPackage.dataUri)
    }

    @Test
    fun overlayFallsBackToBareActionWhenPackageUriMissingOrStubbed() {
        for (packageTarget in listOf(null, googleTvStub, emptyStub)) {
            val resolver = resolverOf(overlayWithPackage to packageTarget, overlayBare to tvSystemAlert)
            assertOpens(SettingsIntentResolver.resolveOverlayPermission(pkg, resolver), overlayBare, false)
        }
    }

    @Test
    fun overlayUnavailableWhenBothStubbedOrMissing() {
        assertSame(
            Result.Unavailable,
            SettingsIntentResolver.resolveOverlayPermission(
                pkg,
                resolverOf(overlayWithPackage to googleTvStub, overlayBare to emptyStub),
            ),
        )
        assertSame(Result.Unavailable, SettingsIntentResolver.resolveOverlayPermission(pkg) { null })
    }

    // ------------------------------------------------------------------ runtime launch fallback

    @Test
    fun launchFallsThroughWhenFirstCandidateThrowsSecurityException() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to phoneA11y,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvRealA11y,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        val attempts = mutableListOf<IntentSpec>()
        val result = SettingsIntentResolver.launchFirst(SettingsIntentResolver.accessibilityCandidates(), resolver) {
            attempts += it
            if (it.action == ACTION_ACCESSIBILITY_SETTINGS) throw SecurityException("guarded")
            true
        }
        assertOpens(result, a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK), false)
        assertEquals(listOf(a11y(ACTION_ACCESSIBILITY_SETTINGS), a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK)), attempts)
    }

    @Test
    fun launchFallsThroughWhenLauncherReportsFailure() {
        val resolver = resolverOf(
            a11y(ACTION_ACCESSIBILITY_SETTINGS) to googleTvStub,
            a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK) to tvRealA11y,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        val attempts = mutableListOf<IntentSpec>()
        val result = SettingsIntentResolver.launchFirst(SettingsIntentResolver.accessibilityCandidates(), resolver) {
            attempts += it
            it.action != ACTION_ACCESSIBILITY_TV_OEM_LINK // e.g. ActivityNotFoundException caught by the caller
        }
        assertOpens(result, a11y(ACTION_SETTINGS), true)
        // The stub is never launched.
        assertEquals(listOf(a11y(ACTION_ACCESSIBILITY_TV_OEM_LINK), a11y(ACTION_SETTINGS)), attempts)
    }

    @Test
    fun launchUnavailableWhenEveryUsableCandidateFails() {
        val resolver = resolverOf(overlayWithPackage to tvSystemAlert, overlayBare to tvSystemAlert)
        var calls = 0
        val result = SettingsIntentResolver.launchFirst(SettingsIntentResolver.overlayCandidates(pkg), resolver) {
            calls++
            throw SecurityException("denied")
        }
        assertSame(Result.Unavailable, result)
        assertEquals(2, calls)
    }

    @Test
    fun launchNeverCallsLauncherWhenAllStubbed() {
        var called: IntentSpec? = null
        val result = SettingsIntentResolver.launchFirst(
            SettingsIntentResolver.overlayCandidates(pkg),
            resolverOf(overlayWithPackage to googleTvStub, overlayBare to null),
        ) { called = it; true }
        assertSame(Result.Unavailable, result)
        assertNull(called)
    }

    // ------------------------------------------------------------------ notification access

    @Test
    fun notificationListenerCandidateOrder() {
        val c = SettingsIntentResolver.notificationListenerCandidates()
        assertEquals(listOf(ACTION_NOTIFICATION_LISTENER_SETTINGS, ACTION_SETTINGS), c.map { it.spec.action })
        assertEquals(listOf(false, true), c.map { it.fallbackGuidance })
        assertEquals("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS", ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    @Test
    fun xiaomiMiTvOpensNotificationAccessDirectly() {
        val resolver = resolverOf(
            notificationListener to tvNotificationAccess,
            a11y(ACTION_SETTINGS) to tvMainSettings,
        )
        assertOpens(SettingsIntentResolver.resolveNotificationListener(resolver), notificationListener, false)
    }

    @Test
    fun stubbedNotificationAccessFallsBackToSettingsWithGuidance() {
        for (bad in listOf(null, googleTvStub, emptyStub, tvNotificationAccess.copy(exported = false),
            ResolvedTarget("com.android.tv.settings", "com.android.tv.settings.oemlink.NotificationAccess"))) {
            val resolver = resolverOf(notificationListener to bad, a11y(ACTION_SETTINGS) to tvMainSettings)
            assertOpens(SettingsIntentResolver.resolveNotificationListener(resolver), a11y(ACTION_SETTINGS), true)
        }
    }

    @Test
    fun notificationAccessUnavailableShowsAdbHint() {
        val resolver = resolverOf(notificationListener to googleTvStub, a11y(ACTION_SETTINGS) to googleTvStub)
        assertSame(Result.Unavailable, SettingsIntentResolver.resolveNotificationListener(resolver))
        assertSame(Result.Unavailable, SettingsIntentResolver.resolveNotificationListener { null })
    }

    @Test
    fun notificationLaunchFallsThroughOnSecurityException() {
        val resolver = resolverOf(notificationListener to tvNotificationAccess, a11y(ACTION_SETTINGS) to tvMainSettings)
        val result = SettingsIntentResolver.launchFirst(
            SettingsIntentResolver.notificationListenerCandidates(),
            resolver,
        ) { spec -> if (spec == notificationListener) throw SecurityException("guarded") else true }
        assertOpens(result, a11y(ACTION_SETTINGS), true)
    }
}
