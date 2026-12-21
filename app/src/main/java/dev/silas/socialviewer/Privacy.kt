package dev.silas.socialviewer

import java.net.URI
import java.net.URLDecoder

/**
 * Anti-tracking rules, kept free of Android types so they can be unit-tested.
 * Used by every WebView in the app to block requests, unwrap redirect links and clean URLs.
 */
object Privacy {

    /** Sent with every page load the app starts itself. */
    val HEADERS = mapOf("DNT" to "1", "Sec-GPC" to "1")

    /** Analytics, ads, attribution and error-reporting domains (and their subdomains). */
    private val BLOCKED_DOMAINS = setOf(
        // Google
        "google-analytics.com", "googletagmanager.com", "googletagservices.com", "doubleclick.net",
        "googlesyndication.com", "googleadservices.com", "app-measurement.com", "adservice.google.com",
        // Meta
        "connect.facebook.net", "pixel.facebook.com", "an.facebook.com",
        // X
        "analytics.twitter.com", "ads-twitter.com", "ads-api.twitter.com", "ads-api.x.com", "analytics.x.com",
        // TikTok
        "analytics.tiktok.com", "ads.tiktok.com", "business-api.tiktok.com",
        // Reddit
        "events.reddit.com", "events.redditmedia.com", "w3-reporting.reddit.com", "error-tracking.reddit.com",
        "alb.reddit.com", "pixel-config.reddit.com",
        // Pinterest
        "ct.pinterest.com", "trk.pinterest.com", "log.pinterest.com",
        // Common third parties
        "sentry.io", "sentry-cdn.com", "hotjar.com", "segment.io", "segment.com", "amplitude.com",
        "mixpanel.com", "branch.io", "app.link", "adjust.com", "appsflyer.com", "onelink.me",
        "scorecardresearch.com", "quantserve.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "bat.bing.com", "clarity.ms", "newrelic.com", "nr-data.net", "bugsnag.com", "datadoghq.com",
        "browser-intake-datadoghq.com", "fullstory.com", "optimizely.com", "adnxs.com", "moatads.com",
    )

    /** TikTok/ByteDance telemetry hosts: mon-va.tiktokv.com, mcs-va.tiktokv.com, libraweb-va.tiktok.com … */
    private val BLOCKED_HOST = Regex("""^(mon|mcs|log|libraweb|abtest)[\w-]*\.(tiktokv|tiktokw|tiktok|byteoversea|ibytedtos)\.""")

    /** First-party logging endpoints on the sites' own hosts. */
    private val BLOCKED_PATHS = listOf(
        Regex("""^/logging(/|_client_events)"""),     // Instagram / Threads (falco, client events)
        Regex("""^/ajax/bz"""),                        // Instagram / Facebook batched logging
        Regex("""^/api/v1/web/logging"""),
        Regex("""^/tr/?$"""),                          // Facebook pixel endpoint
        Regex("""/jot/"""),                            // X client event logging (1.1/jot/client_event…)
        Regex("""^/i/adsct"""),                        // X ad conversion
        Regex("""^/svc/shreddit/events"""),            // Reddit events
        Regex("""^/v\d+/(user_events|log|collect)(/|$)"""), // misc collectors (not /v1/login!)
    )

    /** Redirect wrappers that hide (and count clicks on) the real target, with its query parameter. */
    private val REDIRECTORS = mapOf(
        "l.instagram.com" to "u", "l.facebook.com" to "u", "lm.facebook.com" to "u", "l.threads.net" to "u",
        "l.threads.com" to "u", "out.reddit.com" to "url", "www.google.com" to "q", "google.com" to "q",
        "www.youtube.com" to "q", "href.li" to "", "www.pinterest.com" to "url",
    )

    private val TRACKING_PARAMS = setOf(
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid", "rdt_cid",
        "igsh", "igshid", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok", "oly_anon_id", "oly_enc_id",
        "vero_id", "wickedid", "s_cid", "spm", "si", "ref_src", "ref_url",
    )

    fun shouldBlock(url: String): Boolean {
        val uri = parse(url) ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (BLOCKED_DOMAINS.any { host == it || host.endsWith(".$it") }) return true
        if (BLOCKED_HOST.containsMatchIn(host)) return true
        val isSiteHost = Sites.ALL.any { site -> site.inAppDomains.any { host == it || host.endsWith(".$it") } }
        val path = uri.rawPath ?: return false
        return isSiteHost && BLOCKED_PATHS.any { it.containsMatchIn(path) }
    }

    /** The real target of a redirect wrapper like l.instagram.com/?u=…, or null if [url] isn't one. */
    fun unwrapRedirect(url: String): String? {
        val uri = parse(url) ?: return null
        val host = uri.host?.lowercase() ?: return null
        val param = REDIRECTORS[host] ?: return null
        val path = uri.rawPath.orEmpty()
        // Only the redirect endpoints of the multi-purpose hosts.
        when (host) {
            "www.google.com", "google.com" -> if (path != "/url") return null
            "www.youtube.com" -> if (path != "/redirect") return null
            "www.pinterest.com" -> if (!path.startsWith("/offsite")) return null
            "l.facebook.com", "lm.facebook.com" -> if (path != "/l.php") return null
        }
        if (param.isEmpty()) return uri.rawQuery?.let(::decode)?.takeIf { it.startsWith("http") }
        val value = uri.rawQuery?.split('&')
            ?.firstOrNull { it.substringBefore('=') == param }
            ?.substringAfter('=', "")
            ?.let(::decode)
        return value?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    /** Removes common tracking parameters from any URL (site-specific ones are handled by [Sites.clean]). */
    fun cleanExternal(url: String): String {
        val uri = parse(url) ?: return url
        val query = uri.rawQuery ?: return url
        val kept = query.split('&').filter { p ->
            val key = p.substringBefore('=').lowercase()
            p.isNotEmpty() && key !in TRACKING_PARAMS && !key.startsWith("utm_")
        }
        if (kept.size == query.split('&').size) return url
        val base = url.substringBefore('?')
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        return base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + fragment
    }

    /** Full cleanup for a link: unwrap redirect wrappers, then strip tracking parameters. */
    fun cleanLink(url: String): String {
        val target = unwrapRedirect(url) ?: url
        return if (Sites.isHandled(target)) Sites.clean(target) else cleanExternal(target)
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun parse(url: String): URI? = try { URI(url.trim()) } catch (_: Exception) { null }
}
