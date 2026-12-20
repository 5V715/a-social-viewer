package dev.silas.instaview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedRendererTest {

    private val labels = FeedRenderer.Labels(
        emptyNoFollows = "no follows", emptyNoPosts = "no posts", emptyAccount = "no account posts",
        newBadge = "NEW", openProfile = "Open profile", stories = "Stories", allAccounts = "All",
        markSeen = "Mark seen", addAccount = "Add", checkNow = "Check",
    )
    private val ig = Follow("Instagram", "pascalweick")
    private val tt = Follow("TikTok", "@b")

    private fun item(f: Follow, id: String, isNew: Boolean = false, text: String? = null, thumb: String? = null) =
        FeedItem(f, StoredPost(Post(id, "https://www.instagram.com/p/$id/", thumb, 1000L, text), 0L), isNew)

    private fun render(items: List<FeedItem>, filter: Follow? = null, hasFollows: Boolean = true) =
        FeedRenderer.body(items, filter, hasFollows, labels) { "1 h" }

    @Test
    fun `escapes page-provided text and urls`() {
        val html = render(listOf(item(ig, "X1", text = "<script>alert(1)</script> & \"quotes\"",
            thumb = "https://cdn/x.jpg?a=1&b=\"2\"")))
        assertFalse(html, html.contains("<script>"))
        assertTrue(html, html.contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;quotes&quot;"))
        assertTrue(html, html.contains("src=\"https://cdn/x.jpg?a=1&amp;b=&quot;2&quot;\""))
    }

    @Test
    fun `only http urls become links or images`() {
        val evil = FeedItem(ig, StoredPost(Post("Y", "javascript:alert(1)", "data:image/png;base64,xx", null, "t"), 0L), false)
        val html = render(listOf(evil))
        assertFalse(html, html.contains("javascript:"))
        assertFalse(html, html.contains("data:image"))
    }

    @Test
    fun `everyone view shows accounts, new badges and mark-seen`() {
        val html = render(listOf(item(ig, "A1", isNew = true), item(tt, "B1")))
        assertTrue(html.contains("@pascalweick"))
        assertTrue(html.contains("@b"))
        assertTrue(html.contains(">NEW<"))
        assertTrue(html.contains("href=\"iv:seen\""))
    }

    @Test
    fun `account view filters and links profile and stories`() {
        val html = render(listOf(item(ig, "A1"), item(tt, "B1")), filter = ig)
        assertTrue(html.contains("/p/A1/"))
        assertFalse(html.contains("/p/B1/"))
        assertTrue(html.contains("href=\"iv:profile\""))
        assertTrue(html.contains("href=\"iv:stories\""))
        assertTrue(html.contains("href=\"iv:all\""))
        assertFalse(render(emptyList(), filter = tt).contains("iv:stories")) // TikTok has no stories
    }

    @Test
    fun `empty states`() {
        assertTrue(render(emptyList(), hasFollows = false).contains("no follows"))
        assertTrue(render(emptyList(), hasFollows = false).contains("iv:add"))
        assertTrue(render(emptyList()).contains("no posts"))
        assertTrue(render(emptyList(), filter = ig).contains("no account posts"))
    }
}
