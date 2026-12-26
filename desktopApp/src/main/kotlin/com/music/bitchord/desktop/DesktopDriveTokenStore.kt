package com.music.bitchord.desktop

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.prefs.Preferences

/** Only the platform-protected backend may persist refresh tokens. */
internal class DesktopDriveTokenStore(private val backend: Backend?) {
    interface Backend {
        fun put(key: String, token: String): Boolean
        fun get(key: String): String?
        fun remove(key: String): Boolean
    }

    private val session = mutableMapOf<String, String>()
    // Never read a stale persistent value after replacement or logout failed.
    private val suppressed = mutableSetOf<String>()

    @Synchronized
    fun put(key: String, token: String) {
        require(token.isNotBlank())
        session.remove(key)
        val persisted = runCatching { backend?.put(key, token) == true }.getOrDefault(false)
        if (persisted) {
            suppressed.remove(key)
        } else {
            suppressed.add(key)
            runCatching { backend?.remove(key) }
            session[key] = token
        }
    }

    @Synchronized
    fun get(key: String): String? =
        session[key] ?: if (key in suppressed) null else
            runCatching { backend?.get(key) }.getOrNull()?.takeIf(String::isNotBlank)

    @Synchronized
    fun isSessionOnly(key: String): Boolean = key in session

    @Synchronized
    fun remove(key: String) {
        session.remove(key)
        suppressed.add(key)
        runCatching { backend?.remove(key) }
    }

    companion object {
        private const val LEGACY_PREFIX = "drive_refresh_token_fallback_"
        private const val LEGACY_NODE = "com.music.bitchord.desktop/drive-auth"
        private const val SERVICE = "bitchord-drive-v2"

        fun platform(): DesktopDriveTokenStore {
            val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            val backend = when {
                os.startsWith("windows") -> runCatching {
                    WindowsDpapiBackend(Preferences.userRoot().node("$LEGACY_NODE/dpapi-v2"))
                }.getOrNull()
                os.contains("linux") -> LinuxKeyringBackend
                os.startsWith("mac") || os.startsWith("darwin") -> runCatching { MacFileBackend() }.getOrNull()
                else -> null
            }
            return DesktopDriveTokenStore(backend)
        }

        /** Do not read, migrate, log, or re-use any old unencrypted token. */
        fun purgeLegacy(prefs: Preferences): Boolean = runCatching {
            prefs.keys().filter { it.startsWith(LEGACY_PREFIX) }.forEach(prefs::remove)
            prefs.flush()
            true
        }.getOrDefault(false)

        fun purgeLegacyOnDisk(): Boolean = runCatching {
            purgeLegacy(Preferences.userRoot().node(LEGACY_NODE))
        }.getOrDefault(false)

        /** Hash client + verified account to stay within Preferences key-length limits. */
        fun key(clientId: String, account: String): String = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                (clientId + "\u0000" + account.trim().lowercase(Locale.ROOT))
                    .toByteArray(StandardCharsets.UTF_8),
            ),
        )

        /**
         * macOS has no platform-protected token store without Keychain/security-framework
         * integration. Store each refresh token as a user-only (0600) file inside a 0700
         * directory under Application Support instead.
         */
        private class MacFileBackend : Backend {
            private val directory: Path = DesktopPaths.data.resolve("credentials/drive-tokens")

            private fun ensureDir() {
                Files.createDirectories(directory)
                runCatching {
                    Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
                }
            }

            private fun fileFor(key: String): Path {
                // Keys are SHA-256 hex from key(); keep only safe characters defensively.
                val safe = key.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(128)
                require(safe.isNotEmpty()) { "Invalid credential key" }
                return directory.resolve("$safe.token")
            }

            override fun put(key: String, token: String): Boolean = runCatching {
                ensureDir()
                val file = fileFor(key)
                Files.write(
                    file,
                    token.toByteArray(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                )
                runCatching { Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")) }
                get(key) == token
            }.getOrDefault(false)

            override fun get(key: String): String? = runCatching {
                val file = fileFor(key)
                if (!Files.isRegularFile(file)) return@runCatching null
                val token = Files.readAllBytes(file).toString(StandardCharsets.UTF_8)
                token.takeIf(String::isNotBlank)
            }.getOrNull()

            override fun remove(key: String): Boolean = runCatching {
                Files.deleteIfExists(fileFor(key))
                true
            }.getOrDefault(false)
        }

        private object LinuxKeyringBackend : Backend {
            private fun attrs(key: String) = mapOf("service" to SERVICE, "account" to key)

            override fun put(key: String, token: String): Boolean {
                val bytes = token.toByteArray(StandardCharsets.UTF_8)
                try {
                    if (!DesktopSecretStore.store("BitChord Google Drive", attrs(key), bytes)) return false
                    // CreateItem may return a pending unlock prompt rather than a stored item.
                    return get(key) == token
                } finally {
                    bytes.fill(0)
                }
            }

            override fun get(key: String): String? {
                val bytes = DesktopSecretStore.lookup(attrs(key)) ?: return null
                return try {
                    bytes.toString(StandardCharsets.UTF_8)
                } finally {
                    bytes.fill(0)
                }
            }

            override fun remove(key: String): Boolean = DesktopSecretStore.remove(attrs(key))
        }
    }
}

/** Windows DPAPI binds the encrypted blob to the current Windows user, not the machine. */
internal class WindowsDpapiBackend(private val prefs: Preferences) : DesktopDriveTokenStore.Backend {
    private val flags = WinCrypt.CRYPTPROTECT_UI_FORBIDDEN

    override fun put(key: String, token: String): Boolean {
        val bytes = token.toByteArray(StandardCharsets.UTF_8)
        val encrypted = try {
            Crypt32Util.cryptProtectData(bytes, key.toByteArray(StandardCharsets.UTF_8), flags, "BitChord Google Drive", null)
        } finally {
            bytes.fill(0)
        }
        // No plaintext value is ever passed to Preferences.
        prefs.putByteArray(key, encrypted)
        prefs.flush()
        return get(key) == token
    }

    override fun get(key: String): String? {
        val encrypted = prefs.getByteArray(key, null) ?: return null
        val bytes = Crypt32Util.cryptUnprotectData(encrypted, key.toByteArray(StandardCharsets.UTF_8), flags, null)
        return try {
            bytes.toString(StandardCharsets.UTF_8)
        } finally {
            bytes.fill(0)
        }
    }

    override fun remove(key: String): Boolean {
        prefs.remove(key)
        prefs.flush()
        return true
    }
}
