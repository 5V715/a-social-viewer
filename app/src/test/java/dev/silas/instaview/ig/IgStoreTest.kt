package dev.silas.instaview.ig

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IgStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "instagram.json")

    private fun profile(vararg codes: Pair<String, Long?>, private: Boolean = false) = IgProfile(
        userId = "42", username = "pascalweick", fullName = "Pascal", avatarUrl = "https://cdn/p.jpg", bio = "bio",
        followers = 10, postCount = codes.size.toLong(), isPrivate = private,
        posts = codes.map { (c, t) -> IgPostData(c, t, "https://cdn/$c.jpg", "cap $c", false, false) },
    )

    @Test
    fun `follow is normalised, idempotent and survives restarts`() {
        val s = IgStore(file())
        assertEquals("pascal.weick", s.follow("@Pascal.Weick"))
        assertNull(s.follow("pascal.weick"))          // already followed
        assertNull(s.follow("jane doe"))              // invalid
        assertNull(s.follow("explore"))               // Instagram page, not a profile
        assertEquals("natgeo", s.follow("https://www.instagram.com/natgeo/?igsh=abc"))
        assertEquals(listOf("natgeo", "pascal.weick"), IgStore(file()).accounts().map { it.username })
    }

    @Test
    fun `refresh results never remove accounts`() {
        val s = IgStore(file())
        s.follow("pascalweick")
        s.applyFailure("pascalweick", IgError.RATE_LIMITED, "rate limit", "diag")
        s.applyProfile("pascalweick", profile(), "profile JSON", "diag")
        assertEquals(listOf("pascalweick"), IgStore(file()).accounts().map { it.username })
        assertEquals(IgError.UNREADABLE, s.account("pascalweick")!!.lastError) // profile but no posts
    }

    @Test
    fun `first read is a baseline, later posts are new until seen`() {
        val s = IgStore(file())
        s.follow("pascalweick")
        s.applyProfile("pascalweick", profile("DAbcdefghij" to 2000L, "DBbcdefghij" to 1000L), "profile JSON", "d", now = 10)
        assertEquals(0, s.newCount("pascalweick"))
        assertEquals("2 posts via profile JSON", s.account("pascalweick")!!.lastStatus)

        s.applyProfile("pascalweick", profile("DCbcdefghij" to 3000L, "DAbcdefghij" to 2000L), "profile JSON", "d", now = 20)
        assertEquals(listOf("DCbcdefghij", "DAbcdefghij", "DBbcdefghij"), s.posts("pascalweick").map { it.shortcode })
        assertEquals(1, s.newCount("pascalweick"))
        assertTrue(s.feed().first().isNew)

        s.markSeen("DCbcdefghij")
        assertEquals(0, IgStore(file()).newCount("pascalweick"))
    }

    @Test
    fun `failures keep earlier posts and account details`() {
        val s = IgStore(file())
        s.follow("pascalweick")
        s.applyProfile("pascalweick", profile("DAbcdefghij" to 2000L), "profile JSON", "d")
        s.applyFailure("pascalweick", IgError.LOGIN_REQUIRED, "login wall", "d2")
        val a = s.account("pascalweick")!!
        assertEquals("Pascal", a.fullName)
        assertEquals(IgError.LOGIN_REQUIRED, a.lastError)
        assertEquals(1, s.posts("pascalweick").size)
    }

    @Test
    fun `unfollow removes account and its posts, feed only shows followed`() {
        val s = IgStore(file())
        s.follow("pascalweick"); s.follow("natgeo")
        s.applyProfile("pascalweick", profile("DAbcdefghij" to 2000L), "profile JSON", "d")
        s.unfollow("pascalweick")
        assertFalse(s.isFollowed("pascalweick"))
        assertTrue(s.feed().isEmpty())
        assertEquals(listOf("natgeo"), IgStore(file()).accounts().map { it.username })
    }

    @Test
    fun `keeps at most MAX_POSTS, newest first`() {
        val s = IgStore(file())
        s.follow("pascalweick")
        val many = (1..60).map { "Dpost${it.toString().padStart(6, '0')}" to it * 1000L }.toTypedArray()
        s.applyProfile("pascalweick", profile(*many), "profile JSON", "d")
        val posts = s.posts("pascalweick")
        assertEquals(IgStore.MAX_POSTS, posts.size)
        assertEquals(60_000L, posts.first().takenAt)
    }

    @Test
    fun `imports old exports, plain lists and links, export is readable by old versions`() {
        val s = IgStore(file())
        val old = """[{"site":"Instagram","handle":"natgeo"},{"site":"TikTok","handle":"@x"},{"site":"Instagram","handle":"pascalweick"}]"""
        assertEquals(2, s.import(old))
        assertEquals(1, s.import("natgeo\n@nasa"))
        assertEquals(1, s.import("https://www.instagram.com/esa/"))
        assertEquals(listOf("esa", "nasa", "natgeo", "pascalweick"), s.accounts().map { it.username })
        assertTrue(s.export().contains(""""site":"Instagram","handle":"nasa""""))
        assertEquals(4, IgStore(File(tmp.root, "other.json")).import(s.export()))
    }

    @Test
    fun `a broken file starts empty instead of crashing`() {
        file().writeText("{ not json")
        assertTrue(IgStore(file()).accounts().isEmpty())
    }

    @Test
    fun `listeners hear changes`() {
        val s = IgStore(file())
        var calls = 0
        val l = { calls++ ; Unit }
        s.addListener(l)
        s.follow("natgeo")
        s.unfollow("natgeo")
        s.removeListener(l)
        s.follow("nasa")
        assertEquals(2, calls)
    }
}
