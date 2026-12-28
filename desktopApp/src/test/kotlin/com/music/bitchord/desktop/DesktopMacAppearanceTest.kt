package com.music.bitchord.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.util.UUID
import java.util.prefs.Preferences
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopMacAppearanceTest {

    @Test
    fun parsesNativeAppearanceSnapshotFlagsAndTintSlider() {
        val parsed = parseMacAppearanceSnapshot(
            intArrayOf(1 or 2 or 4 or 8, 236, -1),
        )
        assertTrue(parsed.reduceTransparency)
        assertTrue(parsed.increaseContrast)
        assertTrue(parsed.reduceMotion)
        assertTrue(parsed.differentiateWithoutColor)
        assertEquals(0.236f, parsed.glassTintAmount, 0.001f)

        val defaultSnapshot = parseMacAppearanceSnapshot(intArrayOf(0, -1, -1))
        assertFalse(defaultSnapshot.reduceTransparency)
        assertEquals(MAC_GLASS_TINT_DEFAULT, defaultSnapshot.glassTintAmount, 0.001f)
        assertEquals(DesktopMacSystemAppearance(), parseMacAppearanceSnapshot(null))
    }

    @Test
    fun clearAndTintedOverridesWinOverNumericTintSlider() {
        assertEquals(0f, resolveMacGlassTintAmount(800, 0))
        assertEquals(1f, resolveMacGlassTintAmount(100, 1))
        assertEquals(0.5f, resolveMacGlassTintAmount(500, -1))
        assertEquals(0.7f, parseMacGlassTintText("0.7"))
        assertEquals(null, parseMacGlassTintText("1.4"))
        assertEquals(null, parseMacGlassTintText("not a number"))
    }

    @Test
    fun glassAdaptationGetsClearerForClearModeAndDenserForTintedMode() {
        val clear = resolveDesktopGlassAdaptation(
            baseOpacity = 0.40f,
            baseSaturation = 1.5f,
            baseContrast = 0.9f,
            isDark = true,
            appearance = DesktopMacSystemAppearance(glassTintAmount = 0f),
        )
        val tinted = resolveDesktopGlassAdaptation(
            baseOpacity = 0.40f,
            baseSaturation = 1.5f,
            baseContrast = 0.9f,
            isDark = true,
            appearance = DesktopMacSystemAppearance(glassTintAmount = 1f),
        )
        assertFalse(clear.opaqueFallback)
        assertTrue(clear.opacity < tinted.opacity)
        assertTrue(clear.saturation > tinted.saturation)
        assertTrue(clear.lensScale > tinted.lensScale)
        assertTrue(clear.highlightScale > tinted.highlightScale)
        assertTrue(clear.opacity < 0.40f, "Clear mode should be glassier than the old opaque-ish tint")
        assertTrue(tinted.opacity >= clear.opacity * 2.5f, "Tinted mode must be visibly denser than Clear")
        val macDefault = resolveDesktopGlassAdaptation(
            baseOpacity = 0.40f,
            baseSaturation = 1.5f,
            baseContrast = 1.0f,
            isDark = true,
            appearance = DesktopMacSystemAppearance(glassTintAmount = MAC_GLASS_TINT_DEFAULT),
        )
        assertTrue(macDefault.opacity < 0.25f, "Default macOS slider must remain clearly translucent")
    }

    @Test
    fun reduceTransparencyFallsBackToOpaqueAndIncreaseContrastStrengthensGlass() {
        val reduced = resolveDesktopGlassAdaptation(
            baseOpacity = 0.40f,
            baseSaturation = 1.5f,
            baseContrast = 0.9f,
            isDark = false,
            appearance = DesktopMacSystemAppearance(reduceTransparency = true),
        )
        assertTrue(reduced.opaqueFallback)
        assertEquals(1f, reduced.opacity)
        assertEquals(0f, reduced.lensScale)

        val highContrast = resolveDesktopGlassAdaptation(
            baseOpacity = 0.40f,
            baseSaturation = 1.5f,
            baseContrast = 0.9f,
            isDark = true,
            appearance = DesktopMacSystemAppearance(increaseContrast = true, glassTintAmount = 0f),
        )
        assertFalse(highContrast.opaqueFallback)
        assertTrue(highContrast.opacity >= 0.68f)
        assertTrue(highContrast.contrast >= 1.08f)
        assertEquals(0f, highContrast.lensScale)
        assertTrue(highContrast.highlightScale >= 1.35f)
    }

    @Test
    fun accentContrastKeepsBrightSystemAccentsLegibleOnSidebarSurfaces() {
        val lightSidebar = Color(0xFFE9ECF2)
        val darkSidebar = Color(0xFF1A1A1D)
        val yellow = Color(0xFFFFD60A)
        val graphite = Color(0xFF98989D)

        for ((accent, background, dark) in listOf(
            Triple(yellow, lightSidebar, false),
            Triple(yellow, darkSidebar, true),
            Triple(graphite, lightSidebar, false),
            Triple(graphite, darkSidebar, true),
        )) {
            val adjusted = resolveDesktopAccentContrast(accent, background, dark)
            assertTrue(
                contrastRatio(adjusted, background) >= 3f,
                "Adjusted $accent on $background should reach 3:1, was ${contrastRatio(adjusted, background)}",
            )
        }

        // An accent that already has enough contrast is left alone.
        assertEquals(Color(0xFF0A84FF), resolveDesktopAccentContrast(Color(0xFF0A84FF), darkSidebar, true))
        assertEquals(0f, resolveDesktopAccentContrast(Color.Transparent, darkSidebar, true).alpha, 0.001f)
    }

    @Test
    fun macDefaultsToSystemAccentUnlessTheListenerChoseOtherwise() {
        val preferences = Preferences.userRoot()
            .node("com.music.bitchord.desktop.test.mac_accent_${UUID.randomUUID()}")
        try {
            val persistence = DesktopPersistence(preferences)
            assertEquals(DesktopPlatform.isMac, DesktopTheme.resolveInitialUseSystemAccent(persistence))
            persistence.saveBoolean("desktop_use_system_accent", false)
            assertFalse(DesktopTheme.resolveInitialUseSystemAccent(persistence))
            persistence.saveBoolean("desktop_use_system_accent", true)
            assertTrue(DesktopTheme.resolveInitialUseSystemAccent(persistence))
        } finally {
            preferences.removeNode()
        }
    }

    @Test
    fun macNamedAccentValuesMatchAppearanceSwatchNumbers() {
        assertNotNull(DesktopSystemTheme.macNamedAccentColor(null))
        assertEquals(Color(0xFF0A84FF), DesktopSystemTheme.macNamedAccentColor("4"))
        assertEquals(Color(0xFFA550A7), DesktopSystemTheme.macNamedAccentColor("5"))
        assertEquals(Color(0xFF98989D), DesktopSystemTheme.macNamedAccentColor("-1"))
        assertEquals(null, DesktopSystemTheme.macNamedAccentColor("99"))
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val first = a.luminance() + 0.05f
        val second = b.luminance() + 0.05f
        return max(first, second) / min(first, second)
    }
}
