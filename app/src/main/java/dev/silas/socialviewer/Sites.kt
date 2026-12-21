package dev.silas.socialviewer

import java.net.URI
import java.net.URISyntaxException

/**
 * A social site whose links A Social Viewer handles. Keep [hosts] in sync with the VIEW intent filter in
 * AndroidManifest.xml (a unit test checks this).
 */
data class Site(
    val name: String,
    /** Exact hosts claimed in the manifest. */
    val hosts: Set<String>,
    /** Domains (and their subdomains) the site needs inside the WebView: CDNs, login, short links. */
    val inAppDomains: Set<String>,
    val home: String,
    /** Host every link is rewritten to, or null to keep the host as is. */
    val canonicalHost: String? = null,
    val trackingParams: Set<String> = emptySet(),
    /** Public embed page for a single post (usually without login wall), or null. */
    val embed: (path: String) -> String? = { null },
    /** Account handle if the path is a profile page (e.g. "natgeo", "@user", "r/kotlin"), else null. */
    val profile: (path: String) -> String? = { null },
    val profileUrl: (handle: String) -> String = { "$home$it" },
    /** Stories page for a handle; null where the site has no story pages. */
    val storyUrl: ((handle: String) -> String)? = null,
    /**
     * Regex over absolute link URLs on a profile page that identifies a post; group 1 is the post id.
     * Null if new-post checks aren't supported for this site.
     */
    val postPattern: String? = null,
    /** Link to a single post from its id, for posts known only from captured JSON; null if unsupported. */
    val postUrl: ((handle: String, id: String) -> String)? = null,
)

/** Single-segment profile paths like /natgeo/, minus the site's own top-level pages. */
private fun topLevelProfile(pattern: String, reserved: Set<String>): (String) -> String? = { path ->
    Regex("^/($pattern)/?$").find(path)?.groupValues?.get(1)?.takeIf { it.lowercase() !in reserved }
}

object Sites {

    val ALL: List<Site> = listOf(
        Site(
            name = "Instagram",
            hosts = setOf("instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am", "www.instagr.am"),
            inAppDomains = setOf("instagram.com", "cdninstagram.com", "instagr.am", "facebook.com", "fbcdn.net", "fbsbx.com"),
            home = "https://www.instagram.com/",
            canonicalHost = "www.instagram.com",
            trackingParams = setOf("igsh", "igshid", "ig_rid", "img_index_hint"),
            embed = { path ->
                Regex("^/(?:[^/]+/)?(p|reels?|tv)/([A-Za-z0-9_-]+)").find(path)?.let {
                    val kind = if (it.groupValues[1] == "reels") "reel" else it.groupValues[1]
                    "https://www.instagram.com/$kind/${it.groupValues[2]}/embed/captioned/"
                }
            },
            profile = topLevelProfile(
                "[A-Za-z0-9._]{1,30}",
                setOf("explore", "reels", "reel", "p", "tv", "stories", "direct", "accounts", "about", "legal",
                    "developer", "privacy", "terms", "challenge", "emails", "session", "web", "api", "graphql", "static"),
            ),
            storyUrl = { "https://www.instagram.com/stories/$it/" },
            postPattern = """/(?:p|reel)/([A-Za-z0-9_-]{5,})""",
            postUrl = { _, id -> "https://www.instagram.com/p/$id/" },
        ),
        Site(
            name = "TikTok",
            hosts = setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com", "vm.tiktok.com", "vt.tiktok.com"),
            inAppDomains = setOf("tiktok.com", "tiktokcdn.com", "tiktokcdn-eu.com", "tiktokcdn-us.com", "tiktokv.com", "tiktokv.eu", "ttwstatic.com", "byteoversea.com", "ibytedtos.com"),
            home = "https://www.tiktok.com/",
            trackingParams = setOf("_t", "_r", "is_from_webapp", "sender_device", "sender_web_id", "share_app_id", "share_item_id", "share_link_id", "social_sharing", "source", "tt_from", "u_code", "user_id", "web_id", "_d", "checksum", "sec_uid", "timestamp", "is_copy_url", "embed_source", "refer", "referer_url", "referer_video_id"),
            embed = { path ->
                Regex("^/@[^/]+/(?:video|photo)/(\\d+)").find(path)?.let { "https://www.tiktok.com/embed/v2/${it.groupValues[1]}" }
            },
            profile = { path -> Regex("^/(@[A-Za-z0-9._]+)/?$").find(path)?.groupValues?.get(1) },
            postPattern = """/@[^/]+/(?:video|photo)/(\d+)""",
            postUrl = { handle, id -> "https://www.tiktok.com/$handle/video/$id" },
        ),
        Site(
            name = "X",
            hosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com"),
            inAppDomains = setOf("x.com", "twitter.com", "twimg.com", "t.co", "pscp.tv", "periscope.tv"),
            home = "https://x.com/",
            canonicalHost = "x.com",
            trackingParams = setOf("s", "t", "ref_src", "ref_url"),
            embed = { path ->
                Regex("^/[^/]+/status(?:es)?/(\\d+)").find(path)?.let {
                    "https://platform.twitter.com/embed/Tweet.html?id=${it.groupValues[1]}&dnt=true"
                }
            },
            profile = topLevelProfile(
                "[A-Za-z0-9_]{1,15}",
                setOf("home", "explore", "notifications", "messages", "i", "search", "settings", "compose", "login",
                    "logout", "signup", "tos", "privacy", "jobs", "premium", "communities", "lists", "bookmarks"),
            ),
            postPattern = """/[A-Za-z0-9_]{1,15}/status/(\d+)""",
            postUrl = { handle, id -> "https://x.com/$handle/status/$id" },
        ),
        Site(
            name = "Threads",
            hosts = setOf("threads.net", "www.threads.net", "threads.com", "www.threads.com"),
            inAppDomains = setOf("threads.net", "threads.com", "cdninstagram.com", "instagram.com", "fbcdn.net", "facebook.com"),
            home = "https://www.threads.com/",
            trackingParams = setOf("igsh", "igshid", "xmt", "slof"),
            embed = { path ->
                Regex("^/(@[^/]+)/post/([A-Za-z0-9_-]+)").find(path)?.let {
                    "https://www.threads.com/${it.groupValues[1]}/post/${it.groupValues[2]}/embed"
                }
            },
            profile = { path -> Regex("^/(@[A-Za-z0-9._]+)/?$").find(path)?.groupValues?.get(1) },
            postPattern = """/@[^/]+/post/([A-Za-z0-9_-]+)""",
            postUrl = { handle, id -> "https://www.threads.com/$handle/post/$id" },
        ),
        Site(
            name = "Reddit",
            hosts = setOf("reddit.com", "www.reddit.com", "m.reddit.com", "old.reddit.com", "new.reddit.com", "redd.it"),
            inAppDomains = setOf("reddit.com", "redd.it", "redditmedia.com", "redditstatic.com", "redditinc.com"),
            home = "https://www.reddit.com/",
            trackingParams = setOf("share_id", "ref", "ref_source", "ref_campaign", "rdt"),
            profile = { path ->
                Regex("^/(r|u|user)/([A-Za-z0-9_-]+)/?$").find(path)?.let {
                    (if (it.groupValues[1] == "r") "r/" else "u/") + it.groupValues[2]
                }
            },
            profileUrl = { "https://www.reddit.com/$it/" },
            postPattern = """/comments/([a-z0-9]+)""",
            postUrl = { _, id -> "https://www.reddit.com/comments/$id/" },
        ),
        Site(
            name = "Facebook",
            hosts = setOf("facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com", "fb.com", "fb.watch", "www.fb.watch"),
            inAppDomains = setOf("facebook.com", "fb.com", "fb.watch", "fbcdn.net", "fbsbx.com", "facebook.net"),
            home = "https://www.facebook.com/",
            trackingParams = setOf("mibextid", "rdid", "sfnsn", "__cft__", "__tn__", "eav"),
            profile = topLevelProfile(
                "[A-Za-z0-9.]{5,50}",
                setOf("watch", "groups", "marketplace", "events", "pages", "login", "reel", "reels", "stories",
                    "photo", "photos", "videos", "gaming", "friends", "messages", "notifications", "settings",
                    "help", "privacy", "policies", "bookmarks", "search", "share", "story.php", "profile.php"),
            ),
        ),
        Site(
            name = "Pinterest",
            hosts = setOf("pinterest.com", "www.pinterest.com", "de.pinterest.com", "pin.it"),
            inAppDomains = setOf("pinterest.com", "pinterest.de", "pin.it", "pinimg.com"),
            home = "https://www.pinterest.com/",
            trackingParams = setOf("invite_code", "sender", "sfo", "mweb_unauth_id"),
            profile = topLevelProfile(
                "[A-Za-z0-9_]{3,30}",
                setOf("pin", "search", "ideas", "today", "explore", "login", "signup", "settings", "business",
                    "news_hub", "videos", "shopping", "categories", "topics", "about", "_"),
            ),
            postPattern = """/pin/(\d+)""",
            postUrl = { _, id -> "https://www.pinterest.com/pin/$id/" },
        ),
    )

    val ALL_HOSTS: Set<String> = ALL.flatMapTo(mutableSetOf()) { it.hosts }

    /** Schemes the pages use to push towards a native app or an app store. */
    private val BLOCKED_SCHEMES = setOf(
        "intent", "market", "itms-apps", "itms-services",
        "instagram", "fb", "fb-messenger", "barcelona",          // Meta (barcelona = Threads)
        "snssdk1233", "snssdk1180", "snssdk1128", "tiktok",       // TikTok / ByteDance
        "twitter", "reddit", "pinterest",
    )

    private val BLOCKED_HOSTS = setOf("play.google.com", "apps.apple.com", "itunes.apple.com", "app.adjust.com", "onelink.me", "app.link")

    private val COMMON_TRACKING = setOf("fbclid", "gclid", "si")

    enum class Action { LOAD_IN_APP, BLOCK, OPEN_EXTERNALLY }

    /** The site a link was claimed for (exact manifest hosts only). */
    fun siteFor(url: String): Site? = host(url)?.let { h -> ALL.firstOrNull { h in it.hosts } }

    fun isHandled(url: String): Boolean = siteFor(url) != null

    fun byName(name: String): Site? = ALL.firstOrNull { it.name == name }

    /**
     * Turns what the user typed for [site] into a follow: a username ("natgeo", "@natgeo"),
     * a Reddit "r/name" / "u/name", or a pasted profile link (whose own site then wins).
     * Validated through the same profile rules as browsing, so reserved names like "explore" fail.
     */
    fun followFromInput(site: Site, input: String): Follow? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("http://") || text.startsWith("https://")) return profileOf(text)
        val bare = text.trimStart('@', '/').trimEnd('/')
        if (bare.isEmpty() || bare.any { it.isWhitespace() }) return null
        val candidate = when (site.name) {
            "TikTok", "Threads" -> "@$bare"
            "Reddit" -> Regex("^(r|u|user)/(.+)$").find(bare)
                ?.let { (if (it.groupValues[1] == "r") "r/" else "u/") + it.groupValues[2] }
                ?: "u/$bare"
            else -> bare
        }
        val follow = Follow(site.name, candidate)
        return follow.takeIf { profileOf(site.profileUrl(candidate)) == it }
    }

    /** The followable account behind a profile URL, or null if the page isn't a profile. */
    fun profileOf(url: String): Follow? {
        val site = siteFor(url) ?: return null
        val path = parse(url)?.rawPath ?: return null
        return site.profile(path)?.let { Follow(site.name, it) }
    }

    /**
     * Decide what to do with a top-level navigation the page started. [extraInAppHosts]: additional
     * hosts (and subdomains) to keep in the app, e.g. a configured story viewer.
     */
    fun classify(url: String, extraInAppHosts: Set<String> = emptySet()): Action {
        val uri = parse(url) ?: return Action.BLOCK
        val scheme = uri.scheme?.lowercase() ?: return Action.BLOCK
        if (scheme in BLOCKED_SCHEMES || (scheme != "http" && scheme != "https")) return Action.BLOCK
        val host = uri.host?.lowercase() ?: return Action.BLOCK
        if (BLOCKED_HOSTS.any { host.matchesDomain(it) }) return Action.BLOCK
        if (host == "platform.twitter.com") return Action.LOAD_IN_APP
        if (extraInAppHosts.any { host.matchesDomain(it) }) return Action.LOAD_IN_APP
        if (ALL.any { site -> site.inAppDomains.any { host.matchesDomain(it) } }) return Action.LOAD_IN_APP
        return Action.OPEN_EXTERNALLY
    }

    /** Force https, apply the site's canonical host and drop share-tracking query parameters. */
    fun clean(url: String): String {
        val site = siteFor(url) ?: return url
        val uri = parse(url) ?: return url
        val drop = site.trackingParams + COMMON_TRACKING
        val query = uri.rawQuery
            ?.split('&')
            ?.filter { p ->
                val key = p.substringBefore('=').lowercase()
                p.isNotEmpty() && key !in drop && !key.startsWith("utm_")
            }
            ?.joinToString("&")
            ?.ifEmpty { null }
        val host = site.canonicalHost ?: uri.host.lowercase()
        val path = uri.rawPath?.ifEmpty { "/" } ?: "/"
        return buildString {
            append("https://").append(host).append(path)
            if (query != null) append('?').append(query)
            uri.rawFragment?.let { append('#').append(it) }
        }
    }

    fun embedUrl(url: String): String? {
        val site = siteFor(url) ?: return null
        val path = parse(url)?.rawPath ?: return null
        return site.embed(path)
    }

    /** Maps an embed page back to the normal post URL, so share/open-in-browser use the real link. */
    fun unembed(url: String): String {
        val uri = parse(url) ?: return url
        val path = uri.rawPath ?: return url
        Regex("^/(p|reel|tv)/([A-Za-z0-9_-]+)/embed").find(path)?.takeIf { uri.host?.endsWith("instagram.com") == true }
            ?.let { return "https://www.instagram.com/${it.groupValues[1]}/${it.groupValues[2]}/" }
        Regex("^/embed/v2/(\\d+)").find(path)?.takeIf { uri.host?.endsWith("tiktok.com") == true }
            ?.let { return "https://www.tiktok.com/@/video/${it.groupValues[1]}" }
        Regex("^/(@[^/]+)/post/([A-Za-z0-9_-]+)/embed").find(path)?.takeIf { uri.host?.contains("threads.") == true }
            ?.let { return "https://www.threads.com/${it.groupValues[1]}/post/${it.groupValues[2]}" }
        if (uri.host == "platform.twitter.com") {
            Regex("(?:^|&)id=(\\d+)").find(uri.rawQuery.orEmpty())
                ?.let { return "https://x.com/i/status/${it.groupValues[1]}" }
        }
        return url
    }

    /** First handled link in shared text (e.g. "Look at this! https://vm.tiktok.com/…"). */
    fun extractFromText(text: String): String? =
        Regex("""https?://\S+""").findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ']', '"', '\'') }
            .firstOrNull { isHandled(it) }

    private fun String.matchesDomain(domain: String) = this == domain || endsWith(".$domain")

    private fun host(url: String): String? = parse(url)?.host?.lowercase()

    private fun parse(url: String): URI? = try {
        URI(url.trim())
    } catch (_: URISyntaxException) {
        null
    }
}
