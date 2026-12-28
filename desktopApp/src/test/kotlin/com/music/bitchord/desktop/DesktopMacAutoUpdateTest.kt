package com.music.bitchord.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopMacAutoUpdateTest {

    private fun appBundle(
        root: Path,
        identifier: String,
        version: String,
        marker: String,
        markerContent: String,
        publicVersion: String = if (version.count { it == '.' } >= 3) version.substringBeforeLast('.') else version,
    ): Path {
        val app = Files.createDirectories(root.resolve("BitChord.app"))
        val macos = Files.createDirectories(app.resolve("Contents/MacOS"))
        val appConfig = Files.createDirectories(app.resolve("Contents/app")).resolve("BitChord.cfg")
        Files.writeString(appConfig, "java-options=-Dbitchord.version=$publicVersion\n")
        Files.writeString(app.resolve("Contents/Info.plist"), """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0"><dict>
            <key>CFBundleIdentifier</key><string>$identifier</string>
            <key>CFBundleExecutable</key><string>BitChord</string>
            <key>CFBundleShortVersionString</key><string>$version</string>
            </dict></plist>
        """.trimIndent())
        val launcher = Files.writeString(macos.resolve("BitChord"), "#!/bin/sh\nexit 0\n")
        launcher.toFile().setExecutable(true)
        Files.writeString(app.resolve(marker), markerContent)
        return app
    }

    private fun createDmg(sourceRoot: Path, target: Path) {
        Files.createDirectories(target.parent)
        val process = ProcessBuilder(
            "/usr/bin/hdiutil", "create", "-volname", "BitChordTest",
            "-srcfolder", sourceRoot.toString(), "-ov", "-format", "UDZO", target.toString(),
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "hdiutil create timed out")
        assertEquals(0, process.exitValue(), "hdiutil create failed")
    }

    private fun unregisterBundle(app: Path) {
        runCatching {
            val process = ProcessBuilder(
                "/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister",
                "-u", app.toString(),
            ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            process.waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun waitForFile(path: Path, timeoutSeconds: Long = 10): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (!Files.exists(path) && System.nanoTime() < deadline) Thread.sleep(20)
        return Files.exists(path)
    }

    private fun waitForProcessExit(pid: Long, timeoutSeconds: Long = 5) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false) && System.nanoTime() < deadline) Thread.sleep(20)
    }

    private fun readinessPid(ready: Path): Long? =
        Regex("""(?m)^pid=(\d+)$""").find(Files.readString(ready))?.groupValues?.get(1)?.toLong()

    @Test fun detectsOnlyAnEnclosingCompleteMacAppBundle() {
        val root = Files.createTempDirectory("mac-bundle-detect")
        try {
            val app = appBundle(root, "com.music.bitchord.desktop", "1.11.2.1", "marker", "old")
            val launcher = app.resolve("Contents/MacOS/BitChord")
            assertEquals(app.toAbsolutePath().normalize(), UpdateInstallation.macBundleDirectory(launcher))
            assertEquals(app.toAbsolutePath().normalize(), UpdateInstallation.macBundleDirectory(app))
            assertNull(UpdateInstallation.macBundleDirectory(root.resolve("outside")))
            val link = root.resolve("Link.app")
            Files.createSymbolicLink(link, app)
            assertNull(UpdateInstallation.macBundleDirectory(link.resolve("Contents/MacOS/BitChord")))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun stagedDmgInstallsAutomaticallyWithVerifiedRollbackCopyAndReadiness() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-auto-success")
        try {
            val apps = Files.createDirectories(root.resolve("apps"))
            val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
            val sourceRoot = Files.createDirectories(root.resolve("source"))
            appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.1032", "new.txt", "new", publicVersion = "1.11.3")
            val operation = Files.createDirectory(root.resolve("operation"))
            val dmg = operation.resolve("payload/verified.dmg")
            createDmg(sourceRoot, dmg)
            val hash = DesktopUpdateDownloader.sha256(dmg)
            val token = "a".repeat(32)
            Files.writeString(operation.resolve("request.token"), token)
            val helper = operation.resolve("update.sh")
            javaClass.getResourceAsStream("/updater/macos-update.sh")!!.use { Files.copy(it, helper) }
            val backup = current.resolveSibling(current.fileName.toString() + ".previous-$token")
            val process = ProcessBuilder(
                "/bin/sh", helper.toString(), "99999999", current.toString(), dmg.toString(), backup.toString(),
                operation.resolve("window-ready").toString(), token, "1.11.3", operation.toString(), hash,
                "5", "2", "0.05", "1",
            ).redirectErrorStream(true).redirectOutput(operation.resolve("runner.log").toFile()).start()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "macOS helper timed out")
            assertEquals(0, process.exitValue(), Files.readString(operation.resolve("runner.log")))
            assertEquals("new", Files.readString(current.resolve("new.txt")))
            assertFalse(Files.exists(current.resolve("old.txt")))
            assertEquals("old", Files.readString(backup.resolve("old.txt")))
            assertFalse(Files.exists(apps.resolve(".BitChord.update-staging-$token.app")))
            assertEquals("success-installed; launch skipped", Files.readString(operation.resolve("completed")).trim())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun helperRelaunchesUpdatedBundleThroughLaunchServicesConfirmsReadinessAndRemovesBackup() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-auto-relaunch")
        val apps = Files.createDirectories(root.resolve("apps"))
        val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
        try {
            val sourceRoot = Files.createDirectories(root.resolve("source"))
            val staged = appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.3.9", "new.txt", "new")
            Files.writeString(staged.resolve("Contents/MacOS/BitChord"), """
                #!/bin/sh
                printf 'token=%s\npid=%s\nversion=%s\nlauncher_path=%s\nstate=gui-ready\n' \
                    "${'$'}BITCHORD_UPDATE_TOKEN" "${'$'}${'$'}" "${'$'}BITCHORD_UPDATE_EXPECTED_VERSION" "${'$'}BITCHORD_UPDATE_EXPECTED_LAUNCHER" \
                    > "${'$'}BITCHORD_UPDATE_READY_FILE"
                sleep 1
            """.trimIndent())
            staged.resolve("Contents/MacOS/BitChord").toFile().setExecutable(true)
            val operation = Files.createDirectory(root.resolve("operation"))
            val dmg = operation.resolve("payload/verified.dmg")
            createDmg(sourceRoot, dmg)
            val token = "d".repeat(32)
            Files.writeString(operation.resolve("request.token"), token)
            val helper = operation.resolve("update.sh")
            javaClass.getResourceAsStream("/updater/macos-update.sh")!!.use { Files.copy(it, helper) }
            val backup = current.resolveSibling(current.fileName.toString() + ".previous-$token")
            val ready = operation.resolve("window-ready")
            val process = ProcessBuilder(
                "/bin/sh", helper.toString(), "99999999", current.toString(), dmg.toString(), backup.toString(),
                ready.toString(), token, "1.11.3", operation.toString(),
                DesktopUpdateDownloader.sha256(dmg), "5", "60", "0.05", "0",
            ).redirectErrorStream(true).redirectOutput(operation.resolve("runner.log").toFile()).start()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "macOS helper timed out")
            assertEquals(0, process.exitValue(), Files.readString(operation.resolve("runner.log")))
            assertEquals("new", Files.readString(current.resolve("new.txt")))
            assertFalse(Files.exists(backup), "Confirmed relaunch must remove the rollback backup")
            assertTrue(Files.readString(operation.resolve("completed")).contains("success-gui-confirmed"))
            val log = Files.readString(operation.resolve("install.log"))
            assertTrue(log.contains("relaunch-requested pid="))
            assertTrue(log.contains("launching-updated-app"))
            if (Files.exists(ready)) readinessPid(ready)?.let { waitForProcessExit(it) }
        } finally {
            unregisterBundle(current)
            root.toFile().deleteRecursively()
        }
    }

    @Test fun helperRestoresAndRelaunchesPreviousBundleWhenUpdatedAppExitsBeforeReadiness() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-auto-rollback")
        val apps = Files.createDirectories(root.resolve("apps"))
        val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
        try {
            Files.writeString(current.resolve("Contents/MacOS/BitChord"), """
                #!/bin/sh
                dir=${'$'}{0%/*}
                printf 'old-relaunched\n' > "${'$'}dir/old-relaunch.txt"
                exit 0
            """.trimIndent())
            current.resolve("Contents/MacOS/BitChord").toFile().setExecutable(true)
            val sourceRoot = Files.createDirectories(root.resolve("source"))
            val staged = appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.3.9", "new.txt", "new")
            Files.writeString(staged.resolve("Contents/MacOS/BitChord"), "#!/bin/sh\nexit 0\n")
            staged.resolve("Contents/MacOS/BitChord").toFile().setExecutable(true)
            val operation = Files.createDirectory(root.resolve("operation"))
            val dmg = operation.resolve("payload/verified.dmg")
            createDmg(sourceRoot, dmg)
            val token = "f".repeat(32)
            Files.writeString(operation.resolve("request.token"), token)
            val helper = operation.resolve("update.sh")
            javaClass.getResourceAsStream("/updater/macos-update.sh")!!.use { Files.copy(it, helper) }
            val backup = current.resolveSibling(current.fileName.toString() + ".previous-$token")
            val process = ProcessBuilder(
                "/bin/sh", helper.toString(), "99999999", current.toString(), dmg.toString(), backup.toString(),
                operation.resolve("window-ready").toString(), token, "1.11.3", operation.toString(),
                DesktopUpdateDownloader.sha256(dmg), "5", "60", "0.05", "0",
            ).redirectErrorStream(true).redirectOutput(operation.resolve("runner.log").toFile()).start()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "macOS helper timed out")
            assertEquals(1, process.exitValue(), Files.readString(operation.resolve("runner.log")))
            assertEquals("old", Files.readString(current.resolve("old.txt")))
            assertFalse(Files.exists(current.resolve("new.txt")))
            assertFalse(Files.exists(backup), "Restored backup must no longer exist at the backup path")
            assertFalse(Files.exists(operation.resolve("failed.app")))
            val marker = current.resolve("Contents/MacOS/old-relaunch.txt")
            assertTrue(waitForFile(marker), "Previous bundle must be relaunched via Launch Services")
            assertEquals("old-relaunched", Files.readString(marker).trim())
            assertTrue(Files.readString(operation.resolve("completed")).contains("relaunch-exited; previous bundle restored"))
            val log = Files.readString(operation.resolve("install.log"))
            assertTrue(log.contains("relaunch-requested pid="))
            assertTrue(log.contains("previous-version-relaunch-requested pid="))
        } finally {
            unregisterBundle(current)
            root.toFile().deleteRecursively()
        }
    }

    @Test fun helperPassesReadinessEnvironmentExactlyToRelaunchedApp() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac auto env ")
        val apps = Files.createDirectories(root.resolve("apps with spaces"))
        val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
        try {
            val sourceRoot = Files.createDirectories(root.resolve("source with spaces"))
            val staged = appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.3.9", "new.txt", "new")
            Files.writeString(staged.resolve("Contents/MacOS/BitChord"), """
                #!/bin/sh
                dir=${'$'}{0%/*}
                {
                    printf 'READY_FILE=%s\n' "${'$'}BITCHORD_UPDATE_READY_FILE"
                    printf 'TOKEN=%s\n' "${'$'}BITCHORD_UPDATE_TOKEN"
                    printf 'EXPECTED_VERSION=%s\n' "${'$'}BITCHORD_UPDATE_EXPECTED_VERSION"
                    printf 'EXPECTED_LAUNCHER=%s\n' "${'$'}BITCHORD_UPDATE_EXPECTED_LAUNCHER"
                } > "${'$'}dir/env.txt"
                env | grep '^BITCHORD_UPDATE_' | cut -d= -f1 | sort > "${'$'}dir/env-names.txt"
                printf 'token=%s\npid=%s\nversion=%s\nlauncher_path=%s\nstate=gui-ready\n' \
                    "${'$'}BITCHORD_UPDATE_TOKEN" "${'$'}${'$'}" "${'$'}BITCHORD_UPDATE_EXPECTED_VERSION" "${'$'}BITCHORD_UPDATE_EXPECTED_LAUNCHER" \
                    > "${'$'}BITCHORD_UPDATE_READY_FILE"
                sleep 1
            """.trimIndent())
            staged.resolve("Contents/MacOS/BitChord").toFile().setExecutable(true)
            val operation = Files.createDirectory(root.resolve("operation with spaces"))
            val dmg = operation.resolve("payload/verified.dmg")
            createDmg(sourceRoot, dmg)
            val token = "e".repeat(32)
            Files.writeString(operation.resolve("request.token"), token)
            val helper = operation.resolve("update.sh")
            javaClass.getResourceAsStream("/updater/macos-update.sh")!!.use { Files.copy(it, helper) }
            val backup = current.resolveSibling(current.fileName.toString() + ".previous-$token")
            val ready = operation.resolve("window-ready")
            val process = ProcessBuilder(
                "/bin/sh", helper.toString(), "99999999", current.toString(), dmg.toString(), backup.toString(),
                ready.toString(), token, "1.11.3", operation.toString(),
                DesktopUpdateDownloader.sha256(dmg), "5", "60", "0.05", "0",
            ).redirectErrorStream(true).redirectOutput(operation.resolve("runner.log").toFile()).start()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "macOS helper timed out")
            assertEquals(0, process.exitValue(), Files.readString(operation.resolve("runner.log")))
            val launcher = current.resolve("Contents/MacOS/BitChord")
            assertTrue(ready.toString().contains(' '), "Test must exercise paths with spaces")
            assertTrue(launcher.toString().contains(' '), "Test must exercise paths with spaces")
            val env = Files.readString(current.resolve("Contents/MacOS/env.txt"))
            assertTrue(env.contains("READY_FILE=$ready\n"), env)
            assertTrue(env.contains("TOKEN=$token\n"), env)
            assertTrue(env.contains("EXPECTED_VERSION=1.11.3\n"), env)
            assertTrue(env.contains("EXPECTED_LAUNCHER=$launcher\n"), env)
            assertEquals(
                listOf(
                    "BITCHORD_UPDATE_EXPECTED_LAUNCHER",
                    "BITCHORD_UPDATE_EXPECTED_VERSION",
                    "BITCHORD_UPDATE_READY_FILE",
                    "BITCHORD_UPDATE_TOKEN",
                ),
                Files.readAllLines(current.resolve("Contents/MacOS/env-names.txt")),
            )
            if (Files.exists(ready)) readinessPid(ready)?.let { waitForProcessExit(it) }
        } finally {
            unregisterBundle(current)
            root.toFile().deleteRecursively()
        }
    }

    @Test fun macHelperRelaunchesThroughLaunchServicesWithEnvironmentBeforeBundlePath() {
        val script = javaClass.getResourceAsStream("/updater/macos-update.sh")!!
            .bufferedReader().use { it.readText() }
        val openLine = script.lines().firstOrNull { it.trimStart().startsWith("/usr/bin/open -n -W ") }
        assertNotNull(openLine, "Helper must relaunch the updated bundle via /usr/bin/open -n -W")
        val appPathIndex = openLine.indexOf("\"\$current\"")
        assertTrue(appPathIndex > 0, "open command must include the quoted bundle path: $openLine")
        listOf(
            "--env \"BITCHORD_UPDATE_READY_FILE=\$ready\"",
            "--env \"BITCHORD_UPDATE_TOKEN=\$token\"",
            "--env \"BITCHORD_UPDATE_EXPECTED_VERSION=\$version\"",
            "--env \"BITCHORD_UPDATE_EXPECTED_LAUNCHER=\$launcher\"",
        ).forEach { flag ->
            val index = openLine.indexOf(flag)
            assertTrue(index in 0 until appPathIndex, "Expected $flag before the bundle path in: $openLine")
        }
        assertTrue(openLine.contains("</dev/null >> \"\$operation/launch.log\" 2>&1 &"), openLine)
        val rollbackLine = script.lines().firstOrNull {
            it.trimStart().startsWith("/usr/bin/open -n ") && !it.contains("-W")
        }
        assertNotNull(rollbackLine, "Rollback must relaunch the restored bundle via /usr/bin/open -n")
        assertTrue(rollbackLine.contains("\"\$current\""), rollbackLine)
        assertTrue(rollbackLine.contains("</dev/null >> \"\$operation/launch.log\" 2>&1 &"), rollbackLine)
        assertFalse(script.contains("\"\$launcher\" </dev/null"), "Helper must not execute the updated launcher directly")
        assertFalse(script.contains("\"\$current/Contents/MacOS/BitChord\" </dev/null"), "Helper must not execute the restored launcher directly")
        assertTrue(
            script.contains("/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f \"\$current\""),
            "Helper should refresh Launch Services registration before relaunch",
        )
    }

    @Test fun checksumMismatchAndInvalidBundleLeaveInstalledAppUntouched() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-auto-reject")
        try {
            val apps = Files.createDirectories(root.resolve("apps"))
            val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
            val sourceRoot = Files.createDirectories(root.resolve("source"))
            appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.3.9", "new.txt", "new")
            val operation = Files.createDirectory(root.resolve("operation"))
            val dmg = operation.resolve("payload/verified.dmg")
            createDmg(sourceRoot, dmg)
            val token = "b".repeat(32)
            Files.writeString(operation.resolve("request.token"), token)
            val helper = operation.resolve("update.sh")
            javaClass.getResourceAsStream("/updater/macos-update.sh")!!.use { Files.copy(it, helper) }
            val backup = current.resolveSibling(current.fileName.toString() + ".previous-$token")

            fun run(expected: String): Int {
                val process = ProcessBuilder(
                    "/bin/sh", helper.toString(), "99999999", current.toString(), dmg.toString(), backup.toString(),
                    operation.resolve("window-ready").toString(), token, "1.11.3", operation.toString(), expected,
                    "5", "2", "0.05", "1",
                ).redirectErrorStream(true).redirectOutput(operation.resolve("runner.log").toFile()).start()
                assertTrue(process.waitFor(60, TimeUnit.SECONDS), "macOS helper timed out")
                return process.exitValue()
            }

            assertEquals(1, run("0".repeat(64)))
            assertEquals("old", Files.readString(current.resolve("old.txt")))
            assertFalse(Files.exists(backup))
            assertTrue(Files.readString(operation.resolve("completed")).contains("checksum-mismatch"))
            Files.delete(operation.resolve("completed"))

            // Wrong bundle identifier inside the disk image is rejected before any swap.
            Files.delete(operation.resolve("request.token"))
            Files.writeString(operation.resolve("request.token"), token)
            val wrongRoot = Files.createDirectories(root.resolve("wrong-source"))
            appBundle(wrongRoot, "com.example.other", "1.11.3.9", "new.txt", "new")
            assertFalse(Files.exists(dmg), "Terminal helper cleanup should drop the staged DMG payload")
            createDmg(wrongRoot, dmg)
            assertEquals(1, run(DesktopUpdateDownloader.sha256(dmg)))
            assertEquals("old", Files.readString(current.resolve("old.txt")))
            assertFalse(Files.exists(backup))
            assertTrue(Files.readString(operation.resolve("completed")).contains("bundle-identifier-mismatch"))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun macPrepareStagesHelperPayloadAndAbortCleansIt() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-auto-prepare")
        try {
            val apps = Files.createDirectories(root.resolve("apps"))
            val current = appBundle(apps, "com.music.bitchord.desktop", "1.11.2.1", "old.txt", "old")
            val sourceRoot = Files.createDirectories(root.resolve("source"))
            appBundle(sourceRoot, "com.music.bitchord.desktop", "1.11.3.9", "new.txt", "new")
            val sourceDmg = root.resolve("BitChord-1.11.3-macos-arm64.dmg")
            createDmg(sourceRoot, sourceDmg)
            val operation = Files.createDirectory(root.resolve("operation"))
            val temporary = mutableListOf<Path>()
            val installation = UpdateInstallation(UpdateFormat.MACOS_DMG, appBundle = current)
            assertTrue(DesktopUpdateInstaller.canInstall(installation))
            assertFalse(DesktopUpdateInstaller.canInstall(UpdateInstallation(UpdateFormat.MACOS_DMG)))
            assertFalse(DesktopUpdateInstaller.canInstall(installation.copy(appBundle = apps.resolve("Missing.app"))))
            val hash = DesktopUpdateDownloader.sha256(sourceDmg)
            assertTrue(DesktopUpdateInstaller.validExecutable(sourceDmg, UpdateFormat.MACOS_DMG))
            assertFalse(DesktopUpdateInstaller.validExecutable(
                Files.writeString(root.resolve("fake.dmg"), "not a dmg"), UpdateFormat.MACOS_DMG,
            ))
            val prepared = DesktopMacUpdate.prepare(installation, sourceDmg, hash, "1.11.3", operation, temporary)
            assertEquals(1, temporary.size)
            assertTrue(Files.isRegularFile(operation.resolve("macos-update.sh")))
            assertTrue(Files.isRegularFile(operation.resolve("payload/verified.dmg")))
            assertEquals(32, Files.readString(operation.resolve("request.token")).length)
            assertTrue(
                Files.readString(operation.resolve("request.token")).all { it in '0'..'9' || it in 'a'..'f' },
            )
            val log = Files.readString(operation.resolve("install.log"))
            assertTrue(log.contains("stage=mac-helper-prepared"))
            assertTrue(log.contains("verifiedHash") || log.contains(hash))
            prepared.abort()
            assertFalse(Files.exists(temporary.single()), "Abort must remove the staged DMG payload")
            assertTrue(Files.exists(sourceDmg), "Never delete the downloaded source")
            assertTrue(Files.exists(operation.resolve("abort")))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun macReadinessBindsExpectedLauncherAndExactVersion() {
        if (!DesktopPlatform.isMac) return
        val root = Files.createTempDirectory("mac-update-readiness")
        val oldLauncher = System.getProperty("jpackage.app-path")
        try {
            val app = appBundle(root, "com.music.bitchord.desktop", "1.11.3.9", "marker", "new")
            val launcher = app.resolve("Contents/MacOS/BitChord").toAbsolutePath().normalize()
            System.setProperty("jpackage.app-path", launcher.toString())
            val token = "c".repeat(32)
            Files.writeString(root.resolve("request.token"), token)
            val env = mapOf(
                "BITCHORD_UPDATE_READY_FILE" to root.resolve("window-ready").toString(),
                "BITCHORD_UPDATE_TOKEN" to token,
                "BITCHORD_UPDATE_EXPECTED_VERSION" to "1.11.3",
                "BITCHORD_UPDATE_EXPECTED_LAUNCHER" to launcher.toString(),
            )
            assertFalse(DesktopUpdateReadiness.acknowledge(env, "1.11.2"))
            assertFalse(DesktopUpdateReadiness.acknowledge(
                env + ("BITCHORD_UPDATE_EXPECTED_LAUNCHER" to root.resolve("Other.app/Contents/MacOS/BitChord").toString()),
                "1.11.3",
            ))
            assertTrue(DesktopUpdateReadiness.acknowledge(env, "1.11.3"))
            val marker = Files.readString(root.resolve("window-ready"))
            assertTrue(marker.contains("pid=${ProcessHandle.current().pid()}\n"))
            assertTrue(marker.contains("start_millis="))
            assertTrue(marker.contains("launcher_path=$launcher\n"))
            assertFalse(DesktopUpdateReadiness.acknowledge(env, "1.11.3"), "Never overwrite an existing readiness marker")
        } finally {
            if (oldLauncher == null) System.clearProperty("jpackage.app-path") else System.setProperty("jpackage.app-path", oldLauncher)
            root.toFile().deleteRecursively()
        }
    }
}
