package com.music.bitchord.desktop

import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Interactive browser sign-in: a real browser window with its own temporary profile, never
 * the listener's everyday profile and never an embedded WebView that Google may block.
 *
 * Chromium (Chrome, Edge, Brave, Vivaldi, Chromium) signs in normally with remote
 * debugging off; once the user closes that window, the same profile is briefly reopened
 * headlessly with loopback debugging so Chrome can hand over its completed cookie jar.
 * Firefox-family browsers (Firefox, Zen, LibreWolf, Waterfox) use their own profile
 * argument and an unencrypted `cookies.sqlite`, so the session can be read directly after
 * the window closes.
 *
 * On macOS the default-browser flow ([openDefaultAndWait]) opens the system browser and
 * watches the installed profiles for a signed-in YouTube Music session instead of asking
 * the listener to paste a cookie.
 */
internal object DesktopBrowserSignIn {
    enum class Family { CHROMIUM, FIREFOX }

    data class Browser(
        val name: String,
        val executable: Path,
        val family: Family = Family.CHROMIUM,
    ) {
        val label: String get() = "Sign in with $name"
    }

    data class Captured(val cookie: String, val sourceProfile: String?, val label: String)

    internal const val DEFAULT_BROWSER_BUSY = "Waiting for browser sign-in…"

    private val json = Json { ignoreUnknownKeys = true }

    /** Every browser installed on this machine that can host the interactive sign-in flow. */
    fun installed(): List<Browser> = when {
        DesktopPlatform.isMac -> macBrowsers()
        DesktopPlatform.isWindows -> listOfNotNull(windowsPreferred())
        else -> emptyList()
    }

    /** The first installed browser we can use for the interactive path. */
    fun preferred(): Browser? = installed().firstOrNull()

    /** Opens [browser] for YouTube Music sign-in, then captures the finished session. */
    suspend fun capture(browser: Browser): String = when (browser.family) {
        Family.CHROMIUM -> captureChromium(browser, YOUTUBE_START_URL) { header ->
            header.takeIf(DesktopBrowserCookies::hasSigningSecret)
        } ?: error("Chrome did not contain a signed-in YouTube session. Try again and close ${browser.name} only after YouTube Music has opened.")
        Family.FIREFOX -> captureFirefox(browser, YOUTUBE_START_URL, "%youtube.com") { header ->
            header.takeIf(DesktopBrowserCookies::hasSigningSecret)
        } ?: error("${browser.name} did not contain a signed-in YouTube session. Try again and close it only after YouTube Music has opened.")
    }

    /** Opens [browser] for Spotify sign-in, then captures the `sp_dc` cookie. */
    suspend fun captureSpotify(browser: Browser): String = when (browser.family) {
        Family.CHROMIUM -> captureChromium(browser, SPOTIFY_START_URL) { header ->
            spotifyDc(header)
        } ?: error("Chrome did not contain a signed-in Spotify session. Try again and close ${browser.name} only after open.spotify.com has loaded.")
        Family.FIREFOX -> captureFirefox(browser, SPOTIFY_START_URL, "%spotify.com") { header ->
            spotifyDc(header)
        } ?: error("${browser.name} did not contain a signed-in Spotify session. Try again and close it only after open.spotify.com has loaded.")
    }

    /**
     * macOS default-browser sign-in: open YouTube Music in whatever browser the listener
     * already uses, then poll installed profiles until one holds a signed-in session.
     * Firefox/Zen cookies are readable directly; Chromium cookies are decrypted through
     * the login Keychain (macOS may ask once for permission).
     */
    suspend fun openDefaultAndWait(): Captured = withContext(kotlinx.coroutines.Dispatchers.IO) {
        DesktopExternalLinks.open(YOUTUBE_START_URL)
            .onFailure { error("Could not open your browser: ${it.message}") }
        val deadline = System.nanoTime() + DEFAULT_BROWSER_WAIT_MS * 1_000_000L
        var lastReason: String? = null
        while (System.nanoTime() < deadline) {
            for (profile in DesktopBrowserCookies.profiles()) {
                when (val found = DesktopBrowserCookies.read(profile)) {
                    is DesktopBrowserCookies.Result.Session ->
                        return@withContext Captured(found.cookie, profile.database.toString(), profile.label)
                    is DesktopBrowserCookies.Result.Unavailable -> lastReason = found.reason
                    DesktopBrowserCookies.Result.SignedOut -> Unit
                }
            }
            delay(DEFAULT_BROWSER_POLL_MS)
        }
        val clue = lastReason?.let { " A browser profile could not be read: $it." }.orEmpty()
        error("No signed-in browser session was found. Finish signing in at music.youtube.com in your browser and keep it open, or use the in-app sign-in.$clue")
    }

    private fun spotifyDc(header: String): String? = header.split(';')
        .map(String::trim)
        .firstOrNull { it.substringBefore('=') == SPOTIFY_COOKIE }
        ?.substringAfter('=')
        ?.takeIf(String::isNotBlank)

    private suspend fun captureChromium(
        browser: Browser,
        startUrl: String,
        extract: (String) -> String?,
    ): String? = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val profile = profileDirectory(browser)
        Files.createDirectories(profile)
        val portFile = profile.resolve(DEVTOOLS_ACTIVE_PORT)
        Files.deleteIfExists(portFile)

        var signInProcess: Process? = launch(
            browser,
            profile,
            "--disable-background-mode",
            "--no-first-run",
            "--no-default-browser-check",
            "--new-window",
            startUrl,
        )
        var captureProcess: Process? = null
        var cdp: DevTools? = null
        try {
            // Google sees an ordinary browser launch here. The close is the listener's explicit
            // signal that login is finished and the cookie database has been flushed to disk.
            while (signInProcess?.isAlive == true) delay(BROWSER_CLOSE_POLL_MS)
            signInProcess = null
            Files.deleteIfExists(portFile)

            val readerProcess = launch(
                browser,
                profile,
                "--headless=new",
                "--disable-background-mode",
                "--remote-debugging-port=0",
                "--remote-debugging-address=127.0.0.1",
                "about:blank",
            )
            captureProcess = readerProcess
            val endpoint = waitForEndpoint(portFile, readerProcess)
            cdp = DevTools(endpoint)
            repeat(CAPTURE_POLLS) {
                val header = cdp.cookieHeader()
                extract(header)?.let { return@withContext it }
                delay(POLL_INTERVAL_MS)
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            cdp?.closeBrowser()
            signInProcess?.stop()
            captureProcess?.stop()
        }
    }

    private suspend fun captureFirefox(
        browser: Browser,
        startUrl: String,
        hostPattern: String,
        extract: (String) -> String?,
    ): String? = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val folder = profileDirectory(browser)
        Files.createDirectories(folder)
        var process: Process? = launchFirefox(browser, folder, startUrl)
        try {
            // The listener closes the browser window when sign-in is finished.
            while (process?.isAlive == true) delay(BROWSER_CLOSE_POLL_MS)
            process = null
            val profile = DesktopBrowserCookies.Profile(
                browser = browser.name,
                profile = "Sign-in window",
                family = DesktopBrowserCookies.Family.FIREFOX,
                database = folder.resolve("cookies.sqlite"),
            )
            repeat(CAPTURE_POLLS) {
                val found = DesktopBrowserCookies.readFor(profile, hostPattern)
                if (found is DesktopBrowserCookies.Result.Session) {
                    extract(found.cookie)?.let { return@withContext it }
                }
                delay(POLL_INTERVAL_MS)
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            process?.stop()
        }
    }

    private fun profileDirectory(browser: Browser): Path = if (DesktopPlatform.isMac) {
        DesktopPaths.data.resolve("Browser Sign In").resolve(browser.name)
    } else {
        environmentPath("LOCALAPPDATA", "AppData/Local")
            .resolve("BitChord")
            .resolve("Browser Sign In")
            .resolve(browser.name)
    }

    private fun launch(browser: Browser, profile: Path, vararg arguments: String): Process =
        ProcessBuilder(
            browser.executable.toString(),
            "--user-data-dir=${profile.toAbsolutePath()}",
            *arguments,
        )
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

    private fun launchFirefox(browser: Browser, profile: Path, url: String): Process =
        ProcessBuilder(
            browser.executable.toString(),
            "-profile", profile.toAbsolutePath().toString(),
            "-no-remote",
            "-new-instance",
            url,
        )
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

    private fun Process.stop() {
        descendants().forEach { child -> runCatching { child.destroy() } }
        runCatching { destroy() }
    }

    private suspend fun waitForEndpoint(portFile: Path, process: Process): URI {
        repeat(STARTUP_POLLS) {
            val lines = runCatching { Files.readAllLines(portFile) }.getOrNull()
            if (lines != null && lines.size >= 2) {
                val port = lines[0].trim().toIntOrNull()
                val path = lines[1].trim()
                if (port != null && path.startsWith("/")) return URI("ws://127.0.0.1:$port$path")
            }
            if (!process.isAlive) error("The browser closed before the sign-in page opened.")
            delay(STARTUP_POLL_MS)
        }
        error("Could not connect to the browser's sign-in profile. Close its other sign-in window and try again.")
    }

    private fun macBrowsers(): List<Browser> {
        val home = Paths.get(System.getProperty("user.home"))
        val roots = listOf(Path.of("/Applications"), home.resolve("Applications"))
        data class Spec(val name: String, val app: String, val executable: String, val family: Family)
        val specs = listOf(
            Spec("Chrome", "Google Chrome.app", "Google Chrome", Family.CHROMIUM),
            Spec("Edge", "Microsoft Edge.app", "Microsoft Edge", Family.CHROMIUM),
            Spec("Brave", "Brave Browser.app", "Brave Browser", Family.CHROMIUM),
            Spec("Vivaldi", "Vivaldi.app", "Vivaldi", Family.CHROMIUM),
            Spec("Chromium", "Chromium.app", "Chromium", Family.CHROMIUM),
            Spec("Firefox", "Firefox.app", "firefox", Family.FIREFOX),
            Spec("Zen", "Zen.app", "zen", Family.FIREFOX),
            Spec("LibreWolf", "LibreWolf.app", "librewolf", Family.FIREFOX),
            Spec("Waterfox", "Waterfox.app", "waterfox", Family.FIREFOX),
        )
        return specs.mapNotNull { spec ->
            roots.asSequence()
                .map { it.resolve(spec.app).resolve("Contents/MacOS").resolve(spec.executable) }
                .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
                ?.let { Browser(spec.name, it, spec.family) }
        }
    }

    private fun windowsPreferred(): Browser? {
        val local = environmentPath("LOCALAPPDATA", "AppData/Local")
        val programFiles = System.getenv("ProgramFiles")?.let(Paths::get)
        val programFilesX86 = System.getenv("ProgramFiles(x86)")?.let(Paths::get)
        return listOfNotNull(
            candidate("Chrome", local.resolve("Google/Chrome/Application/chrome.exe")),
            programFiles?.resolve("Google/Chrome/Application/chrome.exe")?.let { candidate("Chrome", it) },
            programFilesX86?.resolve("Google/Chrome/Application/chrome.exe")?.let { candidate("Chrome", it) },
            candidate("Edge", local.resolve("Microsoft/Edge/Application/msedge.exe")),
            programFiles?.resolve("Microsoft/Edge/Application/msedge.exe")?.let { candidate("Edge", it) },
            programFilesX86?.resolve("Microsoft/Edge/Application/msedge.exe")?.let { candidate("Edge", it) },
            candidate("Brave", local.resolve("BraveSoftware/Brave-Browser/Application/brave.exe")),
            candidate("Vivaldi", local.resolve("Vivaldi/Application/vivaldi.exe")),
        ).firstOrNull()
    }

    private fun candidate(name: String, path: Path): Browser? =
        path.takeIf(Files::isRegularFile)?.let { Browser(name, it, Family.CHROMIUM) }

    private fun environmentPath(variable: String, fallback: String): Path =
        System.getenv(variable)?.takeIf(String::isNotBlank)?.let(Paths::get)
            ?: Paths.get(System.getProperty("user.home")).resolve(fallback)

    /** A minimal request/response client for the browser-level Chrome DevTools Protocol socket. */
    private class DevTools(endpoint: URI) : WebSocket.Listener {
        private val sequence = AtomicInteger()
        private val waiting = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
        private val text = StringBuilder()
        private val socket: WebSocket = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build()
            .newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .buildAsync(endpoint, this)
            .get(10, TimeUnit.SECONDS)

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            text.append(data)
            if (last) {
                val message = runCatching { json.parseToJsonElement(text.toString()).jsonObject }.getOrNull()
                text.setLength(0)
                val id = message?.get("id")?.jsonPrimitive?.content?.toIntOrNull()
                if (id != null) waiting.remove(id)?.complete(message)
            }
            webSocket.request(1)
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            waiting.values.forEach { it.completeExceptionally(error) }
            waiting.clear()
        }

        fun command(method: String): JsonObject {
            val id = sequence.incrementAndGet()
            val response = CompletableFuture<JsonObject>()
            waiting[id] = response
            val request = buildJsonObject {
                put("id", id)
                put("method", method)
            }
            try {
                socket.sendText(request.toString(), true).get(10, TimeUnit.SECONDS)
                val message = response.get(10, TimeUnit.SECONDS)
                message["error"]?.let { error(it.toString()) }
                return message
            } finally {
                waiting.remove(id)
            }
        }

        fun cookieHeader(): String {
            val cookies = command("Storage.getCookies")["result"]
                ?.jsonObject
                ?.get("cookies")
                ?.jsonArray
                .orEmpty()
            val jar = LinkedHashMap<String, String>()
            cookies.forEach { element ->
                val cookie = element.jsonObject
                val domain = cookie["domain"]?.jsonPrimitive?.content.orEmpty().removePrefix(".")
                val wanted = domain == "youtube.com" || domain.endsWith(".youtube.com") ||
                    domain == "spotify.com" || domain.endsWith(".spotify.com")
                if (!wanted) return@forEach
                val name = cookie["name"]?.jsonPrimitive?.content.orEmpty()
                val value = cookie["value"]?.jsonPrimitive?.content.orEmpty()
                if (name.isNotBlank() && value.isNotBlank()) jar[name] = value
            }
            return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun closeBrowser() {
            val request = buildJsonObject {
                put("id", sequence.incrementAndGet())
                put("method", "Browser.close")
            }
            runCatching { socket.sendText(request.toString(), true).get(2, TimeUnit.SECONDS) }
            runCatching { socket.abort() }
        }
    }

    private const val YOUTUBE_START_URL = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true" +
        "&continue=https%3A%2F%2Fmusic.youtube.com%2F"
    private const val SPOTIFY_START_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
    private const val SPOTIFY_COOKIE = "sp_dc"
    private const val DEVTOOLS_ACTIVE_PORT = "DevToolsActivePort"
    private const val STARTUP_POLLS = 200
    private const val STARTUP_POLL_MS = 100L
    private const val BROWSER_CLOSE_POLL_MS = 250L
    private const val CAPTURE_POLLS = 15
    private const val POLL_INTERVAL_MS = 1_000L
    private const val DEFAULT_BROWSER_WAIT_MS = 5 * 60 * 1_000L
    private const val DEFAULT_BROWSER_POLL_MS = 2_000L
}
