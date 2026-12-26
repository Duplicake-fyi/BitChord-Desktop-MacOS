package com.music.bitchord.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Layout metrics for a macOS window whose content extends underneath the native traffic lights.
 * The native controls stay real AppKit buttons; the UI only reserves the leading/top space so
 * page headers and sidebar controls never sit underneath them.
 */
internal object DesktopMacCaptionMetrics {
    private val macOSMajor: Int = System.getProperty("os.version")
        .orEmpty().substringBefore('.').toIntOrNull() ?: 0

    /**
     * Fallback native title-bar band. macOS 26+ (Tahoe and later) uses a taller
     * 32 dp / 80 dp top-leading inset than the 28 dp / 76 dp used through macOS 15.
     * Once the window exists, [updateFromNative] replaces these with the real AppKit
     * traffic-light geometry so the app matches both legacy and Liquid Glass chrome.
     */
    private var measuredTitleBarHeight by mutableStateOf(if (macOSMajor >= 26) 32.dp else 28.dp)
    private var measuredLeadingClearance by mutableStateOf(if (macOSMajor >= 26) 80.dp else 76.dp)

    val TITLE_BAR_HEIGHT: Dp get() = measuredTitleBarHeight

    /** Leading clearance for the three native traffic lights and the gap beside them. */
    val LEADING_CLEARANCE: Dp get() = measuredLeadingClearance

    fun titleBarHeight(uiScalePercent: Int = 100): Dp =
        TITLE_BAR_HEIGHT * (100f / uiScalePercent.coerceAtLeast(1))

    fun leadingInset(uiScalePercent: Int = 100): Dp =
        LEADING_CLEARANCE * (100f / uiScalePercent.coerceAtLeast(1))

    /**
     * Aligns the Compose title-bar band to the real AppKit traffic lights. [bandPx] and
     * [leadingEdgePx] are in AWT logical points reported by [DesktopMacMedia.windowMetrics].
     */
    fun updateFromNative(bandPx: Float, leadingEdgePx: Float) {
        if (!bandPx.isFinite() || !leadingEdgePx.isFinite()) return
        val band = bandPx.coerceIn(24f, 56f).dp
        val leading = (leadingEdgePx + 10f).coerceIn(64f, 120f).dp
        if (band != measuredTitleBarHeight) measuredTitleBarHeight = band
        if (leading != measuredLeadingClearance) measuredLeadingClearance = leading
    }
}
