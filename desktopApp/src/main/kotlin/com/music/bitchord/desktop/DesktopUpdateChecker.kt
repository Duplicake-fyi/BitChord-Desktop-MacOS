package com.music.bitchord.desktop

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.json.*
import kotlinx.coroutines.delay

/** Official release discovery shared by startup, Settings and downloads. */
internal object DesktopUpdateChecker {
    val currentVersion: String = System.getProperty("bitchord.version") ?: "1.8-beta1"
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 15_000; connectTimeoutMillis = 10_000 }
    }

    internal fun isNewer(latest: String, current: String): Boolean {
        val left = DesktopUpdateVersion.parse(latest) ?: return false
        val right = DesktopUpdateVersion.parse(current) ?: return false
        return left > right
    }

    enum class Channel { STABLE, PREVIEW }
    data class Asset(val name: String, val url: String, val size: Long, val sha256: String?)
    data class Release(val version: String, val url: String, val notes: String, val preview: Boolean,
        val asset: Asset?, val manifest: Asset?)

    internal fun retryableReleaseStatus(status: Int): Boolean = status in setOf(502, 503, 504)

    /** Releases for the macOS port come from the port repository; other desktops keep upstream. */
    val releaseRepository: String get() = if (DesktopPlatform.isMac) MACOS_REPOSITORY else REPOSITORY

    suspend fun discover(channel: Channel, installation: UpdateInstallation): Release? {
        check(DesktopUpdateVersion.parse(currentVersion) != null) { "This development version cannot be compared automatically. Use the official release page." }
        val repository = releaseRepository
        repeat(3) { attempt ->
            val response = http.get("https://api.github.com/repos/$repository/releases?per_page=100") {
                header("Accept", "application/vnd.github+json")
                header("User-Agent", if (DesktopPlatform.isMac) "BitChord-Desktop-MacOS-updater" else "BitChord-Desktop-Revived-updater")
            }
            val status = response.status.value
            check(status !in setOf(403, 429) || response.headers["X-RateLimit-Remaining"] != "0") {
                "GitHub update rate limit reached. Try again after the limit resets."
            }
            if (response.status.isSuccess()) {
                return selectRelease(response.bodyAsText(), channel, installation, currentVersion, repository)
            }
            if (attempt == 2 || !retryableReleaseStatus(status)) {
                error("Update service returned HTTP $status. Try again later.")
            }
            // A 502/503/504 may be a transient upstream gateway failure.
            // Drain the small error response before reopening the connection.
            response.bodyAsText()
            delay(1_000L * (attempt + 1))
        }
        error("Update service is unavailable. Try again later.")
    }

    internal fun selectRelease(
        body: String,
        channel: Channel,
        installation: UpdateInstallation,
        current: String,
        repository: String = REPOSITORY,
    ): Release? {
        val releases = json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            fun value(key: String) = obj[key]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tag = value("tag_name")
            val version = tag.removePrefix("v")
            val parsed = DesktopUpdateVersion.parse(version) ?: return@mapNotNull null
            val preview = value("prerelease") == "true" || parsed.pre.isNotEmpty()
            if (value("draft") == "true" || (preview && channel == Channel.STABLE) || !isNewer(version, current)) return@mapNotNull null
            val url = value("html_url")
            if (!officialReleaseUrl(url, repository) || java.net.URI(url).rawPath != "/$repository/releases/tag/$tag") return@mapNotNull null
            val assets = obj["assets"]?.jsonArray.orEmpty().mapNotNull { item ->
                val a = item as? JsonObject ?: return@mapNotNull null
                fun field(key: String) = a[key]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = field("name"); val download = field("browser_download_url")
                if (field("state") != "uploaded" || !assetBelongsToRelease(url, download) ||
                    !download.endsWith("/" + name) || !Regex("[A-Za-z0-9._-]+").matches(name)) return@mapNotNull null
                Asset(name, download, field("size").toLongOrNull() ?: 0,
                    field("digest").removePrefix("sha256:").takeIf { field("digest").startsWith("sha256:") && it.matches(Regex("[a-fA-F0-9]{64}")) })
            }
            val expected = installation.format.suffix?.let { "BitChord-$version$it" }
            val asset = assets.filter { it.name == expected && it.size > 0 }.singleOrNull()
            Release(version, url, value("body").take(32_000), preview, asset,
                assets.filter { it.name == "SHA256SUMS" && it.size in 1..262144 }.singleOrNull())
        }
        // Prefer a release matching this distribution; never cross-fallback to another format.
        return releases.filter { installation.format.suffix == null || it.asset != null }
            .maxByOrNull { DesktopUpdateVersion.parse(it.version)!! }
            ?: releases.maxByOrNull { DesktopUpdateVersion.parse(it.version)!! }
    }

    const val REPOSITORY = "Bntagaaa/BitChord-Desktop-Revived"
    const val MACOS_REPOSITORY = "futura-technologies/BitChord-Desktop-MacOS"
    private val officialRepositories = setOf(REPOSITORY, MACOS_REPOSITORY)

    private fun repositoryForPath(path: String, section: String): String? {
        val marker = "/releases/$section/"
        val repo = path.removePrefix("/").substringBefore(marker, "")
        return repo.takeIf { it in officialRepositories && path.startsWith("/$it$marker") }
    }

    internal fun officialReleaseUrl(url: String, repository: String? = null): Boolean = runCatching {
        val uri = java.net.URI(url)
        val allowed = repository?.let { setOf(it) } ?: officialRepositories
        val matched = allowed.firstOrNull { uri.rawPath.startsWith("/$it/releases/tag/") } ?: return false
        val tag = uri.rawPath.removePrefix("/$matched/releases/tag/")
        uri.scheme == "https" && uri.host == "github.com" && uri.port == -1 && uri.userInfo == null &&
            tag.isNotBlank() && !tag.contains('/') &&
            !uri.rawPath.contains("..") && !uri.rawPath.contains('%') && uri.query == null && uri.fragment == null
    }.getOrDefault(false)

    internal fun assetBelongsToRelease(releaseUrl: String, assetUrl: String): Boolean = runCatching {
        val repository = repositoryForPath(java.net.URI(releaseUrl).rawPath, "tag") ?: return false
        officialReleaseUrl(releaseUrl, repository) && officialAssetUrl(assetUrl, repository) &&
            java.net.URI(assetUrl).rawPath.substringBeforeLast('/') ==
            java.net.URI(releaseUrl).rawPath.replace("/releases/tag/", "/releases/download/")
    }.getOrDefault(false)

    internal fun officialAssetUrl(url: String, repository: String? = null): Boolean = runCatching {
        val uri = java.net.URI(url)
        val allowed = repository?.let { setOf(it) } ?: officialRepositories
        val matched = allowed.firstOrNull { uri.rawPath.startsWith("/$it/releases/download/") } ?: return false
        val parts = uri.rawPath.removePrefix("/$matched/releases/download/").split('/')
        uri.scheme == "https" && uri.host == "github.com" && uri.port == -1 && uri.userInfo == null &&
            parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank() &&
            !uri.rawPath.contains("..") && !uri.rawPath.contains('%') && uri.query == null && uri.fragment == null
    }.getOrDefault(false)
}
