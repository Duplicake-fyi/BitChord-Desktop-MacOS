package com.music.bitchord.desktop

import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*

class DesktopUpdateServiceTest {
    private val content=ByteArray(256 * 1024) { (it % 127).toByte() }
    private fun release(hash: String? = hash(content)) = DesktopUpdateChecker.Release("1.8.4", "https://github.com/${DesktopUpdateChecker.REPOSITORY}/releases/tag/v1.8.4", "notes",false,
        DesktopUpdateChecker.Asset("BitChord-1.8.4-linux-x86_64.AppImage","https://github.com/${DesktopUpdateChecker.REPOSITORY}/releases/download/v1.8.4/BitChord-1.8.4-linux-x86_64.AppImage",content.size.toLong(),hash),null)
    private fun hash(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    @Test fun streamedDownloadVerifiesAndRejectsCorruptionTruncationAndMissingChecksum() = runBlocking {
        val dir=Files.createTempDirectory("updater-test")
        try {
            var progress=0L
            val downloader=DesktopUpdateDownloader { ByteArrayInputStream(content) }
            val ready=downloader.download(release(),dir) { n,_ -> progress=n }
            assertEquals(content.size.toLong(),progress); assertContentEquals(content,Files.readAllBytes(ready))
            assertFailsWith<IllegalArgumentException> { downloader.download(release("0".repeat(64)),dir) {_,_->} }
            assertTrue(Files.exists(ready)) // A failed retry must preserve a prior verified package.
            assertFailsWith<IllegalArgumentException> { DesktopUpdateDownloader { ByteArrayInputStream(content.copyOf(32)) }.download(release(),dir) {_,_->} }
            assertFailsWith<IllegalStateException> { downloader.download(release(null),dir) {_,_->} }
            assertEquals(1L,Files.list(dir).use { it.count() })
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun rejectsTraversalFilenameWithoutTouchingFiles() = runBlocking {
        val dir=Files.createTempDirectory("updater-traversal")
        try {
            val normal=release()
            val malicious=normal.copy(asset=normal.asset!!.copy(name="../outside.zip"))
            assertFailsWith<IllegalArgumentException> {
                DesktopUpdateDownloader { error("Network must not open for unsafe filenames") }.download(malicious,dir) {_,_->}
            }
            assertEquals(0L,Files.list(dir).use { it.count() })
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun manifestMatchesExactFilenameOnly() {
        assertEquals(hash(content),DesktopUpdateDownloader.manifestHash("${hash(content)}  package.zip", "package.zip"))
        assertNull(DesktopUpdateDownloader.manifestHash("${hash(content)}  ../package.zip", "package.zip"))
        assertFails { DesktopUpdateDownloader.manifestHash("${hash(content)}  package.zip\n${hash(content)}  package.zip", "package.zip") }
    }
    @Test fun cancellationRemovesPartialFile() = runBlocking {
        val dir=Files.createTempDirectory("updater-cancel")
        try {
            val job=launch { DesktopUpdateDownloader { ByteArrayInputStream(content) }.download(release(),dir) {_,_-> cancel() } }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(0L,Files.list(dir).use { it.count() })
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun duplicateChecksAreCoalescedAndOfflineIsAnExplicitFailure() = runBlocking {
        val dir=Files.createTempDirectory("updater-state")
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val gate=CompletableDeferred<Unit>(); var calls=0
            val service=DesktopUpdateService(UpdateInstallation(UpdateFormat.APPIMAGE),discover={_,_-> calls++;gate.await();release()},scope=scope,directory=dir)
            service.check(); service.check(); service.check()
            gate.complete(Unit)
            withTimeout(5000) { service.state.first { it.phase == UpdatePhase.AVAILABLE } }
            assertEquals(1,calls)
            val offline=DesktopUpdateService(UpdateInstallation(UpdateFormat.UNKNOWN),discover={_,_-> throw java.io.IOException("Offline")},scope=scope,directory=dir)
            offline.check()
            assertEquals("Offline",withTimeout(5000) { offline.state.first { it.phase==UpdatePhase.FAILED } }.error)
        } finally { scope.cancel(); dir.toFile().deleteRecursively() }
    }
    @Test fun startupChecksFreshAndPopsTheInstallPromptEvenAfterAThrottledCheck() = runBlocking {
        val dir = Files.createTempDirectory("updater-startup")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val persistence = DesktopPersistence()
        val savedLast = persistence.string("updates_last_success")
        val savedAuto = persistence.boolean("updates_auto", true)
        val savedDismissed = persistence.string("updates_dismissed")
        try {
            persistence.saveBoolean("updates_auto", true)
            persistence.saveString("updates_last_success", System.currentTimeMillis().toString())
            persistence.saveString("updates_dismissed", "1.8.4")
            val service = DesktopUpdateService(
                UpdateInstallation(UpdateFormat.APPIMAGE),
                discover = { _, _ -> release() },
                scope = scope,
                directory = dir,
                persistence = persistence,
            )
            assertFalse(service.dialog.value)
            service.startup()
            withTimeout(5000) { service.state.first { it.phase == UpdatePhase.AVAILABLE } }
            assertTrue(service.dialog.value, "Startup must pop the update prompt for a newer release")
            service.later()
            assertFalse(service.dialog.value)
        } finally {
            scope.cancel()
            persistence.saveString("updates_last_success", savedLast)
            persistence.saveBoolean("updates_auto", savedAuto)
            persistence.saveString("updates_dismissed", savedDismissed)
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun startupShowsPopupAndWaitsForUpdateButtonBeforeDownloading() = runBlocking {
        val dir = Files.createTempDirectory("updater-popup")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val persistence = DesktopPersistence()
        val savedAuto = persistence.boolean("updates_auto", true)
        val savedLast = persistence.string("updates_last_success")
        try {
            persistence.saveBoolean("updates_auto", true)
            val setupRelease = release().let { candidate ->
                val asset = requireNotNull(candidate.asset)
                candidate.copy(asset = asset.copy(
                    name = "BitChord-1.8.4-windows-x64-setup.exe",
                    url = asset.url.replace("-linux-x86_64-AppImage", "-windows-x64-setup.exe").replace("-linux-x86_64.AppImage", "-windows-x64-setup.exe"),
                ))
            }
            var downloads = 0
            var prepareCalls = 0
            val service = DesktopUpdateService(
                UpdateInstallation(UpdateFormat.WINDOWS_SETUP),
                discover = { _, _ -> setupRelease },
                downloader = DesktopUpdateDownloader { downloads++; ByteArrayInputStream(content) },
                persistence = persistence,
                scope = scope,
                directory = dir,
                prepare = { _, _, _, _ ->
                    prepareCalls++
                    error("automatic fixture preparation failure")
                },
            )
            service.startup()
            withTimeout(5000) { service.state.first { it.phase == UpdatePhase.AVAILABLE } }
            assertTrue(withTimeout(5000) { service.dialog.first { it } }, "Startup must show the update popup")
            assertEquals(0, downloads, "Startup discovery must not start downloading before the user clicks")
            assertEquals(0, prepareCalls)
        } finally {
            scope.cancel()
            persistence.saveBoolean("updates_auto", savedAuto)
            persistence.saveString("updates_last_success", savedLast)
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun updateButtonDownloadsAndStagesBeforeShowingRelaunch() = runBlocking {
        val dir = Files.createTempDirectory("updater-staged")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val setupRelease = release().let { candidate ->
                val asset = requireNotNull(candidate.asset)
                candidate.copy(asset = asset.copy(
                    name = "BitChord-1.8.4-windows-x64-setup.exe",
                    url = asset.url.replace("-linux-x86_64.AppImage", "-windows-x64-setup.exe"),
                ))
            }
            val localCheck = Files.createTempDirectory("updater-startup")
            var prepareCalls = 0
            val operation = Files.createDirectory(dir.resolve("fake-operation"))
            val service = DesktopUpdateService(
                UpdateInstallation(UpdateFormat.WINDOWS_SETUP),
                discover = { _, _ -> setupRelease },
                downloader = DesktopUpdateDownloader { ByteArrayInputStream(content) },
                scope = scope,
                directory = localCheck,
                prepare = { _, _, _, _ ->
                    prepareCalls++
                    DesktopPreparedUpdate(
                        operation,
                        listOf("/bin/sh", "-c", "printf 'armed\\n' > \"$1/armed\"; sleep 1", "sh", operation.toString()),
                        mutableListOf(),
                    )
                },
            )
            service.check()
            withTimeout(5000) { service.state.first { it.phase == UpdatePhase.AVAILABLE } }
            var exitCalls = 0
            service.startUpdate { exitCalls++ }
            val staged = withTimeout(5000) { service.state.first { it.phase == UpdatePhase.RELAUNCH_READY } }
            assertEquals(1, prepareCalls)
            assertEquals(0, exitCalls, "Staging must not exit until the Relaunch button is pressed")
            assertFalse(Files.exists(operation.resolve("armed")), "Prepared helper must stay unarmed before Relaunch")
            assertNotNull(staged.file)
            assertNotNull(staged.hash)

            service.relaunch()
            withTimeout(5000) {
                while (!operation.resolve("armed").toFile().exists()) delay(20)
            }
            val failed = withTimeout(5000) { service.state.first { it.phase == UpdatePhase.FAILED } }
            assertTrue(failed.error.orEmpty().contains("shutdown"))
            assertEquals(1, exitCalls)
        } finally {
            scope.cancel()
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun downloadStateBecomesReadyAndPortableNeverExtractsOrInstalls() = runBlocking {
        val dir=Files.createTempDirectory("updater-state")
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val service=DesktopUpdateService(UpdateInstallation(UpdateFormat.WINDOWS_PORTABLE),discover={_,_->release()},downloader=DesktopUpdateDownloader { ByteArrayInputStream(content) },scope=scope,directory=dir)
            service.check()
            withTimeout(5000) { service.state.first { it.phase==UpdatePhase.AVAILABLE } }
            service.download(); service.download()
            val ready=withTimeout(5000) { service.state.first { it.phase==UpdatePhase.READY } }
            assertNotNull(ready.file)
            assertFalse(DesktopUpdateInstaller.canInstall(service.installation))
            assertFails { DesktopUpdateInstaller.prepare(service.installation,ready.file,ready.hash!!) }
            Unit
        } finally { scope.cancel();dir.toFile().deleteRecursively() }
    }
    @Test fun appImageHelperConfirmsWindowBeforeSuccess() {
        if (!DesktopPlatform.isLinux) return
        UpdaterHelperFixture().use { fixture ->
            val unrelated = Files.writeString(fixture.directory.resolve("other.previous-unrelated"), "preserve")
            fixture.candidate("test -f \"${fixture.backup}\" || exit 8\n" + fixture.acknowledge + "\nsleep 20\n")
            val expected = DesktopUpdateDownloader.sha256(fixture.staged)
            assertEquals(0, fixture.run())
            assertTrue(Files.exists(fixture.ready))
            assertEquals(expected, DesktopUpdateDownloader.sha256(fixture.current))
            assertFalse(Files.exists(fixture.backup), "Confirmed startup must retire this operation's backup")
            assertEquals("deleted-after-gui-confirmed", Files.readString(fixture.operation.resolve("backup.cleanup")).trim())
            assertEquals("preserve", Files.readString(unrelated))
            assertFalse(Files.exists(fixture.staged))
        }
    }
    @Test fun appImageHelperRestoresOriginalOnRelaunchFailure() {
        if (!DesktopPlatform.isLinux) return
        UpdaterHelperFixture().use { fixture ->
            fixture.candidate("exit 1")
            assertEquals(1, fixture.run())
            assertEquals(fixture.original, Files.readString(fixture.current))
            assertEquals(fixture.original, Files.readString(fixture.backup))
        }
    }
}
