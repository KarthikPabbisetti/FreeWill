package com.example.gemvault.health

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.gemvault.AppDeviceAdminReceiver
import com.example.gemvault.DetoxShieldController
import com.example.gemvault.ShortsBlockerService
import com.example.gemvault.data.local.StrictLockRecoveryRepository
import com.example.gemvault.data.usage.UsageStatsStitcher
import com.example.gemvault.focus.FocusEngineCoordinator
import com.example.gemvault.focus.FocusRecoveryState
import com.example.gemvault.scheduler.ScheduleAlarmManager

enum class AccessibilityHealthState {
    ACTIVE,
    ZOMBIE_KILLED,
    DISABLED
}

enum class BackgroundRestrictionState {
    UNRESTRICTED,
    OPTIMIZED,
    RESTRICTED_BUCKET,
    BACKGROUND_RESTRICTED
}

enum class OverallHealthLevel {
    HEALTHY,
    NEEDS_ATTENTION,
    ACTION_REQUIRED
}

data class RecentSystemKillInfo(
    val reasonCode: Int,
    val reasonLabel: String,
    val timestampMs: Long,
    val description: String?,
    val subtitle: String? = null,
    val isSwipeUpClean: Boolean = false
)

data class ServiceHealthSnapshot(
    val accessibilityState: AccessibilityHealthState,
    val hasUsageAccess: Boolean,
    val hasOverlayPermission: Boolean,
    val hasNotificationPermission: Boolean,
    val canScheduleExactAlarms: Boolean,
    val isIgnoringBatteryOptimizations: Boolean,
    val backgroundRestrictionState: BackgroundRestrictionState,
    val isDeviceAdminActive: Boolean,
    val isUninstallProtectionEnabled: Boolean,
    val focusRecoveryState: FocusRecoveryState,
    val durabilityRepairPending: Boolean,
    val recentOemKill: RecentSystemKillInfo?,
    val oemProfile: OemReliabilityProfile,
    val confirmedOemStepIds: Set<String>,
    val overallLevel: OverallHealthLevel,
    val needsRestrictedSettingsGuidance: Boolean,
    val appStandbyBucket: Int? = null
) {
    val isBatteryUnrestrictedByDeviceAdmin: Boolean
        get() = isDeviceAdminActive &&
            !isIgnoringBatteryOptimizations &&
            backgroundRestrictionState == BackgroundRestrictionState.UNRESTRICTED
}

/**
 * Read-only runtime diagnostics collector evaluating live Accessibility binding state
 * (including zombie-killed detection), battery/standby restrictions, recent OEM process exits,
 * persistence repair state, and OEM manual checklist confirmation.
 */
object ServiceHealthDiagnostics {

    private const val RECENT_KILL_LOOKBACK_MS = 7L * 24L * 3_600_000L

    internal const val SWIPE_UP_CLEAN_LABEL = "Swiped closed from Recents"
    internal const val SWIPE_UP_CLEAN_SUBTITLE =
        "Lock Freewill in Recents so swipe-clear doesn't stop protection."

    /** Mirrors @SystemApi UsageStatsManager.STANDBY_BUCKET_EXEMPTED (5). */
    internal const val STANDBY_BUCKET_EXEMPTED = 5

    internal fun isBatterySaverStep(step: OemGuidedStep): Boolean =
        step.target == OemDeepLinkTarget.XIAOMI_BATTERY_SAVER ||
            step.target == OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS

    internal fun isOemStepAutoSatisfied(
        step: OemGuidedStep,
        isIgnoringBatteryOptimizations: Boolean,
        isBatteryUnrestrictedByDeviceAdmin: Boolean = false
    ): Boolean {
        if (!isBatterySaverStep(step)) return false
        if (step.target == OemDeepLinkTarget.XIAOMI_BATTERY_SAVER) {
            return isIgnoringBatteryOptimizations
        }
        return !step.requiresManualConfirmation &&
            (isIgnoringBatteryOptimizations || isBatteryUnrestrictedByDeviceAdmin)
    }

    internal fun isOemStepSatisfied(
        step: OemGuidedStep,
        confirmedOemStepIds: Set<String>,
        isIgnoringBatteryOptimizations: Boolean,
        isBatteryUnrestrictedByDeviceAdmin: Boolean = false
    ): Boolean = isOemStepAutoSatisfied(
        step = step,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
        isBatteryUnrestrictedByDeviceAdmin = isBatteryUnrestrictedByDeviceAdmin
    ) || step.id in confirmedOemStepIds

    internal fun areAllCriticalOemStepsSatisfied(
        oemProfile: OemReliabilityProfile,
        confirmedOemStepIds: Set<String>,
        isIgnoringBatteryOptimizations: Boolean,
        isBatteryUnrestrictedByDeviceAdmin: Boolean = false
    ): Boolean = oemProfile.steps.none { step ->
        step.priority == OemStepPriority.CRITICAL &&
            !isOemStepSatisfied(
                step = step,
                confirmedOemStepIds = confirmedOemStepIds,
                isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                isBatteryUnrestrictedByDeviceAdmin = isBatteryUnrestrictedByDeviceAdmin
            )
    }

    internal fun isSwipeUpCleanEvent(reasonCode: Int, description: String?): Boolean =
        reasonCode == ApplicationExitInfo.REASON_USER_REQUESTED ||
            description?.contains("SwipeUpClean", ignoreCase = true) == true

    internal fun buildRecentSystemKillInfo(
        reasonCode: Int,
        timestampMs: Long,
        description: String?
    ): RecentSystemKillInfo? {
        val trimmedDescription = description?.takeIf { it.isNotBlank() }
        val isSwipeUp = isSwipeUpCleanEvent(reasonCode, trimmedDescription)
        if (isSwipeUp) {
            return RecentSystemKillInfo(
                reasonCode = reasonCode,
                reasonLabel = SWIPE_UP_CLEAN_LABEL,
                timestampMs = timestampMs,
                description = null,
                subtitle = SWIPE_UP_CLEAN_SUBTITLE,
                isSwipeUpClean = true
            )
        }
        val label = classifyProcessExitReason(reasonCode) ?: return null
        return RecentSystemKillInfo(
            reasonCode = reasonCode,
            reasonLabel = label,
            timestampMs = timestampMs,
            description = trimmedDescription,
            subtitle = null,
            isSwipeUpClean = false
        )
    }

    internal fun shouldSuppressRecentKill(
        kill: RecentSystemKillInfo?,
        lastKillDismissedAtMs: Long,
        oemChecklistAcknowledgedAtMs: Long,
        allCriticalOemStepsSatisfied: Boolean
    ): Boolean {
        if (kill == null) return true
        if (lastKillDismissedAtMs > 0L && kill.timestampMs <= lastKillDismissedAtMs) {
            return true
        }
        if (allCriticalOemStepsSatisfied &&
            oemChecklistAcknowledgedAtMs > 0L &&
            kill.timestampMs <= oemChecklistAcknowledgedAtMs
        ) {
            return true
        }
        return false
    }

    internal fun resolveEffectiveBatteryUnrestricted(
        isIgnoringBatteryOptimizations: Boolean,
        isDeviceAdminActive: Boolean,
        appStandbyBucket: Int?
    ): Boolean = isIgnoringBatteryOptimizations ||
        (
            isDeviceAdminActive &&
                (
                    appStandbyBucket == null ||
                        appStandbyBucket == 0 ||
                        appStandbyBucket in 1..UsageStatsManager.STANDBY_BUCKET_ACTIVE
                    )
            )

    internal fun resolveAccessibilityState(
        enabledInSettings: Boolean,
        isServiceBound: Boolean
    ): AccessibilityHealthState = when {
        enabledInSettings && isServiceBound -> AccessibilityHealthState.ACTIVE
        enabledInSettings && !isServiceBound -> AccessibilityHealthState.ZOMBIE_KILLED
        else -> AccessibilityHealthState.DISABLED
    }

    internal fun resolveNeedsRestrictedSettingsGuidance(
        sdkInt: Int,
        accessibilityState: AccessibilityHealthState
    ): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU &&
        accessibilityState == AccessibilityHealthState.DISABLED

    internal fun classifyProcessExitReason(reasonCode: Int): String? = when (reasonCode) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Killed due to low memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Killed by system battery/resource limiter"
        ApplicationExitInfo.REASON_FREEZER -> "Frozen & killed by OEM/OS background freezer"
        ApplicationExitInfo.REASON_ANR -> "Stopped after App Not Responding"
        ApplicationExitInfo.REASON_OTHER -> "Terminated unexpectedly by system"
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> null
        else -> null
    }

    internal fun computeOverallHealthLevel(
        accessibilityState: AccessibilityHealthState,
        hasUsageAccess: Boolean,
        hasOverlayPermission: Boolean,
        hasNotificationPermission: Boolean,
        canScheduleExactAlarms: Boolean,
        isIgnoringBatteryOptimizations: Boolean,
        backgroundRestrictionState: BackgroundRestrictionState,
        focusRecoveryState: FocusRecoveryState,
        durabilityRepairPending: Boolean,
        recentOemKill: RecentSystemKillInfo?,
        oemProfile: OemReliabilityProfile,
        confirmedOemStepIds: Set<String>,
        isDeviceAdminActive: Boolean = false,
        appStandbyBucket: Int? = null,
        lastKillDismissedAtMs: Long = 0L,
        oemChecklistAcknowledgedAtMs: Long = 0L
    ): OverallHealthLevel {
        if (accessibilityState != AccessibilityHealthState.ACTIVE ||
            !hasOverlayPermission ||
            !hasUsageAccess ||
            backgroundRestrictionState == BackgroundRestrictionState.BACKGROUND_RESTRICTED ||
            focusRecoveryState == FocusRecoveryState.CORRUPT ||
            durabilityRepairPending
        ) {
            return OverallHealthLevel.ACTION_REQUIRED
        }

        val effectiveBatteryUnrestricted = resolveEffectiveBatteryUnrestricted(
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isDeviceAdminActive = isDeviceAdminActive,
            appStandbyBucket = appStandbyBucket
        )
        val batteryUnrestrictedByDeviceAdmin = isDeviceAdminActive &&
            !isIgnoringBatteryOptimizations &&
            backgroundRestrictionState == BackgroundRestrictionState.UNRESTRICTED

        val allCriticalStepsSatisfied = areAllCriticalOemStepsSatisfied(
            oemProfile = oemProfile,
            confirmedOemStepIds = confirmedOemStepIds,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isBatteryUnrestrictedByDeviceAdmin = batteryUnrestrictedByDeviceAdmin
        )

        val effectiveRecentKill = if (shouldSuppressRecentKill(
                kill = recentOemKill,
                lastKillDismissedAtMs = lastKillDismissedAtMs,
                oemChecklistAcknowledgedAtMs = oemChecklistAcknowledgedAtMs,
                allCriticalOemStepsSatisfied = allCriticalStepsSatisfied
            )
        ) {
            null
        } else {
            recentOemKill
        }

        val killDegradesHealth = effectiveRecentKill != null &&
            !(effectiveRecentKill.isSwipeUpClean && allCriticalStepsSatisfied)

        if (!effectiveBatteryUnrestricted ||
            !canScheduleExactAlarms ||
            !hasNotificationPermission ||
            backgroundRestrictionState == BackgroundRestrictionState.RESTRICTED_BUCKET ||
            killDegradesHealth ||
            !allCriticalStepsSatisfied
        ) {
            return OverallHealthLevel.NEEDS_ATTENTION
        }

        return OverallHealthLevel.HEALTHY
    }

    fun collectSnapshot(
        context: Context,
        confirmedOemStepIds: Set<String> = emptySet(),
        oemProfile: OemReliabilityProfile = OemDetector.detectCurrentDeviceProfile(),
        isServiceBoundOverride: Boolean? = null,
        nowMs: Long = System.currentTimeMillis(),
        lastKillDismissedAtMs: Long = 0L,
        oemChecklistAcknowledgedAtMs: Long = 0L
    ): ServiceHealthSnapshot {
        val appContext = context.applicationContext

        val enabledInSettings = runCatching {
            DetoxShieldController.isAccessibilityServiceEnabled(appContext, ShortsBlockerService::class.java)
        }.getOrDefault(false)
        val isServiceBound = isServiceBoundOverride ?: ShortsBlockerService.isServiceConnected.value
        val accessibilityState = resolveAccessibilityState(enabledInSettings, isServiceBound)

        val hasUsageAccess = runCatching {
            UsageStatsStitcher.hasUsageAccess(appContext)
        }.getOrDefault(false)

        val hasOverlayPermission = runCatching {
            Settings.canDrawOverlays(appContext)
        }.getOrDefault(false)

        val hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            true
        }

        val canScheduleExactAlarms = runCatching {
            ScheduleAlarmManager.canScheduleExactAlarms(appContext)
        }.getOrDefault(false)

        val powerManager = runCatching {
            appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }.getOrNull()
        val isIgnoringBatteryOptimizations = runCatching {
            powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        }.getOrDefault(false)

        val activityManager = runCatching {
            appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull()
        val usageStatsManager = runCatching {
            appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        }.getOrNull()

        val isDeviceAdminActive = runCatching {
            val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val admin = ComponentName(appContext, AppDeviceAdminReceiver::class.java)
            dpm?.isAdminActive(admin) == true
        }.getOrDefault(false)

        val isBackgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { activityManager?.isBackgroundRestricted == true }.getOrDefault(false)
        } else {
            false
        }

        val appStandbyBucket: Int? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { usageStatsManager?.appStandbyBucket }.getOrNull()
        } else {
            null
        }

        val backgroundRestrictionState = resolveBackgroundRestrictionState(
            isBackgroundRestricted = isBackgroundRestricted,
            appStandbyBucket = appStandbyBucket,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isDeviceAdminActive = isDeviceAdminActive,
            sdkInt = Build.VERSION.SDK_INT
        )

        val isUninstallProtectionEnabled = runCatching {
            FocusEngineCoordinator.isStrictBlockUninstallFlagEnabled(appContext)
        }.getOrDefault(false)

        val focusRecoveryState = runCatching {
            FocusEngineCoordinator.getInstance(appContext).recoveryState.value
        }.getOrDefault(FocusRecoveryState.NOT_STARTED)

        val durabilityRepairPending = runCatching {
            StrictLockRecoveryRepository.getInstance(appContext).durabilityRepairPending.value
        }.getOrDefault(false)

        val batteryUnrestrictedByDeviceAdmin = isDeviceAdminActive &&
            !isIgnoringBatteryOptimizations &&
            backgroundRestrictionState == BackgroundRestrictionState.UNRESTRICTED

        val allCriticalStepsSatisfied = areAllCriticalOemStepsSatisfied(
            oemProfile = oemProfile,
            confirmedOemStepIds = confirmedOemStepIds,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isBatteryUnrestrictedByDeviceAdmin = batteryUnrestrictedByDeviceAdmin
        )

        val rawRecentOemKill = readMostRecentSystemKill(
            activityManager = activityManager,
            packageName = appContext.packageName,
            nowMs = nowMs
        )

        val recentOemKill = if (shouldSuppressRecentKill(
                kill = rawRecentOemKill,
                lastKillDismissedAtMs = lastKillDismissedAtMs,
                oemChecklistAcknowledgedAtMs = oemChecklistAcknowledgedAtMs,
                allCriticalOemStepsSatisfied = allCriticalStepsSatisfied
            )
        ) {
            null
        } else {
            rawRecentOemKill
        }

        val overallLevel = computeOverallHealthLevel(
            accessibilityState = accessibilityState,
            hasUsageAccess = hasUsageAccess,
            hasOverlayPermission = hasOverlayPermission,
            hasNotificationPermission = hasNotificationPermission,
            canScheduleExactAlarms = canScheduleExactAlarms,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            backgroundRestrictionState = backgroundRestrictionState,
            focusRecoveryState = focusRecoveryState,
            durabilityRepairPending = durabilityRepairPending,
            recentOemKill = recentOemKill,
            oemProfile = oemProfile,
            confirmedOemStepIds = confirmedOemStepIds,
            isDeviceAdminActive = isDeviceAdminActive,
            appStandbyBucket = appStandbyBucket,
            lastKillDismissedAtMs = lastKillDismissedAtMs,
            oemChecklistAcknowledgedAtMs = oemChecklistAcknowledgedAtMs
        )

        val needsRestrictedSettingsGuidance = resolveNeedsRestrictedSettingsGuidance(
            sdkInt = Build.VERSION.SDK_INT,
            accessibilityState = accessibilityState
        )

        return ServiceHealthSnapshot(
            accessibilityState = accessibilityState,
            hasUsageAccess = hasUsageAccess,
            hasOverlayPermission = hasOverlayPermission,
            hasNotificationPermission = hasNotificationPermission,
            canScheduleExactAlarms = canScheduleExactAlarms,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            backgroundRestrictionState = backgroundRestrictionState,
            isDeviceAdminActive = isDeviceAdminActive,
            isUninstallProtectionEnabled = isUninstallProtectionEnabled,
            focusRecoveryState = focusRecoveryState,
            durabilityRepairPending = durabilityRepairPending,
            recentOemKill = recentOemKill,
            oemProfile = oemProfile,
            confirmedOemStepIds = confirmedOemStepIds,
            overallLevel = overallLevel,
            needsRestrictedSettingsGuidance = needsRestrictedSettingsGuidance,
            appStandbyBucket = appStandbyBucket
        )
    }

    internal fun resolveBackgroundRestrictionState(
        isBackgroundRestricted: Boolean,
        appStandbyBucket: Int?,
        isIgnoringBatteryOptimizations: Boolean,
        isDeviceAdminActive: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): BackgroundRestrictionState {
        if (sdkInt >= Build.VERSION_CODES.P) {
            if (isBackgroundRestricted) {
                return BackgroundRestrictionState.BACKGROUND_RESTRICTED
            }
            if (sdkInt >= Build.VERSION_CODES.R &&
                appStandbyBucket != null &&
                appStandbyBucket >= UsageStatsManager.STANDBY_BUCKET_RESTRICTED
            ) {
                return BackgroundRestrictionState.RESTRICTED_BUCKET
            }
        }
        val effectiveBatteryUnrestricted = resolveEffectiveBatteryUnrestricted(
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isDeviceAdminActive = isDeviceAdminActive,
            appStandbyBucket = appStandbyBucket
        )
        return if (effectiveBatteryUnrestricted) {
            BackgroundRestrictionState.UNRESTRICTED
        } else {
            BackgroundRestrictionState.OPTIMIZED
        }
    }

    private fun readMostRecentSystemKill(
        activityManager: ActivityManager?,
        packageName: String,
        nowMs: Long
    ): RecentSystemKillInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || activityManager == null) {
            return null
        }
        return runCatching {
            val cutoffMs = nowMs - RECENT_KILL_LOOKBACK_MS
            val exits = activityManager.getHistoricalProcessExitReasons(packageName, 0, 10)
            exits.asSequence()
                .filter { it.timestamp >= cutoffMs }
                .mapNotNull { info ->
                    val desc = info.description?.takeIf { it.isNotBlank() }
                    val isExplicitSwipeUpDesc =
                        desc?.contains("SwipeUpClean", ignoreCase = true) == true
                    if (!isExplicitSwipeUpDesc && classifyProcessExitReason(info.reason) == null) {
                        return@mapNotNull null
                    }
                    buildRecentSystemKillInfo(
                        reasonCode = info.reason,
                        timestampMs = info.timestamp,
                        description = desc
                    )
                }
                .maxByOrNull { it.timestampMs }
        }.getOrNull()
    }
}
