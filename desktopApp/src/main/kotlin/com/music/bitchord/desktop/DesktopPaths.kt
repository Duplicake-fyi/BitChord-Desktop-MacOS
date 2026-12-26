package com.music.bitchord.desktop

import java.nio.file.Path

/**
 * Platform-native locations for BitChord's own data.
 *
 * macOS keeps app data under `~/Library/Application Support/BitChord` and caches under
 * `~/Library/Caches/BitChord`, never XDG or Windows-style directories. Other desktops
 * keep their existing XDG / AppData layout.
 */
internal object DesktopPaths {
    private val home: Path
        get() = Path.of(System.getProperty("user.home").orEmpty().ifBlank { "." })

    /** Application data (models, analysis, peer sync, credentials). */
    val data: Path
        get() = when {
            DesktopPlatform.isMac -> home.resolve("Library/Application Support/BitChord")
            DesktopPlatform.isWindows -> {
                val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve("AppData/Local")
                local.resolve("bitchord")
            }
            else -> {
                val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve(".local/share")
                xdg.resolve("bitchord")
            }
        }

    /** Disposable caches (media, audio ranges, artwork, updates). */
    val caches: Path
        get() = when {
            DesktopPlatform.isMac -> home.resolve("Library/Caches/BitChord")
            DesktopPlatform.isWindows -> {
                val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve("AppData/Local")
                local.resolve("BitChord")
            }
            else -> {
                val xdg = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve(".cache")
                xdg.resolve("bitchord")
            }
        }

    /** Logs and updater operation records. */
    val state: Path
        get() = when {
            DesktopPlatform.isMac -> home.resolve("Library/Application Support/BitChord/logs")
            DesktopPlatform.isWindows -> {
                val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve("AppData/Local")
                local.resolve("BitChord").resolve("logs")
            }
            else -> {
                val xdg = System.getenv("XDG_STATE_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
                    ?: home.resolve(".local/state")
                xdg.resolve("bitchord")
            }
        }

    /** Persistent credentials directory root (0600 files; other platforms use their own stores). */
    val credentials: Path
        get() = data.resolve("credentials")
}
