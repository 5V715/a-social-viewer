package dev.silas.socialviewer.follow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StoriesTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun item(type: String, src: String, section: String, dl: String = "", thumb: String = "") =
        JSONObject().put("type", type).put("src", src).put("section", section).put("dl", dl).put("thumb", thumb)

    private fun page(items: List<JSONObject>, tab: String = "", none: Boolean = false, priv: Boolean = false,
                     missing: Boolean = false, limited: Boolean = false, filled: String = "submitted") =
        JSONObject().put("filled", filled).put("tab", tab).put("items", JSONArray(items)).put("none", none)
            .put("priv", priv).put("missing", missing).put("limited", limited).put("sections", JSONArray(listOf("Stories", "Posts"))).toString()

    @Test
    fun `stories section is read, posts are ignored`() {
        val v = page(listOf(
            item("video", "https://cdn.v/s1.mp4?sig=1", "Stories", thumb = "https://cdn.v/s1.jpg"),
            item("image", "https://cdn.v/s2.jpg?sig=2", "Stories (2)"),
            item("image", "https://cdn.v/p1.jpg", "Posts"),
        ))
        val c = StorySource.interpret(v, "page")
        assertEquals(StoryCheck.Status.OK, c.status)
        assertEquals(listOf(true, false), c.items.map { it.isVideo })
        assertEquals("https://cdn.v/s1.jpg", c.items[0].thumb)
        assertTrue(c.diagnostics, c.diagnostics.contains("stories=2"))
        assertTrue(StorySource.settled(v))
    }

    @Test
    fun `unlabelled media count as stories only when the Stories tab is active`() {
        val media = listOf(item("image", "https://cdn.v/a.jpg", ""), item("image", "https://cdn.v/b.jpg", ""))
        assertEquals(0, StorySource.interpret(page(media, tab = "clicked"), "p").items.size)
        assertEquals(2, StorySource.interpret(page(media, tab = "active"), "p").items.size)
        val unsure = StorySource.interpret(page(media, tab = ""), "p")
        assertEquals(StoryCheck.Status.UNREADABLE, unsure.status)
        assertFalse(StorySource.settled(page(media, tab = "")))
    }

    @Test
    fun `download link is used when the media itself has no usable link`() {
        val c = StorySource.interpret(page(listOf(item("video", "blob:https://v/1", "Stories", dl = "https://cdn.v/dl/1.mp4"))), "p")
        assertEquals("https://cdn.v/dl/1.mp4", c.items.single().url)
    }

    @Test
    fun `page messages`() {
        assertEquals(StoryCheck.Status.NONE, StorySource.interpret(page(emptyList(), none = true), "p").status)
        assertEquals(StoryCheck.Status.PRIVATE, StorySource.interpret(page(emptyList(), priv = true), "p").status)
        assertEquals(StoryCheck.Status.NOT_FOUND, StorySource.interpret(page(emptyList(), missing = true), "p").status)
        assertEquals(StoryCheck.Status.RATE_LIMITED, StorySource.interpret(page(emptyList(), limited = true, none = true), "p").status)
        assertEquals(StoryCheck.Status.UNREADABLE, StorySource.interpret(page(emptyList(), filled = "no-input"), "p").status)
        assertEquals(StoryCheck.Status.UNREADABLE, StorySource.interpret(null, "p").status)
        assertTrue(StorySource.settled(page(emptyList(), none = true)))
        assertFalse(StorySource.settled(page(emptyList())))
    }

    @Test
    fun `diagnostics carry the page structure only when no stories were found`() {
        val structure = JSONObject().put("url", "https://viewer.example/").put("headings", JSONArray(listOf("Posts", "Highlights")))
        val empty = JSONObject(page(emptyList())).put("structure", structure).toString()
        assertTrue(StorySource.interpret(empty, "p").diagnostics.contains("viewer page structure: {"))
        assertTrue(StorySource.interpret(empty, "p").diagnostics.contains("Highlights"))
        val found = JSONObject(page(listOf(item("image", "https://cdn.v/s.jpg", "Stories")))).put("structure", structure).toString()
        assertFalse(StorySource.interpret(found, "p").diagnostics.contains("viewer page structure"))
    }

    @Test
    fun `storiesig cards - only cards count, video plays the download link, ids from the inner link`() {
        fun get(u: String) = "https://media.storiesig.info/get?__sig=x&uri=" + java.net.URLEncoder.encode(u, "UTF-8")
        fun card(type: String, src: String, thumb: String) = item(type, src, "Stories", dl = src, thumb = thumb).put("card", 1)
        val v = JSONObject(page(listOf(
            card("video", get("https://cdn.ig/s1.mp4"), get("https://cdn.ig/s1.jpg")),
            card("image", get("https://cdn.ig/s2.jpg"), get("https://cdn.ig/s2.jpg")),
            item("image", "https://storiesig.info/img/feature1.jpg", ""),
        ), tab = "active")).put("cards", true).toString()
        val c = StorySource.interpret(v, "p")
        assertEquals(StoryCheck.Status.OK, c.status)
        assertEquals(listOf(true, false), c.items.map { it.isVideo })
        assertEquals(listOf("cdn.ig/s1.mp4", "cdn.ig/s2.jpg"), c.items.map { it.key })
        // Stories tab active but no story cards (posts only seen earlier): loose feature images are not stories.
        val empty = JSONObject(page(listOf(item("image", "https://storiesig.info/img/feature1.jpg", "")), tab = "active"))
            .put("cards", true).toString()
        assertEquals(0, StorySource.interpret(empty, "p").items.size)
        assertFalse(StorySource.settled(empty))
    }

    @Test
    fun `hidden reader follows redirects within the viewer site only`() {
        assertTrue(PageReader.sameSite("https://storiesig.info/en8tf/", "https://storiesig.info/"))
        assertTrue(PageReader.sameSite("https://www.storiesig.info/x", "https://storiesig.info/"))
        assertTrue(PageReader.sameSite("https://m.example.org/a", "https://example.org/"))
        assertFalse(PageReader.sameSite("https://ads.example/landing", "https://storiesig.info/"))
        assertFalse(PageReader.sameSite("https://evilstoriesig.info/", "https://storiesig.info/"))
        assertFalse(PageReader.sameSite("https://storiesig.info/", null))
    }

    @Test
    fun `generic download endpoints keep their query as identity`() {
        assertTrue(StorySource.stableKey("https://v.example/get?id=1&sig=a") != StorySource.stableKey("https://v.example/get?id=2&sig=a"))
        assertEquals(StorySource.stableKey("https://v.example/get?id=1&sig=a"), StorySource.stableKey("https://v.example/get?sig=b&id=1"))
    }

    @Test
    fun `stable keys ignore signatures and unwrap proxies`() {
        assertEquals("cdn.v/s1.mp4", StorySource.stableKey("https://cdn.v/s1.mp4?sig=1&exp=2"))
        assertEquals(StorySource.stableKey("https://cdn.v/s1.mp4?sig=1"), StorySource.stableKey("https://cdn.v/s1.mp4?sig=9"))
        assertEquals("scontent.cdninstagram.com/v/t51/123_n.jpg",
            StorySource.stableKey("https://viewer.example/proxy?url=https%3A%2F%2Fscontent.cdninstagram.com%2Fv%2Ft51%2F123_n.jpg%3Fstp%3Dx"))
        assertTrue(StorySource.stableKey("https://viewer.example/proxy?url=https%3A%2F%2Fa%2F1.jpg") !=
            StorySource.stableKey("https://viewer.example/proxy?url=https%3A%2F%2Fa%2F2.jpg"))
    }

    @Test
    fun `story lane - Instagram only, stale first, cooling and cap`() {
        val now = 1_000_000_000L
        val accs = listOf(
            Account("Instagram", "a", 0), Account("Instagram", "b", 0), Account("Instagram", "secret", 0, isPrivate = true),
            Account("TikTok", "@x", 0),
        )
        val checked = mapOf("Instagram:a" to now - 60 * 60_000L, "Instagram:b" to now - 1_000L)
        val (lane, note) = RefreshPlan.storyLane(accs, { checked[it] ?: 0 }, null, false, now, 15 * 60_000L, 0)
        assertEquals(listOf("Instagram:a"), lane)
        assertEquals(null, note)
        assertEquals(listOf("Instagram:b", "Instagram:a"),
            RefreshPlan.storyLane(accs, { checked[it] ?: 0 }, null, true, now, 15 * 60_000L, 0).first.sortedByDescending { checked[it] })
        val (paused, pausedNote) = RefreshPlan.storyLane(accs, { 0 }, null, true, now, 0, now + 1) { "T" }
        assertTrue(paused.isEmpty())
        assertTrue(pausedNote!!.contains("paused until T"))
        val many = (1..30).map { Account("Instagram", "u$it", 0) }
        val (capped, capNote) = RefreshPlan.storyLane(many, { 0 }, null, false, now, 0, 0)
        assertEquals(RefreshPlan.AUTO_CAP_PER_NETWORK, capped.size)
        assertTrue(capNote!!.contains("20 of 30"))
    }

    @Test
    fun `store keeps stories, tracks seen items and survives restarts`() {
        val f = File(tmp.root, "follows.json")
        val s = AccountStore(f)
        val key = s.follow("Instagram", "pascalweick")!!
        val one = StoryMedia(true, "https://cdn.v/s1.mp4?sig=1", null)
        val two = StoryMedia(false, "https://cdn.v/s2.jpg?sig=2", null)
        s.applyStories(key, StoryCheck(listOf(one), StoryCheck.Status.OK, "d"), now = 10)
        assertEquals(1, s.stories(key).newCount)
        assertEquals(1, s.newStoryCount())
        s.markStoriesSeen(key)
        assertFalse(s.stories(key).hasNew)

        // Same story with a new signature is not new; a second one is.
        s.applyStories(key, StoryCheck(listOf(one.copy(url = "https://cdn.v/s1.mp4?sig=9"), two), StoryCheck.Status.OK, "d"), now = 20)
        assertEquals(1, AccountStore(f).stories(key).newCount)
        assertEquals(listOf(key), AccountStore(f).accountsWithStories().map { it.key })

        // A failed check keeps the items; "no stories" clears them.
        s.applyStories(key, StoryCheck(emptyList(), StoryCheck.Status.UNREADABLE, "d"), now = 30)
        assertEquals(2, s.stories(key).items.size)
        s.applyStories(key, StoryCheck(emptyList(), StoryCheck.Status.NONE, "d"), now = 40)
        assertTrue(s.stories(key).items.isEmpty())
        assertTrue(s.accountsWithStories().isEmpty())

        s.unfollow(key)
        assertEquals(0L, s.stories(key).checkedAt)
    }
}
