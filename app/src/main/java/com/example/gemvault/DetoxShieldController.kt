package com.example.gemvault

import android.accessibilityservice.AccessibilityService
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.edit
import com.example.gemvault.DetoxTimerManager.Platform
import com.example.gemvault.DetoxTimerManager.TimerState
import com.example.gemvault.focus.FocusEngineCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DetoxShieldUiState(
    val ytState: TimerState = TimerState(isActive = false, remainingMillis = 0L, justExpired = false),
    val igState: TimerState = TimerState(isActive = false, remainingMillis = 0L, justExpired = false),
    val ytStrictEnabled: Boolean = false,
    val igStrictEnabled: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val isDeviceAdminActive: Boolean = false
) {
    val anyTimerActive: Boolean get() = ytState.isActive || igState.isActive
}

sealed interface DetoxStartOutcome {
    data object Started : DetoxStartOutcome
    data object NeedsAccessibility : DetoxStartOutcome
    data object NeedsDeviceAdmin : DetoxStartOutcome
    data object InvalidDuration : DetoxStartOutcome
}

/**
 * Bridges Compose UI state with the existing [DetoxTimerManager], [ShortsBlockerService],
 * and [AppDeviceAdminReceiver] so blocking timers stay reconciled and active.
 */
class DetoxShieldController internal constructor(
    private val storage: DetoxTimerManager.TimerStorage,
    private val setStrictPref: (Platform, Boolean) -> Unit,
    private val elapsedRealtimeProvider: () -> Long,
    private val bootCountProvider: () -> Int,
    private val accessibilityEnabledProvider: () -> Boolean,
    private val deviceAdminActiveProvider: () -> Boolean,
    private val isFocusOwnedYoutubeDetoxProvider: () -> Boolean,
    private val updateCachedDetoxStrictState: (Boolean) -> Unit,
    private val deviceAdminIntentProvider: () -> Intent
) {

    constructor(context: Context) : this(
        storage = DetoxTimerManager.SharedPrefsStorage(
            context.applicationContext.getSharedPreferences(DetoxTimerManager.PREFS_NAME, Context.MODE_PRIVATE)
        ),
        setStrictPref = { platform, enabled ->
            context.applicationContext.getSharedPreferences(DetoxTimerManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit { putBoolean(platform.strictModeKey, enabled) }
        },
        elapsedRealtimeProvider = { SystemClock.elapsedRealtime() },
        bootCountProvider = { DetoxTimerManager.getCurrentBootCount(context.applicationContext) },
        accessibilityEnabledProvider = {
            isAccessibilityServiceEnabled(context.applicationContext, ShortsBlockerService::class.java)
        },
        deviceAdminActiveProvider = {
            val dpm = context.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val adminComponent = ComponentName(context.applicationContext, AppDeviceAdminReceiver::class.java)
            dpm.isAdminActive(adminComponent)
        },
        isFocusOwnedYoutubeDetoxProvider = {
            FocusEngineCoordinator.isFocusOwnedYoutubeDetox(context.applicationContext)
        },
        updateCachedDetoxStrictState = { active ->
            ShortsBlockerService.updateCachedDetoxStrictState(active)
        },
        deviceAdminIntentProvider = {
            val adminComponent = ComponentName(context.applicationContext, AppDeviceAdminReceiver::class.java)
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    context.applicationContext.getString(R.string.device_admin_explanation)
                )
            }
        }
    )

    @Volatile
    private var cachedBootCount: Int = -1

    private val _uiState = MutableStateFlow(DetoxShieldUiState())
    val uiState: StateFlow<DetoxShieldUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        val currentElapsed = elapsedRealtimeProvider()
        val bootCount = bootCountProvider()
        cachedBootCount = bootCount

        val ytState = DetoxTimerManager.reconcileTimer(
            storage = storage,
            platform = Platform.YOUTUBE,
            currentElapsed = currentElapsed,
            bootCount = bootCount,
            persistCheckpoint = true
        )
        val igState = DetoxTimerManager.reconcileTimer(
            storage = storage,
            platform = Platform.INSTAGRAM,
            currentElapsed = currentElapsed,
            bootCount = bootCount,
            persistCheckpoint = true
        )

        val ytStrictEnabled = DetoxTimerManager.isStrictModeEnabled(storage, Platform.YOUTUBE)
        val igStrictEnabled = DetoxTimerManager.isStrictModeEnabled(storage, Platform.INSTAGRAM)
        val ytDetoxStrict = ytState.isActive && ytStrictEnabled &&
            !isFocusOwnedYoutubeDetoxProvider()
        val igDetoxStrict = igState.isActive && igStrictEnabled
        updateCachedDetoxStrictState(ytDetoxStrict || igDetoxStrict)

        _uiState.update {
            DetoxShieldUiState(
                ytState = ytState,
                igState = igState,
                ytStrictEnabled = ytStrictEnabled,
                igStrictEnabled = igStrictEnabled,
                isAccessibilityEnabled = accessibilityEnabledProvider(),
                isDeviceAdminActive = deviceAdminActiveProvider()
            )
        }
    }

    /**
     * Lightweight 1-second foreground countdown tick with zero Binder IPCs (no boot-count,
     * accessibility, or device-admin queries, and no checkpoint disk writes). Triggers a full
     * [refresh] only when a timer expires so strict-mode caches and checkpoints reconcile once.
     */
    fun tickCountdown() {
        val currentElapsed = elapsedRealtimeProvider()
        val bootCount = cachedBootCount

        val ytState = DetoxTimerManager.reconcileTimer(
            storage = storage,
            platform = Platform.YOUTUBE,
            currentElapsed = currentElapsed,
            bootCount = bootCount,
            persistCheckpoint = false
        )
        val igState = DetoxTimerManager.reconcileTimer(
            storage = storage,
            platform = Platform.INSTAGRAM,
            currentElapsed = currentElapsed,
            bootCount = bootCount,
            persistCheckpoint = false
        )

        if (ytState.justExpired || igState.justExpired) {
            refresh()
            return
        }

        _uiState.update { current ->
            current.copy(
                ytState = ytState,
                igState = igState
            )
        }
    }

    fun persistCheckpoints() {
        val currentElapsed = elapsedRealtimeProvider()
        val bootCount = bootCountProvider()
        cachedBootCount = bootCount
        for (platform in Platform.entries) {
            DetoxTimerManager.reconcileTimer(
                storage = storage,
                platform = platform,
                currentElapsed = currentElapsed,
                bootCount = bootCount,
                persistCheckpoint = true
            )
        }
    }

    fun setStrictMode(platform: Platform, enabled: Boolean) {
        if (!enabled) {
            val bootCount = bootCountProvider()
            cachedBootCount = bootCount
            val active = DetoxTimerManager.reconcileTimer(
                storage = storage,
                platform = platform,
                currentElapsed = elapsedRealtimeProvider(),
                bootCount = bootCount,
                persistCheckpoint = false
            ).isActive
            if (active) {
                refresh()
                return
            }
        }
        setStrictPref(platform, enabled)
        refresh()
    }

    fun requestStartTimer(platform: Platform, durationMillis: Long): DetoxStartOutcome {
        if (!accessibilityEnabledProvider()) {
            refresh()
            return DetoxStartOutcome.NeedsAccessibility
        }
        if (durationMillis <= 0L) {
            return DetoxStartOutcome.InvalidDuration
        }
        val strictEnabled = DetoxTimerManager.isStrictModeEnabled(storage, platform)
        if (strictEnabled && !deviceAdminActiveProvider()) {
            refresh()
            return DetoxStartOutcome.NeedsDeviceAdmin
        }
        val bootCount = bootCountProvider()
        cachedBootCount = bootCount
        val started = DetoxTimerManager.startTimer(
            storage = storage,
            platform = platform,
            durationMillis = durationMillis,
            currentElapsed = elapsedRealtimeProvider(),
            bootCount = bootCount
        )
        refresh()
        return if (started) DetoxStartOutcome.Started else DetoxStartOutcome.InvalidDuration
    }

    fun startTimerDirectlyAfterAdminGranted(platform: Platform, durationMillis: Long): Boolean {
        val bootCount = bootCountProvider()
        cachedBootCount = bootCount
        val started = DetoxTimerManager.startTimer(
            storage = storage,
            platform = platform,
            durationMillis = durationMillis,
            currentElapsed = elapsedRealtimeProvider(),
            bootCount = bootCount
        )
        refresh()
        return started
    }

    fun cancelTimer(platform: Platform) {
        if (DetoxTimerManager.isStrictModeEnabled(storage, platform)) {
            // Preserve strict mode lock guarantee when strict mode is enabled.
            refresh()
            return
        }
        DetoxTimerManager.cancelTimer(storage, platform)
        refresh()
    }

    fun isDeviceAdminActive(): Boolean = deviceAdminActiveProvider()

    fun createDeviceAdminIntent(): Intent = deviceAdminIntentProvider()

    fun createAccessibilityIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    companion object {
        fun isAccessibilityServiceEnabled(
            context: Context,
            service: Class<out AccessibilityService>
        ): Boolean {
            val accessibilityEnabled = try {
                Settings.Secure.getInt(
                    context.applicationContext.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED
                )
            } catch (_: Settings.SettingNotFoundException) {
                0
            }

            if (accessibilityEnabled != 1) return false

            val settingValue = Settings.Secure.getString(
                context.applicationContext.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val expectedComponent = ComponentName(context, service)
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(settingValue)
            while (splitter.hasNext()) {
                val enabledComponent = ComponentName.unflattenFromString(splitter.next())
                if (enabledComponent == expectedComponent) {
                    return true
                }
            }
            return false
        }
    }
}
