package com.music.bitchord.desktop

import com.music.bitchord.desktop.secrets.SecretServiceApi
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.types.Variant
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/** The platform's own password store, for the credentials this app holds. */
internal object DesktopSecretStore {

    /** Plain-text transport. */
    private const val PLAIN = "plain"

    private const val DEFAULT_COLLECTION = "/org/freedesktop/secrets/aliases/default"

    /** Runs [block] with an open Secret Service session, or returns null. */
    private fun <T> withService(
        block: (DBusConnection, SecretServiceApi.Service, DBusPath) -> T?,
    ): T? = runCatching {
        DBusConnectionBuilder.forSessionBus().withShared(false).build().use { connection ->
            val service = connection.getRemoteObject(
                SecretServiceApi.BUS_NAME,
                SecretServiceApi.SERVICE_PATH,
                SecretServiceApi.Service::class.java,
            )
            val session = service.OpenSession(PLAIN, Variant("")).session
            block(connection, service, session)
        }
    }.getOrElse {
        DesktopTrackLog.log("secret store unavailable: ${it.message}")
        null
    }

    /**
     * macOS has no platform password store without Keychain/security-framework bindings, so
     * secrets are kept as user-only (0600) files inside a 0700 directory under Application
     * Support. Keys are derived from the attribute map, matching the Secret Service attributes.
     */
    private object MacFileBackend {
        private val directory: Path = DesktopPaths.credentials.resolve("secrets")

        private fun keyFor(attributes: Map<String, String>): String {
            val canonical = attributes.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
            return MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private fun fileFor(attributes: Map<String, String>): Path =
            directory.resolve(keyFor(attributes) + ".secret")

        private fun ensureDirectory() {
            Files.createDirectories(directory)
            runCatching {
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
            }
        }

        fun lookup(attributes: Map<String, String>): ByteArray? = runCatching {
            val file = fileFor(attributes)
            if (!Files.isRegularFile(file)) null else Files.readAllBytes(file)
        }.getOrNull()

        fun store(attributes: Map<String, String>, secret: ByteArray): Boolean = runCatching {
            ensureDirectory()
            val target = fileFor(attributes)
            val partial = Files.createTempFile(directory, "secret.", ".partial")
            try {
                runCatching {
                    Files.setPosixFilePermissions(partial, PosixFilePermissions.fromString("rw-------"))
                }
                Files.write(partial, secret, StandardOpenOption.TRUNCATE_EXISTING)
                Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
                runCatching {
                    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"))
                }
            } finally {
                runCatching { Files.deleteIfExists(partial) }
            }
            lookup(attributes)?.contentEquals(secret) == true
        }.getOrDefault(false)

        fun remove(attributes: Map<String, String>): Boolean = runCatching {
            Files.deleteIfExists(fileFor(attributes))
            true
        }.getOrDefault(false)
    }

    /** The first secret stored under [attributes], as bytes. */
    fun lookup(attributes: Map<String, String>): ByteArray? =
        if (DesktopPlatform.isMac) MacFileBackend.lookup(attributes) else linuxLookup(attributes)

    private fun linuxLookup(attributes: Map<String, String>): ByteArray? = withService { _, service, session ->
        val found = service.SearchItems(attributes)
        val items = buildList {
            addAll(found.unlocked)
            if (found.locked.isNotEmpty()) {
                runCatching { service.Unlock(found.locked) }.getOrNull()?.let { addAll(it.unlocked) }
            }
        }
        if (items.isEmpty()) return@withService null
        service.GetSecrets(items, session).values.firstOrNull()?.value
    }

    /** Stores [secret] under [attributes], replacing whatever was there. */
    fun store(label: String, attributes: Map<String, String>, secret: ByteArray): Boolean =
        if (DesktopPlatform.isMac) MacFileBackend.store(attributes, secret) else linuxStore(label, attributes, secret)

    private fun linuxStore(label: String, attributes: Map<String, String>, secret: ByteArray): Boolean =
        withService { connection, service, session ->
            val collection = runCatching { service.ReadAlias("default")?.path }
                .getOrNull()
                ?.takeIf { it.isNotBlank() && it != "/" }
                ?: DEFAULT_COLLECTION
            val properties = mapOf<String, Variant<*>>(
                "org.freedesktop.Secret.Item.Label" to Variant(label),
                "org.freedesktop.Secret.Item.Attributes" to Variant(attributes, "a{ss}"),
            )
            val item = connection.getRemoteObject(
                SecretServiceApi.BUS_NAME,
                collection,
                SecretServiceApi.Collection::class.java,
            )
            item.CreateItem(
                properties,
                SecretServiceApi.Secret(session, ByteArray(0), secret, "text/plain; charset=utf8"),
                true,
            )
            true
        } ?: false

    /** Forgets everything stored under [attributes]. */
    fun remove(attributes: Map<String, String>): Boolean =
        if (DesktopPlatform.isMac) MacFileBackend.remove(attributes) else linuxRemove(attributes)

    private fun linuxRemove(attributes: Map<String, String>): Boolean = withService { connection, service, _ ->
        val found = service.SearchItems(attributes)
        (found.unlocked + found.locked).forEach { path ->
            runCatching {
                connection.getRemoteObject(
                    SecretServiceApi.BUS_NAME,
                    path.path,
                    SecretServiceApi.Item::class.java,
                ).Delete()
            }
        }
        true
    } ?: false

    /** Whether a store is actually reachable, for the settings screen to say so. */
    fun isAvailable(): Boolean = if (DesktopPlatform.isMac) true else withService { _, _, _ -> true } == true
}
