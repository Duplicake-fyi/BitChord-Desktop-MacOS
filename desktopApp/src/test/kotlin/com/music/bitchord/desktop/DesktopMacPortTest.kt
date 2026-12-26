package com.music.bitchord.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopMacPortTest {

    @Test
    fun macInstallationsUseTheDmgUpdateFormat() {
        assertEquals(UpdateFormat.MACOS_DMG, UpdateInstallation.classify("Mac OS X", "aarch64", null, false, true, "").format)
        assertEquals(UpdateFormat.MACOS_DMG, UpdateInstallation.classify("Darwin", "arm64", null, false, true, "").format)
        assertEquals(UpdateFormat.UNKNOWN, UpdateInstallation.classify("Mac OS X", "x86_64", null, false, true, "").format)
        assertEquals("-macos-arm64.dmg", UpdateFormat.MACOS_DMG.suffix)
    }

    @Test
    fun macReleasesComeFromThePortRepositoryAndOnlyMatchTheDmgAsset() {
        val repo = DesktopUpdateChecker.MACOS_REPOSITORY
        fun body(target: String, suffix: String) = """
            [
              {
                "tag_name": "v1.8.1",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/$target/releases/tag/v1.8.1",
                "assets": [
                  {
                    "name": "BitChord-1.8.1$suffix",
                    "state": "uploaded",
                    "size": 100,
                    "browser_download_url": "https://github.com/$target/releases/download/v1.8.1/BitChord-1.8.1$suffix"
                  }
                ]
              }
            ]
        """.trimIndent()

        val installation = UpdateInstallation(UpdateFormat.MACOS_DMG)
        val selected = DesktopUpdateChecker.selectRelease(
            body(repo, "-macos-arm64.dmg"),
            DesktopUpdateChecker.Channel.STABLE,
            installation,
            "1.8.0",
            repo,
        )
        assertNotNull(selected)
        assertEquals("1.8.1", selected.version)
        val asset = assertNotNull(selected.asset)
        assertEquals("BitChord-1.8.1-macos-arm64.dmg", asset.name)
        assertTrue(DesktopUpdateChecker.assetBelongsToRelease(selected.url, asset.url))

        // A DMG from the upstream Windows/Linux repository is not this port's release.
        val foreign = body(DesktopUpdateChecker.REPOSITORY, "-macos-arm64.dmg")
        assertNull(
            DesktopUpdateChecker.selectRelease(
                foreign,
                DesktopUpdateChecker.Channel.STABLE,
                installation,
                "1.8.0",
                repo,
            )?.asset,
        )

        // A release without a mac asset still offers the release page but no download.
        val noAsset = body(repo, "-linux-x86_64.AppImage")
        val partial = DesktopUpdateChecker.selectRelease(
            noAsset,
            DesktopUpdateChecker.Channel.STABLE,
            installation,
            "1.8.0",
            repo,
        )
        assertNotNull(partial)
        assertNull(partial.asset)
    }
}
