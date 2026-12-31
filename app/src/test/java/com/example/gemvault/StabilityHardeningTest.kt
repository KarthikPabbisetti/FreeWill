package com.example.gemvault

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.blocker.BlockerEngineCoordinator
import com.example.gemvault.blocker.BlockerRulesSnapshot
import com.example.gemvault.data.local.DirectBootLockStore
import com.example.gemvault.data.local.GemVaultDatabase
import com.example.gemvault.data.local.UserPreferences
import com.example.gemvault.data.local.model.AppLimitPolicy
import com.example.gemvault.data.local.model.FocusMode
import com.example.gemvault.focus.FocusEngineCoordinator
import com.example.gemvault.focus.FocusSessionConfig
import com.example.gemvault.focus.UltraFocusConfig
import com.example.gemvault.overlay.AppBlockerInterceptor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StabilityHardeningTest {

    @Test
    fun deviceAdminIsNotRevokedDuringIdleRefreshOrSessionStop() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(context, AppDeviceAdminReceiver::class.java)
        Shadows.shadowOf(dpm).setActiveAdmin(admin)
        assertTrue(dpm.isAdminActive(admin))

        FocusEngineCoordinator.setStrictBlockUninstallFlag(context, false)

        // Idle shield refresh must NEVER auto-revoke Device Admin
        val shield = DetoxShieldController(context)
        shield.refresh()
        assertTrue("Device Admin should stay active on DetoxShieldController.refresh()", dpm.isAdminActive(admin))

        // Turning off Ultra Focus / stopping a focus session must NEVER auto-revoke Device Admin
        val coordinator = FocusEngineCoordinator.getInstance(context)
        if (coordinator.runtimeState.value != null) {
            coordinator.stopSession(completedNaturally = false)
        }
        val started = coordinator.startSession(
            FocusSessionConfig(
                mode = FocusMode.TIMER,
                timerDurationMs = 25 * 60_000L,
                ultraFocus = UltraFocusConfig(uninstallProtection = true)
            )
        )
        assertTrue(started.config.ultraFocus.uninstallProtection)
        coordinator.updateActiveUltraFocus(UltraFocusConfig(uninstallProtection = false))
        assertTrue("Device Admin should stay active when Ultra Focus toggles off", dpm.isAdminActive(admin))

        coordinator.stopSession(completedNaturally = true)
        assertTrue("Device Admin should stay active after focus session completes", dpm.isAdminActive(admin))

        // Only explicit releaseDeviceAdminIfIdle (called on manual release / user turning off strict uninstall) removes it
        val released = FocusEngineCoordinator.releaseDeviceAdminIfIdle(context)
        assertTrue(released)
        assertFalse(dpm.isAdminActive(admin))
    }

    @Test
    fun emergencyPassGraceWindowGrantsImmediateFiveMinuteAllowanceAndExpires() {
        val pkg = "com.example.distracting"
        val dayKey = "2026-12-09"
        val t0 = 1_000_000L
        AppBlockerInterceptor.clearEmergencyPassForTest(pkg, dayKey)

        assertFalse(AppBlockerInterceptor.hasActiveEmergencyPass(pkg, dayKey, nowElapsedMs = t0))

        AppBlockerInterceptor.grantEmergencyPassGrace(pkg, dayKey, nowElapsedMs = t0)
        assertTrue(AppBlockerInterceptor.hasActiveEmergencyPass(pkg, dayKey, nowElapsedMs = t0))
        assertTrue(AppBlockerInterceptor.hasActiveEmergencyPass(pkg, dayKey, nowElapsedMs = t0 + 60_000L))

        val exactExpiry = t0 + AppLimitPolicy.EMERGENCY_PASS_MINUTES * 60_000L
        assertTrue(AppBlockerInterceptor.hasActiveEmergencyPass(pkg, dayKey, nowElapsedMs = exactExpiry - 1L))
        assertFalse(AppBlockerInterceptor.hasActiveEmergencyPass(pkg, dayKey, nowElapsedMs = exactExpiry))

        AppBlockerInterceptor.clearEmergencyPassForTest(pkg, dayKey)
    }

    @Test
    fun focusEngineCoordinatorDoubleStartReturnsSameActiveSession() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = FocusEngineCoordinator.getInstance(context)
        if (coordinator.runtimeState.value != null) {
            coordinator.stopSession(completedNaturally = false)
        }

        val config1 = FocusSessionConfig(
            mode = FocusMode.TIMER,
            timerDurationMs = 25 * 60_000L,
            blockedPackages = setOf("com.google.android.youtube")
        )
        val config2 = FocusSessionConfig(
            mode = FocusMode.STOPWATCH,
            blockedPackages = setOf("com.instagram.android")
        )

        val (first, second) = listOf(
            async { coordinator.startSession(config1) },
            async { coordinator.startSession(config2) }
        ).awaitAll()

        assertEquals(first.sessionId, second.sessionId)
        assertEquals(first.config.mode, second.config.mode)

        coordinator.stopSession(completedNaturally = false)
    }

    @Test
    fun settingsTamperPredicateAllowsPermissionPagesAndBlocksTamperDialogs() {
        // Permission screens mentioning Freewill should NOT be blocked
        assertFalse(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("Battery usage", "Freewill", "Unrestricted", "Optimized")
            )
        )
        assertFalse(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("Usage access", "Freewill", "Permit usage access")
            )
        )

        // Tampering dialogs mentioning Freewill MUST be detected
        assertTrue(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("App info", "Freewill", "Uninstall", "Force stop")
            )
        )
        assertTrue(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("Device admin apps", "Freewill", "Deactivate this device admin app")
            )
        )
        assertTrue(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("Accessibility", "Freewill", "Use Freewill", "Stop")
            )
        )
        assertTrue(
            ShortsDetectionRules.isSettingsTamperScreen(
                listOf("Storage & cache", "Freewill", "Clear storage", "Clear cache")
            )
        )
    }

    @Test
    fun strictModeToggledDuringManualBreakCoversRemainingFocusAndRearmsOnResume() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = GemVaultDatabase.getInstance(context)
        val coordinator = FocusEngineCoordinator.getInstance(context)
        if (coordinator.runtimeState.value != null) {
            coordinator.stopSession(completedNaturally = false)
        }
        DirectBootLockStore.clearForTest(context)

        try {
            val timerMs = 30 * 60_000L
            val breakMs = 5 * 60_000L
            coordinator.startSession(
                FocusSessionConfig(
                    mode = FocusMode.TIMER,
                    timerDurationMs = timerMs,
                    manualBreakDurationMs = breakMs,
                    maxBreaksAllowed = 2,
                    ultraFocus = UltraFocusConfig(strictMode = false)
                )
            )
            // Focus for 5 minutes before taking manual break (25 min focus left).
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
            val onBreak = coordinator.takeManualBreak()
            assertNotNull(onBreak)
            assertTrue(onBreak!!.isOnManualBreak)

            // Enable Strict Mode during the 5-minute manual break.
            val strictOnBreak = coordinator.updateActiveUltraFocus(
                UltraFocusConfig(strictMode = true, uninstallProtection = true)
            )
            assertNotNull(strictOnBreak)
            val lockAfterToggle = db.strictLockStateDao().getById("active_focus_session")
            val dbLockAfterToggle = DirectBootLockStore.loadAll(context)
                .firstOrNull { it.lockId == "active_focus_session" }
            assertNotNull(lockAfterToggle)
            assertNotNull(dbLockAfterToggle)
            // Must cover remaining break (5m) + saved remaining focus (25m) ~= 30m, NOT just 5m.
            assertTrue(
                "Expected lock duration >= 25m during break, got ${lockAfterToggle!!.durationMs}",
                lockAfterToggle.durationMs >= 25 * 60_000L
            )
            assertTrue(
                "Expected DirectBoot lock duration >= 25m during break, got ${dbLockAfterToggle!!.durationMs}",
                dbLockAfterToggle.durationMs >= 25 * 60_000L
            )

            // Case 1: endManualBreakEarly() re-arms both Room & DirectBoot locks with ~25m remaining.
            val resumedEarly = coordinator.endManualBreakEarly()
            assertNotNull(resumedEarly)
            assertFalse(resumedEarly!!.isOnManualBreak)
            val lockAfterEarly = db.strictLockStateDao().getById("active_focus_session")
            val dbLockAfterEarly = DirectBootLockStore.loadAll(context)
                .firstOrNull { it.lockId == "active_focus_session" }
            assertNotNull(lockAfterEarly)
            assertNotNull(dbLockAfterEarly)
            assertTrue(lockAfterEarly!!.durationMs >= 24 * 60_000L)
            assertTrue(dbLockAfterEarly!!.durationMs >= 24 * 60_000L)

            // Case 2: break-end tick() also re-arms both Room & DirectBoot locks.
            coordinator.stopSession(completedNaturally = false)
            coordinator.startSession(
                FocusSessionConfig(
                    mode = FocusMode.TIMER,
                    timerDurationMs = timerMs,
                    manualBreakDurationMs = breakMs,
                    maxBreaksAllowed = 2,
                    ultraFocus = UltraFocusConfig(strictMode = false)
                )
            )
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
            coordinator.takeManualBreak()
            coordinator.updateActiveUltraFocus(
                UltraFocusConfig(strictMode = true, uninstallProtection = true)
            )
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(5) + Duration.ofSeconds(1))
            val resumedByTick = coordinator.tick()
            assertNotNull(resumedByTick)
            assertFalse(resumedByTick!!.isOnManualBreak)
            val lockAfterTick = db.strictLockStateDao().getById("active_focus_session")
            val dbLockAfterTick = DirectBootLockStore.loadAll(context)
                .firstOrNull { it.lockId == "active_focus_session" }
            assertNotNull(lockAfterTick)
            assertNotNull(dbLockAfterTick)
            assertTrue(lockAfterTick!!.durationMs >= 24 * 60_000L)
            assertTrue(dbLockAfterTick!!.durationMs >= 24 * 60_000L)
        } finally {
            coordinator.stopSession(completedNaturally = false)
            DirectBootLockStore.clearForTest(context)
        }
    }

    @Test
    fun releaseDeviceAdminIfIdle_refusesWhenAntiTamperActiveInMemory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(context, AppDeviceAdminReceiver::class.java)
        Shadows.shadowOf(dpm).setActiveAdmin(admin)
        FocusEngineCoordinator.setStrictBlockUninstallFlag(context, false)
        DirectBootLockStore.clearForTest(context)

        val blocker = BlockerEngineCoordinator.getInstance(context)
        try {
            BlockerEngineCoordinator.setSnapshotForTest(
                blocker,
                BlockerRulesSnapshot(
                    isInitialized = true,
                    prefs = UserPreferences(strictBlockUninstall = true)
                )
            )
            assertTrue(blocker.isAntiTamperActiveInMemory())
            val released = FocusEngineCoordinator.releaseDeviceAdminIfIdle(context)
            assertFalse(released)
            assertTrue(dpm.isAdminActive(admin))
        } finally {
            BlockerEngineCoordinator.resetForTest()
        }
    }
}
