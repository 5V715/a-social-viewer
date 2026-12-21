package dev.silas.socialviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyTest {

    @Test
    fun `blocks analytics, ads and telemetry`() {
        listOf(
            "https://www.google-analytics.com/g/collect?v=2",
            "https://www.googletagmanager.com/gtm.js?id=X",
            "https://connect.facebook.net/en_US/fbevents.js",
            "https://www.facebook.com/tr?id=1&ev=PageView",
            "https://www.instagram.com/logging/falco",
            "https://graph.instagram.com/logging_client_events",
            "https://www.instagram.com/ajax/bz",
            "https://mon-va.tiktokv.com/monitor_browser/collect/batch/",
            "https://mcs-va.tiktokv.com/v1/list",
            "https://analytics.tiktok.com/i18n/pixel/events.js",
            "https://api.x.com/1.1/jot/client_event.json",
            "https://events.reddit.com/v2",
            "https://www.reddit.com/svc/shreddit/events",
            "https://ct.pinterest.com/v3/",
            "https://o123.ingest.sentry.io/api/1/envelope/",
        ).forEach { assertTrue(it, Privacy.shouldBlock(it)) }
    }

    @Test
    fun `does not block content, login or APIs`() {
        listOf(
            "https://www.instagram.com/natgeo/",
            "https://www.instagram.com/api/v1/users/web_profile_info/?username=natgeo",
            "https://www.instagram.com/graphql/query",
            "https://scontent-ber1-1.cdninstagram.com/v/t51/x.jpg",
            "https://www.tiktok.com/api/post/item_list/",
            "https://www.tiktok.com/v1/login",
            "https://v16-webapp.tiktok.com/video.mp4",
            "https://x.com/nasa/status/1",
            "https://abs.twimg.com/responsive-web/client-web/main.js",
            "https://www.reddit.com/r/kotlin/",
            "https://i.pinimg.com/236x/a.jpg",
            "https://example.com/tr", // path rules only apply to the sites' own hosts
            "https://blog.example/logging/howto",
        ).forEach { assertFalse(it, Privacy.shouldBlock(it)) }
    }

    @Test
    fun `unwraps redirect wrappers`() {
        assertEquals(
            "https://example.com/a?b=1",
            Privacy.unwrapRedirect("https://l.instagram.com/?u=https%3A%2F%2Fexample.com%2Fa%3Fb%3D1&e=AT0xyz"),
        )
        assertEquals("https://example.com/", Privacy.unwrapRedirect("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2F&h=AT1"))
        assertEquals("https://example.com/x", Privacy.unwrapRedirect("https://out.reddit.com/t3_abc?url=https%3A%2F%2Fexample.com%2Fx&token=1"))
        assertEquals("https://example.com/", Privacy.unwrapRedirect("https://www.google.com/url?q=https://example.com/&sa=D"))
        assertNull(Privacy.unwrapRedirect("https://www.google.com/search?q=https://example.com"))
        assertNull(Privacy.unwrapRedirect("https://l.instagram.com/?u=javascript%3Aalert(1)"))
        assertNull(Privacy.unwrapRedirect("https://example.com/?u=https://x.org"))
    }

    @Test
    fun `cleans tracking parameters from any link`() {
        assertEquals("https://example.com/a?id=5#top", Privacy.cleanExternal("https://example.com/a?utm_source=ig&id=5&fbclid=XYZ#top"))
        assertEquals("https://example.com/a", Privacy.cleanExternal("https://example.com/a?gclid=1&utm_medium=x"))
        assertEquals("https://example.com/a?q=1", Privacy.cleanExternal("https://example.com/a?q=1"))
        assertEquals(
            "https://example.com/article",
            Privacy.cleanLink("https://l.instagram.com/?u=https%3A%2F%2Fexample.com%2Farticle%3Futm_source%3Dig%26fbclid%3Dabc&e=AT0"),
        )
        assertEquals("https://www.instagram.com/p/X/", Privacy.cleanLink("https://instagram.com/p/X/?igsh=abc"))
    }
}
