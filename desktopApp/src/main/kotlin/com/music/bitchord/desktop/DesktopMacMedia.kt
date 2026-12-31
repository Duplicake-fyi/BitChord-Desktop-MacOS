package com.music.bitchord.desktop

import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * macOS Now Playing / media-key integration.
 *
 * Publishes track metadata, artwork and playback state to `MPNowPlayingInfoCenter` and
 * receives play/pause/next/previous/seek commands from `MPRemoteCommandCenter` through a
 * small Objective-C JNI library (`libbitchord_media.dylib`) built on macOS. Absent the
 * library (or on other platforms) everything here is a no-op.
 */
internal object DesktopMacMedia {

    private val started = AtomicBoolean(false)
    private val shutdownHookAdded = AtomicBoolean(false)

    @Volatile
    private var controller: Controller? = null

    /** What a media key or Control Center button does, filled in by the player. */
    internal class Controller(
        val onPlay: () -> Unit,
        val onPause: () -> Unit,
        val onTogglePlayPause: () -> Unit,
        val onNext: () -> Unit,
        val onPrevious: () -> Unit,
        val onStop: () -> Unit,
        val onSeek: (Long) -> Unit,
    )

    /** True once the native MediaPlayer bridge has been loaded and told to start. */
    internal val isActive: Boolean get() = started.get()

    private val available: Boolean by lazy {
        if (!DesktopPlatform.isMac) return@lazy false
        runCatching { DesktopAnalysisRuntime.loadNative(LIBRARY) }
            .onFailure { DesktopTrackLog.log("macOS media controls unavailable: ${it.message}") }
            .isSuccess
    }

    private val artworkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val artworkCache = ConcurrentHashMap<String, ByteArray>()
    private val artworkLoading = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastState: DesktopPlaybackState? = null

    fun start(controller: Controller) {
        this.controller = controller
        if (!available || !started.compareAndSet(false, true)) return
        if (!nativeStart()) {
            started.set(false)
            DesktopTrackLog.log("macOS media controls could not be created")
            return
        }
        // Quitting from the tray exits the process without disposing the window; clear the
        // system Now Playing item before the JVM goes away.
        if (shutdownHookAdded.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(Thread(::stop, "bitchord-media-stop"))
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        controller = null
        lastState = null
        runCatching { nativeStop() }
    }

    /** Publishes the current track and playback state; opens no network connections on the caller. */
    fun publish(state: DesktopPlaybackState) {
        if (!started.get()) return
        lastState = state
        val song = state.song
        if (song == null) {
            artworkCache.clear()
            nativeUpdate("", "", "", ByteArray(0), false, 0L, 0L)
            return
        }
        val url = song.thumbnailUrl?.trim().orEmpty()
        val cached = url.takeIf { it.isNotEmpty() }?.let(artworkCache::get)
        nativeUpdate(
            title = song.title.orEmpty(),
            artist = song.artist.orEmpty(),
            album = song.albumName.orEmpty(),
            artwork = cached ?: ByteArray(0),
            isPlaying = state.isPlaying,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
        )
        if (url.isEmpty() || cached != null || !artworkLoading.add(url)) return
        artworkScope.launch {
            try {
                val bytes = fetchArtwork(url)
                if (bytes.isEmpty()) return@launch
                artworkCache[url] = bytes
                val latest = lastState ?: return@launch
                if (!started.get() || latest.song?.thumbnailUrl?.trim() != url) return@launch
                nativeUpdate(
                    title = latest.song?.title.orEmpty(),
                    artist = latest.song?.artist.orEmpty(),
                    album = latest.song?.albumName.orEmpty(),
                    artwork = bytes,
                    isPlaying = latest.isPlaying,
                    positionMs = latest.positionMs,
                    durationMs = latest.durationMs,
                )
            } finally {
                artworkLoading.remove(url)
            }
        }
    }

    private fun fetchArtwork(url: String): ByteArray = runCatching {
        val uri = URI(url)
        require(uri.scheme == "https" || uri.scheme == "http") { "Unsupported artwork URL" }
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 4_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("User-Agent", "BitChord-Desktop-MacOS")
            connection.setRequestProperty("Accept", "image/*")
            if (connection.responseCode != 200) return@runCatching ByteArray(0)
            val declared = connection.contentLengthLong
            if (declared > MAX_ARTWORK_BYTES) return@runCatching ByteArray(0)
            val output = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MAX_ARTWORK_BYTES) return@runCatching ByteArray(0)
                }
            }
            output.toByteArray()
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(ByteArray(0))

    /**
     * Replaces the running Dock / app-switcher icon. When [useBundleIcon] is true the
     * IconServices-rendered bundle icon is loaded so the running tile matches the quit Dock
     * tile (including system styling); otherwise [png] is used as a runtime fallback.
     */
    fun setApplicationIcon(png: ByteArray, useBundleIcon: Boolean = false) {
        if (!DesktopPlatform.isMac || png.isEmpty() || !available) return
        runCatching { nativeSetIcon(png, useBundleIcon) }
            .onFailure { DesktopTrackLog.log("macOS app icon update failed: ${it.message}") }
    }

    /**
     * System accent colour resolved by AppKit for light and dark appearances. Unlike the
     * `defaults` fallback this follows the exact shades macOS uses for controls and follows
     * multicolour/accent changes immediately.
     */
    internal fun systemAccentColors(): DesktopSystemAccentColors? {
        if (!DesktopPlatform.isMac || !available) return null
        val packed = runCatching { nativeAccentColors() }.getOrNull() ?: return null
        if (packed.size < 2) return null
        val light = androidx.compose.ui.graphics.Color(packed[0])
        val dark = androidx.compose.ui.graphics.Color(packed[1])
        return DesktopSystemAccentColors(base = dark, light = light, dark = dark)
    }

    /**
     * Raw macOS accessibility flags and Liquid Glass tint preference:
     * `[flags, glassTintMilli, glassTintOverride]`. Null when the native bridge is unavailable.
     */
    internal fun macAppearanceSnapshot(): IntArray? {
        if (!DesktopPlatform.isMac || !available) return null
        return runCatching { nativeMacAppearance() }.getOrNull()
    }

    /** Path of the running BitChord.app bundle, used to persist the selected app icon. */
    internal fun applicationBundlePath(): java.nio.file.Path? {
        if (!DesktopPlatform.isMac || !available) return null
        val raw = runCatching { nativeBundlePath() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { java.nio.file.Path.of(raw).toAbsolutePath().normalize() }
            .getOrNull()
            ?.takeIf { it.fileName?.toString()?.endsWith(".app", ignoreCase = true) == true && java.nio.file.Files.isDirectory(it) }
    }

    /** Keeps the native title bar transparent and its traffic lights hidden in fullscreen. */
    fun syncFullscreenChrome() {
        if (!DesktopPlatform.isMac || !available) return
        runCatching { nativeSyncFullscreenChrome() }
    }

    /** Moves the native traffic lights down so they sit at [centerFromTop] points from the window top. */
    fun anchorTrafficLights(centerFromTop: Float) {
        if (!DesktopPlatform.isMac || !available) return
        runCatching { nativeAnchorTrafficLights(centerFromTop) }
    }

    internal data class WindowMetrics(val titleBarHeight: Float, val leadingEdge: Float, val centerFromTop: Float)

    /** Reads the real AppKit traffic-light geometry for the main window, or null while unavailable. */
    fun windowMetrics(): WindowMetrics? {
        if (!DesktopPlatform.isMac || !available) return null
        val values = runCatching { nativeTitleBarMetrics() }.getOrNull() ?: return null
        if (values.size < 3) return null
        return WindowMetrics(values[0], values[1], values[2])
    }

    /** Called from the native side when a media key or Control Center button is used. */
    @JvmStatic
    fun onButton(button: Int) {
        val target = controller ?: return
        when (button) {
            BUTTON_PLAY -> target.onPlay()
            BUTTON_PAUSE -> target.onPause()
            BUTTON_TOGGLE -> target.onTogglePlayPause()
            BUTTON_NEXT -> target.onNext()
            BUTTON_PREVIOUS -> target.onPrevious()
            BUTTON_STOP -> target.onStop()
        }
    }

    /** Called from the native side when the Now Playing scrubber is moved. */
    @JvmStatic
    fun onSeek(positionMs: Long) {
        controller?.onSeek?.invoke(positionMs.coerceAtLeast(0L))
    }

    private external fun nativeStart(): Boolean
    private external fun nativeStop()
    private external fun nativeSetIcon(png: ByteArray, useBundleIcon: Boolean)
    private external fun nativeBundlePath(): String?
    private external fun nativeAccentColors(): IntArray?
    private external fun nativeMacAppearance(): IntArray?
    private external fun nativeTitleBarMetrics(): FloatArray?
    private external fun nativeSyncFullscreenChrome()
    private external fun nativeAnchorTrafficLights(centerFromTop: Float)
    private external fun nativeUpdate(
        title: String,
        artist: String,
        album: String,
        artwork: ByteArray,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
    )

    private const val LIBRARY = "bitchord_media"
    private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024

    private const val BUTTON_PLAY = 0
    private const val BUTTON_PAUSE = 1
    private const val BUTTON_TOGGLE = 2
    private const val BUTTON_NEXT = 3
    private const val BUTTON_PREVIOUS = 4
    private const val BUTTON_STOP = 5
}
