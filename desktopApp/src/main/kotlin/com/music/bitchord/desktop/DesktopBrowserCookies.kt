package com.music.bitchord.desktop

/**
 * Validation for a manually pasted YouTube Music `Cookie` header. BitChord does not read,
 * decrypt, copy from, or launch other browsers; sign-in happens only in the in-app sign-in
 * window (or by manually pasting a cookie header).
 */
internal object DesktopBrowserCookies {
    /** Whether a jar can actually sign a request. */
    fun hasSigningSecret(cookie: String): Boolean = cookie.split(';').any { entry ->
        entry.substringBefore('=').trim() in SIGNING_COOKIES &&
            entry.substringAfter('=', "").trim().isNotEmpty()
    }

    private val SIGNING_COOKIES = setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")
}
