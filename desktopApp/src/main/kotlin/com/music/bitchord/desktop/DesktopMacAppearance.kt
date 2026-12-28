package com.music.bitchord.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.music.bitchord.ui.graphics.ColorUtils
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

internal const val MAC_GLASS_TINT_DEFAULT = 0.3f

/** macOS appearance options that should shape BitChord's icons, glass and contrast. */
internal data class DesktopMacSystemAppearance(
    val reduceTransparency: Boolean = false,
    val increaseContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val differentiateWithoutColor: Boolean = false,
    /** macOS Appearance → Liquid Glass slider: 0 clear, 0.5 default, 1 heavily tinted. */
    val glassTintAmount: Float = MAC_GLASS_TINT_DEFAULT,
)

/**
 * Translates the native `[flags, glassTintMilli, glassTintOverride]` array into a typed
 * snapshot. Kept pure so the mapping can be unit-tested without AppKit.
 */
internal fun parseMacAppearanceSnapshot(values: IntArray?): DesktopMacSystemAppearance {
    if (values == null || values.size < 3) return DesktopMacSystemAppearance()
    val flags = values[0]
    return DesktopMacSystemAppearance(
        reduceTransparency = flags and 1 != 0,
        increaseContrast = flags and 2 != 0,
        reduceMotion = flags and 4 != 0,
        differentiateWithoutColor = flags and 8 != 0,
        glassTintAmount = resolveMacGlassTintAmount(values[1], values[2]),
    )
}

/** macOS 26's Clear/Tinted choice wins over macOS 27's numeric tint slider. */
internal fun resolveMacGlassTintAmount(rawMilli: Int, overrideCode: Int): Float = when {
    overrideCode == 0 -> 0f
    overrideCode == 1 -> 1f
    rawMilli >= 0 -> (rawMilli / 1000f).coerceIn(0f, 1f)
    else -> MAC_GLASS_TINT_DEFAULT
}

internal fun parseMacGlassTintText(raw: String?): Float? {
    val value = raw?.trim()?.toFloatOrNull() ?: return null
    return value.takeIf { it in 0f..1f }
}

/**
 * Live macOS system appearance consumed by Compose. Refreshed from Main off the UI thread
 * at startup, when the app becomes visible again and on the existing appearance poll.
 */
internal object DesktopMacAppearance {

    var snapshot: DesktopMacSystemAppearance by mutableStateOf(DesktopMacSystemAppearance())
        private set

    private var lastRefreshValues: List<Int>? = null

    /**
     * Reads the native/process state without touching Compose state, so callers can run it on
     * an IO dispatcher. Returns null when nothing changed since the last probe.
     */
    @Synchronized
    internal fun probe(force: Boolean = false): DesktopMacSystemAppearance? {
        if (!DesktopPlatform.isMac) {
            lastRefreshValues = null
            return DesktopMacSystemAppearance().takeIf { it != snapshot }
        }
        val native = DesktopMacMedia.macAppearanceSnapshot()
        return if (native != null && native.size >= 3) {
            val values = native.toList()
            if (!force && values == lastRefreshValues) return null
            lastRefreshValues = values
            parseMacAppearanceSnapshot(native)
        } else {
            val tint = readDefaultsGlassTint() ?: MAC_GLASS_TINT_DEFAULT
            val fallback = DesktopMacSystemAppearance(glassTintAmount = tint)
            if (!force && fallback == snapshot) null else fallback
        }
    }

    /** Applies a probe result; expected to run on the UI thread. */
    internal fun applySnapshot(updated: DesktopMacSystemAppearance) {
        if (snapshot != updated) snapshot = updated
    }

    /** Synchronous refresh for startup, before the window exists. */
    fun refresh(force: Boolean = false) {
        probe(force)?.let(::applySnapshot)
    }

    /** Probes the native appearance off the UI thread, then updates state on the caller. */
    suspend fun refreshFromWorker(force: Boolean = false) {
        val updated = withContext(Dispatchers.IO) { probe(force) } ?: return
        applySnapshot(updated)
    }

    private fun readDefaultsGlassTint(): Float? = runCatching {
        val process = ProcessBuilder("defaults", "read", "-g", "NSGlassTintAmount")
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(1200, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return@runCatching null
        }
        if (process.exitValue() != 0) return@runCatching null
        parseMacGlassTintText(process.inputStream.bufferedReader().use { it.readText() })
    }.getOrNull()
}

/** How a Liquid Glass surface should respond to the current macOS glass settings. */
internal data class DesktopGlassAdaptation(
    val opaqueFallback: Boolean,
    val opacity: Float,
    val saturation: Float,
    val contrast: Float,
    val lensScale: Float,
    val highlightScale: Float,
)

/**
 * Resolves the effective glass parameters. macOS's Liquid Glass slider ranges from clear
 * (less tint, more vibrancy/refraction) to heavily tinted (denser surface). Increase
 * Contrast thickens the surface and removes refraction; Reduce Transparency opts out of
 * glass entirely so the solid material matches the accessibility setting.
 */
internal fun resolveDesktopGlassAdaptation(
    baseOpacity: Float,
    baseSaturation: Float,
    baseContrast: Float,
    isDark: Boolean,
    appearance: DesktopMacSystemAppearance = DesktopMacAppearance.snapshot,
): DesktopGlassAdaptation {
    if (appearance.reduceTransparency) {
        return DesktopGlassAdaptation(
            opaqueFallback = true,
            opacity = 1f,
            saturation = 1f,
            contrast = 1f,
            lensScale = 0f,
            highlightScale = 0f,
        )
    }
    val tint = appearance.glassTintAmount.coerceIn(0f, 1f)
    val clearness = 1f - tint
    // Clear/Tinted changes the material noticeably while keeping dark chrome legible over
    // bright album artwork (at the default macOS slider the opacity is lowered ~17%).
    val tintScale = 0.72f + 0.42f * tint
    var opacity = (baseOpacity * tintScale).coerceIn(0.06f, 0.90f)
    var saturation = (baseSaturation + 0.16f * clearness).coerceAtMost(2.2f)
    var contrast = (baseContrast + 0.04f * clearness).coerceIn(0.5f, 1.5f)
    var lensScale = 0.96f + 0.16f * clearness
    var highlightScale = 1.0f + 0.35f * clearness
    if (appearance.increaseContrast) {
        opacity = max(opacity, if (isDark) 0.70f else 0.82f)
        saturation = min(saturation, baseSaturation)
        contrast = max(contrast, 1.08f)
        lensScale = 0f
        highlightScale = max(highlightScale, 1.35f)
    }
    return DesktopGlassAdaptation(
        opaqueFallback = false,
        opacity = opacity,
        saturation = saturation,
        contrast = contrast,
        lensScale = lensScale,
        highlightScale = highlightScale,
    )
}

/**
 * Ensures accent-coloured icons stay legible on their actual background. macOS accent
 * colours include bright yellow and graphite; adjusting HSL lightness preserves the hue
 * while meeting the contrast target instead of letting sidebar icons wash out.
 */
internal fun resolveDesktopAccentContrast(
    accent: Color,
    background: Color,
    isDarkTheme: Boolean,
    minimumRatio: Float = 3f,
): Color {
    if (accent.alpha <= 0.05f) return accent
    val opaqueAccent = accent.copy(alpha = 1f)
    if (contrastRatio(opaqueAccent, background) >= minimumRatio) return opaqueAccent
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(opaqueAccent.toArgb(), it) }
    var candidate = opaqueAccent
    val steps = 16
    for (step in 1..steps) {
        val t = step / steps.toFloat()
        val adjusted = hsl.copyOf()
        adjusted[2] = if (isDarkTheme) {
            hsl[2] + (0.94f - hsl[2]) * t
        } else {
            hsl[2] + (0.10f - hsl[2]) * t
        }
        adjusted[2] = adjusted[2].coerceIn(0f, 1f)
        candidate = Color(ColorUtils.HSLToColor(adjusted)).copy(alpha = 1f)
        if (contrastRatio(candidate, background) >= minimumRatio) return candidate
    }
    return candidate
}

private fun contrastRatio(a: Color, b: Color): Float {
    val first = a.luminance() + 0.05f
    val second = b.luminance() + 0.05f
    return max(first, second) / min(first, second)
}
