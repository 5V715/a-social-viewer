package dev.silas.instaview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `script calls the extractor with the pattern as an escaped JS string`() {
        val js = FeedExtract.script("/*extract*/", site("TikTok").postPattern!!)
        assertTrue(js, js.startsWith("/*extract*/"))
        assertTrue(js, js.contains("""window.__ivExtract("/@[^/]+/(?:video|photo)/(\\d+)")"""))
        assertTrue(js, js.contains("window.__ivCaptured")) // captured JSON posts are appended
    }

    @Test
    fun `parses thumbnails, dates and text from the extractor format`() {
        val sep = "\\u001f" // as evaluateJavascript encodes U+001F
        val json = """["https://www.reddit.com/r/kotlin/comments/abc12/x/${sep}https://preview.redd.it/a.jpg${sep}2026-12-19T10:00:00.000000+0000${sep}Kotlin \"2.3\" released"]"""
        val p = FeedExtract.parse(json, site("Reddit"), now = NOW).single()
        assertEquals("abc12", p.id)
        assertEquals("https://preview.redd.it/a.jpg", p.thumb)
        assertEquals(java.time.Instant.parse("2026-12-19T10:00:00Z").toEpochMilli(), p.time)
        assertEquals("Kotlin \"2.3\" released", p.text)
    }

    @Test
    fun `parse drops non-https thumbnails and keeps empty fields empty`() {
        val sep = "\\u001f"
        val json = """["https://www.pinterest.com/pin/4455/${sep}javascript:alert(1)${sep}${sep}"]"""
        val p = FeedExtract.parse(json, site("Pinterest"), now = NOW).single()
        assertNull(p.thumb)
        assertNull(p.time)
        assertNull(p.text)
    }

    @Test
    fun `captured JSON details win and captured-only posts get links`() {
        val sep = "\\u001f"
        val json = "[" + listOf(
            // From the rendered grid: link + small thumbnail, no date or text.
            "https://www.instagram.com/pascalweick/p/C1abcDE/${sep}https://cdn/small.jpg${sep}${sep}",
            // From the page's own JSON: same post with better data, plus one not rendered yet.
            "C${sep}C1abcDE${sep}1766138400${sep}https://cdn/big.jpg${sep}Gipfel erreicht",
            "C${sep}C9xyzAB${sep}1766052000${sep}https://cdn/c9.jpg${sep}",
        ).joinToString(",") { "\"$it\"" } + "]"
        val posts = FeedExtract.parse(json, site("Instagram"), now = NOW, handle = "pascalweick")
        assertEquals(
            listOf(
                Post("C1abcDE", "https://www.instagram.com/pascalweick/p/C1abcDE/", "https://cdn/big.jpg", 1766138400000L, "Gipfel erreicht"),
                Post("C9xyzAB", "https://www.instagram.com/p/C9xyzAB/", "https://cdn/c9.jpg", 1766052000000L, null),
            ),
            posts,
        )
        // Without a handle (or a site without post links) captured-only posts are dropped.
        assertEquals(listOf("C1abcDE"), FeedExtract.parse(json, site("Instagram"), now = NOW).map { it.id })
    }

    @Test
    fun `captured-only tiktok posts link to the account`() {
        val sep = "\\u001f"
        val json = "[\"C${sep}7450000000000000001${sep}1766100000${sep}${sep}Berlin\"]"
        val p = FeedExtract.parse(json, site("TikTok"), now = NOW, handle = "@user").single()
        assertEquals("https://www.tiktok.com/@user/video/7450000000000000001", p.url)
        assertEquals("Berlin", p.text)
    }

    @Test
    fun `json unescape`() {
        assertEquals("a\"b\\c/d\ne\u001f", FeedExtract.unescape("""a\"b\\c\/d\ne\u001f"""))
        assertEquals("plain", FeedExtract.unescape("plain"))
    }

    @Test
    fun `post times decoded from ids`() {
        val t = java.time.Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()
        // X snowflake: (ms - epoch) << 22
        val xId = ((t - 1288834974657L) shl 22).toString()
        assertEquals(t, PostTime.fromId(site("X"), xId, NOW))
        // TikTok: seconds << 32
        val ttId = java.math.BigInteger.valueOf(t / 1000).shiftLeft(32).toString()
        assertEquals(t, PostTime.fromId(site("TikTok"), ttId, NOW))
        // Instagram: media id = (ms - epoch) << 23 | shard/seq, shortcode = base64 of the media id
        val mediaId = java.math.BigInteger.valueOf(t - 1314220021721L).shiftLeft(23).add(java.math.BigInteger.valueOf(12345))
        assertEquals(t, PostTime.fromId(site("Instagram"), shortcode(mediaId), NOW))
        // Garbage and implausible dates give null rather than a wrong date.
        assertNull(PostTime.fromId(site("Instagram"), "___________", NOW)) // decodes far into the future
        assertNull(PostTime.fromId(site("Instagram"), "Cabc", NOW))        // too short to be a shortcode
        assertNull(PostTime.fromId(site("Instagram"), "Cab!defghij", NOW)) // not base64
        assertNull(PostTime.fromId(site("X"), "9223372036854775807", NOW))
        assertNull(PostTime.fromId(site("Reddit"), "abc12", NOW))
    }

    @Test
    fun `page times`() {
        assertEquals(1766138400000L, PostTime.parse("2025-12-19T10:00:00Z", NOW))
        assertEquals(1766138400000L, PostTime.parse("1766138400", NOW))
        assertEquals(1766138400000L, PostTime.parse("1766138400000", NOW))
        assertNull(PostTime.parse("yesterday", NOW))
        assertNull(PostTime.parse("2099-01-01T00:00:00Z", NOW))
    }

    @Test
    fun `merge keeps first-seen times, fills gaps and sorts newest first`() {
        val old = listOf(
            StoredPost(Post("a", "u/a", thumb = "https://t/a", time = 1000L), firstSeen = 5000L),
            StoredPost(Post("b", "u/b"), firstSeen = 5000L),
        )
        val merged = FeedMerge.merge(old, listOf(Post("c", "u/c", time = 9000L), Post("a", "u/a")), now = 8000L)
        assertEquals(listOf("c", "b", "a"), merged.map { it.post.id })
        assertEquals("https://t/a", merged.last().post.thumb) // kept from before
        assertEquals(1000L, merged.last().post.time)
        assertEquals(FeedMerge.merge(old, emptyList(), 8000L), old) // nothing visible: keep what we have
    }

    @Test
    fun `merge keeps page order for undated posts and caps the list`() {
        val latest = (1..40).map { Post("p$it", "u/$it") }
        val merged = FeedMerge.merge(emptyList(), latest, now = 1L)
        assertEquals(FeedMerge.MAX_POSTS, merged.size)
        assertEquals((1..FeedMerge.MAX_POSTS).map { "p$it" }, merged.map { it.post.id })
    }

    @Test
    fun `combined feed is newest first and marks new posts`() {
        val a = Follow("Instagram", "a")
        val b = Follow("TikTok", "@b")
        val feed = FeedMerge.feed(
            listOf(
                a to listOf(StoredPost(Post("1", "u/1", time = 100L), 0L), StoredPost(Post("2", "u/2", time = 300L), 0L)),
                b to listOf(StoredPost(Post("3", "u/3", time = 200L), 0L)),
            ),
            newIds = { if (it == b) setOf("3") else emptySet() },
        )
        assertEquals(listOf("2", "3", "1"), feed.map { it.stored.post.id })
        assertEquals(listOf(false, true, false), feed.map { it.isNew })
    }

    @Test
    fun `stored posts round trip`() {
        val posts = listOf(
            StoredPost(Post("a", "https://x/a", "https://t/a", 123L, "text\twith\ttabs\nand lines"), 99L),
            StoredPost(Post("b", "https://x/b"), 100L),
        )
        val back = FeedStore.decodePosts(FeedStore.encodePosts(posts))
        assertEquals("text with tabs and lines", back[0].post.text)
        assertEquals(posts[1], back[1])
        assertEquals(posts[0].copy(post = posts[0].post.copy(text = "text with tabs and lines")), back[0])
    }

    private companion object {
        val NOW = java.time.Instant.parse("2026-12-20T22:00:00Z").toEpochMilli()
        const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun shortcode(id: java.math.BigInteger): String {
            var n = id
            val sb = StringBuilder()
            val b64 = java.math.BigInteger.valueOf(64)
            while (n > java.math.BigInteger.ZERO) {
                sb.append(ALPHABET[n.mod(b64).toInt()])
                n = n.divide(b64)
            }
            return sb.reverse().toString().padStart(11, 'A')
        }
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
