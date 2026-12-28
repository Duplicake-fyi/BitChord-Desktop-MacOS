package com.music.bitchord.desktop

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class UpdatePhase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING, READY, PREPARING, RELAUNCH_READY, INSTALLING, UP_TO_DATE, CANCELLED, FAILED, UNSUPPORTED }
internal data class DesktopUpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: DesktopUpdateChecker.Release? = null,
    val received: Long = 0, val total: Long = 0,
    val file: Path? = null, val hash: String? = null, val error: String? = null,
)

internal class DesktopUpdateService(
    val installation: UpdateInstallation,
    private val discover: suspend (DesktopUpdateChecker.Channel, UpdateInstallation) -> DesktopUpdateChecker.Release? = DesktopUpdateChecker::discover,
    private val downloader: DesktopUpdateDownloader = DesktopUpdateDownloader(),
    private val persistence: DesktopPersistence = DesktopPersistence(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val directory: Path = if (DesktopPlatform.isMac) DesktopPaths.caches.resolve("updates")
        else Path.of(System.getProperty("user.home"), ".cache", "bitchord", "updates"),
    private val prepare: (UpdateInstallation, Path, String, String) -> DesktopPreparedUpdate = DesktopUpdateInstaller::prepare,
) {
    private val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    val canAutoInstall = DesktopUpdateInstaller.canInstall(installation)
    val state = MutableStateFlow(DesktopUpdateState())
    val dialog = MutableStateFlow(false)
    val autoCheck = MutableStateFlow(persistence.boolean("updates_auto", true))
    // Stable is the only user-facing channel. Ignore any persisted Preview choice from older builds.
    val channel = MutableStateFlow(DesktopUpdateChecker.Channel.STABLE)
    val lastCheck = MutableStateFlow(persistence.string("updates_last_success").toLongOrNull() ?: 0)
    private var job: Job? = null
    private var autoLoop: Job? = null
    private var generation = 0L
    private var preparedUpdate: DesktopPreparedUpdate? = null
    private var relaunchHandler: (suspend () -> Unit)? = null
    private val preferenceWrites = Mutex()
    private val busy get() = state.value.phase in setOf(
        UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING,
        UpdatePhase.PREPARING, UpdatePhase.INSTALLING,
    )

    private fun persist(write: () -> Unit) { scope.launch(Dispatchers.IO) { preferenceWrites.withLock { write() } } }

    fun setAuto(value: Boolean) {
        if (autoCheck.value == value) return
        autoCheck.value = value
        persist { persistence.saveBoolean("updates_auto", value) }
        if (value) {
            startAutoLoop()
            check(force = true, ignoreThrottle = true, notify = true)
        } else {
            autoLoop?.cancel()
            autoLoop = null
        }
    }

    private fun startAutoLoop() {
        autoLoop?.cancel()
        autoLoop = scope.launch {
            while (isActive && autoCheck.value) {
                delay(AUTO_CHECK_INTERVAL_MS)
                if (autoCheck.value) check(force = true, ignoreThrottle = true, notify = true)
            }
        }
    }

    @Synchronized fun setChannel(value: DesktopUpdateChecker.Channel) {
        if (channel.value == value || state.value.phase == UpdatePhase.INSTALLING) return
        generation++
        job?.cancel()
        channel.value = value
        persist { persistence.saveString("updates_channel", channel.value.name) }
        state.value = DesktopUpdateState()
        check(force = true)
    }

    fun startup() {
        // Cleanup is independent of whether automatic update checking is
        // enabled or throttled by the six-hour check interval.
        if (DesktopPlatform.isWindows) scope.launch(Dispatchers.IO) {
            runCatching { DesktopUpdateDiagnostics.compactCompletedWindowsOperations() }
                .onFailure { DesktopTrackLog.log("updater: startup payload cleanup deferred: ${it.javaClass.simpleName}") }
        }
        if (autoCheck.value) {
            check(force = true, ignoreThrottle = true, notify = true)
            startAutoLoop()
        } else {
            autoLoop?.cancel()
            autoLoop = null
        }
    }

    /** Manual check from Settings; a newer release opens the update popup just like automatic checks. */
    fun checkNow() {
        check(force = true, ignoreThrottle = true, notify = true)
    }

    /** Serialize filesystem work across cancellation, and fence all publications by operation. */
    @Synchronized private fun begin(initial: DesktopUpdateState, work: suspend (Long) -> Unit) {
        val previous = job
        previous?.cancel()
        val request = ++generation
        state.value = initial
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                previous?.join()
                ensureActive()
                work(request)
            } catch (cancelled: CancellationException) {
                publish(request, initial.copy(phase = if (initial.phase == UpdatePhase.INSTALLING) UpdatePhase.FAILED else UpdatePhase.CANCELLED,
                    error = if (initial.phase == UpdatePhase.INSTALLING) "Update preparation was cancelled; installation was not changed." else null))
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                val latest = state.value
                publish(request, initial.copy(
                    phase = UpdatePhase.FAILED,
                    release = latest.release ?: initial.release,
                    received = latest.received,
                    total = latest.total,
                    file = latest.file ?: initial.file,
                    hash = latest.hash ?: initial.hash,
                    error = failure.message ?: "Update failed. See updater logs.",
                ))
            }
        }.also { it.start() }
    }

    @Synchronized private fun publish(request: Long, value: DesktopUpdateState) {
        if (request == generation) state.value = value
    }

    @Synchronized fun check(
        force: Boolean = true,
        ignoreThrottle: Boolean = false,
        notify: Boolean = force,
    ) {
        if (busy) return
        if (!force && !ignoreThrottle &&
            System.currentTimeMillis() - lastCheck.value < 6 * 60 * 60 * 1000
        ) return
        val requestedChannel = channel.value
        begin(DesktopUpdateState(UpdatePhase.CHECKING)) { request ->
            cleanCache()
            val release = discover(requestedChannel, installation)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (request == generation) {
                    lastCheck.value = System.currentTimeMillis()
                    persist { persistence.saveString("updates_last_success", lastCheck.value.toString()) }
                    // Publish the prompt before the state transition so observers of AVAILABLE
                    // already see it when automatic installation is unavailable.
                    // "Later" dismisses this session only and does not suppress the next launch.
                    if (release != null && notify) dialog.value = true
                    publish(request, DesktopUpdateState(when {
                        release == null -> UpdatePhase.UP_TO_DATE
                        release.asset == null -> UpdatePhase.UNSUPPORTED
                        else -> UpdatePhase.AVAILABLE
                    }, release))
                }
            }
        }
    }

    @Synchronized fun download() {
        if (busy) return
        val release = state.value.release ?: return
        if (release.asset == null) return
        begin(DesktopUpdateState(UpdatePhase.DOWNLOADING, release)) { request ->
            val (file, hash) = downloadVerified(request, release)
            publish(request, DesktopUpdateState(UpdatePhase.READY, release, file = file, hash = hash))
        }
    }

    private suspend fun downloadVerified(request: Long, release: DesktopUpdateChecker.Release): Pair<Path, String> {
        cleanCache()
        DesktopUpdateDiskSpace.checkBeforeDownload(installation, directory, requireNotNull(release.asset).size)
        var lastProgress = 0L
        val file = downloader.download(release, directory) { received, total ->
            val now = System.nanoTime()
            if (received == total || now - lastProgress > 100_000_000) {
                publish(request, DesktopUpdateState(if (received == total) UpdatePhase.VERIFYING else UpdatePhase.DOWNLOADING, release, received, total))
                lastProgress = now
            }
        }
        currentCoroutineContext().ensureActive()
        val hash = DesktopUpdateDownloader.sha256(file)
        currentCoroutineContext().ensureActive()
        cleanCache(keep = file.parent)
        return file to hash
    }

    /**
     * The popup's primary action: download, verify and install/prepare the update. The
     * prepared helper stays unarmed until [relaunch] is pressed, so the user sees a
     * Relaunch button rather than the app exiting immediately.
     */
    @Synchronized fun startUpdate(onRelaunch: suspend () -> Unit) {
        if (busy) return
        val current = state.value
        val release = current.release ?: return
        if (release.asset == null) return
        if (!canAutoInstall) {
            download()
            return
        }
        synchronized(this) {
            runCatching { preparedUpdate?.abort() }
            preparedUpdate = null
            relaunchHandler = null
        }
        val reuseDownload = current.phase in setOf(UpdatePhase.READY, UpdatePhase.FAILED) &&
            current.file != null && current.hash != null && Files.isRegularFile(current.file)
        begin(DesktopUpdateState(if (reuseDownload) UpdatePhase.PREPARING else UpdatePhase.DOWNLOADING, release, current.received, current.total, current.file, current.hash)) { request ->
            val (file, hash) = if (reuseDownload) {
                requireNotNull(current.file) to requireNotNull(current.hash)
            } else {
                downloadVerified(request, release).also { (downloaded, verified) ->
                    publish(request, DesktopUpdateState(UpdatePhase.PREPARING, release, file = downloaded, hash = verified))
                }
            }
            currentCoroutineContext().ensureActive()
            val prepared = try {
                prepare(installation, file, hash, release.version)
            } catch (failure: Throwable) {
                DesktopUpdateDiagnostics.logPreflightFailure(installation.format, failure)
                throw failure
            }
            if (request != generation) {
                prepared.abort()
                return@begin
            }
            synchronized(this) {
                if (request != generation) {
                    prepared.abort()
                    return@begin
                }
                preparedUpdate = prepared
                relaunchHandler = onRelaunch
            }
            publish(request, DesktopUpdateState(UpdatePhase.RELAUNCH_READY, release, file = file, hash = hash))
        }
    }

    /** Completes a staged update: exits BitChord so the prepared helper swaps and relaunches it. */
    @Synchronized fun relaunch() {
        val current = state.value
        val prepared = preparedUpdate ?: return
        val onExit = relaunchHandler ?: return
        if (current.phase != UpdatePhase.RELAUNCH_READY) return
        begin(current.copy(phase = UpdatePhase.INSTALLING)) { _ ->
            try {
                currentCoroutineContext().ensureActive()
                prepared.launch()
                prepared.handoff()
                DesktopUpdateDiagnostics.log(prepared.operation, "stage=shutdown-requested")
                withContext(Dispatchers.Main) { onExit() }
                error("Application shutdown did not complete. The update was aborted; see updater logs.")
            } catch (failure: Throwable) {
                DesktopUpdateDiagnostics.log(prepared.operation, "stage=shutdown-or-handoff-failed error=${failure.javaClass.simpleName}")
                throw failure
            } finally { prepared.abort() }
        }
    }

    @Synchronized fun cancel() {
        if (state.value.phase == UpdatePhase.INSTALLING || !busy) return
        generation++
        job?.cancel()
        synchronized(this) {
            runCatching { preparedUpdate?.abort() }
            preparedUpdate = null
            relaunchHandler = null
        }
        state.value = state.value.copy(phase = UpdatePhase.CANCELLED)
    }

    fun later() { dialog.value = false }

    fun showDownload() { state.value.file?.parent?.let(::showDirectory) }

    /** Opens the verified package itself when this platform installs it manually (macOS DMG). */
    fun openDownload() { state.value.file?.let(::showFile) }
    fun showLogs() = showDirectory(DesktopUpdateDiagnostics.directory(mac = DesktopPlatform.isMac))
    private fun showDirectory(path: Path) {
        scope.launch {
            runCatching { Files.createDirectories(path); java.awt.Desktop.getDesktop().open(path.toFile()) }
                .onFailure { DesktopTrackLog.log("updater: unable to open directory $path (${it.javaClass.simpleName})") }
        }
    }
    private fun showFile(path: Path) {
        scope.launch {
            runCatching { java.awt.Desktop.getDesktop().open(path.toFile()) }
                .onFailure { DesktopTrackLog.log("updater: unable to open $path (${it.javaClass.simpleName})") }
        }
    }

    @Synchronized fun install(onExit: suspend () -> Unit) {
        val ready = state.value
        if (ready.phase != UpdatePhase.READY || ready.file == null || ready.hash == null || !canAutoInstall) return
        begin(ready.copy(phase = UpdatePhase.INSTALLING)) { _ ->
            val prepared = try {
                prepare(installation, ready.file, ready.hash, requireNotNull(ready.release).version)
            } catch (failure: Throwable) {
                DesktopUpdateDiagnostics.logPreflightFailure(installation.format, failure)
                throw failure
            }
            try {
                currentCoroutineContext().ensureActive()
                prepared.launch() // Disk/process work remains off the UI thread.
                prepared.handoff()
                DesktopUpdateDiagnostics.log(prepared.operation, "stage=shutdown-requested")
                withContext(Dispatchers.Main) { onExit() }
                error("Application shutdown did not complete. The update was aborted; see updater logs.")
            } catch (failure: Throwable) {
                DesktopUpdateDiagnostics.log(prepared.operation, "stage=shutdown-or-handoff-failed error=${failure.javaClass.simpleName}")
                throw failure
            } finally { prepared.abort() }
        }
    }

    private fun cleanCache(keep: Path? = null) {
        // Recover space from prior completed EXE/Portable operations on the
        // next app startup/check, even when no new install is attempted.
        if (DesktopPlatform.isWindows) {
            runCatching { DesktopUpdateDiagnostics.compactCompletedWindowsOperations() }
                .onFailure { DesktopTrackLog.log("updater: completed payload cleanup deferred: ${it.javaClass.simpleName}") }
        }
        Files.createDirectories(directory)
        require(!Files.isSymbolicLink(directory)) { "Update cache cannot be a symbolic link." }
        // Never traverse unrelated files or delete a different active operation's partial file.
        // Jobs are joined before this executes; retain only one verified download directory.
        Files.list(directory).use { files ->
            files.filter { it.fileName.toString().startsWith("download-") && !Files.isSymbolicLink(it) && Files.isDirectory(it, NOFOLLOW_LINKS) }
                .sorted(compareByDescending<Path> { if (it == keep) Long.MAX_VALUE else Files.getLastModifiedTime(it).toMillis() }).skip(1).forEach { old ->
                    runCatching {
                        Files.list(old).use { contents -> contents.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach(Files::deleteIfExists) }
                        Files.deleteIfExists(old)
                    }
                }
        }
    }
}

internal object DesktopUpdateManager {
    // Filesystem/package ownership probes run on a worker, never during first composition.
    // macOS checks the port's GitHub releases, shows the update popup, then downloads,
    // stages and relaunches through the bundled helper after the user clicks Relaunch.
    val service: DesktopUpdateService? by lazy {
        DesktopUpdateService(UpdateInstallation.detect())
    }
}
