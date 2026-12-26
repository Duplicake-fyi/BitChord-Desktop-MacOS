package com.music.bitchord.desktop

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
     * Native title-bar band. macOS 26+ (Tahoe and later) uses a taller 32 dp / 80 dp
     * top-leading inset than the 28 dp / 76 dp used through macOS 15.
     */
    val TITLE_BAR_HEIGHT: Dp = if (macOSMajor >= 26) 32.dp else 28.dp

    /** Leading clearance for the three native traffic lights and the gap beside them. */
    val LEADING_CLEARANCE: Dp = if (macOSMajor >= 26) 80.dp else 76.dp

    fun titleBarHeight(uiScalePercent: Int = 100): Dp =
        TITLE_BAR_HEIGHT * (100f / uiScalePercent.coerceAtLeast(1))

    fun leadingInset(uiScalePercent: Int = 100): Dp =
        LEADING_CLEARANCE * (100f / uiScalePercent.coerceAtLeast(1))
}
