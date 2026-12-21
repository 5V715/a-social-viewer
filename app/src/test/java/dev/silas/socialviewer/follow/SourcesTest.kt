package dev.silas.socialviewer.follow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {

    private val S = "\u001f"

    // --- Instagram ---

    private val igProfileBody = """{"data":{"user":{"id":"1234567","username":"pascalweick","full_name":"Pascal Weick",
        "profile_pic_url_hd":"https://scontent.cdninstagram.com/p.jpg","is_private":false,"edge_followed_by":{"count":10},
        "edge_owner_to_timeline_media":{"count":2,"edges":[
          {"node":{"shortcode":"DAbcdefghij","display_url":"https://scontent.cdninstagram.com/a.jpg","taken_at_timestamp":1766138400}}]}}},"status":"ok"}"""

    private fun igPage(
        status: Int?, body: String = "", links: List<String> = emptyList(), cap: List<String> = emptyList(),
        ogTitle: String = "", ogDescription: String = "", title: String = "", gone: Boolean = false, priv: Boolean = false, uid: String = "",
    ) = JSONObject().apply {
        put("res", if (status == null) JSONObject.NULL else JSONObject().put("status", status).put("body", body))
        put("og", JSONObject().put("title", ogTitle).put("image", if (ogTitle.isEmpty()) "" else "https://cdn/avatar.jpg").put("description", ogDescription))
        put("text", JSONObject().put("gone", gone).put("priv", priv))
        put("uid", uid); put("consent", ""); put("title", title)
        put("seen", JSONArray(listOf("404 /api/v1/users/web_profile_info/")))
        put("cap", JSONArray(cap)); put("links", JSONArray(links)); put("path", "/pascalweick/")
    }.toString()

    private val notFoundHtml = "<!DOCTYPE html><html><head><title>Page Not Found &bull; Instagram</title></head></html>"
    private val ogTitle = "Pascal Weick (@pascalweick) • Instagram photos and videos"

    @Test
    fun `instagram profile JSON fetched inside the page`() {
        val r = InstagramSource.interpret(igPage(200, igProfileBody), "pascalweick", "page", false) as FetchResult.Ok
        assertEquals("profile JSON", r.via)
        assertEquals("Pascal Weick", r.profile.displayName)
        assertEquals("1234567", r.profile.networkId)
        assertEquals(listOf("https://www.instagram.com/p/DAbcdefghij/"), r.profile.posts.map { it.url })
        assertEquals(1766138400000L, r.profile.posts[0].takenAt)
        assertTrue(r.diagnostics, r.diagnostics.contains("HTTP 200"))
    }

    @Test
    fun `instagram logged out, API answers 404 but the page has the posts`() {
        val cap = listOf("DBbcdefghij${S}1766000000${S}https://cdn/b.jpg${S}Caption")
        val v = igPage(404, notFoundHtml, cap = cap, ogTitle = ogTitle, uid = "1234567", title = ogTitle,
            ogDescription = "1,520 Followers, 300 Following, 87 Posts - See Instagram photos and videos from Pascal Weick (@pascalweick)")
        val r = InstagramSource.interpret(v, "pascalweick", "page", false) as FetchResult.Ok
        assertEquals("profile page", r.via)
        assertEquals(listOf("DBbcdefghij"), r.profile.posts.map { it.id })
        assertEquals("https://www.instagram.com/p/DBbcdefghij/", r.profile.posts[0].url)
        assertEquals("Pascal Weick", r.profile.displayName)
        assertEquals("https://cdn/avatar.jpg", r.profile.avatarUrl)
        assertEquals(1520L, r.profile.followers)
        assertEquals(87L, r.profile.postCount)
        assertEquals("1234567", r.profile.networkId)
        assertTrue(r.diagnostics, r.diagnostics.contains("data requests (1): 404 /api/v1/users/web_profile_info/"))
    }

    @Test
    fun `instagram API 404 alone never means the account is missing`() {
        // The case from the field: profile page fine, data request answered with the 404 page, no posts yet.
        val r = InstagramSource.interpret(igPage(404, notFoundHtml, ogTitle = ogTitle, title = ogTitle), "pascalweick", "page", false)
        assertTrue(r is FetchResult.Ok)
        assertEquals("Pascal Weick", (r as FetchResult.Ok).profile.displayName)
        assertTrue(r.profile.posts.isEmpty()) // fetch() goes on to the embed page

        val bare = InstagramSource.interpret(igPage(404, notFoundHtml), "pascalweick", "page", false) as FetchResult.Fail
        assertEquals(FetchError.UNREADABLE, bare.error)
    }

    @Test
    fun `instagram missing and private accounts come from the page itself`() {
        fun fail(v: String, wall: Boolean = false) = (InstagramSource.interpret(v, "x", "page", wall) as FetchResult.Fail).error
        assertEquals(FetchError.NOT_FOUND, fail(igPage(404, notFoundHtml, gone = true)))
        assertEquals(FetchError.NOT_FOUND, fail(igPage(null, title = "Page Not Found • Instagram")))
        val priv = InstagramSource.interpret(igPage(404, notFoundHtml, priv = true, ogTitle = ogTitle), "x", "page", false) as FetchResult.Ok
        assertTrue(priv.profile.isPrivate)
        assertEquals(FetchError.RATE_LIMITED, fail(igPage(429, """{"message":"Please wait a few minutes","status":"fail"}""")))
        assertEquals(FetchError.LOGIN_REQUIRED, fail(igPage(401, "")))
        assertEquals(FetchError.LOGIN_REQUIRED, fail(igPage(null), wall = true))
        assertEquals(FetchError.NETWORK, (InstagramSource.interpret(null, "x", "page", false) as FetchResult.Fail).error)
    }

    @Test
    fun `instagram embed page fills in posts`() {
        val first = InstagramSource.interpret(igPage(404, notFoundHtml, ogTitle = ogTitle, title = ogTitle), "pascalweick", "page", false)
        val embed = JSONObject().put("ctx", 1)
            .put("cap", JSONArray(listOf("DCbcdefghij${S}1765000000${S}https://cdn/c.jpg${S}Aus dem Embed")))
            .put("links", JSONArray(listOf("https://www.instagram.com/p/DDbcdefghij/${S}https://cdn/d_t.jpg${S}${S}"))).toString()
        val r = InstagramSource.mergeEmbed(first, embed, "pascalweick", "embed") as FetchResult.Ok
        assertEquals("embed page", r.via)
        assertEquals("Pascal Weick", r.profile.displayName) // kept from the profile page
        assertEquals(setOf("DCbcdefghij", "DDbcdefghij"), r.profile.posts.map { it.id }.toSet())
        assertEquals("Aus dem Embed", r.profile.posts.first { it.id == "DCbcdefghij" }.text)
        assertTrue(r.diagnostics, r.diagnostics.contains("embed data: 2 posts"))

        // Nothing on the embed page either: the first result stands, with both diagnostics.
        val failed = InstagramSource.interpret(igPage(404, notFoundHtml), "pascalweick", "page", false)
        val still = InstagramSource.mergeEmbed(failed, """{"cap":[],"links":[],"ctx":0}""", "pascalweick", "embed diag") as FetchResult.Fail
        assertEquals(FetchError.UNREADABLE, still.error)
        assertTrue(still.diagnostics.contains("embed diag"))
    }

    @Test
    fun `instagram page scripts call the asset functions with safely quoted arguments`() {
        val js = InstagramSource.script("/*page.js*/", "a'b\"c")
        assertTrue(js, js.startsWith("/*page.js*/"))
        assertTrue(js, js.contains("window.__ivIgProfile(\"a'b\\\"c\", \"936619743392459\")"))
        assertTrue(js, js.contains("window.__ivPage(\"/(?:p|reel)/([A-Za-z0-9_-]{5,})\""))
        assertTrue(InstagramSource.embedScript("x").endsWith("window.__ivIgEmbed())"))
    }

    @Test
    fun `counts in page descriptions`() {
        assertEquals(1520L, SourceSupport.parseCount("1,520"))
        assertEquals(1520L, SourceSupport.parseCount("1.520"))
        assertEquals(12300L, SourceSupport.parseCount("12.3K"))
        assertEquals(1200000L, SourceSupport.parseCount("1,2 Mio."))
        assertEquals(3000000L, SourceSupport.parseCount("3M"))
        assertNull(SourceSupport.parseCount("many"))
    }

    // --- TikTok ---

    @Test
    fun `tiktok user detail and captured videos`() {
        val user = JSONObject("""{"statusCode":0,"userInfo":{"user":{"id":"6800","uniqueId":"user","nickname":"User Name",
            "avatarLarger":"https://p16.tiktokcdn.com/a.jpg","signature":"Hi","privateAccount":false},
            "stats":{"followerCount":1234,"videoCount":56}}}""")
        val v = JSONObject().put("user", user)
            .put("cap", JSONArray(listOf("7450000000000000001${S}1766100000${S}https://p16.tiktokcdn.com/c.jpg${S}Berlin")))
            .put("links", JSONArray(listOf("https://www.tiktok.com/@user/video/7450000000000000002${S}${S}${S}"))).toString()
        val r = TikTokSource.interpret(v, "@user", "page", false) as FetchResult.Ok
        assertEquals("User Name", r.profile.displayName)
        assertEquals(1234L, r.profile.followers)
        assertEquals(56L, r.profile.postCount)
        assertEquals(setOf("7450000000000000001", "7450000000000000002"), r.profile.posts.map { it.id }.toSet())
        assertTrue(r.profile.posts.all { it.isVideo })
        assertEquals("https://www.tiktok.com/@user/video/7450000000000000001", r.profile.posts.first { it.id.endsWith("1") }.url)
    }

    @Test
    fun `tiktok missing user`() {
        val v = JSONObject().put("user", JSONObject("""{"statusCode":10221}""")).put("cap", JSONArray()).put("links", JSONArray()).toString()
        assertEquals(FetchError.NOT_FOUND, (TikTokSource.interpret(v, "@nobody", "page", false) as FetchResult.Fail).error)
    }

    // --- Threads ---

    @Test
    fun `threads og tags and captured posts`() {
        val v = JSONObject()
            .put("og", JSONObject().put("title", "Zuck (@zuck) • Threads, Say more").put("image", "https://cdn/z.jpg").put("description", "3M Followers"))
            .put("cap", JSONArray(listOf("C1abcdefghi${S}1766000000${S}${S}Hello Threads")))
            .put("links", JSONArray()).toString()
        val r = ThreadsSource.interpret(v, "@zuck", "page", false) as FetchResult.Ok
        assertEquals("Zuck", r.profile.displayName)
        assertEquals("https://www.threads.com/@zuck/post/C1abcdefghi", r.profile.posts.single().url)
        assertEquals("Hello Threads", r.profile.posts.single().text)
    }

    // --- Reddit ---

    private val oldReddit = """<html><head><title>Kotlin</title></head><body>
        <div class=" thing id-t3_abc12 linkflair odd link " id="thing_t3_abc12" data-fullname="t3_abc12" data-type="link"
          data-subreddit="Kotlin" data-timestamp="1766138400000" data-url="https://v.redd.it/xyz" data-domain="v.redd.it"
          data-permalink="/r/Kotlin/comments/abc12/kotlin_23_released/" data-promoted="false" >
          <a class="thumbnail invisible-when-pinned may-blank outbound" href="/r/Kotlin/comments/abc12/"><img src="//b.thumbs.redditmedia.com/t.jpg" width="70" height="52" alt=""></a>
          <div class="entry"><p class="title"><a class="title may-blank " data-event-action="title" href="/r/Kotlin/comments/abc12/">Kotlin 2.3 &amp; more <span>x</span></a></p></div>
        </div>
        <div class=" thing id-t3_ad1 promoted " data-fullname="t3_ad1" data-promoted="true" data-permalink="/r/x/comments/ad1/"></div>
        <div class=" thing id-t3_def34 " data-fullname="t3_def34" data-timestamp="1766000000000" data-url="/r/Kotlin/comments/def34/q/"
          data-permalink="/r/Kotlin/comments/def34/question/"><div class="entry"><a class="title " href="#">A question</a></div></div>
        </body></html>"""

    @Test
    fun `old reddit listing`() {
        val p = RedditSource.parseOldReddit(oldReddit, "r/kotlin")
        assertEquals("Kotlin", p.displayName)
        assertEquals(listOf("abc12", "def34"), p.posts.map { it.id }) // promoted post skipped
        val first = p.posts[0]
        assertEquals("https://www.reddit.com/r/Kotlin/comments/abc12/kotlin_23_released/", first.url)
        assertEquals(1766138400000L, first.takenAt)
        assertEquals("https://b.thumbs.redditmedia.com/t.jpg", first.thumbUrl)
        assertEquals("Kotlin 2.3 & more x", first.text)
        assertTrue(first.isVideo)
        assertNull(p.posts[1].thumbUrl)
        assertEquals("https://old.reddit.com/user/spez/submitted/", RedditSource.oldRedditUrl("u/spez"))
        assertEquals("https://old.reddit.com/r/kotlin/", RedditSource.oldRedditUrl("r/kotlin"))
    }

    // --- X ---

    @Test
    fun `x embed timeline`() {
        val data = JSONObject().put("props", JSONObject().put("pageProps", JSONObject().put("timeline", JSONObject().put("entries", JSONArray(listOf(
            JSONObject().put("type", "tweet").put("content", JSONObject().put("tweet", JSONObject(
                """{"id_str":"1869000000000000001","created_at":"Fri Dec 18 10:00:00 +0000 2026","full_text":"Hello &amp; welcome https://t.co/abc",
                   "entities":{"media":[{"media_url_https":"https://pbs.twimg.com/media/a.jpg","type":"photo"}]},
                   "user":{"id_str":"11348282","name":"NASA","screen_name":"NASA","profile_image_url_https":"https://pbs.twimg.com/p_normal.jpg",
                           "description":"Space","followers_count":90000000,"statuses_count":70000}}"""))),
            JSONObject().put("type", "tweet").put("content", JSONObject().put("tweet", JSONObject(
                """{"id_str":"1869000000000000002","created_at":"Thu Dec 17 10:00:00 +0000 2026","text":"Second","user":{"screen_name":"NASA"}}"""))),
        ))))))
        val html = """<html><body><script id="__NEXT_DATA__" type="application/json">$data</script></body></html>"""
        val p = XSource.parseSyndication(html, "nasa")!!
        assertEquals("NASA", p.displayName)
        assertEquals("https://pbs.twimg.com/p_400x400.jpg", p.avatarUrl)
        assertEquals(90000000L, p.followers)
        assertEquals(listOf("1869000000000000001", "1869000000000000002"), p.posts.map { it.id })
        assertEquals("Hello & welcome", p.posts[0].text)
        assertEquals("https://pbs.twimg.com/media/a.jpg", p.posts[0].thumbUrl)
        assertEquals("https://x.com/nasa/status/1869000000000000001", p.posts[0].url)
        assertEquals(java.time.Instant.parse("2026-12-18T10:00:00Z").toEpochMilli(), p.posts[0].takenAt)
        assertNull(XSource.parseSyndication("<html>no data</html>", "nasa"))
    }

    // --- Pinterest ---

    @Test
    fun `pinterest rss`() {
        val rss = """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"><channel>
            <title>NASA</title><description>Explore the universe</description>
            <image><url>https://i.pinimg.com/avatar.jpg</url></image>
            <item><title>Nebula</title><link>https://www.pinterest.com/pin/4455/</link>
              <description>&lt;a href="/pin/4455/"&gt;&lt;img src="https://i.pinimg.com/236x/n.jpg"&gt;&lt;/a&gt;A nebula</description>
              <pubDate>Fri, 18 Dec 2026 10:00:00 GMT</pubDate></item>
            <item><title><![CDATA[Moon & more]]></title><link>https://www.pinterest.com/pin/4456/</link><description></description></item>
            </channel></rss>"""
        val p = PinterestSource.parseRss(rss, "nasa")!!
        assertEquals("NASA", p.displayName)
        assertEquals("https://i.pinimg.com/avatar.jpg", p.avatarUrl)
        assertEquals(listOf("4455", "4456"), p.posts.map { it.id })
        assertEquals("https://i.pinimg.com/236x/n.jpg", p.posts[0].thumbUrl)
        assertEquals("A nebula", p.posts[0].text)
        assertEquals(java.time.Instant.parse("2026-12-18T10:00:00Z").toEpochMilli(), p.posts[0].takenAt)
        assertEquals("Moon & more", p.posts[1].text)
        assertNull(PinterestSource.parseRss("<html>login</html>", "nasa"))
    }

    // --- Facebook ---

    @Test
    fun `facebook links or login wall`() {
        val v = JSONObject().put("og", JSONObject().put("title", "NASA").put("image", "https://cdn/f.jpg"))
            .put("links", JSONArray(listOf("https://www.facebook.com/NASA/posts/pfbid0abcDEF${S}https://cdn/i.jpg${S}${S}Launch"))).toString()
        val r = FacebookSource.interpret(v, "page", false) as FetchResult.Ok
        assertEquals(listOf("pfbid0abcDEF"), r.profile.posts.map { it.id })
        assertEquals(FetchError.LOGIN_REQUIRED, (FacebookSource.interpret("""{"links":[]}""", "page", true) as FetchResult.Fail).error)
    }

    // --- shared ---

    @Test
    fun `html entities`() {
        assertEquals("a & b \"c\" 'd' <e> ü", SourceSupport.unescapeHtml("a &amp; b &quot;c&quot; &#39;d&#39; &lt;e&gt; &#252;"))
        assertEquals("&amp;", SourceSupport.unescapeHtml("&amp;amp;"))
    }

    @Test
    fun `every network has a source`() {
        assertEquals(dev.silas.socialviewer.Sites.ALL.map { it.name }.toSet(), Sources.ALL.map { it.network }.toSet())
    }
}
