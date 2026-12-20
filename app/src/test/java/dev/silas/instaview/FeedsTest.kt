package dev.silas.instaview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedsTest {

    private fun site(name: String) = Sites.byName(name)!!

    @Test
    fun `parses post links per site from evaluateJavascript output`() {
        val ig = """["https://www.instagram.com/natgeo/p/C1abcDE/","https://www.instagram.com/reel/C2xyz_-9/","https://www.instagram.com/explore/","https://www.instagram.com/p/C1abcDE/"]"""
        assertEquals(
            listOf(Post("C1abcDE", "https://www.instagram.com/natgeo/p/C1abcDE/"), Post("C2xyz_-9", "https://www.instagram.com/reel/C2xyz_-9/")),
            FeedExtract.parse(ig, site("Instagram")),
        )
        assertEquals(
            listOf("7300000000000000001"),
            FeedExtract.parse("""["https:\/\/www.tiktok.com\/@u\/video\/7300000000000000001"]""", site("TikTok")).map { it.id },
        )
        assertEquals(listOf("abc12"), FeedExtract.parse("""["https://www.reddit.com/r/kotlin/comments/abc12/title/"]""", site("Reddit")).map { it.id })
        assertEquals(listOf("123"), FeedExtract.parse("""["https://x.com/nasa/status/123"]""", site("X")).map { it.id })
        assertEquals(listOf("C9"), FeedExtract.parse("""["https://www.threads.com/@zuck/post/C9"]""", site("Threads")).map { it.id })
        assertEquals(listOf("4455"), FeedExtract.parse("""["https://www.pinterest.com/pin/4455/"]""", site("Pinterest")).map { it.id })
    }

    @Test
    fun `parse ignores other hosts, garbage and unsupported sites`() {
        assertEquals(emptyList<Post>(), FeedExtract.parse("""["https://evil.example/p/C1abcDE/"]""", site("Instagram")))
        assertEquals(emptyList<Post>(), FeedExtract.parse("null", site("Instagram")))
        assertEquals(emptyList<Post>(), FeedExtract.parse(null, site("Instagram")))
        assertEquals(emptyList<Post>(), FeedExtract.parse("""["https://www.facebook.com/x/posts/1"]""", site("Facebook")))
    }

    @Test
    fun `script embeds the pattern as an escaped JS string`() {
        val js = FeedExtract.script(site("TikTok").postPattern!!)
        assertTrue(js, js.contains(""""/@[^/]+/(?:video|photo)/(\\d+)""""))
    }

    @Test
    fun `first check is a baseline`() {
        val latest = listOf(Post("a", "u/a"), Post("b", "u/b"))
        val r = FeedDiff.apply(emptyList(), emptyList(), latest)
        assertEquals(listOf("a", "b"), r.seen)
        assertEquals(emptyList<Post>(), r.newPosts)
    }

    @Test
    fun `new posts are reported once and accumulate until opened`() {
        val r1 = FeedDiff.apply(listOf("a", "b"), emptyList(), listOf(Post("c", "u/c"), Post("a", "u/a")))
        assertEquals(listOf(Post("c", "u/c")), r1.newPosts)
        assertEquals(listOf("c", "a", "b"), r1.seen)

        val r2 = FeedDiff.apply(r1.seen, r1.newPosts, listOf(Post("d", "u/d"), Post("c", "u/c")))
        assertEquals(listOf(Post("d", "u/d"), Post("c", "u/c")), r2.newPosts)
    }

    @Test
    fun `pinned old posts and empty results change nothing`() {
        // A pinned post that was seen long ago stays "seen" even when it shows first.
        val r = FeedDiff.apply(listOf("new1", "pinned"), emptyList(), listOf(Post("pinned", "u/p"), Post("new1", "u/1")))
        assertEquals(emptyList<Post>(), r.newPosts)
        val pending = listOf(Post("x", "u/x"))
        assertEquals(FeedDiff.Result(listOf("a"), pending), FeedDiff.apply(listOf("a"), pending, emptyList()))
    }

    @Test
    fun `seen list is capped`() {
        val seen = (1..FeedDiff.MAX_SEEN).map { "old$it" }
        val r = FeedDiff.apply(seen, emptyList(), listOf(Post("n", "u/n")))
        assertEquals(FeedDiff.MAX_SEEN, r.seen.size)
        assertEquals("n", r.seen.first())
    }
}
