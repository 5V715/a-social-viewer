package dev.silas.socialviewer.follow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "follows.json")

    private fun ok(vararg posts: Pair<String, Long?>, private: Boolean = false) = FetchResult.Ok(
        Profile(displayName = "Pascal", avatarUrl = "https://cdn/p.jpg", isPrivate = private, networkId = "42",
            posts = posts.map { (id, t) -> PostData(id, "https://x/$id", t, "https://cdn/$id.jpg", "text $id") }),
        via = "test", diagnostics = "diag",
    )

    @Test
    fun `follow on any network, normalised, idempotent, survives restarts`() {
        val s = AccountStore(file())
        assertEquals("Instagram:pascal.weick", s.follow("Instagram", "@Pascal.Weick"))
        assertNull(s.follow("Instagram", "pascal.weick"))
        assertEquals("TikTok:@khaby.lame", s.follow("TikTok", "Khaby.Lame"))
        assertEquals("Reddit:r/kotlin", s.follow("Reddit", "r/Kotlin"))
        assertEquals("X:nasa", s.follow("X", "@NASA"))
        assertNull(s.follow("Instagram", "explore"))
        assertNull(s.follow("Instagram", "jane doe"))
        assertNull(s.follow("Myspace", "tom"))
        assertEquals(
            listOf("Instagram:pascal.weick", "Reddit:r/kotlin", "TikTok:@khaby.lame", "X:nasa"),
            AccountStore(file()).accounts().map { it.key },
        )
        assertEquals(listOf("Instagram", "TikTok", "X", "Reddit"), s.networks())
    }

    @Test
    fun `refresh results never remove accounts`() {
        val s = AccountStore(file())
        val key = s.follow("Instagram", "pascalweick")!!
        s.applyFailure(key, FetchResult.Fail(FetchError.RATE_LIMITED, "rate limit", "d"))
        s.applyResult(key, ok())
        assertEquals(listOf(key), AccountStore(file()).accounts().map { it.key })
        assertEquals(FetchError.UNREADABLE, s.account(key)!!.lastError) // read, but no posts
    }

    @Test
    fun `first read is a baseline, later posts are new until seen`() {
        val s = AccountStore(file())
        val key = s.follow("TikTok", "@user")!!
        s.applyResult(key, ok("2" to 2000L, "1" to 1000L), now = 10)
        assertEquals(0, s.newCountFor(key))
        assertEquals("2 posts via test", s.account(key)!!.lastStatus)
        s.applyResult(key, ok("3" to 3000L, "2" to 2000L), now = 20)
        assertEquals(listOf("3", "2", "1"), s.posts(key).map { it.id })
        assertEquals(1, s.newCountFor(key))
        s.markSeen(key, "3")
        assertEquals(0, AccountStore(file()).newCountFor(key))
    }

    @Test
    fun `feed mixes networks newest first and filters by network`() {
        val s = AccountStore(file())
        val ig = s.follow("Instagram", "a")!!
        val tt = s.follow("TikTok", "@b")!!
        s.applyResult(ig, ok("i1" to 1000L, "i2" to 3000L))
        s.applyResult(tt, ok("t1" to 2000L))
        assertEquals(listOf("i2", "t1", "i1"), s.feed().map { it.id })
        assertEquals(listOf("t1"), s.feed("TikTok").map { it.id })
        // Same post id on two networks stays two posts.
        val x = s.follow("X", "c")!!
        s.applyResult(x, ok("i1" to 4000L))
        assertEquals(4, s.feed().size)
    }

    @Test
    fun `failures keep earlier posts and details, unfollow removes posts`() {
        val s = AccountStore(file())
        val key = s.follow("Instagram", "pascalweick")!!
        s.applyResult(key, ok("DAbcdefghij" to 2000L))
        s.applyFailure(key, FetchResult.Fail(FetchError.LOGIN_REQUIRED, "login wall", "d2"))
        assertEquals("Pascal", s.account(key)!!.displayName)
        assertEquals("42", s.account(key)!!.networkId)
        assertEquals(1, s.posts(key).size)
        s.unfollow(key)
        assertFalse(s.isFollowed("Instagram", "pascalweick"))
        assertTrue(s.feed().isEmpty())
    }

    @Test
    fun `keeps at most MAX_POSTS per account`() {
        val s = AccountStore(file())
        val key = s.follow("Instagram", "a")!!
        s.applyResult(key, ok(*(1..60).map { "p$it" to it * 1000L }.toTypedArray()))
        assertEquals(AccountStore.MAX_POSTS, s.posts(key).size)
        assertEquals(60_000L, s.posts(key).first().takenAt)
    }

    @Test
    fun `imports every export format and profile links`() {
        val s = AccountStore(file())
        val old = """[{"site":"Instagram","handle":"natgeo"},{"site":"TikTok","handle":"@x.y"},{"site":"Reddit","handle":"r/kotlin"},{"site":"Myspace","handle":"tom"}]"""
        assertEquals(3, s.import(old))
        assertEquals(2, s.import("https://www.instagram.com/esa/\nhttps://x.com/nasa"))
        assertEquals(5, AccountStore(File(tmp.root, "other.json")).import(s.export()))
    }

    @Test
    fun `migrates the Instagram-only store and the first list`() {
        val ig = File(tmp.root, "instagram.json")
        ig.writeText("""{"version":2,"accounts":[{"username":"pascalweick","addedAt":1},{"username":"natgeo","addedAt":2}],"posts":{}}""")
        val s = AccountStore(file())
        AccountStore.migrate(s, ig, """[{"site":"X","handle":"nasa"},{"site":"Instagram","handle":"natgeo"}]""")
        assertEquals(listOf("Instagram:natgeo", "Instagram:pascalweick", "X:nasa"), s.accounts().map { it.key })
    }

    @Test
    fun `a broken file starts empty instead of crashing`() {
        file().writeText("{ not json")
        assertTrue(AccountStore(file()).accounts().isEmpty())
    }
}
