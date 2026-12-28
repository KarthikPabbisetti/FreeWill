package com.example.gemvault.ui.onboarding

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.gemvault.AppDeviceAdminReceiver
import com.example.gemvault.DetoxShieldController
import com.example.gemvault.ShortsBlockerService
import com.example.gemvault.data.local.UserPreferences
import com.example.gemvault.data.local.UserPreferencesRepository
import com.example.gemvault.data.usage.UsageStatsStitcher
import com.example.gemvault.health.OemDeepLinkTarget
import com.example.gemvault.health.OemDetector
import com.example.gemvault.health.OemFamily
import com.example.gemvault.health.OemGuidedStep
import com.example.gemvault.health.OemLaunchResult
import com.example.gemvault.health.OemReliabilityProfile
import com.example.gemvault.health.OemSettingsIntentResolver
import com.example.gemvault.scheduler.ScheduleAlarmManager
import com.example.gemvault.ui.theme.GemVaultCard
import com.example.gemvault.ui.theme.GemVaultNumericStyles
import com.example.gemvault.ui.theme.GemVaultPrimaryPillButton
import com.example.gemvault.ui.theme.GemVaultTheme
import com.example.gemvault.ui.theme.obsidianForestGlow

internal enum class OnboardingPermissionId(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    ACCESSIBILITY(
        title = "Accessibility Service",
        subtitle = "Blocks Shorts, Reels, websites & apps",
        icon = Icons.Rounded.AccessibilityNew
    ),
    USAGE_ACCESS(
        title = "Usage Access",
        subtitle = "Screen time & daily app limits",
        icon = Icons.Rounded.BarChart
    ),
    OVERLAY(
        title = "Display Over Other Apps",
        subtitle = "Calm Lock & Floating Timer",
        icon = Icons.Rounded.Layers
    ),
    NOTIFICATIONS(
        title = "Notifications",
        subtitle = "Live Focus timer",
        icon = Icons.Rounded.NotificationsActive
    ),
    UNRESTRICTED_BATTERY(
        title = "Unrestricted Battery",
        subtitle = "Prevents background kills",
        icon = Icons.Rounded.BatteryChargingFull
    ),
    DEVICE_ADMIN(
        title = "Device Admin",
        subtitle = "Uninstall protection & Strict Mode",
        icon = Icons.Rounded.AdminPanelSettings
    ),
    EXACT_ALARMS(
        title = "Alarms & Reminders",
        subtitle = "Exact Focus schedules",
        icon = Icons.Rounded.Alarm
    ),
    DND_ACCESS(
        title = "Do Not Disturb Access",
        subtitle = "Auto-silences distractions during Focus",
        icon = Icons.Rounded.DoNotDisturbOn
    )
}

internal const val BATTERY_DEVICE_ADMIN_HINT =
    "On Android 12+, Device Admin often sets Unrestricted automatically. Check App info → App battery usage → tap 'Allow background usage' text → Unrestricted."

internal fun shouldShowBatteryConfirmationFallback(
    hasUnrestrictedBattery: Boolean,
    batteryOptimizationAcknowledged: Boolean,
    hasDeviceAdmin: Boolean,
    hasAttemptedBatterySettings: Boolean
): Boolean = !hasUnrestrictedBattery &&
    !batteryOptimizationAcknowledged &&
    (hasDeviceAdmin || hasAttemptedBatterySettings)

internal data class OnboardingPermissionsState(
    val hasAccessibility: Boolean = false,
    val hasUsageAccess: Boolean = false,
    val hasOverlay: Boolean = false,
    val hasNotifications: Boolean = false,
    val hasDeviceAdmin: Boolean = false,
    val hasExactAlarms: Boolean = false,
    val hasUnrestrictedBattery: Boolean = false,
    val hasDndAccess: Boolean = false,
    val batteryOptimizationAcknowledged: Boolean = false,
    val requiredOemSteps: List<OemGuidedStep> = emptyList(),
    val confirmedOemStepIds: Set<String> = emptySet()
) {
    fun isGranted(id: OnboardingPermissionId): Boolean = when (id) {
        OnboardingPermissionId.ACCESSIBILITY -> hasAccessibility
        OnboardingPermissionId.USAGE_ACCESS -> hasUsageAccess
        OnboardingPermissionId.OVERLAY -> hasOverlay
        OnboardingPermissionId.NOTIFICATIONS -> hasNotifications
        OnboardingPermissionId.DEVICE_ADMIN -> hasDeviceAdmin
        OnboardingPermissionId.EXACT_ALARMS -> hasExactAlarms
        OnboardingPermissionId.UNRESTRICTED_BATTERY ->
            hasUnrestrictedBattery || batteryOptimizationAcknowledged
        OnboardingPermissionId.DND_ACCESS -> hasDndAccess
    }

    fun isOemStepConfirmed(step: OemGuidedStep): Boolean =
        step.id in confirmedOemStepIds

    val totalCount: Int
        get() = OnboardingPermissionId.entries.size + requiredOemSteps.size

    val grantedCount: Int
        get() = OnboardingPermissionId.entries.count(::isGranted) +
            requiredOemSteps.count(::isOemStepConfirmed)

    val nextMissing: OnboardingPermissionId?
        get() = OnboardingPermissionId.entries.firstOrNull { !isGranted(it) }

    val nextMissingOemStep: OemGuidedStep?
        get() = requiredOemSteps.firstOrNull { !isOemStepConfirmed(it) }

    val canFinish: Boolean
        get() = nextMissing == null && nextMissingOemStep == null
}

internal val ONBOARDING_OEM_TARGETS: Set<OemDeepLinkTarget> = setOf(
    OemDeepLinkTarget.XIAOMI_AUTOSTART,
    OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP,
    OemDeepLinkTarget.OPPO_REALME_ONEPLUS_AUTOSTART,
    OemDeepLinkTarget.VIVO_IQOO_AUTOSTART
)

internal fun onboardingOemStepsForProfile(profile: OemReliabilityProfile): List<OemGuidedStep> =
    profile.steps.filter { it.target in ONBOARDING_OEM_TARGETS }

internal fun onboardingOemStepTitle(step: OemGuidedStep): String = when (step.target) {
    OemDeepLinkTarget.XIAOMI_AUTOSTART -> "Enable Autostart (MIUI)"
    OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP -> "Allow Background Pop-up Windows (MIUI)"
    else -> step.title
}

internal fun onboardingOemStepSubtitle(step: OemGuidedStep): String = when (step.target) {
    OemDeepLinkTarget.XIAOMI_AUTOSTART ->
        "Required on Redmi/Xiaomi so protection survives background kills. MIUI doesn't let apps check this automatically — tap Open Settings, turn it ON, then confirm."
    OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP ->
        "Normal pop-up alone isn't enough on MIUI — enable 'Display pop-up windows while running in the background', then confirm."
    else -> step.summary
}

internal fun onboardingOemCtaLabel(step: OemGuidedStep, grantedCount: Int, totalCount: Int): String =
    when (step.target) {
        OemDeepLinkTarget.XIAOMI_AUTOSTART ->
            "Open Autostart Settings ($grantedCount/$totalCount)"
        OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP ->
            "Open Background Pop-up Settings ($grantedCount/$totalCount)"
        else ->
            "Open ${step.title} ($grantedCount/$totalCount)"
    }

internal fun onboardingPrimaryCtaLabel(
    step: Int,
    permState: OnboardingPermissionsState
): String = if (step == 0) {
    "Get started"
} else {
    val nextPerm = permState.nextMissing
    val nextOem = permState.nextMissingOemStep
    when {
        nextPerm != null ->
            "Allow ${nextPerm.title} (${permState.grantedCount}/${permState.totalCount})"
        nextOem != null ->
            onboardingOemCtaLabel(nextOem, permState.grantedCount, permState.totalCount)
        else ->
            "Finish & Enter Freewill"
    }
}

private fun readOnboardingPermissions(context: Context): OnboardingPermissionsState {
    val appContext = context.applicationContext
    val dpm = runCatching {
        appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
    }.getOrNull()
    val adminComponent = ComponentName(appContext, AppDeviceAdminReceiver::class.java)
    val powerManager = runCatching {
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }.getOrNull()
    val notificationManager = runCatching {
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }.getOrNull()

    val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    } else {
        true
    }

    val hasExactAlarms = runCatching {
        ScheduleAlarmManager.canScheduleExactAlarms(appContext)
    }.getOrDefault(false)

    val hasUnrestrictedBattery = runCatching {
        powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true
    }.getOrDefault(false)

    val hasDndAccess = runCatching {
        notificationManager?.isNotificationPolicyAccessGranted == true
    }.getOrDefault(false)

    return OnboardingPermissionsState(
        hasAccessibility = runCatching {
            DetoxShieldController.isAccessibilityServiceEnabled(
                appContext,
                ShortsBlockerService::class.java
            )
        }.getOrDefault(false),
        hasUsageAccess = runCatching {
            UsageStatsStitcher.hasUsageAccess(appContext)
        }.getOrDefault(false),
        hasOverlay = runCatching {
            Settings.canDrawOverlays(appContext)
        }.getOrDefault(false),
        hasNotifications = hasNotifications,
        hasDeviceAdmin = runCatching {
            dpm?.isAdminActive(adminComponent) == true
        }.getOrDefault(false),
        hasExactAlarms = hasExactAlarms,
        hasUnrestrictedBattery = hasUnrestrictedBattery,
        hasDndAccess = hasDndAccess
    )
}

@Composable
fun OnboardingScreen(
    prefs: UserPreferences,
    onSetStep: (Int) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestUsageAccess: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestDeviceAdmin: () -> Unit,
    onRequestExactAlarmPermission: () -> Unit,
    onRequestBatteryOptimizationSettings: () -> Unit,
    onRequestDndPermission: () -> Unit,
    onCompleteOnboarding: () -> Unit,
    oemProfile: OemReliabilityProfile = OemDetector.detectCurrentDeviceProfile(),
    confirmedOemStepIds: Set<String> = emptySet(),
    onToggleOemStepConfirmed: (stepId: String, confirmed: Boolean) -> Unit = { _, _ -> },
    onAcknowledgeBatteryOptimization: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = GemVaultTheme.colors
    val oemSteps = remember(oemProfile) { onboardingOemStepsForProfile(oemProfile) }

    var rawPermState by remember { mutableStateOf(readOnboardingPermissions(context)) }
    var hasAttemptedBatterySettings by remember { mutableStateOf(false) }
    val permState = remember(
        rawPermState,
        prefs.batteryOptimizationAcknowledged,
        oemSteps,
        confirmedOemStepIds
    ) {
        rawPermState.copy(
            batteryOptimizationAcknowledged = prefs.batteryOptimizationAcknowledged,
            requiredOemSteps = oemSteps,
            confirmedOemStepIds = confirmedOemStepIds
        )
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val updated = readOnboardingPermissions(context)
        rawPermState = updated
        if (!granted && !updated.hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    // Re-check all live Android permissions on resume; MIUI items require explicit user confirmation.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                rawPermState = readOnboardingPermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val launchPermission: (OnboardingPermissionId) -> Unit = { id ->
        when (id) {
            OnboardingPermissionId.ACCESSIBILITY -> onOpenAccessibilitySettings()
            OnboardingPermissionId.USAGE_ACCESS -> onRequestUsageAccess()
            OnboardingPermissionId.OVERLAY -> onRequestOverlayPermission()
            OnboardingPermissionId.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    runCatching { context.startActivity(intent) }
                }
            }
            OnboardingPermissionId.DEVICE_ADMIN -> onRequestDeviceAdmin()
            OnboardingPermissionId.EXACT_ALARMS -> {
                val res = OemSettingsIntentResolver.launchTarget(
                    context,
                    OemDeepLinkTarget.ANDROID_EXACT_ALARM_SETTINGS
                )
                if (res is OemLaunchResult.Failed) {
                    onRequestExactAlarmPermission()
                }
            }
            OnboardingPermissionId.UNRESTRICTED_BATTERY -> {
                hasAttemptedBatterySettings = true
                val res = OemSettingsIntentResolver.launchTarget(
                    context,
                    OemDeepLinkTarget.ANDROID_IGNORE_BATTERY_OPTIMIZATIONS
                )
                if (res is OemLaunchResult.Failed) {
                    onRequestBatteryOptimizationSettings()
                }
            }
            OnboardingPermissionId.DND_ACCESS -> onRequestDndPermission()
        }
    }

    val launchOemStep: (OemGuidedStep) -> Unit = { oemStep ->
        OemSettingsIntentResolver.launchTarget(context, oemStep.target)
    }

    val step = prefs.onboardingStep.coerceIn(0, UserPreferencesRepository.MAX_ONBOARDING_STEP)

    BackHandler(enabled = step > 0) {
        onSetStep(0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .obsidianForestGlow()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        // Top Header with Back & 2-Step Indicator
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (step > 0) {
                IconButton(onClick = { onSetStep(0) }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(48.dp))
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "STEP ${step + 1} OF 2",
                    style = GemVaultNumericStyles.BadgeCount,
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (step + 1) / 2f },
                    modifier = Modifier
                        .width(120.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(100.dp)),
                    color = colors.primaryAccent,
                    trackColor = colors.ringTrack,
                    strokeCap = StrokeCap.Round
                )
            }

            Spacer(modifier = Modifier.width(48.dp))
        }

        // Step Body
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "onboarding_step"
        ) { currentStep ->
            if (currentStep == 0) {
                WelcomeStep()
            } else {
                ActivatePermissionsStep(
                    permState = permState,
                    hasAttemptedBatterySettings = hasAttemptedBatterySettings,
                    onAllowPermission = launchPermission,
                    onAcknowledgeBatteryOptimization = onAcknowledgeBatteryOptimization,
                    oemProfile = oemProfile,
                    oemSteps = oemSteps,
                    confirmedOemStepIds = confirmedOemStepIds,
                    onOpenOemStep = launchOemStep,
                    onToggleOemStepConfirmed = onToggleOemStepConfirmed
                )
            }
        }

        // Pinned CTA Footer (above 3-button nav bars via navigationBarsPadding on parent)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 16.dp)
        ) {
            val buttonLabel = onboardingPrimaryCtaLabel(step, permState)
            GemVaultPrimaryPillButton(
                text = buttonLabel,
                enabled = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (step == 0) {
                        onSetStep(1)
                    } else {
                        val nextMissing = permState.nextMissing
                        val nextOem = permState.nextMissingOemStep
                        when {
                            nextMissing != null -> launchPermission(nextMissing)
                            nextOem != null -> launchOemStep(nextOem)
                            else -> onCompleteOnboarding()
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun WelcomeStep() {
    val colors = GemVaultTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Box(
            modifier = Modifier.size(132.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawArc(
                    color = colors.ringTrack,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = colors.primaryAccent,
                    startAngle = -90f,
                    sweepAngle = 280f,
                    useCenter = false,
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round)
                )
            }
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(colors.segmentedSelectedFill),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.HourglassTop,
                    contentDescription = null,
                    tint = colors.segmentedSelectedText,
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "Reclaim your\ndeepest focus",
            style = MaterialTheme.typography.displayMedium,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Built for competitive exams and distraction-free study. Offline-first, zero tracking, zero dark patterns.",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(28.dp))

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WelcomeFeatureRow(
                icon = Icons.Rounded.Shield,
                title = "Shorts & Reels Shield",
                subtitle = "Stop doomscrolling automatically while keeping lectures & search open."
            )
            WelcomeFeatureRow(
                icon = Icons.Rounded.CalendarMonth,
                title = "Scheduled Study Locks",
                subtitle = "Lock distracting apps during morning study and night wind-down blocks."
            )
            WelcomeFeatureRow(
                icon = Icons.Rounded.Lock,
                title = "Strict Mode Integrity",
                subtitle = "Reboot-safe timers and uninstall guards keep you locked in."
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun WelcomeFeatureRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    val colors = GemVaultTheme.colors
    GemVaultCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(colors.segmentedSelectedFill),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.segmentedSelectedText,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun ActivatePermissionsStep(
    permState: OnboardingPermissionsState,
    hasAttemptedBatterySettings: Boolean,
    onAllowPermission: (OnboardingPermissionId) -> Unit,
    onAcknowledgeBatteryOptimization: () -> Unit,
    oemProfile: OemReliabilityProfile,
    oemSteps: List<OemGuidedStep>,
    confirmedOemStepIds: Set<String>,
    onOpenOemStep: (OemGuidedStep) -> Unit,
    onToggleOemStepConfirmed: (stepId: String, confirmed: Boolean) -> Unit
) {
    val colors = GemVaultTheme.colors
    val nextMissing = permState.nextMissing
    val nextMissingOemStep = if (nextMissing == null) permState.nextMissingOemStep else null
    val animatedProgress by animateFloatAsState(
        targetValue = permState.grantedCount.toFloat() / permState.totalCount.toFloat(),
        animationSpec = tween(durationMillis = 350),
        label = "perm_progress"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Activate Permissions",
            style = MaterialTheme.typography.headlineLarge,
            color = colors.textPrimary
        )
        Text(
            text = if (oemSteps.isEmpty()) {
                "Grant all 8 required permissions below so blocking, exact schedules, and background focus timers work reliably."
            } else {
                "Complete all ${permState.totalCount} setup steps below (8 Android permissions + ${oemSteps.size} ${oemProfile.displayName.substringBefore(" (")} settings) so protection stays reliable."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = colors.segmentedSelectedFill.copy(alpha = 0.3f),
            border = BorderStroke(1.dp, colors.primaryAccent.copy(alpha = 0.45f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.primaryAccentBright,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "100% offline — zero internet permission. Everything you enable stays strictly on your phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary
                )
            }
        }

        // Compact Progress Summary Card
        GemVaultCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (oemSteps.isEmpty()) {
                        "${permState.grantedCount} of ${permState.totalCount} permissions enabled"
                    } else {
                        "${permState.grantedCount} of ${permState.totalCount} setup steps complete"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (permState.canFinish) colors.primaryAccentBright else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (permState.canFinish) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "All granted",
                        tint = colors.primaryAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(100.dp)),
                color = colors.primaryAccent,
                trackColor = colors.ringTrack,
                strokeCap = StrokeCap.Round
            )
        }

        Spacer(modifier = Modifier.height(2.dp))

        OnboardingPermissionId.entries.forEach { id ->
            val isGranted = permState.isGranted(id)
            val isNextUp = id == nextMissing
            val showBatteryFallback = id == OnboardingPermissionId.UNRESTRICTED_BATTERY &&
                shouldShowBatteryConfirmationFallback(
                    hasUnrestrictedBattery = permState.hasUnrestrictedBattery,
                    batteryOptimizationAcknowledged = permState.batteryOptimizationAcknowledged,
                    hasDeviceAdmin = permState.hasDeviceAdmin,
                    hasAttemptedBatterySettings = hasAttemptedBatterySettings
                )
            val isBatteryConfirmedOnly = id == OnboardingPermissionId.UNRESTRICTED_BATTERY &&
                !permState.hasUnrestrictedBattery &&
                permState.batteryOptimizationAcknowledged
            PermissionOnboardingCard(
                icon = id.icon,
                title = id.title,
                subtitle = id.subtitle,
                isGranted = isGranted,
                isNextUp = isNextUp,
                grantedLabel = if (isBatteryConfirmedOnly) "Confirmed" else "Granted",
                inlineHint = if (showBatteryFallback) BATTERY_DEVICE_ADMIN_HINT else null,
                secondaryActionLabel = if (showBatteryFallback) "Confirm Already Unrestricted" else null,
                onSecondaryActionClick = if (showBatteryFallback) onAcknowledgeBatteryOptimization else null,
                onAllowClick = { onAllowPermission(id) }
            )
        }

        if (oemSteps.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (oemProfile.family == OemFamily.XIAOMI_HYPEROS_MIUI) {
                    "Xiaomi / MIUI Anti-Kill Setup"
                } else {
                    "${oemProfile.displayName.substringBefore(" (")} Anti-Kill Setup"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = if (oemProfile.family == OemFamily.XIAOMI_HYPEROS_MIUI) {
                    "MIUI doesn't let apps check these automatically — tap Open Settings, turn them ON, then tick \"I turned it on\"."
                } else {
                    "Your phone doesn't let apps check these automatically — tap Open Settings, turn them ON, then tick \"I turned it on\"."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            oemSteps.forEach { step ->
                val isConfirmed = step.id in confirmedOemStepIds
                val isNextUp = nextMissingOemStep?.id == step.id
                OemOnboardingCard(
                    step = step,
                    title = onboardingOemStepTitle(step),
                    subtitle = onboardingOemStepSubtitle(step),
                    isConfirmed = isConfirmed,
                    isNextUp = isNextUp,
                    onOpenSettingsClick = { onOpenOemStep(step) },
                    onToggleConfirmed = { checked -> onToggleOemStepConfirmed(step.id, checked) }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun OemOnboardingCard(
    step: OemGuidedStep,
    title: String,
    subtitle: String,
    isConfirmed: Boolean,
    isNextUp: Boolean,
    onOpenSettingsClick: () -> Unit,
    onToggleConfirmed: (Boolean) -> Unit
) {
    val colors = GemVaultTheme.colors
    val icon = when (step.target) {
        OemDeepLinkTarget.XIAOMI_BACKGROUND_POPUP -> Icons.Rounded.Layers
        else -> Icons.Rounded.BatteryChargingFull
    }
    val borderColor by animateColorAsState(
        targetValue = when {
            isNextUp -> colors.primaryAccent
            isConfirmed -> colors.primaryAccent.copy(alpha = 0.7f)
            else -> colors.warningAmber.copy(alpha = 0.6f)
        },
        animationSpec = tween(250),
        label = "oem_card_border"
    )
    val containerColor by animateColorAsState(
        targetValue = if (isNextUp) {
            colors.segmentedSelectedFill.copy(alpha = 0.38f)
        } else {
            colors.cardSurface
        },
        animationSpec = tween(250),
        label = "oem_card_bg"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isConfirmed) Modifier.alpha(0.85f) else Modifier),
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(
            width = if (isNextUp) 1.5.dp else 1.dp,
            color = borderColor
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            if (isConfirmed || isNextUp) colors.segmentedSelectedFill else colors.elevatedSheet
                        )
                        .border(
                            1.dp,
                            if (isConfirmed || isNextUp) colors.primaryAccent else colors.warningAmber,
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isConfirmed || isNextUp) colors.segmentedSelectedText else colors.warningAmber,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isConfirmed) colors.textSecondary else colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(100.dp),
                            color = if (isConfirmed) colors.segmentedSelectedFill else colors.elevatedSheet,
                            border = BorderStroke(
                                1.dp,
                                if (isConfirmed) colors.primaryAccent else colors.cardBorder
                            )
                        ) {
                            Text(
                                text = if (isConfirmed) "Confirmed" else "Required",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConfirmed) colors.segmentedSelectedText else colors.primaryAccentBright,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        if (isNextUp) {
                            Surface(
                                shape = RoundedCornerShape(100.dp),
                                color = colors.primaryAccent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, colors.primaryAccent)
                            ) {
                                Text(
                                    text = "Up next",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryAccentBright,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onOpenSettingsClick,
                    shape = RoundedCornerShape(100.dp),
                    color = if (isNextUp) colors.actionCircleFill else colors.elevatedSheet,
                    border = if (isNextUp) null else BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Text(
                        text = "Open Settings",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isNextUp) colors.actionCircleIcon else colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isConfirmed,
                        onCheckedChange = onToggleConfirmed,
                        colors = CheckboxDefaults.colors(
                            checkedColor = colors.primaryAccent,
                            uncheckedColor = colors.textMuted
                        )
                    )
                    Text(
                        text = "I turned it on",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isConfirmed) colors.primaryAccentBright else colors.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionOnboardingCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isGranted: Boolean,
    isNextUp: Boolean,
    grantedLabel: String = "Granted",
    inlineHint: String? = null,
    secondaryActionLabel: String? = null,
    onSecondaryActionClick: (() -> Unit)? = null,
    onAllowClick: () -> Unit
) {
    val colors = GemVaultTheme.colors
    val borderColor by animateColorAsState(
        targetValue = when {
            isNextUp -> colors.primaryAccent
            isGranted -> colors.cardBorder
            else -> colors.cardBorder
        },
        animationSpec = tween(250),
        label = "perm_card_border"
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            isNextUp -> colors.segmentedSelectedFill.copy(alpha = 0.38f)
            else -> colors.cardSurface
        },
        animationSpec = tween(250),
        label = "perm_card_bg"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isGranted) Modifier.alpha(0.82f) else Modifier),
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(
            width = if (isNextUp) 1.5.dp else 1.dp,
            color = borderColor
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isGranted -> colors.segmentedSelectedFill
                                isNextUp -> colors.segmentedSelectedFill
                                else -> colors.elevatedSheet
                            }
                        )
                        .border(
                            1.dp,
                            if (isGranted || isNextUp) colors.primaryAccent else colors.cardBorder,
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isGranted || isNextUp) colors.segmentedSelectedText else colors.textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Title gets full column width with maxLines = 2; status pills live cleanly below.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isGranted) colors.textSecondary else colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(100.dp),
                            color = if (isGranted) colors.segmentedSelectedFill else colors.elevatedSheet,
                            border = BorderStroke(
                                1.dp,
                                if (isGranted) colors.primaryAccent else colors.cardBorder
                            )
                        ) {
                            Text(
                                text = if (isGranted) grantedLabel else "Required",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isGranted) colors.segmentedSelectedText else colors.primaryAccentBright,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        if (isNextUp) {
                            Surface(
                                shape = RoundedCornerShape(100.dp),
                                color = colors.primaryAccent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, colors.primaryAccent)
                            ) {
                                Text(
                                    text = "Up next",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryAccentBright,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                if (isGranted) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.segmentedSelectedFill)
                            .border(1.dp, colors.primaryAccent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = grantedLabel,
                            tint = colors.segmentedSelectedText,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                } else {
                    Surface(
                        onClick = onAllowClick,
                        shape = RoundedCornerShape(100.dp),
                        color = if (isNextUp) colors.actionCircleFill else colors.elevatedSheet,
                        border = if (isNextUp) null else BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Text(
                            text = "Allow",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (isNextUp) colors.actionCircleIcon else colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            if (inlineHint != null && secondaryActionLabel != null && onSecondaryActionClick != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = inlineHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    onClick = onSecondaryActionClick,
                    shape = RoundedCornerShape(100.dp),
                    color = colors.elevatedSheet,
                    border = BorderStroke(1.dp, colors.primaryAccent.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = secondaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryAccentBright,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}
