package com.music.bitchord.desktop

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * Persists the selected app icon inside the installed `.app` bundle itself. macOS's Dock,
 * Finder and Launch Services all read `CFBundleIconFile` (`Contents/Resources/BitChord.icns`),
 * so replacing that resource (instead of only setting Finder's root `Icon` file) survives quits
 * and relaunches. The bundle is re-signed ad-hoc afterwards so its code signature stays valid.
 */
internal object DesktopMacAppIconPersistence {

    private val ICONSET_FILES = linkedMapOf(
        "icon_16x16.png" to 16,
        "icon_16x16@2x.png" to 32,
        "icon_32x32.png" to 32,
        "icon_32x32@2x.png" to 64,
        "icon_128x128.png" to 128,
        "icon_128x128@2x.png" to 256,
        "icon_256x256.png" to 256,
        "icon_256x256@2x.png" to 512,
        "icon_512x512.png" to 512,
        "icon_512x512@2x.png" to 1024,
    )

    fun apply(
        icon: DesktopAppIcon,
        dockPng: ByteArray,
        bundle: Path,
        caches: Path = DesktopPaths.caches,
    ): Boolean = runCatching {
        if (!DesktopPlatform.isMac || dockPng.isEmpty()) return false
        val resources = bundle.resolve("Contents/Resources")
        require(Files.isDirectory(resources)) { "App bundle resources directory is missing." }
        val target = resources.resolve("BitChord.icns")
        val cacheRoot = caches.resolve("app-icons").also(Files::createDirectories)
        val defaultBackup = cacheRoot.resolve("default.icns")
        // Preserve the shipped high-resolution default icon once, before the first replacement.
        if (!Files.isRegularFile(defaultBackup) && Files.isRegularFile(target)) {
            Files.copy(target, defaultBackup, StandardCopyOption.REPLACE_EXISTING)
        }
        val bytes = if (icon == DesktopAppIcon.DARK && Files.isRegularFile(defaultBackup)) {
            Files.readAllBytes(defaultBackup)
        } else {
            val cached = cacheRoot.resolve("${icon.slug}.icns")
            if (Files.isRegularFile(cached) && Files.size(cached) > 1024) {
                Files.readAllBytes(cached)
            } else {
                buildIcns(dockPng, cacheRoot).also { generated ->
                    Files.write(cached, generated)
                }
            }
        }
        val temporary = Files.createTempFile(resources, ".BitChord.icns.", ".tmp")
        try {
            Files.write(temporary, bytes)
            Files.move(
                temporary, target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            runCatching { Files.deleteIfExists(temporary) }
        }
        // Remove the legacy Finder custom icon (root Icon + FinderInfo xattr) which both
        // overrides CFBundleIconFile inconsistently and blocks re-signing.
        runCatching { Files.deleteIfExists(bundle.resolve("Icon")) }
        runCatching { runCommand("/usr/bin/xattr", "-d", "com.apple.FinderInfo", bundle.toString()) }
        val now = FileTime.fromMillis(System.currentTimeMillis())
        runCatching { Files.setLastModifiedTime(target, now) }
        runCatching { Files.setLastModifiedTime(bundle.resolve("Contents/Info.plist"), now) }
        runCatching { Files.setLastModifiedTime(bundle, now) }
        val signed = runCommand(
            "/usr/bin/codesign", "--force", "--deep", "--sign", "-", "--timestamp=none", bundle.toString(),
            timeoutSeconds = 120,
        )
        if (!signed) DesktopTrackLog.log("macOS app icon: ad-hoc re-sign failed for $bundle")
        runCatching {
            runCommand(
                "/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister",
                "-f", bundle.toString(),
                timeoutSeconds = 15,
            )
        }
        DesktopTrackLog.log("macOS app icon: persisted ${icon.slug} into $target (signed=$signed)")
        true
    }.getOrElse { failure ->
        DesktopTrackLog.log("macOS app icon persistence failed: ${failure.message}")
        false
    }

    private fun buildIcns(dockPng: ByteArray, cacheRoot: Path): ByteArray {
        val source = ImageIO.read(ByteArrayInputStream(dockPng))
            ?: error("Selected app icon PNG could not be decoded.")
        val work = Files.createTempDirectory(cacheRoot, "iconset-")
        val iconset = Files.createDirectory(work.resolve("BitChord.iconset"))
        val output = work.resolve("BitChord.icns")
        try {
            for ((name, size) in ICONSET_FILES) {
                ImageIO.write(scale(source, size, size), "png", iconset.resolve(name).toFile())
            }
            val ok = runCommand(
                "/usr/bin/iconutil", "-c", "icns", iconset.toString(), "-o", output.toString(),
                timeoutSeconds = 60,
            )
            require(ok && Files.size(output) > 512) { "iconutil could not build BitChord.icns." }
            return Files.readAllBytes(output)
        } finally {
            runCatching { work.toFile().deleteRecursively() }
        }
    }

    private fun scale(source: BufferedImage, width: Int, height: Int): BufferedImage {
        val output = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = output.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.drawImage(source, 0, 0, width, height, null)
        } finally {
            graphics.dispose()
        }
        return output
    }

    private fun runCommand(vararg command: String, timeoutSeconds: Long = 30): Boolean = runCatching {
        val process = ProcessBuilder(*command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return@runCatching false
        }
        process.exitValue() == 0
    }.getOrDefault(false)
}
