package dev.silas.socialviewer

import dev.silas.socialviewer.Sites.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SitesTest {

    @Test
    fun `manifest claims exactly the hosts in Sites`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val claimed = Regex("""android:host="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(Sites.ALL_HOSTS, claimed)
    }

    @Test
    fun `recognises handled hosts`() {
        assertEquals("Instagram", Sites.siteFor("https://www.instagram.com/p/ABC123/")?.name)
        assertEquals("TikTok", Sites.siteFor("https://vm.tiktok.com/ZMabc123/")?.name)
        assertEquals("X", Sites.siteFor("https://twitter.com/user/status/1")?.name)
        assertEquals("Reddit", Sites.siteFor("https://redd.it/abc")?.name)
        assertFalse(Sites.isHandled("https://notinstagram.com/p/ABC"))
        assertFalse(Sites.isHandled("https://example.com/?u=instagram.com"))
    }

    @Test
    fun `clean drops tracking params and normalises host`() {
        assertEquals(
            "https://www.instagram.com/p/ABC123/",
            Sites.clean("https://instagram.com/p/ABC123/?igsh=MTc4MmM1YmI2Ng=="),
        )
        assertEquals(
            "https://www.instagram.com/reel/XyZ/?hl=de",
            Sites.clean("http://m.instagram.com/reel/XyZ/?utm_source=ig_web_copy_link&hl=de&igshid=abc"),
        )
        assertEquals("https://www.instagram.com/", Sites.clean("https://instagr.am"))
        assertEquals(
            "https://www.tiktok.com/@user/video/7300000000000000000",
            Sites.clean("https://www.tiktok.com/@user/video/7300000000000000000?is_from_webapp=1&sender_device=pc&_t=8abc&_r=1"),
        )
        assertEquals("https://x.com/user/status/123", Sites.clean("https://twitter.com/user/status/123?s=20&t=abcd"))
        assertEquals(
            "https://www.reddit.com/r/kotlin/comments/abc/title/?context=3",
            Sites.clean("https://www.reddit.com/r/kotlin/comments/abc/title/?share_id=xyz&utm_medium=android_app&context=3"),
        )
        assertEquals("https://example.com/?igsh=1", Sites.clean("https://example.com/?igsh=1"))
    }

    @Test
    fun `embed urls`() {
        assertEquals(
            "https://www.instagram.com/p/ABC123/embed/captioned/",
            Sites.embedUrl("https://www.instagram.com/p/ABC123/"),
        )
        assertEquals(
            "https://www.instagram.com/reel/C_x-1/embed/captioned/",
            Sites.embedUrl("https://www.instagram.com/reels/C_x-1/"),
        )
        assertEquals(
            "https://www.instagram.com/p/ABC/embed/captioned/",
            Sites.embedUrl("https://www.instagram.com/someuser/p/ABC/"),
        )
        assertEquals(
            "https://www.tiktok.com/embed/v2/7300000000000000000",
            Sites.embedUrl("https://www.tiktok.com/@user/video/7300000000000000000"),
        )
        assertEquals(
            "https://platform.twitter.com/embed/Tweet.html?id=123&dnt=true",
            Sites.embedUrl("https://x.com/user/status/123"),
        )
        assertEquals(
            "https://www.threads.com/@user/post/Cabc/embed",
            Sites.embedUrl("https://www.threads.net/@user/post/Cabc"),
        )
        assertNull(Sites.embedUrl("https://www.instagram.com/someuser/"))
        assertNull(Sites.embedUrl("https://www.reddit.com/r/kotlin/"))
    }

    @Test
    fun `unembed maps back to the post`() {
        assertEquals("https://www.instagram.com/p/ABC/", Sites.unembed("https://www.instagram.com/p/ABC/embed/captioned/"))
        assertEquals("https://x.com/i/status/123", Sites.unembed("https://platform.twitter.com/embed/Tweet.html?id=123&dnt=true"))
        assertEquals("https://www.tiktok.com/@/video/42", Sites.unembed("https://www.tiktok.com/embed/v2/42"))
        assertEquals("https://www.threads.com/@u/post/C1", Sites.unembed("https://www.threads.com/@u/post/C1/embed"))
        assertEquals("https://x.com/home", Sites.unembed("https://x.com/home"))
    }

    @Test
    fun `classify blocks app and store redirects`() {
        assertEquals(Action.BLOCK, Sites.classify("intent://instagram.com/p/x#Intent;package=com.instagram.android;end"))
        assertEquals(Action.BLOCK, Sites.classify("market://details?id=com.instagram.android"))
        assertEquals(Action.BLOCK, Sites.classify("instagram://media?id=1"))
        assertEquals(Action.BLOCK, Sites.classify("snssdk1233://aweme/detail/1"))
        assertEquals(Action.BLOCK, Sites.classify("https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically"))
        assertEquals(Action.BLOCK, Sites.classify("https://tiktok.onelink.me/abc"))
    }

    @Test
    fun `classify keeps site domains in app and sends other sites out`() {
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://www.instagram.com/accounts/login/"))
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://scontent.cdninstagram.com/v/t51/x.jpg"))
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://l.instagram.com/?u=https%3A%2F%2Fexample.com"))
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://vm.tiktok.com/ZMabc/"))
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://t.co/abc"))
        assertEquals(Action.LOAD_IN_APP, Sites.classify("https://platform.twitter.com/embed/Tweet.html?id=1"))
        assertEquals(Action.OPEN_EXTERNALLY, Sites.classify("https://example.com/article"))
    }

    @Test
    fun `extracts link from shared text`() {
        assertEquals(
            "https://www.instagram.com/reel/ABC/?igsh=xyz",
            Sites.extractFromText("Schau mal: https://www.instagram.com/reel/ABC/?igsh=xyz."),
        )
        assertEquals("https://vm.tiktok.com/ZMabc/", Sites.extractFromText("lol https://vm.tiktok.com/ZMabc/"))
        assertNull(Sites.extractFromText("https://example.com only"))
    }
}
