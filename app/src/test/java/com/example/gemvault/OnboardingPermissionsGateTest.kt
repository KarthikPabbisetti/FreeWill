package com.example.gemvault

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.data.local.UserPreferencesRepository
import com.example.gemvault.health.OemDeepLinkTarget
import com.example.gemvault.health.OemDetector
import com.example.gemvault.health.OemFamily
import com.example.gemvault.health.ServiceHealthDiagnostics
import com.example.gemvault.ui.onboarding.OnboardingPermissionId
import com.example.gemvault.ui.onboarding.OnboardingPermissionsState
import com.example.gemvault.ui.onboarding.onboardingOemStepTitle
import com.example.gemvault.ui.onboarding.onboardingOemStepsForProfile
import com.example.gemvault.ui.onboarding.onboardingPrimaryCtaLabel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingPermissionsGateTest {

    private fun allGranted() = OnboardingPermissionsState(
        hasAccessibility = true,
        hasUsageAccess = true,
        hasOverlay = true,
        hasNotifications = true,
        hasDeviceAdmin = true,
        hasExactAlarms = true,
        hasUnrestrictedBattery = true,
        hasDndAccess = true
    )

    @Test
    fun twoStepFlow_maxStepIsOne() {
        assertEquals(1, UserPreferencesRepository.MAX_ONBOARDING_STEP)
        assertEquals("Get started", onboardingPrimaryCtaLabel(step = 0, permState = OnboardingPermissionsState()))
    }

    @Test
    fun permissionList_hasExactEightRequiredEntriesInGuidedOrder() {
        assertEquals(
            listOf(
                OnboardingPermissionId.ACCESSIBILITY,
                OnboardingPermissionId.USAGE_ACCESS,
                OnboardingPermissionId.OVERLAY,
                OnboardingPermissionId.NOTIFICATIONS,
                OnboardingPermissionId.DEVICE_ADMIN,
                OnboardingPermissionId.EXACT_ALARMS,
                OnboardingPermissionId.UNRESTRICTED_BATTERY,
                OnboardingPermissionId.DND_ACCESS
            ),
            OnboardingPermissionId.entries
        )
        assertEquals(8, OnboardingPermissionsState().totalCount)
    }

    @Test
    fun canFinish_isFalseWhenAnyRequiredPermissionIsMissing() {
        val empty = OnboardingPermissionsState()
        assertFalse(empty.canFinish)
        assertEquals(0, empty.grantedCount)
        assertEquals(OnboardingPermissionId.ACCESSIBILITY, empty.nextMissing)
        assertEquals(
            "Allow Accessibility Service (0/8)",
            onboardingPrimaryCtaLabel(step = 1, permState = empty)
        )

        val missingDeviceAdmin = allGranted().copy(hasDeviceAdmin = false)
        assertFalse(missingDeviceAdmin.canFinish)
        assertEquals(7, missingDeviceAdmin.grantedCount)
        assertEquals(OnboardingPermissionId.DEVICE_ADMIN, missingDeviceAdmin.nextMissing)
        assertEquals(
            "Allow Device Admin (7/8)",
            onboardingPrimaryCtaLabel(step = 1, permState = missingDeviceAdmin)
        )

        val missingExactAlarms = allGranted().copy(hasExactAlarms = false)
        assertFalse(missingExactAlarms.canFinish)
        assertEquals(7, missingExactAlarms.grantedCount)
        assertEquals(OnboardingPermissionId.EXACT_ALARMS, missingExactAlarms.nextMissing)
        assertEquals(
            "Allow Alarms & Reminders (7/8)",
            onboardingPrimaryCtaLabel(step = 1, permState = missingExactAlarms)
        )

        val missingBattery = allGranted().copy(hasUnrestrictedBattery = false)
        assertFalse(missingBattery.canFinish)
        assertEquals(7, missingBattery.grantedCount)
        assertEquals(OnboardingPermissionId.UNRESTRICTED_BATTERY, missingBattery.nextMissing)
        assertEquals(
            "Allow Unrestricted Battery (7/8)",
            onboardingPrimaryCtaLabel(step = 1, permState = missingBattery)
        )

        val missingDnd = allGranted().copy(hasDndAccess = false)
        assertFalse(missingDnd.canFinish)
        assertEquals(7, missingDnd.grantedCount)
        assertEquals(OnboardingPermissionId.DND_ACCESS, missingDnd.nextMissing)
        assertEquals(
            "Allow Do Not Disturb Access (7/8)",
            onboardingPrimaryCtaLabel(step = 1, permState = missingDnd)
        )

        assertFalse(allGranted().copy(hasAccessibility = false).canFinish)
        assertFalse(allGranted().copy(hasUsageAccess = false).canFinish)
        assertFalse(allGranted().copy(hasOverlay = false).canFinish)
        assertFalse(allGranted().copy(hasNotifications = false).canFinish)
    }

    @Test
    fun canFinish_isTrueOnlyWhenAllEightPermissionsAreGranted() {
        val full = allGranted()
        assertTrue(full.canFinish)
        assertEquals(8, full.grantedCount)
        assertNull(full.nextMissing)
        assertEquals(
            "Finish & Enter Freewill",
            onboardingPrimaryCtaLabel(step = 1, permState = full)
        )
    }

    @Test
    fun onboardingStep2_includesMiuiAutostartAndPopup_onlyOnAggressiveOems() {
        val redmiProfile = OemDetector.detectProfile(
            manufacturer = "Xiaomi",
            brand = "Redmi",
            miuiVersionName = "V14"
        )
        val xiaomiSteps = onboardingOemStepsForProfile(redmiProfile)
        assertEquals(
            listOf(
                OemDeepLinkTarget.XIAOMI_AUTOSTART,
                OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP
            ),
            xiaomiSteps.map { it.target }
        )
        assertEquals(
            listOf("Enable Autostart", "Allow background pop-up windows"),
            xiaomiSteps.map { it.title }
        )

        val motorolaSteps = onboardingOemStepsForProfile(OemDetector.profileForFamily(OemFamily.MOTOROLA))
        assertTrue(motorolaSteps.isEmpty())

        val pixelSteps = onboardingOemStepsForProfile(OemDetector.detectProfile("Google", "google"))
        assertTrue(pixelSteps.isEmpty())

        val samsungSteps = onboardingOemStepsForProfile(OemDetector.profileForFamily(OemFamily.SAMSUNG_ONEUI))
        assertTrue(samsungSteps.isEmpty())

        val oplusSteps = onboardingOemStepsForProfile(OemDetector.profileForFamily(OemFamily.OPPO_REALME_ONEPLUS))
        assertEquals(listOf(OemDeepLinkTarget.OPPO_REALME_ONEPLUS_AUTOSTART), oplusSteps.map { it.target })

        val vivoSteps = onboardingOemStepsForProfile(OemDetector.profileForFamily(OemFamily.VIVO_IQOO))
        assertEquals(listOf(OemDeepLinkTarget.VIVO_IQOO_AUTOSTART), vivoSteps.map { it.target })

        // Verify exact MIUI display titles and 10-item gate progression.
        assertEquals(
            listOf("Enable Autostart (MIUI)", "Allow Background Pop-up Windows (MIUI)"),
            xiaomiSteps.map(::onboardingOemStepTitle)
        )

        val zeroOfTen = OnboardingPermissionsState(requiredOemSteps = xiaomiSteps)
        assertEquals(10, zeroOfTen.totalCount)
        assertEquals("Allow Accessibility Service (0/10)", onboardingPrimaryCtaLabel(step = 1, permState = zeroOfTen))

        val eightOfTen = allGranted().copy(requiredOemSteps = xiaomiSteps)
        assertFalse(eightOfTen.canFinish)
        assertEquals(8, eightOfTen.grantedCount)
        assertEquals("xiaomi_autostart", eightOfTen.nextMissingOemStep?.id)
        assertEquals("Open Autostart Settings (8/10)", onboardingPrimaryCtaLabel(step = 1, permState = eightOfTen))

        val nineOfTen = allGranted().copy(
            requiredOemSteps = xiaomiSteps,
            confirmedOemStepIds = setOf("xiaomi_autostart")
        )
        assertFalse(nineOfTen.canFinish)
        assertEquals(9, nineOfTen.grantedCount)
        assertEquals("xiaomi_bg_popup", nineOfTen.nextMissingOemStep?.id)
        assertEquals("Open Background Pop-up Settings (9/10)", onboardingPrimaryCtaLabel(step = 1, permState = nineOfTen))

        val tenOfTen = allGranted().copy(
            requiredOemSteps = xiaomiSteps,
            confirmedOemStepIds = setOf("xiaomi_autostart", "xiaomi_bg_popup")
        )
        assertTrue(tenOfTen.canFinish)
        assertEquals(10, tenOfTen.grantedCount)
        assertNull(tenOfTen.nextMissing)
        assertNull(tenOfTen.nextMissingOemStep)
        assertEquals("Finish & Enter Freewill", onboardingPrimaryCtaLabel(step = 1, permState = tenOfTen))
    }

    @Test
    fun confirmingMiuiStepsInOnboarding_persistsToSharedServiceHealthOemChecklist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("onboarding_oem_shared", ".preferences_pb", context.cacheDir)
        try {
            val repo = UserPreferencesRepository(PreferenceDataStoreFactory.create(produceFile = { file }))
            val xiaomiProfile = OemDetector.profileForFamily(OemFamily.XIAOMI_HYPEROS_MIUI)
            val xiaomiOnboardingSteps = onboardingOemStepsForProfile(xiaomiProfile)

            assertEquals(2, xiaomiOnboardingSteps.size)
            assertFalse(
                ServiceHealthDiagnostics.areAllCriticalOemStepsSatisfied(
                    oemProfile = xiaomiProfile,
                    confirmedOemStepIds = repo.confirmedOemHealthSteps.first(),
                    isIgnoringBatteryOptimizations = true
                )
            )

            // User confirms both MIUI steps in Onboarding.
            xiaomiOnboardingSteps.forEach { repo.setOemHealthStepConfirmed(it.id, true) }
            val persisted = repo.confirmedOemHealthSteps.first()

            assertEquals(setOf("xiaomi_autostart", "xiaomi_bg_popup"), persisted)
            assertTrue(
                allGranted().copy(
                    requiredOemSteps = xiaomiOnboardingSteps,
                    confirmedOemStepIds = persisted
                ).canFinish
            )
            // Service Health sees all critical MIUI steps satisfied (with Battery Saver live-checked).
            assertTrue(
                ServiceHealthDiagnostics.areAllCriticalOemStepsSatisfied(
                    oemProfile = xiaomiProfile,
                    confirmedOemStepIds = persisted,
                    isIgnoringBatteryOptimizations = true
                )
            )
        } finally {
            file.delete()
        }
    }
}
