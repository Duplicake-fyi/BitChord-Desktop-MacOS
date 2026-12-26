package com.music.bitchord.desktop

import java.nio.file.Files
import java.security.MessageDigest
import java.sql.DriverManager
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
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

    @Test
    fun decryptsMacChromiumAesCbcCookies() {
        val password = "test-keychain-password"
        val host = ".youtube.com"
        val value = "youtube-session-value"
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(password.toCharArray(), "saltysalt".toByteArray(), 1003, 128))
            .encoded
        val hostDigest = MessageDigest.getInstance("SHA-256").digest(host.toByteArray())
        val encrypted = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16) { ' '.code.toByte() }))
            doFinal(hostDigest + value.toByteArray())
        }
        val sealed = "v10".toByteArray() + encrypted
        assertEquals(value, DesktopBrowserCookies.decryptMac(sealed, host, password.toByteArray()))
        assertNull(DesktopBrowserCookies.decryptMac(sealed, host, null))
    }

    @Test
    fun readsFirefoxCookiesForRequestedHost() {
        val dir = Files.createTempDirectory("bitchord-firefox-test")
        try {
            val db = dir.resolve("cookies.sqlite")
            DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("CREATE TABLE moz_cookies (host TEXT, name TEXT, value TEXT)")
                    statement.execute("INSERT INTO moz_cookies VALUES ('.youtube.com', 'SID', 'sid-value')")
                    statement.execute("INSERT INTO moz_cookies VALUES ('.youtube.com', '__Secure-3PAPISID', 'secret')")
                    statement.execute("INSERT INTO moz_cookies VALUES ('.spotify.com', 'sp_dc', 'spotify-cookie')")
                }
            }
            val profile = DesktopBrowserCookies.Profile("Zen", "test", DesktopBrowserCookies.Family.FIREFOX, db)
            val youtube = DesktopBrowserCookies.read(profile)
            assertTrue(youtube is DesktopBrowserCookies.Result.Session)
            assertTrue(youtube.cookie.contains("__Secure-3PAPISID=secret"))
            val spotify = DesktopBrowserCookies.readFor(profile, "%spotify.com")
            assertTrue(spotify is DesktopBrowserCookies.Result.Session)
            assertEquals("sp_dc=spotify-cookie", spotify.cookie)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun browserDiscoveryIsSafeOnEveryPlatform() {
        DesktopBrowserSignIn.installed()
    }
}
