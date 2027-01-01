package com.example.gemvault

import androidx.compose.ui.graphics.Color
import com.example.gemvault.ui.theme.GemVaultAccentPreset
import com.example.gemvault.ui.theme.GemVaultPalette
import com.example.gemvault.ui.theme.buildExtendedColors
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * JVM WCAG 2.2 Level AA contrast regression gate for [com.example.gemvault.ui.theme.GemVaultExtendedColors]
 * across dark and light themes and all four [GemVaultAccentPreset] palettes.
 *
 * Uses the W3C WCAG 2.2 relative luminance formula directly without requiring Android instrumentation.
 */
class ThemeContrastComplianceTest {

    private companion object {
        const val WCAG_AA_NORMAL_TEXT = 4.5
        const val WCAG_AA_NON_TEXT = 3.0
    }

    private fun linearizeChannel(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(color: Color): Double {
        val r = linearizeChannel(color.red)
        val g = linearizeChannel(color.green)
        val b = linearizeChannel(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertContrast(
        description: String,
        foreground: Color,
        background: Color,
        minimum: Double
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "$description failed WCAG 2.2 contrast: got %.2f:1, required >= %.1f:1".format(ratio, minimum),
            ratio >= minimum
        )
    }

    @Test
    fun textHierarchyMeetsWcagAaAcrossAllThemesAndPresets() {
        for (darkTheme in listOf(true, false)) {
            val mode = if (darkTheme) "dark" else "light"
            for (preset in GemVaultAccentPreset.entries) {
                val colors = buildExtendedColors(darkTheme = darkTheme, preset = preset)
                val surfaces = listOf(
                    "canvas" to colors.canvas,
                    "cardSurface" to colors.cardSurface,
                    "elevatedSheet" to colors.elevatedSheet,
                    "bottomNavSurface" to colors.bottomNavSurface,
                    "radialGlowTop" to colors.radialGlowTop
                )
                val textTokens = listOf(
                    "textPrimary" to colors.textPrimary,
                    "textSecondary" to colors.textSecondary,
                    "textMuted" to colors.textMuted
                )
                for ((textName, fg) in textTokens) {
                    for ((surfaceName, bg) in surfaces) {
                        assertContrast(
                            description = "[$mode/${preset.id}] $textName on $surfaceName",
                            foreground = fg,
                            background = bg,
                            minimum = WCAG_AA_NORMAL_TEXT
                        )
                    }
                }
            }
        }
    }

    @Test
    fun accentPresetsAndCtaPairingsMeetWcagAaAcrossAllThemes() {
        for (darkTheme in listOf(true, false)) {
            val mode = if (darkTheme) "dark" else "light"
            for (preset in GemVaultAccentPreset.entries) {
                val colors = buildExtendedColors(darkTheme = darkTheme, preset = preset)
                val surfaces = listOf(
                    "canvas" to colors.canvas,
                    "cardSurface" to colors.cardSurface,
                    "elevatedSheet" to colors.elevatedSheet,
                    "bottomNavSurface" to colors.bottomNavSurface,
                    "radialGlowTop" to colors.radialGlowTop
                )
                for ((surfaceName, bg) in surfaces) {
                    assertContrast(
                        description = "[$mode/${preset.id}] primaryAccent on $surfaceName",
                        foreground = colors.primaryAccent,
                        background = bg,
                        minimum = WCAG_AA_NORMAL_TEXT
                    )
                    assertContrast(
                        description = "[$mode/${preset.id}] primaryAccentBright on $surfaceName",
                        foreground = colors.primaryAccentBright,
                        background = bg,
                        minimum = WCAG_AA_NORMAL_TEXT
                    )
                }

                // Material3 onPrimary / onSecondary and CTA button pairings
                val onAccent = if (darkTheme) GemVaultPalette.ObsidianCanvas else Color.White
                assertContrast(
                    description = "[$mode/${preset.id}] onPrimary on primaryAccent",
                    foreground = onAccent,
                    background = colors.primaryAccent,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] onSecondary on primaryAccentBright",
                    foreground = onAccent,
                    background = colors.primaryAccentBright,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] canvas on primaryAccent button",
                    foreground = colors.canvas,
                    background = colors.primaryAccent,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] segmentedSelectedText on segmentedSelectedFill",
                    foreground = colors.segmentedSelectedText,
                    background = colors.segmentedSelectedFill,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] primaryCtaText on primaryCtaFill",
                    foreground = colors.primaryCtaText,
                    background = colors.primaryCtaFill,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] actionCircleIcon on actionCircleFill",
                    foreground = colors.actionCircleIcon,
                    background = colors.actionCircleFill,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
                assertContrast(
                    description = "[$mode/${preset.id}] ultraFocusOnCard on ultraFocusCard",
                    foreground = colors.ultraFocusOnCard,
                    background = colors.ultraFocusCard,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
            }
        }
    }

    @Test
    fun statusTokensAndErrorPairingsMeetWcagAaAcrossAllThemes() {
        for (darkTheme in listOf(true, false)) {
            val mode = if (darkTheme) "dark" else "light"
            for (preset in GemVaultAccentPreset.entries) {
                val colors = buildExtendedColors(darkTheme = darkTheme, preset = preset)
                val surfaces = listOf(
                    "canvas" to colors.canvas,
                    "cardSurface" to colors.cardSurface,
                    "elevatedSheet" to colors.elevatedSheet,
                    "bottomNavSurface" to colors.bottomNavSurface,
                    "radialGlowTop" to colors.radialGlowTop
                )
                val statusTokens = listOf(
                    "distractingOrange" to colors.distractingOrange,
                    "productiveGreen" to colors.productiveGreen,
                    "neutralSlate" to colors.neutralSlate,
                    "strictCrimson" to colors.strictCrimson,
                    "warningAmber" to colors.warningAmber,
                    "freezeAccent" to colors.freezeAccent
                )
                for ((statusName, fg) in statusTokens) {
                    for ((surfaceName, bg) in surfaces) {
                        assertContrast(
                            description = "[$mode/${preset.id}] $statusName on $surfaceName",
                            foreground = fg,
                            background = bg,
                            minimum = WCAG_AA_NORMAL_TEXT
                        )
                    }
                }

                val onError = if (darkTheme) GemVaultPalette.ObsidianCanvas else Color.White
                assertContrast(
                    description = "[$mode/${preset.id}] onError on error (strictCrimson)",
                    foreground = onError,
                    background = colors.strictCrimson,
                    minimum = WCAG_AA_NORMAL_TEXT
                )
            }
        }
    }

    @Test
    fun nonTextControlBoundariesMeetWcagAaAcrossAllThemes() {
        for (darkTheme in listOf(true, false)) {
            val mode = if (darkTheme) "dark" else "light"
            for (preset in GemVaultAccentPreset.entries) {
                val colors = buildExtendedColors(darkTheme = darkTheme, preset = preset)
                val surfaces = listOf(
                    "canvas" to colors.canvas,
                    "cardSurface" to colors.cardSurface,
                    "elevatedSheet" to colors.elevatedSheet
                )
                val nonTextTokens = listOf(
                    "controlBorder" to colors.controlBorder,
                    "dragHandle" to colors.dragHandle,
                    "ringTrack" to colors.ringTrack
                )
                for ((tokenName, fg) in nonTextTokens) {
                    for ((surfaceName, bg) in surfaces) {
                        assertContrast(
                            description = "[$mode/${preset.id}] $tokenName on $surfaceName",
                            foreground = fg,
                            background = bg,
                            minimum = WCAG_AA_NON_TEXT
                        )
                    }
                }
            }
        }
    }
}
