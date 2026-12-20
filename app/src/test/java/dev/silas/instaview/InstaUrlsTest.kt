package dev.silas.instaview

import dev.silas.instaview.InstaUrls.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstaUrlsTest {

    @Test
    fun `recognises instagram hosts`() {
        assertTrue(InstaUrls.isInstagram("https://www.instagram.com/p/ABC123/"))
        assertTrue(InstaUrls.isInstagram("https://instagram.com/reel/xyz"))
        assertTrue(InstaUrls.isInstagram("http://instagr.am/p/ABC"))
        assertFalse(InstaUrls.isInstagram("https://notinstagram.com/p/ABC"))
        assertFalse(InstaUrls.isInstagram("https://example.com/?u=instagram.com"))
    }

    @Test
    fun `clean drops tracking params and normalises host`() {
        assertEquals(
            "https://www.instagram.com/p/ABC123/",
            InstaUrls.clean("https://instagram.com/p/ABC123/?igsh=MTc4MmM1YmI2Ng=="),
        )
        assertEquals(
            "https://www.instagram.com/reel/XyZ/?hl=de",
            InstaUrls.clean("http://m.instagram.com/reel/XyZ/?utm_source=ig_web_copy_link&hl=de&igshid=abc"),
        )
        assertEquals("https://www.instagram.com/", InstaUrls.clean("https://instagr.am"))
        assertEquals("https://example.com/?igsh=1", InstaUrls.clean("https://example.com/?igsh=1"))
    }

    @Test
    fun `embed url for posts reels and tv`() {
        assertEquals(
            "https://www.instagram.com/p/ABC123/embed/captioned/",
            InstaUrls.embedUrl("https://www.instagram.com/p/ABC123/"),
        )
        assertEquals(
            "https://www.instagram.com/reel/C_x-1/embed/captioned/",
            InstaUrls.embedUrl("https://www.instagram.com/reels/C_x-1/"),
        )
        assertEquals(
            "https://www.instagram.com/p/ABC/embed/captioned/",
            InstaUrls.embedUrl("https://www.instagram.com/someuser/p/ABC/"),
        )
        assertNull(InstaUrls.embedUrl("https://www.instagram.com/someuser/"))
        assertNull(InstaUrls.embedUrl("https://www.instagram.com/"))
    }

    @Test
    fun `classify blocks app and store redirects`() {
        assertEquals(Action.BLOCK, InstaUrls.classify("intent://instagram.com/p/x#Intent;package=com.instagram.android;end"))
        assertEquals(Action.BLOCK, InstaUrls.classify("market://details?id=com.instagram.android"))
        assertEquals(Action.BLOCK, InstaUrls.classify("instagram://media?id=1"))
        assertEquals(Action.BLOCK, InstaUrls.classify("https://play.google.com/store/apps/details?id=com.instagram.android"))
    }

    @Test
    fun `classify keeps instagram in app and sends other sites out`() {
        assertEquals(Action.LOAD_IN_APP, InstaUrls.classify("https://www.instagram.com/accounts/login/"))
        assertEquals(Action.LOAD_IN_APP, InstaUrls.classify("https://scontent.cdninstagram.com/v/t51/x.jpg"))
        assertEquals(Action.LOAD_IN_APP, InstaUrls.classify("https://l.instagram.com/?u=https%3A%2F%2Fexample.com"))
        assertEquals(Action.OPEN_EXTERNALLY, InstaUrls.classify("https://example.com/article"))
    }

    @Test
    fun `extracts link from shared text`() {
        assertEquals(
            "https://www.instagram.com/reel/ABC/?igsh=xyz",
            InstaUrls.extractFromText("Schau mal: https://www.instagram.com/reel/ABC/?igsh=xyz."),
        )
        assertNull(InstaUrls.extractFromText("https://example.com only"))
    }
}
