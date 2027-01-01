package com.example.gemvault

import java.util.Locale

enum class TamperMatchKind {
    NONE,
    SETTINGS_APP_INFO,
    SETTINGS_DATE_TIME,
    DEVICE_ADMIN_DEACTIVATION,
    PACKAGE_INSTALLER_UNINSTALL
}

data class TamperWindowSnapshot(
    val packageName: String,
    val className: String = "",
    val texts: List<String> = emptyList(),
    val viewIds: List<String> = emptyList(),
    val isFloatingOrDialog: Boolean = false,
    val isAccessibilityOverlay: Boolean = false
)

data class AntiTamperDecision(
    val shouldBlock: Boolean,
    val matchKind: TamperMatchKind = TamperMatchKind.NONE,
    val preferDialogDismiss: Boolean = false,
    val shouldClickCancel: Boolean = false,
    val matchedPackage: String = ""
)

/**
 * Pure, JVM-testable anti-tamper classifier inspecting interactive window snapshots
 * (package name, class name, viewIds, and collected texts).
 *
 * Strictly scoped to Freewill ("freewill" or "com.freewill.app"):
 * - Never matches Freewill's own package (`com.freewill.app` / `ownPackageName`) or
 *   `TYPE_ACCESSIBILITY_OVERLAY` windows so the shield overlay can never match itself.
 * - Never blocks other apps' App info or uninstall prompts.
 * - Normalizes `&` to `and` so OEM variants like Motorola Hello UI's `"Deactivate & uninstall"`
 *   always match cleanly.
 * - Hard Invariant #6: Never blocks Android's `"Activate device admin app?"` prompt
 *   when text mentions activating device admin and does not contain `"deactivate"` or
 *   standalone `"uninstall"`.
 */
object AntiTamperClassifier {

    const val TARGET_APP_NAME_LOWER = "freewill"
    const val TARGET_LEGACY_APP_NAME_LOWER = "gemvault"
    const val TARGET_PACKAGE_LOWER = "com.freewill.app"

    private val UNINSTALL_WORD_REGEX = Regex("""\buninstall\b""")
    private val STOP_WORD_REGEX = Regex("""\bstop\b""")
    private val ACTIVATE_WORD_REGEX = Regex("""\b(?:activate|activar|activer|aktivieren|attiva|ativar)\b""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val DEVICE_ADMIN_ACTIVATION_PHRASES = listOf(
        "activate device admin",
        "activate this device admin",
        "activate admin",
        "enable device admin",
        "turn on device admin",
        "allow this app to be a device admin"
    )

    private val DEVICE_ADMIN_DISALLOW_ACTIVATION_PHRASES = listOf(
        "deactivate",
        "remove device admin",
        "this admin app is active",
        "active admin"
    )

    private val SETTINGS_TAMPER_PHRASES = listOf(
        "app info",
        "uninstall",
        "force stop",
        "disable",
        "clear storage",
        "clear data",
        "manage space",
        "deactivate",
        "device admin"
    )

    private val DATE_TIME_TAMPER_PHRASES = listOf(
        "set time automatically",
        "automatic date and time",
        "automatic time zone",
        "use network-provided time",
        "use network-provided time zone",
        "date and time",
        "set time",
        "set date",
        "select time zone",
        "change date and time"
    )

    private val DEVICE_ADMIN_DEACTIVATE_PHRASES = listOf(
        "deactivate and uninstall",
        "deactivate this device admin",
        "remove device admin",
        "manage device admin",
        "this admin app is active",
        "device admin app"
    )

    private val PACKAGE_INSTALLER_UNINSTALL_PHRASES = listOf(
        "do you want to uninstall this app",
        "do you want to uninstall",
        "uninstall this app",
        "deactivate and uninstall",
        "delete this app",
        "uninstall"
    )

    private val CONFIRM_DIALOG_PHRASES = listOf(
        "are you sure",
        "deactivate and uninstall",
        "do you want to uninstall this app",
        "do you want to uninstall",
        "delete this app",
        "uninstall this app"
    )

    /**
     * Normalizes case, ampersands (`&` -> `and`), and repeated whitespace so OEM strings like
     * `"Deactivate & uninstall"` and `"Deactivate and uninstall"` match identically.
     */
    internal fun normalizeText(raw: String): String =
        raw.trim()
            .lowercase(Locale.ROOT)
            .replace("&", " and ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    fun referencesFreewill(
        texts: Iterable<String>,
        ownPackageName: String = TARGET_PACKAGE_LOWER
    ): Boolean {
        val ownPkgLower = ownPackageName.trim().lowercase(Locale.ROOT)
        for (raw in texts) {
            val lower = normalizeText(raw)
            if (lower.contains(TARGET_APP_NAME_LOWER) ||
                lower.contains(TARGET_LEGACY_APP_NAME_LOWER) ||
                lower.contains(TARGET_PACKAGE_LOWER) ||
                (ownPkgLower.isNotEmpty() && lower.contains(ownPkgLower))
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Returns `true` whenever Accessibility anti-tamper must stay active.
     * Crucially, this does NOT require `isDeviceAdminActive == true`: even if Device Admin is
     * inactive or deactivated mid-session, Accessibility continues blocking App info and
     * uninstall dialogs whenever Strict Mode or Uninstall Protection is enabled.
     */
    fun shouldEnforceAntiTamper(
        isStrictModeActive: Boolean,
        isUninstallProtected: Boolean,
        @Suppress("UNUSED_PARAMETER") isDeviceAdminActive: Boolean = false
    ): Boolean = isStrictModeActive || isUninstallProtected

    /**
     * Hard Invariant #6: explicitly allow Android's "Activate device admin app?" prompt
     * when text mentions activating device admin and does NOT contain "deactivate" or
     * standalone "uninstall". (Note: "uninstallation" in GemVault's explanation text does
     * not match the word-boundary regex.)
     */
    fun isDeviceAdminActivationAllowed(
        texts: Iterable<String>,
        className: String = ""
    ): Boolean {
        val isDeviceAdminAddScreen = className.lowercase(Locale.ROOT).contains("deviceadminadd")
        var sawActivate = false
        for (raw in texts) {
            val lower = normalizeText(raw)
            if (lower.isEmpty()) continue
            if (DEVICE_ADMIN_DISALLOW_ACTIVATION_PHRASES.any { lower.contains(it) } ||
                UNINSTALL_WORD_REGEX.containsMatchIn(lower)
            ) {
                return false
            }
            if (DEVICE_ADMIN_ACTIVATION_PHRASES.any { lower.contains(it) } ||
                (isDeviceAdminAddScreen && ACTIVATE_WORD_REGEX.containsMatchIn(lower))
            ) {
                sawActivate = true
            }
        }
        return sawActivate
    }

    fun isDialogOrDeviceAdminClass(className: String): Boolean {
        if (className.isBlank()) return false
        val lower = className.lowercase(Locale.ROOT)
        return lower.contains("alertdialog") ||
            lower.contains("dialog") ||
            lower.contains("deviceadminadd") ||
            lower.contains("deviceadminsettingsactivity")
    }

    fun isDeviceAdminClass(className: String): Boolean {
        if (className.isBlank()) return false
        val lower = className.lowercase(Locale.ROOT)
        return lower.contains("deviceadminadd") ||
            lower.contains("deviceadminsettingsactivity")
    }

    fun isCancelButtonCandidate(text: String, contentDesc: String, viewId: String): Boolean {
        val idLower = viewId.lowercase(Locale.ROOT)
        if (idLower == "android:id/button2" || idLower.endsWith(":id/button2") || idLower.endsWith("/cancel_button")) {
            return true
        }
        val t = text.trim().lowercase(Locale.ROOT)
        val d = contentDesc.trim().lowercase(Locale.ROOT)
        return t == "cancel" || d == "cancel"
    }

    fun classify(
        windows: List<TamperWindowSnapshot>,
        isStrictModeActive: Boolean,
        isUninstallProtected: Boolean,
        rules: ExternalDetectionRules = ExternalDetectionRules(),
        ownPackageName: String = TARGET_PACKAGE_LOWER
    ): AntiTamperDecision {
        if (!shouldEnforceAntiTamper(isStrictModeActive, isUninstallProtected)) {
            return AntiTamperDecision(shouldBlock = false)
        }
        if (windows.isEmpty()) {
            return AntiTamperDecision(shouldBlock = false)
        }

        // First pass: direct per-window matches (highest precision).
        // Prefer dialog/confirmation matches over underlying Settings App Info when both exist
        // so we click Cancel and fire GLOBAL_ACTION_BACK before HOME.
        var bestSettingsMatch: AntiTamperDecision? = null
        var sawFreewillTamperWindow = false

        for (window in windows) {
            // Never inspect or match Freewill's own package or accessibility overlay windows.
            if (window.isAccessibilityOverlay) continue
            val pkg = window.packageName
            if (pkg.isBlank() ||
                pkg.equals(TARGET_PACKAGE_LOWER, ignoreCase = true) ||
                (ownPackageName.isNotBlank() && pkg.equals(ownPackageName, ignoreCase = true))
            ) continue

            val normalizedTexts = window.texts.map(::normalizeText).filter { it.isNotEmpty() }
            if (normalizedTexts.isEmpty() && !isDeviceAdminClass(window.className)) continue

            // Hard Invariant #6: never block the Device Admin activation prompt.
            if (isDeviceAdminActivationAllowed(normalizedTexts, window.className)) {
                continue
            }

            val hasFreewill = referencesFreewill(normalizedTexts, ownPackageName)
            val isPkgInstaller = ShortsDetectionRules.isPackageInstaller(pkg)
            val isSettings = ShortsDetectionRules.isSettingsPackage(pkg, rules)
            val isAdminCls = isDeviceAdminClass(window.className)
            val isDialog = window.isFloatingOrDialog || isDialogOrDeviceAdminClass(window.className)

            // (c) PackageInstaller uninstall confirmation popups referencing Freewill
            if (isPkgInstaller && hasFreewill) {
                val hasUninstallPhrase = normalizedTexts.any { text ->
                    PACKAGE_INSTALLER_UNINSTALL_PHRASES.any { text.contains(it) } ||
                        text.contains("are you sure")
                }
                if (hasUninstallPhrase) {
                    return AntiTamperDecision(
                        shouldBlock = true,
                        matchKind = TamperMatchKind.PACKAGE_INSTALLER_UNINSTALL,
                        preferDialogDismiss = true,
                        shouldClickCancel = true,
                        matchedPackage = pkg
                    )
                }
            }

            // (b) Device Admin deactivation screens / dialogs referencing Freewill
            if (hasFreewill && (isSettings || isAdminCls || isDialog)) {
                val hasDeactivatePhrase = normalizedTexts.any { text ->
                    DEVICE_ADMIN_DEACTIVATE_PHRASES.any { text.contains(it) }
                } || (normalizedTexts.any { it.contains("deactivate") } &&
                    (isAdminCls || normalizedTexts.any {
                        it.contains("device admin") || it.contains("admin app")
                    }))
                if (hasDeactivatePhrase) {
                    return AntiTamperDecision(
                        shouldBlock = true,
                        matchKind = TamperMatchKind.DEVICE_ADMIN_DEACTIVATION,
                        preferDialogDismiss = true,
                        shouldClickCancel = true,
                        matchedPackage = pkg
                    )
                }
            }

            // (a) Settings App Info (including initial "Computing..." frame) / App battery usage /
            // Storage / Accessibility tamper for Freewill
            if (isSettings && hasFreewill) {
                val hasTamperControl = normalizedTexts.any { text ->
                    SETTINGS_TAMPER_PHRASES.any { text.contains(it) }
                }
                val hasAccessibilityStop =
                    normalizedTexts.any { it.contains("accessibility") || it.contains("stop freewill") } &&
                        normalizedTexts.any { STOP_WORD_REGEX.containsMatchIn(it) }
                if (hasTamperControl || hasAccessibilityStop) {
                    sawFreewillTamperWindow = true
                    val candidate = AntiTamperDecision(
                        shouldBlock = true,
                        matchKind = TamperMatchKind.SETTINGS_APP_INFO,
                        preferDialogDismiss = isDialog,
                        shouldClickCancel = isDialog,
                        matchedPackage = pkg
                    )
                    if (isDialog) {
                        bestSettingsMatch = candidate
                    } else if (bestSettingsMatch == null) {
                        bestSettingsMatch = candidate
                    }
                }
            }

            // (d) Settings Date & Time / Timezone screens during active strict or uninstall-protected locks
            if (isSettings) {
                val hasDateTimeTamper = normalizedTexts.any { text ->
                    DATE_TIME_TAMPER_PHRASES.any { text.contains(it) }
                }
                if (hasDateTimeTamper) {
                    val candidate = AntiTamperDecision(
                        shouldBlock = true,
                        matchKind = TamperMatchKind.SETTINGS_DATE_TIME,
                        preferDialogDismiss = isDialog,
                        shouldClickCancel = isDialog,
                        matchedPackage = pkg
                    )
                    if (isDialog) {
                        bestSettingsMatch = candidate
                    } else if (bestSettingsMatch == null) {
                        bestSettingsMatch = candidate
                    }
                }
            }
        }

        // Second pass: floating confirmation AlertDialog / PackageInstaller popup layered over
        // an already-matched Freewill Settings tamper window (Motorola Hello UI often omits the
        // app name inside the "Are you sure?" / "Deactivate & uninstall" popup window itself).
        if (sawFreewillTamperWindow) {
            for (window in windows) {
                if (window.isAccessibilityOverlay) continue
                val pkg = window.packageName
                if (pkg.isBlank() ||
                    pkg.equals(TARGET_PACKAGE_LOWER, ignoreCase = true) ||
                    (ownPackageName.isNotBlank() && pkg.equals(ownPackageName, ignoreCase = true))
                ) continue
                val isPkgInstaller = ShortsDetectionRules.isPackageInstaller(pkg)
                val isSettings = ShortsDetectionRules.isSettingsPackage(pkg, rules)
                val isSystemDialog = pkg == "android"
                val isDialog = window.isFloatingOrDialog || isDialogOrDeviceAdminClass(window.className)
                if (!isDialog && !isPkgInstaller) continue
                if (!isPkgInstaller && !isSettings && !isSystemDialog) continue

                val normalizedTexts = window.texts.map(::normalizeText).filter { it.isNotEmpty() }
                if (isDeviceAdminActivationAllowed(normalizedTexts, window.className)) continue

                val hasConfirm = normalizedTexts.any { text ->
                    CONFIRM_DIALOG_PHRASES.any { text.contains(it) }
                }
                if (hasConfirm) {
                    val kind = if (isPkgInstaller) {
                        TamperMatchKind.PACKAGE_INSTALLER_UNINSTALL
                    } else if (normalizedTexts.any {
                            it.contains("deactivate") ||
                                it.contains("device admin") ||
                                it.contains("this admin app is active")
                        }
                    ) {
                        TamperMatchKind.DEVICE_ADMIN_DEACTIVATION
                    } else {
                        TamperMatchKind.SETTINGS_APP_INFO
                    }
                    return AntiTamperDecision(
                        shouldBlock = true,
                        matchKind = kind,
                        preferDialogDismiss = true,
                        shouldClickCancel = true,
                        matchedPackage = pkg
                    )
                }
            }
        }

        return bestSettingsMatch ?: AntiTamperDecision(shouldBlock = false)
    }
}
