package com.music.bitchord.desktop

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/**
 * Stages a verified macOS DMG update and arms the bundled detached helper. The helper waits
 * for BitChord to exit, mounts the DMG read-only, copies the single signed app bundle beside
 * the installed one, swaps it atomically with a rollback copy, and relaunches through Launch
 * Services. If anything fails the previous bundle stays in place.
 */
internal object DesktopMacUpdate {
    fun prepare(
        installation: UpdateInstallation,
        source: Path,
        verifiedHash: String,
        targetVersion: String,
        operation: Path,
        temporary: MutableList<Path>,
    ): DesktopPreparedUpdate {
        require(DesktopUpdateVersion.parse(targetVersion) != null) { "Invalid target update version." }
        val bundle = requireNotNull(installation.appBundle) { "Cannot find the installed BitChord.app bundle." }
            .toAbsolutePath().normalize()
        val parent = requireNotNull(bundle.parent) { "The app bundle has no parent directory." }
        val launcher = bundle.resolve("Contents/MacOS/BitChord")
        require(bundle.fileName.toString().endsWith(".app") && !Files.isSymbolicLink(parent) &&
            !Files.isSymbolicLink(bundle) && Files.isDirectory(bundle, NOFOLLOW_LINKS) &&
            Files.isRegularFile(bundle.resolve("Contents/Info.plist"), NOFOLLOW_LINKS) &&
            Files.isRegularFile(launcher, NOFOLLOW_LINKS) && Files.isExecutable(launcher)) {
            "The installed BitChord.app bundle is incomplete."
        }
        require('\n' !in bundle.toString() && '\r' !in bundle.toString()) {
            "Use manual replacement for a path containing line breaks."
        }
        require(DesktopUpdateInstaller.validExecutable(source, UpdateFormat.MACOS_DMG)) {
            "The verified file is not a disk image."
        }
        val payload = Files.createDirectory(operation.resolve("payload"))
        val packageFile = payload.resolve("verified.dmg")
        temporary.add(packageFile)
        Files.copy(source, packageFile, REPLACE_EXISTING)
        require(DesktopUpdateDownloader.sha256(packageFile).equals(verifiedHash, true)) {
            "Staged macOS update changed. Download it again."
        }
        val helper = operation.resolve("macos-update.sh")
        requireNotNull(javaClass.getResourceAsStream("/updater/macos-update.sh")) {
            "This build is missing its bundled macOS updater helper."
        }.use { Files.copy(it, helper) }
        val token = UUID.randomUUID().toString().replace("-", "")
        Files.writeString(operation.resolve("request.token"), token)
        val backup = bundle.resolveSibling(bundle.fileName.toString() + ".previous-" + token)
        val ready = operation.resolve("window-ready")
        DesktopUpdateDiagnostics.log(
            operation,
            "stage=mac-helper-prepared current=$bundle package=$packageFile backup=$backup " +
                "target=$targetVersion sha256=${verifiedHash.lowercase()}",
        )
        return DesktopPreparedUpdate(
            operation,
            listOf(
                "/bin/sh", helper.toString(),
                ProcessHandle.current().pid().toString(),
                bundle.toString(), packageFile.toString(), backup.toString(),
                ready.toString(), token, targetVersion, operation.toString(), verifiedHash.lowercase(),
            ),
            temporary,
        )
    }
}
