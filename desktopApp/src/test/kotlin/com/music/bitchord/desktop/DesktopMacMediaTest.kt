package com.music.bitchord.desktop

import bitchord.desktopapp.generated.resources.Res
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun nativeSetIconUsesIconServicesRenderedBundleIconAndRefreshesDockTile() {
        val source = listOf(
            File("../native/macos-media/BitChordMedia.m"),
            File("native/macos-media/BitChordMedia.m"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("BitChordMedia.m was not found from ${File(".").absolutePath}")
        val marker = "Java_com_music_bitchord_desktop_DesktopMacMedia_nativeSetIcon"
        val start = source.indexOf(marker)
        assertTrue(start >= 0, "nativeSetIcon must exist in BitChordMedia.m")
        val nextExport = source.indexOf("JNIEXPORT", start + marker.length)
        val body = source.substring(start, if (nextExport > start) nextExport else source.length)

        val useBundleBranch = body.substringAfter("if (useBundleIcon == JNI_TRUE)", "")
        assertTrue(useBundleBranch.isNotEmpty(), "nativeSetIcon must branch on useBundleIcon")
        assertTrue(
            useBundleBranch.contains("NSWorkspace sharedWorkspace") &&
                useBundleBranch.contains("iconForFile:bundlePath"),
            "useBundleIcon must load the IconServices-rendered bundle icon via NSWorkspace iconForFile:",
        )
        assertTrue(
            useBundleBranch.contains("NSBundle.mainBundle.bundlePath"),
            "useBundleIcon must resolve the running app bundle path",
        )
        assertTrue(
            useBundleBranch.contains("image.size = NSMakeSize"),
            "workspace icon must be sized up so AppKit snapshots applicationIconImage at high resolution",
        )
        val iconForFile = useBundleBranch.indexOf("iconForFile:")
        val rawIcns = useBundleBranch.indexOf("initWithContentsOfFile:")
        assertTrue(
            rawIcns == -1 || rawIcns > iconForFile,
            "raw ICNS may only be a fallback after iconForFile:, not the primary bundle icon",
        )
        assertFalse(
            Regex("""applicationIconImage\s*=\s*\[\[NSImage alloc\]\s*initWithContentsOfFile:""")
                .containsMatchIn(body),
            "applicationIconImage must not be assigned the raw ICNS directly",
        )
        assertTrue(
            body.contains("applicationIconImage = image"),
            "nativeSetIcon must assign the resolved image to applicationIconImage",
        )
        val dockDisplay = body.indexOf("dockTile display")
        assertTrue(dockDisplay >= 0, "nativeSetIcon must call dockTile display to refresh the running tile")
        assertTrue(
            dockDisplay > body.indexOf("applicationIconImage = image"),
            "dockTile display must run after assigning applicationIconImage",
        )
        assertTrue(
            body.contains("initWithData:data"),
            "useBundleIcon=false must keep the raw PNG fallback",
        )
        assertTrue(
            dockDisplay > body.indexOf("initWithData:data"),
            "dockTile display must also run for the raw PNG fallback path",
        )
    }

    @Test
    fun nativeTrafficLightAnchoringNeverRunsInNativeFullscreen() {
        val source = listOf(
            File("../native/macos-media/BitChordMedia.m"),
            File("native/macos-media/BitChordMedia.m"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("BitChordMedia.m was not found from ${File(".").absolutePath}")
        for (marker in listOf(
            "Java_com_music_bitchord_desktop_DesktopMacMedia_nativeTitleBarMetrics",
            "Java_com_music_bitchord_desktop_DesktopMacMedia_nativeAnchorTrafficLights",
        )) {
            val start = source.indexOf(marker)
            assertTrue(start >= 0, "$marker must exist in BitChordMedia.m")
            val nextExport = source.indexOf("JNIEXPORT", start + marker.length)
            val body = source.substring(start, if (nextExport > start) nextExport else source.length)
            assertTrue(
                body.contains("NSWindowStyleMaskFullScreen") &&
                    body.contains("NSApplicationPresentationFullScreen"),
                "$marker must skip Windows in native fullscreen so the title bar cannot stick",
            )
        }
    }

    @Test
    fun nativeFullscreenChromeHidesTrafficLightsAndKeepsTitlebarTransparent() {
        val source = listOf(
            File("../native/macos-media/BitChordMedia.m"),
            File("native/macos-media/BitChordMedia.m"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("BitChordMedia.m was not found from ${File(".").absolutePath}")
        val marker = "Java_com_music_bitchord_desktop_DesktopMacMedia_nativeSyncFullscreenChrome"
        val start = source.indexOf(marker)
        assertTrue(start >= 0, "$marker must exist in BitChordMedia.m")
        val nextExport = source.indexOf("JNIEXPORT", start + marker.length)
        val body = source.substring(start, if (nextExport > start) nextExport else source.length)
        assertTrue(body.contains("BChApplyFullscreenChrome"), "nativeSyncFullscreenChrome must apply the fullscreen chrome")
        assertTrue(source.contains("setTitlebarAppearsTransparent:YES"), "fullscreen must keep titlebar transparent")
        assertTrue(source.contains("setTitleVisibility:NSWindowTitleHidden"), "fullscreen must keep title invisible")
        assertTrue(source.contains("button.hidden = fullscreen"), "fullscreen must hide traffic lights and restore them on exit")
        assertTrue(source.contains("NSWindowStyleMaskFullScreen"), "fullscreen state must come from AppKit")
        assertTrue(source.contains("NSToolbarFullScreenWindow"), "fullscreen must also hide AppKit's separate fullscreen toolbar window")
        assertTrue(source.contains("orderOut:nil"), "the fullscreen toolbar window must be ordered out so its white strip cannot remain")
        assertTrue(source.contains("NSApplicationPresentationAutoHideMenuBar"), "fullscreen must hide the menu bar")
        assertTrue(source.contains("NSApplicationPresentationAutoHideDock"), "fullscreen must hide the dock")
        assertTrue(source.contains("setFrame:screen.frame display:YES"), "fullscreen must cover the full display frame, not the visible frame")
        assertTrue(source.contains("NSWindowCollectionBehaviorFullScreenPrimary"), "the window must advertise native fullscreen support")
    }

    @Test
    fun settingApplicationIconWithBundleIconDoesNotCrash() = runBlocking {
        if (!DesktopPlatform.isMac) return@runBlocking
        install()
        assertTrue(DesktopMacMedia.isActive, "The macOS media bridge should load from the jar")
        val png = Res.readBytes(DesktopAppIcon.DARK.pngPath)
        DesktopMacMedia.setApplicationIcon(png, useBundleIcon = true)
        DesktopMacMedia.setApplicationIcon(png, useBundleIcon = false)
        Thread.sleep(250)
    }
}
