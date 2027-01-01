package com.example.gemvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntiTamperClassifierTest {

    @Test
    fun blocksFreewillAppInfoAndBatteryUsageWithUninstallOrForceStop() {
        val appInfo = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "Freewill", "Uninstall", "Force stop", "Storage & cache")
            )
        )
        val appInfoDecision = AntiTamperClassifier.classify(
            windows = appInfo,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(appInfoDecision.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_APP_INFO, appInfoDecision.matchKind)

        val batteryUsage = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.SubSettings",
                texts = listOf("App battery usage", "Freewill", "Uninstall", "Unrestricted", "Optimized")
            )
        )
        val batteryDecision = AntiTamperClassifier.classify(
            windows = batteryUsage,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(batteryDecision.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_APP_INFO, batteryDecision.matchKind)

        val manageSpace = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                texts = listOf("com.freewill.app", "Manage space", "Disable")
            )
        )
        val manageDecision = AntiTamperClassifier.classify(
            windows = manageSpace,
            isStrictModeActive = true,
            isUninstallProtected = false
        )
        assertTrue(manageDecision.shouldBlock)
    }

    @Test
    fun blocksDeviceAdminDeactivationAndUninstallDialogsForFreewill() {
        val deactivateAndUninstall = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "android.app.AlertDialog",
                texts = listOf("Freewill", "Deactivate and uninstall", "Cancel", "OK"),
                isFloatingOrDialog = true
            )
        )
        val d1 = AntiTamperClassifier.classify(
            windows = deactivateAndUninstall,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(d1.shouldBlock)
        assertEquals(TamperMatchKind.DEVICE_ADMIN_DEACTIVATION, d1.matchKind)
        assertTrue(d1.preferDialogDismiss)
        assertTrue(d1.shouldClickCancel)

        val deactivateAdmin = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf("Device admin app", "Freewill", "Deactivate this device admin app", "Cancel")
            )
        )
        val d2 = AntiTamperClassifier.classify(
            windows = deactivateAdmin,
            isStrictModeActive = true,
            isUninstallProtected = true
        )
        assertTrue(d2.shouldBlock)
        assertEquals(TamperMatchKind.DEVICE_ADMIN_DEACTIVATION, d2.matchKind)
        assertTrue(d2.preferDialogDismiss)
        assertTrue(d2.shouldClickCancel)

        val removeAdmin = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.DeviceAdminSettingsActivity",
                texts = listOf("Manage device admin apps", "Freewill", "Remove device admin")
            )
        )
        val d3 = AntiTamperClassifier.classify(
            windows = removeAdmin,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(d3.shouldBlock)
        assertEquals(TamperMatchKind.DEVICE_ADMIN_DEACTIVATION, d3.matchKind)
    }

    @Test
    fun blocksPackageInstallerUninstallDialogsForFreewill() {
        val googleInstaller = listOf(
            TamperWindowSnapshot(
                packageName = "com.google.android.packageinstaller",
                className = "android.app.AlertDialog",
                texts = listOf("Do you want to uninstall Freewill?", "Cancel", "OK"),
                isFloatingOrDialog = true
            )
        )
        val d1 = AntiTamperClassifier.classify(
            windows = googleInstaller,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(d1.shouldBlock)
        assertEquals(TamperMatchKind.PACKAGE_INSTALLER_UNINSTALL, d1.matchKind)
        assertTrue(d1.preferDialogDismiss)
        assertTrue(d1.shouldClickCancel)

        val layeredPopup = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "Freewill", "Uninstall", "Force stop")
            ),
            TamperWindowSnapshot(
                packageName = "com.google.android.packageinstaller",
                className = "android.app.AlertDialog",
                texts = listOf("Are you sure?", "Deactivate and uninstall", "Cancel", "OK"),
                isFloatingOrDialog = true
            )
        )
        val d2 = AntiTamperClassifier.classify(
            windows = layeredPopup,
            isStrictModeActive = true,
            isUninstallProtected = true
        )
        assertTrue(d2.shouldBlock)
        assertEquals(TamperMatchKind.PACKAGE_INSTALLER_UNINSTALL, d2.matchKind)
        assertTrue(d2.preferDialogDismiss)
        assertTrue(d2.shouldClickCancel)
    }

    @Test
    fun allowsDeviceAdminActivationPromptForFreewill() {
        val activatePrompt = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf(
                    "Activate device admin app?",
                    "Freewill",
                    "Freewill needs Device Admin to prevent uninstallation during strict detox.",
                    "Activate this device admin app",
                    "Cancel"
                )
            )
        )
        val decision = AntiTamperClassifier.classify(
            windows = activatePrompt,
            isStrictModeActive = true,
            isUninstallProtected = true
        )
        assertFalse(decision.shouldBlock)
    }

    @Test
    fun allowsOtherAppsAppInfoAndUninstallPrompts() {
        val youtubeAppInfo = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "YouTube", "Uninstall", "Force stop")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = youtubeAppInfo,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        val youtubeUninstall = listOf(
            TamperWindowSnapshot(
                packageName = "com.google.android.packageinstaller",
                className = "android.app.AlertDialog",
                texts = listOf("Do you want to uninstall YouTube?", "Cancel", "OK"),
                isFloatingOrDialog = true
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = youtubeUninstall,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )
    }

    @Test
    fun allowsFreewillAppInfoWhenStrictModeAndUninstallProtectionAreOff() {
        val appInfo = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                texts = listOf("App info", "Freewill", "Uninstall", "Force stop")
            )
        )
        val decision = AntiTamperClassifier.classify(
            windows = appInfo,
            isStrictModeActive = false,
            isUninstallProtected = false
        )
        assertFalse(decision.shouldBlock)
    }

    @Test
    fun cancelButtonCandidate_matchesCancelAndButton2Only() {
        assertTrue(AntiTamperClassifier.isCancelButtonCandidate("Cancel", "", ""))
        assertTrue(AntiTamperClassifier.isCancelButtonCandidate("", "Cancel", ""))
        assertTrue(AntiTamperClassifier.isCancelButtonCandidate("", "", "android:id/button2"))
        assertFalse(AntiTamperClassifier.isCancelButtonCandidate("OK", "", "android:id/button1"))
        assertFalse(AntiTamperClassifier.isCancelButtonCandidate("Uninstall", "", ""))
    }

    @Test
    fun blocksMotorolaDeviceAdminAmpersandAndActiveAdminStrings() {
        val ampersandDialog = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf(
                    "Device admin app",
                    "Freewill",
                    "This admin app is active",
                    "Deactivate & uninstall",
                    "Cancel"
                ),
                isFloatingOrDialog = true
            )
        )
        val d1 = AntiTamperClassifier.classify(
            windows = ampersandDialog,
            isStrictModeActive = true,
            isUninstallProtected = false
        )
        assertTrue(d1.shouldBlock)
        assertEquals(TamperMatchKind.DEVICE_ADMIN_DEACTIVATION, d1.matchKind)
        assertTrue(d1.preferDialogDismiss)
        assertTrue(d1.shouldClickCancel)

        val layeredAmpersand = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "Freewill", "Computing...")
            ),
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "android.app.AlertDialog",
                texts = listOf("Are you sure?", "Deactivate & uninstall", "Cancel"),
                isFloatingOrDialog = true
            )
        )
        val d2 = AntiTamperClassifier.classify(
            windows = layeredAmpersand,
            isStrictModeActive = true,
            isUninstallProtected = true
        )
        assertTrue(d2.shouldBlock)
        assertEquals(TamperMatchKind.DEVICE_ADMIN_DEACTIVATION, d2.matchKind)
        assertTrue(d2.preferDialogDismiss)
        assertTrue(d2.shouldClickCancel)
    }

    @Test
    fun blocksFreewillAppInfoFirstFrameWhileComputing() {
        val computingWithUninstall = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "Freewill", "Computing...", "Uninstall", "Force stop")
            )
        )
        val d1 = AntiTamperClassifier.classify(
            windows = computingWithUninstall,
            isStrictModeActive = true,
            isUninstallProtected = false
        )
        assertTrue(d1.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_APP_INFO, d1.matchKind)

        val computingFirstFrameOnly = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "Freewill", "Computing...")
            )
        )
        val d2 = AntiTamperClassifier.classify(
            windows = computingFirstFrameOnly,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(d2.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_APP_INFO, d2.matchKind)
    }

    @Test
    fun blocksGooglePackageInstallerDoYouWantToUninstallThisApp() {
        val popup = listOf(
            TamperWindowSnapshot(
                packageName = "com.google.android.packageinstaller",
                className = "android.app.AlertDialog",
                texts = listOf("Freewill", "Do you want to uninstall this app?", "Cancel", "OK"),
                isFloatingOrDialog = true
            )
        )
        val decision = AntiTamperClassifier.classify(
            windows = popup,
            isStrictModeActive = true,
            isUninstallProtected = false
        )
        assertTrue(decision.shouldBlock)
        assertEquals(TamperMatchKind.PACKAGE_INSTALLER_UNINSTALL, decision.matchKind)
        assertTrue(decision.preferDialogDismiss)
        assertTrue(decision.shouldClickCancel)
    }

    @Test
    fun neverMatchesFreewillOwnPackageOrAccessibilityOverlayShield() {
        val ownOverlay = listOf(
            TamperWindowSnapshot(
                packageName = "com.freewill.app",
                className = "android.widget.FrameLayout",
                texts = listOf("FREEWILL SHIELD", "Uninstall protection active", "Returning you safely to focus"),
                isFloatingOrDialog = true
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = ownOverlay,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        val mislabeledOverlay = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                texts = listOf("Freewill", "Uninstall protection active"),
                isAccessibilityOverlay = true
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = mislabeledOverlay,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )
    }

    @Test
    fun antiTamperRemainsActiveWhenStrictModeActiveEvenIfDeviceAdminInactive() {
        assertTrue(
            AntiTamperClassifier.shouldEnforceAntiTamper(
                isStrictModeActive = true,
                isUninstallProtected = false,
                isDeviceAdminActive = false
            )
        )
        assertTrue(
            AntiTamperClassifier.shouldEnforceAntiTamper(
                isStrictModeActive = false,
                isUninstallProtected = true,
                isDeviceAdminActive = false
            )
        )
        assertFalse(
            AntiTamperClassifier.shouldEnforceAntiTamper(
                isStrictModeActive = false,
                isUninstallProtected = false,
                isDeviceAdminActive = true
            )
        )
    }

    @Test
    fun allowsActivateDeviceAdminPromptWithDeviceAdminAppHeader() {
        val prompt = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf(
                    "Device admin app",
                    "Activate device admin app?",
                    "Freewill",
                    "Freewill needs Device Admin to prevent uninstallation during strict detox.",
                    "Activate this device admin app",
                    "Cancel"
                )
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = prompt,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )
    }

    @Test
    fun allowsGeneralSettingsListsAndOemLocalizedActivation_whileBlockingFreewillAndGemVaultTamper() {
        // Settings app list mentioning "Device admin apps" or "App info" without Freewill must NOT block
        val adminListWithoutFreewill = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.Settings\$DeviceAdminSettingsActivity",
                texts = listOf("Device admin apps", "Find My Device", "Company Portal")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = adminListWithoutFreewill,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        val appInfoListWithoutFreewill = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.SubSettings",
                texts = listOf("App info", "Disable", "Force stop", "Calculator")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = appInfoListWithoutFreewill,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        // OEM / localized Device Admin activation screens must be allowed
        val oemActivate = listOf(
            TamperWindowSnapshot(
                packageName = "com.miui.securitycenter",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf("Freewill", "Activar", "Cancelar")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = oemActivate,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )
        assertTrue(
            AntiTamperClassifier.isDeviceAdminActivationAllowed(
                texts = listOf("Freewill", "Activar", "Cancelar"),
                className = "com.android.settings.DeviceAdminAdd"
            )
        )

        // Freewill / legacy GemVault App Info and Deactivate screens must still block
        val freewillDeactivate = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf("Device admin app", "Freewill", "Deactivate this device admin app", "Cancel")
            )
        )
        assertTrue(
            AntiTamperClassifier.classify(
                windows = freewillDeactivate,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        val legacyGemVaultAppInfo = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.InstalledAppDetails",
                texts = listOf("App info", "GemVault", "Disable", "Force stop")
            )
        )
        assertTrue(
            AntiTamperClassifier.classify(
                windows = legacyGemVaultAppInfo,
                isStrictModeActive = true,
                isUninstallProtected = false
            ).shouldBlock
        )
    }

    @Test
    fun blocksDateAndTimeSettingsDuringActiveStrictOrUninstallProtectedLocks() {
        val dateTimeScreen = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.SubSettings",
                texts = listOf("Date & time", "Set time automatically", "Set date", "Set time", "Time zone")
            )
        )

        val underStrict = AntiTamperClassifier.classify(
            windows = dateTimeScreen,
            isStrictModeActive = true,
            isUninstallProtected = false
        )
        assertTrue(underStrict.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_DATE_TIME, underStrict.matchKind)

        val underUninstallProtection = AntiTamperClassifier.classify(
            windows = dateTimeScreen,
            isStrictModeActive = false,
            isUninstallProtected = true
        )
        assertTrue(underUninstallProtection.shouldBlock)
        assertEquals(TamperMatchKind.SETTINGS_DATE_TIME, underUninstallProtection.matchKind)

        val whenNoStrictLock = AntiTamperClassifier.classify(
            windows = dateTimeScreen,
            isStrictModeActive = false,
            isUninstallProtected = false
        )
        assertFalse(whenNoStrictLock.shouldBlock)

        // Regular Settings screens (e.g. Wi-Fi / Display) remain reachable in Allowlist Mode
        val wifiScreen = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.SubSettings",
                texts = listOf("Internet", "Wi-Fi", "Saved networks", "Network preferences")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = wifiScreen,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )

        // "Activate device admin app?" must still never be blocked
        val activateAdmin = listOf(
            TamperWindowSnapshot(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                texts = listOf("Activate device admin app?", "Freewill", "Activate this device admin app", "Cancel")
            )
        )
        assertFalse(
            AntiTamperClassifier.classify(
                windows = activateAdmin,
                isStrictModeActive = true,
                isUninstallProtected = true
            ).shouldBlock
        )
    }
}
