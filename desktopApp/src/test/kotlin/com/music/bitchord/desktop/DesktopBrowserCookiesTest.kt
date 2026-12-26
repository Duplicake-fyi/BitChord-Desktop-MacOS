package com.music.bitchord.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopBrowserCookiesTest {
    @Test
    fun `recognises a YouTube signing cookie`() {
        assertTrue(DesktopBrowserCookies.hasSigningSecret("SID=x; __Secure-3PAPISID=secret; other=y"))
        assertFalse(DesktopBrowserCookies.hasSigningSecret("SID=x; other=y"))
    }
}
