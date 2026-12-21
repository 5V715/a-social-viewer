package dev.silas.socialviewer.ig

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IgParserTest {

    /** Shape of /api/v1/users/web_profile_info/ (trimmed). */
    private val profileJson = """
        {"data":{"user":{"id":"1234567","username":"PascalWeick","full_name":"Pascal Weick","biography":"Berlin 🏔",
          "profile_pic_url":"https://scontent.cdninstagram.com/p.jpg","profile_pic_url_hd":"https://scontent.cdninstagram.com/p_hd.jpg",
          "is_private":false,"edge_followed_by":{"count":1520},
          "edge_owner_to_timeline_media":{"count":87,"edges":[
            {"node":{"__typename":"GraphImage","id":"1","shortcode":"DAbcdefghij","display_url":"https://scontent.cdninstagram.com/a.jpg",
              "thumbnail_src":"https://scontent.cdninstagram.com/a_t.jpg","is_video":false,"taken_at_timestamp":1766138400,
              "edge_media_to_caption":{"edges":[{"node":{"text":"  Gipfel erreicht  "}}]}}},
            {"node":{"__typename":"GraphVideo","shortcode":"DBbcdefghij","display_url":"https://scontent.cdninstagram.com/b.jpg",
              "is_video":true,"taken_at_timestamp":1766052000,"edge_media_to_caption":{"edges":[]}}},
            {"node":{"__typename":"GraphSidecar","shortcode":"DCbcdefghij","display_url":"https://scontent.cdninstagram.com/c.jpg",
              "taken_at_timestamp":1765000000,"edge_sidecar_to_children":{"edges":[]}}},
            {"node":{"__typename":"GraphImage","shortcode":"x"}}
          ]}}},"status":"ok"}
    """.trimIndent()

    @Test
    fun `parses profile with posts`() {
        val p = (IgParser.parseProfile(profileJson, "pascalweick") as IgParser.Parsed.Ok).value
        assertEquals("1234567", p.userId)
        assertEquals("pascalweick", p.username)
        assertEquals("Pascal Weick", p.fullName)
        assertEquals("https://scontent.cdninstagram.com/p_hd.jpg", p.avatarUrl)
        assertEquals(1520L, p.followers)
        assertEquals(87L, p.postCount)
        assertFalse(p.isPrivate)
        assertEquals(listOf("DAbcdefghij", "DBbcdefghij", "DCbcdefghij"), p.posts.map { it.shortcode })
        val first = p.posts[0]
        assertEquals(1766138400000L, first.takenAt)
        assertEquals("https://scontent.cdninstagram.com/a_t.jpg", first.thumbUrl)
        assertEquals("Gipfel erreicht", first.caption)
        assertTrue(p.posts[1].isVideo)
        assertNull(p.posts[1].caption)
        assertTrue(p.posts[2].isCarousel)
    }

    @Test
    fun `parses v1 style items with image candidates`() {
        val node = org.json.JSONObject("""{"code":"DDbcdefghij","taken_at":1766000000,"media_type":8,
            "caption":{"text":"Hallo"},"carousel_media":[{"image_versions2":{"candidates":[
              {"url":"https://cdn/1080.jpg","width":1080},{"url":"https://cdn/640.jpg","width":640},{"url":"https://cdn/320.jpg","width":320}]}}]}""")
        val p = IgParser.graphNode(node)!!
        assertEquals("https://cdn/640.jpg", p.thumbUrl) // smallest that is still >= 480 px
        assertTrue(p.isCarousel)
        assertEquals("Hallo", p.caption)
        assertEquals(1766000000000L, p.takenAt)
    }

    @Test
    fun `private and empty profiles`() {
        val priv = """{"data":{"user":{"id":"9","username":"secret","is_private":true,"edge_owner_to_timeline_media":{"count":12,"edges":[]}}}}"""
        val p = (IgParser.parseProfile(priv, "secret") as IgParser.Parsed.Ok).value
        assertTrue(p.isPrivate)
        assertTrue(p.posts.isEmpty())
        assertEquals(12L, p.postCount)
    }

    @Test
    fun `errors are classified`() {
        fun err(body: String) = (IgParser.parseProfile(body, "x") as IgParser.Parsed.Fail).error
        assertEquals(IgError.RATE_LIMITED, err("""{"message":"Please wait a few minutes before you try again.","status":"fail"}"""))
        assertEquals(IgError.LOGIN_REQUIRED, err("""{"message":"login_required","status":"fail"}"""))
        assertEquals(IgError.LOGIN_REQUIRED, err("<!DOCTYPE html><html><head><title>Login • Instagram</title>"))
        assertEquals(IgError.NOT_FOUND, err("""{"data":{"user":null},"status":"ok"}"""))
        assertEquals(IgError.UNREADABLE, err("garbage"))
    }

    @Test
    fun `parses stories in both shapes, oldest first`() {
        val a = """{"reels":{"1234567":{"items":[
            {"pk":"2","taken_at":1766100000,"media_type":2,"image_versions2":{"candidates":[{"url":"https://cdn/s2.jpg","width":720}]},
             "video_versions":[{"url":"https://cdn/s2_480.mp4","width":480},{"url":"https://cdn/s2_720.mp4","width":720}]},
            {"pk":"1","taken_at":1766090000,"media_type":1,"image_versions2":{"candidates":[
              {"url":"https://cdn/s1_small.jpg","width":320},{"url":"https://cdn/s1.jpg","width":1080}]}}]}},"status":"ok"}"""
        val items = (IgParser.parseStories(a) as IgParser.Parsed.Ok).value
        assertEquals(listOf("1", "2"), items.map { it.id })
        assertEquals("https://cdn/s1.jpg", items[0].imageUrl)
        assertNull(items[0].videoUrl)
        assertEquals("https://cdn/s2_720.mp4", items[1].videoUrl)

        val b = """{"reels_media":[{"items":[{"id":"7_1","taken_at":1766000000,"image_versions2":{"candidates":[{"url":"https://cdn/x.jpg"}]}}]}]}"""
        assertEquals(listOf("7_1"), (IgParser.parseStories(b) as IgParser.Parsed.Ok).value.map { it.id })
        assertEquals(emptyList<IgStoryItem>(), (IgParser.parseStories("""{"reels":{},"status":"ok"}""") as IgParser.Parsed.Ok).value)
    }

    @Test
    fun `captured fallback entries`() {
        val posts = IgParser.parseCaptured(listOf(
            "DAbcdefghij\u001f1766138400\u001fhttps://cdn/a.jpg\u001fCaption",
            "DAbcdefghij\u001f1766138400\u001f\u001f",   // duplicate
            "bad!\u001f1\u001f\u001f",
            "DBbcdefghij\u001f\u001fjavascript:x\u001f",
        ))
        assertEquals(listOf("DAbcdefghij", "DBbcdefghij"), posts.map { it.shortcode })
        assertEquals(1766138400000L, posts[0].takenAt)
        assertNull(posts[1].thumbUrl)
    }
}
