package dev.silas.socialviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowsTest {

    @Test
    fun `detects profile pages per site`() {
        assertEquals(Follow("Instagram", "natgeo"), Sites.profileOf("https://www.instagram.com/natgeo/"))
        assertEquals(Follow("Instagram", "some.user_1"), Sites.profileOf("https://instagram.com/some.user_1?igsh=x"))
        assertEquals(Follow("TikTok", "@khaby.lame"), Sites.profileOf("https://www.tiktok.com/@khaby.lame"))
        assertEquals(Follow("X", "nasa"), Sites.profileOf("https://twitter.com/nasa"))
        assertEquals(Follow("Threads", "@zuck"), Sites.profileOf("https://www.threads.net/@zuck"))
        assertEquals(Follow("Reddit", "r/kotlin"), Sites.profileOf("https://www.reddit.com/r/kotlin/"))
        assertEquals(Follow("Reddit", "u/spez"), Sites.profileOf("https://old.reddit.com/user/spez"))
        assertEquals(Follow("Pinterest", "nasa"), Sites.profileOf("https://www.pinterest.com/nasa/"))
    }

    @Test
    fun `ignores non-profile pages`() {
        assertNull(Sites.profileOf("https://www.instagram.com/"))
        assertNull(Sites.profileOf("https://www.instagram.com/explore/"))
        assertNull(Sites.profileOf("https://www.instagram.com/p/ABC123/"))
        assertNull(Sites.profileOf("https://www.instagram.com/natgeo/reels/"))
        assertNull(Sites.profileOf("https://x.com/home"))
        assertNull(Sites.profileOf("https://x.com/nasa/status/1"))
        assertNull(Sites.profileOf("https://www.tiktok.com/@user/video/1"))
        assertNull(Sites.profileOf("https://www.reddit.com/r/kotlin/comments/abc/x/"))
        assertNull(Sites.profileOf("https://www.facebook.com/watch/"))
        assertNull(Sites.profileOf("https://example.com/natgeo"))
    }

    @Test
    fun `profile and story urls`() {
        assertEquals("https://www.instagram.com/natgeo", Follow("Instagram", "natgeo").profileUrl)
        assertEquals("https://www.instagram.com/stories/natgeo/", Follow("Instagram", "natgeo").storyUrl)
        assertEquals("https://www.tiktok.com/@user", Follow("TikTok", "@user").profileUrl)
        assertEquals("https://www.reddit.com/r/kotlin/", Follow("Reddit", "r/kotlin").profileUrl)
        assertNull(Follow("TikTok", "@user").storyUrl)
        assertEquals("@natgeo", Follow("Instagram", "natgeo").label)
        assertEquals("r/kotlin", Follow("Reddit", "r/kotlin").label)
    }

    @Test
    fun `adds accounts from typed usernames`() {
        fun add(site: String, input: String) = Sites.followFromInput(Sites.byName(site)!!, input)
        assertEquals(Follow("Instagram", "natgeo"), add("Instagram", "natgeo"))
        assertEquals(Follow("Instagram", "natgeo"), add("Instagram", "  @natgeo "))
        assertEquals(Follow("TikTok", "@khaby.lame"), add("TikTok", "khaby.lame"))
        assertEquals(Follow("TikTok", "@khaby.lame"), add("TikTok", "@khaby.lame"))
        assertEquals(Follow("Threads", "@zuck"), add("Threads", "zuck"))
        assertEquals(Follow("X", "nasa"), add("X", "@nasa"))
        assertEquals(Follow("Reddit", "r/kotlin"), add("Reddit", "r/kotlin"))
        assertEquals(Follow("Reddit", "r/kotlin"), add("Reddit", "/r/kotlin/"))
        assertEquals(Follow("Reddit", "u/spez"), add("Reddit", "spez"))
        assertEquals(Follow("Reddit", "u/spez"), add("Reddit", "user/spez"))
        assertEquals(Follow("Pinterest", "nasa"), add("Pinterest", "nasa"))
        assertEquals(Follow("Facebook", "nasaearth"), add("Facebook", "nasaearth"))
    }

    @Test
    fun `pasted profile links win over the selected network`() {
        assertEquals(
            Follow("TikTok", "@user1"),
            Sites.followFromInput(Sites.byName("Instagram")!!, "https://www.tiktok.com/@user1?lang=de"),
        )
        assertNull(Sites.followFromInput(Sites.byName("Instagram")!!, "https://www.instagram.com/p/ABC/"))
    }

    @Test
    fun `rejects invalid usernames`() {
        fun add(site: String, input: String) = Sites.followFromInput(Sites.byName(site)!!, input)
        assertNull(add("Instagram", ""))
        assertNull(add("Instagram", "   "))
        assertNull(add("Instagram", "jane doe"))
        assertNull(add("Instagram", "explore"))      // reserved page, not a profile
        assertNull(add("Instagram", "a/b"))
        assertNull(add("X", "waytoolongusername123"))  // X handles are max 15 chars
        assertNull(add("X", "home"))
        assertNull(add("TikTok", "bad name"))
    }

    @Test
    fun `codec round trip and lenient decode`() {
        val list = listOf(Follow("Instagram", "natgeo"), Follow("TikTok", "@a.b"), Follow("Reddit", "r/kotlin"))
        assertEquals(list, FollowCodec.decode(FollowCodec.encode(list)))
        assertEquals(emptyList<Follow>(), FollowCodec.decode(FollowCodec.encode(emptyList())))
        assertEquals(
            listOf(Follow("X", "nasa")),
            FollowCodec.decode("""[ { "handle" : "nasa", "site":"X", "extra": "1" }, {"site":"Myspace","handle":"tom"}, {"site":"X","handle":"nasa"} ]"""),
        )
        assertEquals(emptyList<Follow>(), FollowCodec.decode("not json"))
    }
}
