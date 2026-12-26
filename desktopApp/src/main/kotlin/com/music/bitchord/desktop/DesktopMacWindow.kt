package com.music.bitchord.desktop

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Layout metrics for a macOS window whose content extends underneath the native traffic lights.
 * The native controls stay real AppKit buttons; the UI only reserves the leading/top space so
 * page headers and sidebar controls never sit underneath them.
 */
internal object DesktopMacCaptionMetrics {
    /** Native macOS title bar height; traffic lights are vertically centred in this band. */
    val TITLE_BAR_HEIGHT: Dp = 28.dp

    /** Leading clearance for the three native traffic lights and the gap beside them. */
    val LEADING_CLEARANCE: Dp = 78.dp

    fun titleBarHeight(uiScalePercent: Int = 100): Dp =
        TITLE_BAR_HEIGHT * (100f / uiScalePercent.coerceAtLeast(1))

    fun leadingInset(uiScalePercent: Int = 100): Dp =
        LEADING_CLEARANCE * (100f / uiScalePercent.coerceAtLeast(1))
}
