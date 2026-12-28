package com.music.bitchord.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal enum class UpdateFormat(val suffix: String?, val guidance: String) {
    WINDOWS_SETUP("-windows-x64-setup.exe", "A new version of BitChord is available. Update now to enjoy the latest improvements."),
    WINDOWS_PORTABLE("-windows-x64-portable.zip", "A new version of BitChord is available. Update now to enjoy the latest improvements."),
    APPIMAGE("-linux-x86_64.AppImage", "A new version of BitChord is available. Update now to enjoy the latest improvements."),
    DEB("-linux-amd64.deb", "Open the verified package with your system package installer. Authorization is handled by your package manager."),
    RPM("-linux-x86_64.rpm", "Open the verified package with your system package installer. Authorization is handled by your package manager."),
    ARCH(null, "Update through pacman or your AUR helper. BitChord will not replace package-managed files."),
    MACOS_DMG("-macos-arm64.dmg", "Download the verified disk image, open it, and drag BitChord to Applications."),
    UNKNOWN(null, "Automatic installation is unavailable for this installation. See the release instructions."),
}

internal data class UpdateInstallation(
    val format: UpdateFormat,
    val appImage: Path? = null,
    val portableRoot: Path? = null,
    val appBundle: Path? = null,
) {
    companion object {
        fun detect(): UpdateInstallation {
            val command = System.getProperty("jpackage.app-path")
            val executable = command?.let { runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull() }
            val observedPortableRoot = portableRootDirectory(executable)
            val portable = observedPortableRoot != null ||
                System.getProperty("bitchord.distribution") == "portable"
            val image = System.getenv("APPIMAGE")?.takeIf(String::isNotBlank)
            val owner = if (DesktopPlatform.isLinux && image == null && executable != null) ownerOf(executable) else ""
            val classified = classify(System.getProperty("os.name", ""), System.getProperty("os.arch", ""), image,
                portable, System.getProperty("bitchord.distribution") == "installed", owner)
            return when (classified.format) {
                UpdateFormat.WINDOWS_PORTABLE -> classified.copy(portableRoot = observedPortableRoot)
                UpdateFormat.MACOS_DMG -> classified.copy(appBundle = macBundleDirectory(executable))
                else -> classified
            }
        }

        /** Resolves the enclosing `.app` bundle of a jpackage launcher for automatic replacement. */
        internal fun macBundleDirectory(executable: Path?): Path? {
            var candidate = executable?.toAbsolutePath()?.normalize()
            repeat(8) {
                val current = candidate ?: return null
                if (current.fileName?.toString()?.endsWith(".app", ignoreCase = true) == true) {
                    val valid = Files.isDirectory(current, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isSymbolicLink(current) &&
                        Files.isRegularFile(current.resolve("Contents/Info.plist"), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                        Files.isRegularFile(current.resolve("Contents/MacOS/BitChord"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    return current.takeIf { valid }
                }
                candidate = current.parent
            }
            return null
        }

        internal fun portableRootDirectory(executable: Path?): Path? = executable?.let { path ->
            // The portable marker is inside the actual extracted app directory,
            // not the ZIP's parent and not an installer-owned directory.
            val parent = path.parent ?: return null
            val root = if (parent.fileName?.toString().equals("bin", true)) parent.parent else parent
            root?.toAbsolutePath()?.normalize()?.takeIf {
                Files.isDirectory(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(it) &&
                    Files.isRegularFile(it.resolve(".bitchord-portable"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        }

        internal fun portableMarker(executable: Path?): Boolean = portableRootDirectory(executable) != null

        internal fun ownerOf(executable: Path, probe: (List<String>) -> Boolean = ::owns): String {
            val canonical = runCatching { executable.toRealPath() }.getOrDefault(executable)
            return listOf(listOf("pacman", "-Qqo"), listOf("dpkg-query", "-S"), listOf("rpm", "-qf"))
                .firstOrNull { args -> probe(args + canonical.toString()) }?.first().orEmpty()
        }

        private fun owns(arguments: List<String>): Boolean = runCatching {
            val process = ProcessBuilder(arguments).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly(); process.waitFor(1, TimeUnit.SECONDS); false
            } else process.exitValue() == 0
        }.getOrDefault(false)

        internal fun classify(os: String, arch: String, image: String?, portable: Boolean, installed: Boolean, owner: String): UpdateInstallation {
            val normalizedArch = arch.lowercase()
            val isMacOs = os.startsWith("Mac", true) || os.startsWith("Darwin", true)
            if (isMacOs) {
                return UpdateInstallation(
                    if (normalizedArch in setOf("aarch64", "arm64")) UpdateFormat.MACOS_DMG else UpdateFormat.UNKNOWN,
                )
            }
            if (normalizedArch !in setOf("amd64", "x86_64", "x64")) return UpdateInstallation(UpdateFormat.UNKNOWN)
            if (os.startsWith("Windows", true)) return UpdateInstallation(when {
                portable -> UpdateFormat.WINDOWS_PORTABLE
                installed -> UpdateFormat.WINDOWS_SETUP
                else -> UpdateFormat.UNKNOWN
            })
            if (!os.contains("Linux", true)) return UpdateInstallation(UpdateFormat.UNKNOWN)
            if (!image.isNullOrBlank()) return runCatching { UpdateInstallation(UpdateFormat.APPIMAGE, Path.of(image).toAbsolutePath()) }
                .getOrDefault(UpdateInstallation(UpdateFormat.UNKNOWN))
            return UpdateInstallation(when(owner) { "pacman" -> UpdateFormat.ARCH; "dpkg-query" -> UpdateFormat.DEB; "rpm" -> UpdateFormat.RPM; else -> UpdateFormat.UNKNOWN })
        }
    }
}
