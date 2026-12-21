package dev.silas.socialviewer.follow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshPlanTest {

    private val min = 60_000L
    private val now = 1_000 * min
    private fun acc(network: String, handle: String, triedMinAgo: Long?) =
        Account(network, handle, addedAt = 0, lastAttemptAt = triedMinAgo?.let { now - it * min } ?: 0)

    private fun plan(accounts: List<Account>, explicit: Set<String>? = null, force: Boolean = false, cooling: Map<String, Long> = emptyMap()) =
        RefreshPlan.plan(accounts, explicit, force, now, 20 * min, cooling) { "T" }

    @Test
    fun `one lane per network, stale accounts only, least recently tried first`() {
        val p = plan(listOf(
            acc("Instagram", "a", 30), acc("Instagram", "b", 5), acc("Instagram", "c", null), acc("Instagram", "d", 90),
            acc("TikTok", "@x", 25), acc("Reddit", "r/kotlin", 1),
        ))
        assertEquals(listOf("Instagram:c", "Instagram:d", "Instagram:a"), p.lanes["Instagram"])
        assertEquals(listOf("TikTok:@x"), p.lanes["TikTok"])
        assertEquals(setOf("Instagram", "TikTok"), p.lanes.keys)
        assertEquals(4, p.total)
    }

    @Test
    fun `automatic runs are capped per network, manual refresh is not`() {
        val many = (1..50).map { acc("Instagram", "u$it", 100L + it) }
        val auto = plan(many)
        assertEquals(RefreshPlan.AUTO_CAP_PER_NETWORK, auto.lanes["Instagram"]!!.size)
        assertEquals("Instagram:u50", auto.lanes["Instagram"]!!.first()) // longest ago first
        assertTrue(auto.notes.single().contains("20 of 50"))
        val manual = plan(many, force = true)
        assertEquals(50, manual.total)
        assertTrue(manual.notes.isEmpty())
    }

    @Test
    fun `a cooling network is left alone, even on manual refresh and for single accounts`() {
        val accounts = listOf(acc("Instagram", "a", 30), acc("TikTok", "@x", 30))
        val cooling = mapOf("Instagram" to now + 10 * min, "TikTok" to now - 1)
        val p = plan(accounts, force = true, cooling = cooling)
        assertEquals(setOf("TikTok"), p.lanes.keys)
        assertTrue(p.notes.single().startsWith("Instagram is paused until T"))
        assertEquals(0, plan(accounts, explicit = setOf("Instagram:a"), cooling = cooling).total)
    }

    @Test
    fun `explicit accounts ignore staleness`() {
        val p = plan(listOf(acc("X", "nasa", 1), acc("X", "esa", 1)), explicit = setOf("X:nasa"))
        assertEquals(mapOf("X" to listOf("X:nasa")), p.lanes)
    }

    @Test
    fun `cooldown doubles and is capped`() {
        assertEquals(30 * min, RefreshPlan.cooldownMs(1))
        assertEquals(60 * min, RefreshPlan.cooldownMs(2))
        assertEquals(120 * min, RefreshPlan.cooldownMs(3))
        assertEquals(360 * min, RefreshPlan.cooldownMs(5))
        assertEquals(360 * min, RefreshPlan.cooldownMs(40))
    }
}
