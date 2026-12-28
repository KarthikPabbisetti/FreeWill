package com.example.gemvault

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.health.OemDeepLinkTarget
import com.example.gemvault.health.OemDetector
import com.example.gemvault.health.OemFamily
import com.example.gemvault.health.OemLaunchResult
import com.example.gemvault.health.OemSettingsIntentResolver
import com.example.gemvault.health.OemStepPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OemReliabilityTest {

    @Test
    fun detectFamily_identifiesAllSupportedOemsAndHyperOsFallback() {
        assertEquals(OemFamily.XIAOMI_HYPEROS_MIUI, OemDetector.detectFamily("Xiaomi", "xiaomi"))
        assertEquals(OemFamily.XIAOMI_HYPEROS_MIUI, OemDetector.detectFamily("Xiaomi", "Redmi"))
        assertEquals(OemFamily.XIAOMI_HYPEROS_MIUI, OemDetector.detectFamily("unknown", "POCO"))
        assertEquals(
            OemFamily.XIAOMI_HYPEROS_MIUI,
            OemDetector.detectFamily("Generic", "Generic", hyperOsVersionName = "OS1.0.3.0")
        )
        assertEquals(
            OemFamily.XIAOMI_HYPEROS_MIUI,
            OemDetector.detectFamily("Generic", "Generic", miuiVersionName = "V14")
        )
        assertEquals(OemFamily.SAMSUNG_ONEUI, OemDetector.detectFamily("samsung", "samsung"))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemDetector.detectFamily("OPPO", "OPPO"))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemDetector.detectFamily("realme", "realme"))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemDetector.detectFamily("OnePlus", "OnePlus"))
        assertEquals(OemFamily.VIVO_IQOO, OemDetector.detectFamily("vivo", "vivo"))
        assertEquals(OemFamily.VIVO_IQOO, OemDetector.detectFamily("vivo", "iQOO"))
        assertEquals(OemFamily.MOTOROLA, OemDetector.detectFamily("motorola", "motorola"))
        assertEquals(OemFamily.MOTOROLA, OemDetector.detectFamily("Moto", "edge"))
        assertEquals(OemFamily.GENERIC_ANDROID, OemDetector.detectFamily("Google", "google"))
        assertEquals(OemFamily.GENERIC_ANDROID, OemDetector.detectFamily("Nothing", "Nothing"))
        assertEquals(OemFamily.GENERIC_ANDROID, OemDetector.detectFamily(null, null))
    }

    @Test
    fun detectProfile_everyFamilyHasUniqueStepIdsAndAtLeastOneCriticalStep() {
        for (family in OemFamily.entries) {
            val profile = OemDetector.profileForFamily(family)
            assertEquals(family, profile.family)
            assertTrue("Profile $family must have steps", profile.steps.isNotEmpty())
            assertEquals(
                "Profile $family must have unique step IDs",
                profile.steps.size,
                profile.steps.map { it.id }.toSet().size
            )
            assertTrue(
                "Profile $family must have at least one CRITICAL step",
                profile.steps.any { it.priority == OemStepPriority.CRITICAL }
            )
        }
    }

    @Test
    fun buildCandidateIntents_everyDeepLinkableTargetEndsWithSafeFallback() {
        for (target in OemDeepLinkTarget.entries) {
            val candidates = OemSettingsIntentResolver.buildCandidateIntents(
                target = target,
                packageName = "com.freewill.app",
                sdkInt = 34
            )
            if (target == OemDeepLinkTarget.MANUAL_RECENTS_LOCK) {
                assertTrue(candidates.isEmpty())
            } else {
                assertTrue("Target $target must have at least one candidate", candidates.isNotEmpty())
                assertTrue(
                    "Target $target must end with a safe fallback candidate",
                    candidates.last().isFallback
                )
            }
        }

        // Exact alarm omits ACTION_REQUEST_SCHEDULE_EXACT_ALARM below API 31 but keeps fallback.
        val api30ExactAlarm = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_EXACT_ALARM_SETTINGS,
            packageName = "com.freewill.app",
            sdkInt = 30
        )
        assertEquals(1, api30ExactAlarm.size)
        assertTrue(api30ExactAlarm.single().isFallback)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, api30ExactAlarm.single().intent.action)
    }

    @Test
    fun launchTarget_catchesSecurityExceptionOnPrimaryOemActivity_andCascadesToFallback() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = Shadows.shadowOf(baseContext.packageManager)

        val primaryCandidate = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.XIAOMI_AUTOSTART,
            packageName = baseContext.packageName
        ).first()
        val fallbackCandidate = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.XIAOMI_AUTOSTART,
            packageName = baseContext.packageName
        ).last()

        // Register both primary OEM component and App Info fallback in Robolectric PackageManager.
        shadowPm.addResolveInfoForIntent(
            primaryCandidate.intent,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = primaryCandidate.intent.component!!.packageName
                    name = primaryCandidate.intent.component!!.className
                }
            }
        )
        shadowPm.addResolveInfoForIntent(
            fallbackCandidate.intent,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.android.settings"
                    name = "com.android.settings.applications.InstalledAppDetails"
                }
            }
        )

        val launchedIntents = mutableListOf<Intent>()
        val throwingContext = object : ContextWrapper(baseContext) {
            override fun startActivity(intent: Intent) {
                launchedIntents.add(intent)
                if (intent.component?.packageName == "com.miui.securitycenter") {
                    throw SecurityException("Unexported OEM activity on Android 15")
                }
            }
        }

        val result = OemSettingsIntentResolver.launchTarget(throwingContext, OemDeepLinkTarget.XIAOMI_AUTOSTART)
        assertTrue("Expected fallback launch result, got $result", result is OemLaunchResult.LaunchedFallback)
        assertFalse(launchedIntents.isEmpty())
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launchedIntents.last().action)

        // Manual target returns ManualInstructionOnly without calling startActivity.
        val manualResult = OemSettingsIntentResolver.launchTarget(throwingContext, OemDeepLinkTarget.MANUAL_RECENTS_LOCK)
        assertTrue(manualResult is OemLaunchResult.ManualInstructionOnly)
    }

    @Test
    fun batteryOptimizationIntentChain_respectsPermissionAndDeviceAdmin_andUsesNullDataForList() {
        val pkg = "com.freewill.app"
        val expectedFallbackActions = listOf(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            Settings.ACTION_SETTINGS
        )

        // Missing permission -> omits ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS.
        val withoutPermission = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS,
            packageName = pkg,
            hasRequestIgnoreBatteryPermission = false,
            isIgnoringBatteryOptimizations = false,
            isDeviceAdminActive = false
        )
        assertEquals(expectedFallbackActions, withoutPermission.map { it.intent.action })
        assertEquals(Uri.parse("package:$pkg"), withoutPermission[0].intent.data)
        assertNull(withoutPermission[1].intent.data)
        assertTrue(withoutPermission.all { it.isFallback })

        // Permission present + Device Admin active -> still omits dialog intent.
        val withAdmin = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS,
            packageName = pkg,
            hasRequestIgnoreBatteryPermission = true,
            isIgnoringBatteryOptimizations = false,
            isDeviceAdminActive = true
        )
        assertEquals(expectedFallbackActions, withAdmin.map { it.intent.action })
        assertNull(withAdmin[1].intent.data)

        // Permission present + already ignoring battery -> still omits dialog intent.
        val alreadyIgnoring = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS,
            packageName = pkg,
            hasRequestIgnoreBatteryPermission = true,
            isIgnoringBatteryOptimizations = true,
            isDeviceAdminActive = false
        )
        assertEquals(expectedFallbackActions, alreadyIgnoring.map { it.intent.action })

        // Permission present + !ignoring + !admin -> tries dialog first, then ordered safe fallbacks.
        val eligibleForDialog = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS,
            packageName = pkg,
            hasRequestIgnoreBatteryPermission = true,
            isIgnoringBatteryOptimizations = false,
            isDeviceAdminActive = false
        )
        assertEquals(
            listOf(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) + expectedFallbackActions,
            eligibleForDialog.map { it.intent.action }
        )
        assertEquals(Uri.parse("package:$pkg"), eligibleForDialog[0].intent.data)
        assertFalse(eligibleForDialog[0].isFallback)
        assertNull(eligibleForDialog[2].intent.data)

        // Xiaomi battery saver respects the same permission/admin guard and keeps null data on list screen.
        val xiaomiWithAdmin = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.XIAOMI_BATTERY_SAVER,
            packageName = pkg,
            hasRequestIgnoreBatteryPermission = true,
            isIgnoringBatteryOptimizations = false,
            isDeviceAdminActive = true
        )
        assertFalse(xiaomiWithAdmin.any { it.intent.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        val xiaomiListIntent = xiaomiWithAdmin.first {
            it.intent.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
        }.intent
        assertNull(xiaomiListIntent.data)
        assertEquals(Settings.ACTION_SETTINGS, xiaomiWithAdmin.last().intent.action)
    }

    @Test
    fun launchTarget_batteryOptimization_cascadesAppInfoToBatteryListWithNullDataToSettings() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS must not be added to AndroidManifest.xml",
            OemSettingsIntentResolver.isRequestIgnoreBatteryPermissionDeclared(baseContext)
        )

        val shadowPm = Shadows.shadowOf(baseContext.packageManager)
        val candidates = OemSettingsIntentResolver.buildCandidateIntents(
            target = OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS,
            packageName = baseContext.packageName,
            hasRequestIgnoreBatteryPermission = false
        )
        candidates.forEachIndexed { idx, candidate ->
            shadowPm.addResolveInfoForIntent(
                candidate.intent,
                ResolveInfo().apply {
                    activityInfo = ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.FakeSettingsActivity$idx"
                    }
                }
            )
        }

        // First call opens App Info directly without trying ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS.
        val firstRunIntents = mutableListOf<Intent>()
        val okContext = object : ContextWrapper(baseContext) {
            override fun startActivity(intent: Intent) {
                firstRunIntents.add(intent)
            }
        }
        val firstRes = OemSettingsIntentResolver.launchTarget(
            okContext,
            OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS
        )
        assertTrue(firstRes is OemLaunchResult.LaunchedFallback)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), firstRunIntents.map { it.action })

        // If App Info throws ActivityNotFoundException -> falls back to battery list with null data.
        val secondRunIntents = mutableListOf<Intent>()
        val appInfoMissingContext = object : ContextWrapper(baseContext) {
            override fun startActivity(intent: Intent) {
                secondRunIntents.add(intent)
                if (intent.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                    throw ActivityNotFoundException("No App Info screen")
                }
            }
        }
        val secondRes = OemSettingsIntentResolver.launchTarget(
            appInfoMissingContext,
            OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS
        )
        assertTrue(secondRes is OemLaunchResult.LaunchedFallback)
        assertEquals(
            listOf(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
            ),
            secondRunIntents.map { it.action }
        )
        assertNull(secondRunIntents.last().data)

        // If both App Info and battery list fail -> falls back to ACTION_SETTINGS.
        val thirdRunIntents = mutableListOf<Intent>()
        val onlySettingsContext = object : ContextWrapper(baseContext) {
            override fun startActivity(intent: Intent) {
                thirdRunIntents.add(intent)
                when (intent.action) {
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> throw ActivityNotFoundException("Missing")
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS -> throw SecurityException("Blocked")
                }
            }
        }
        val thirdRes = OemSettingsIntentResolver.launchTarget(
            onlySettingsContext,
            OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS
        )
        assertTrue(thirdRes is OemLaunchResult.LaunchedFallback)
        assertEquals(
            listOf(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                Settings.ACTION_SETTINGS
            ),
            thirdRunIntents.map { it.action }
        )
    }
}
