package com.music.bitchord.desktop

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopMacMediaTest {

    private val actions = mutableListOf<String>()

    private fun install() {
        DesktopMacMedia.start(
            DesktopMacMedia.Controller(
                onPlay = { actions += "play" },
                onPause = { actions += "pause" },
                onTogglePlayPause = { actions += "toggle" },
                onNext = { actions += "next" },
                onPrevious = { actions += "previous" },
                onStop = { actions += "stop" },
                onSeek = { actions += "seek:$it" },
            ),
        )
    }

    @AfterTest
    fun tearDown() = DesktopMacMedia.stop()

    @Test
    fun everyCommandReachesItsOwnControl() {
        install()
        (0..5).forEach(DesktopMacMedia::onButton)
        DesktopMacMedia.onSeek(12_345L)
        assertEquals(listOf("play", "pause", "toggle", "next", "previous", "stop", "seek:12345"), actions)
    }

    @Test
    fun unknownButtonIsIgnoredAndNegativeSeekIsClamped() {
        install()
        DesktopMacMedia.onButton(99)
        DesktopMacMedia.onButton(-1)
        DesktopMacMedia.onSeek(-50L)
        assertEquals(listOf("seek:0"), actions)
    }

    @Test
    fun publishingWithoutPlaybackDoesNotCrash() {
        install()
        DesktopMacMedia.publish(DesktopPlaybackState())
        if (DesktopPlatform.isMac) assertTrue(DesktopMacMedia.isActive, "The macOS media bridge should load from the jar")
    }

    @Test
    fun macOSAppearanceAndAccentBridgeQueriesReturnPlausibleValues() {
        if (!DesktopPlatform.isMac) return
        val rawAppearance = assertNotNull(DesktopMacMedia.macAppearanceSnapshot())
        assertEquals(3, rawAppearance.size)
        val appearance = parseMacAppearanceSnapshot(rawAppearance)
        assertTrue(appearance.glassTintAmount in 0f..1f)
        val accents = assertNotNull(DesktopMacMedia.systemAccentColors())
        val light = assertNotNull(accents.light)
        val dark = assertNotNull(accents.dark)
        assertTrue(light.alpha > 0.99f && dark.alpha > 0.99f)
        DesktopMacAppearance.refresh(force = true)
        assertEquals(appearance, DesktopMacAppearance.snapshot)
    }
}
