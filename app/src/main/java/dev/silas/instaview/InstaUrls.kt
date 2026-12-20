package dev.silas.instaview

import java.net.URI
import java.net.URISyntaxException

/** Pure URL logic, kept free of Android types so it can be unit-tested on the JVM. */
object InstaUrls {

    const val HOME = "https://www.instagram.com/"

    private val INSTAGRAM_HOSTS = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com",
        "instagr.am", "www.instagr.am",
    )

    /** Hosts the page itself needs (login, CDN, consent) and that may stay inside the WebView. */
    private val IN_APP_HOST_SUFFIXES = listOf(
        "instagram.com", "cdninstagram.com", "instagr.am",
        "facebook.com", "fbcdn.net", "fbsbx.com",
    )

    /** Schemes the page uses to push towards the native app or the Play Store. */
    private val BLOCKED_SCHEMES = setOf("intent", "market", "instagram", "fb", "itms-apps", "itms-services")

    private val BLOCKED_HOSTS = setOf("play.google.com", "apps.apple.com", "itunes.apple.com")

    private val TRACKING_PARAMS = setOf("igsh", "igshid", "ig_rid", "img_index_hint", "fbclid")

    private val EMBEDDABLE = Regex("^/(?:[^/]+/)?(p|reel|reels|tv)/([A-Za-z0-9_-]+)")

    enum class Action { LOAD_IN_APP, BLOCK, OPEN_EXTERNALLY }

    fun isInstagram(url: String): Boolean = host(url)?.let { it in INSTAGRAM_HOSTS } == true

    /** Decide what to do with a navigation the page started. */
    fun classify(url: String): Action {
        val uri = parse(url) ?: return Action.BLOCK
        val scheme = uri.scheme?.lowercase() ?: return Action.BLOCK
        if (scheme in BLOCKED_SCHEMES) return Action.BLOCK
        if (scheme != "http" && scheme != "https") return Action.BLOCK
        val host = uri.host?.lowercase() ?: return Action.BLOCK
        if (host in BLOCKED_HOSTS) return Action.BLOCK
        if (IN_APP_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }) return Action.LOAD_IN_APP
        return Action.OPEN_EXTERNALLY
    }

    /** Force https, normalise instagr.am / m. hosts and drop share-tracking query parameters. */
    fun clean(url: String): String {
        val uri = parse(url) ?: return url
        if (!isInstagram(url)) return url
        val query = uri.rawQuery
            ?.split('&')
            ?.filter { it.isNotEmpty() && it.substringBefore('=').lowercase() !in TRACKING_PARAMS && !it.startsWith("utm_") }
            ?.joinToString("&")
            ?.ifEmpty { null }
        val path = uri.rawPath?.ifEmpty { "/" } ?: "/"
        return buildString {
            append("https://www.instagram.com").append(path)
            if (query != null) append('?').append(query)
            uri.rawFragment?.let { append('#').append(it) }
        }
    }

    /** For posts, reels and IGTV, the public embed page (no login wall). Null if not embeddable. */
    fun embedUrl(url: String): String? {
        if (!isInstagram(url)) return null
        val path = parse(url)?.rawPath ?: return null
        val match = EMBEDDABLE.find(path) ?: return null
        val kind = if (match.groupValues[1] == "reels") "reel" else match.groupValues[1]
        return "https://www.instagram.com/$kind/${match.groupValues[2]}/embed/captioned/"
    }

    /** First http(s) Instagram link in shared text (e.g. "Look at this! https://instagram.com/p/…"). */
    fun extractFromText(text: String): String? =
        Regex("""https?://\S+""").findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ']', '"', '\'') }
            .firstOrNull { isInstagram(it) }

    private fun host(url: String): String? = parse(url)?.host?.lowercase()

    private fun parse(url: String): URI? = try {
        URI(url.trim())
    } catch (_: URISyntaxException) {
        null
    }
}
