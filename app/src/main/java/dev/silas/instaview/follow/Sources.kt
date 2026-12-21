package dev.silas.instaview.follow

import dev.silas.instaview.ig.IgParser
import dev.silas.instaview.ig.IgClient
import dev.silas.instaview.ig.IgError
import dev.silas.instaview.follow.SourceSupport.https
import dev.silas.instaview.follow.SourceSupport.site
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/** The source for each network. */
object Sources {
    val ALL: List<Source> = listOf(
        InstagramSource, TikTokSource, XSource, ThreadsSource, RedditSource, FacebookSource, PinterestSource,
    )

    fun of(network: String): Source? = ALL.firstOrNull { it.network == network }
}

// --- Instagram -------------------------------------------------------------------------------------

/**
 * Loads the profile page in the hidden WebView and, from inside that page, requests the profile JSON
 * Instagram's web app uses (same origin, Instagram's own cookies, real browser). Also reads what the
 * page loaded itself and its post links. A login inside InstaView applies automatically.
 */
object InstagramSource : Source {
    override val network = "Instagram"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        val req = PageReader.Request(
            url = "https://www.instagram.com/$handle/",
            script = script(env.extractJs, handle),
            isDone = { it != null && !it.contains("\"res\":null") },
        )
        env.reader.read(req) { r -> done(interpret(r.value, handle, r.describe("profile page"), r.loginWall)) }
    }

    fun script(extractJs: String, handle: String): String {
        val user = JSONObject.quote(handle)
        val start = "if (!window.__ivIgReq) { window.__ivIgReq = 1; try { " +
            "var m = document.cookie.match(/(?:^|; )csrftoken=([^;]+)/); " +
            "fetch('/api/v1/users/web_profile_info/?username=' + encodeURIComponent($user), { credentials: 'include', " +
            "headers: { 'x-ig-app-id': '${IgClient.WEB_APP_ID}', 'x-csrftoken': m ? m[1] : '', 'x-requested-with': 'XMLHttpRequest', 'accept': '*/*' } })" +
            ".then(function (r) { return r.text().then(function (t) { window.__ivIgRes = { status: r.status, body: t.slice(0, 3000000) }; }); })" +
            ".catch(function (e) { window.__ivIgRes = { status: 0, body: String(e) }; }); " +
            "} catch (e) { window.__ivIgRes = { status: 0, body: String(e) }; } }"
        return SourceSupport.pageScript(extractJs, site(network), "res: (function(){ $start; return window.__ivIgRes || null; })()")
    }

    /** Pure: turns the page script's result into a fetch result. */
    fun interpret(value: String?, handle: String, pageDiag: String, loginWall: Boolean): FetchResult {
        val o = SourceSupport.parseObject(value)
        val res = o?.optJSONObject("res")
        val status = res?.optInt("status", 0) ?: -1
        val body = res?.optString("body").orEmpty()
        val pagePosts = SourceSupport.postsFromPage(site(network), handle, o?.optJSONArray("links"), o?.optJSONArray("cap"))
        val diag = pageDiag + "\nprofile JSON (in page): " +
            (if (res == null) "no answer" else "HTTP $status · ${body.length} chars · " + body.take(300).replace(Regex("\\s+"), " ")) +
            "\npage data: " + SourceSupport.summary(pagePosts)

        val parsed = if (status == 200) IgParser.parseProfile(body, handle) else null
        if (parsed is IgParser.Parsed.Ok) {
            val p = parsed.value
            val jsonPosts = p.posts.map {
                PostData(it.shortcode, "https://www.instagram.com/p/${it.shortcode}/", it.takenAt, it.thumbUrl, it.caption, it.isVideo, it.isCarousel)
            }
            val posts = jsonPosts.ifEmpty { pagePosts }
            return FetchResult.Ok(
                Profile(p.fullName, p.avatarUrl, p.bio, p.followers, p.postCount, p.isPrivate, p.userId, posts),
                via = if (jsonPosts.isNotEmpty()) "profile JSON" else "page data",
                diagnostics = diag + "\nparsed: ${jsonPosts.size} posts from JSON, private=${p.isPrivate}",
            )
        }
        if (pagePosts.isNotEmpty()) return FetchResult.Ok(Profile(posts = pagePosts), "page data", diag)

        val error = when {
            parsed is IgParser.Parsed.Fail -> parsed.error.toFetchError()
            status == 429 || "wait a few minutes" in body.lowercase() -> FetchError.RATE_LIMITED
            status == 401 || status == 403 || loginWall -> FetchError.LOGIN_REQUIRED
            status == 404 -> FetchError.NOT_FOUND
            res == null && o == null -> FetchError.NETWORK
            else -> FetchError.UNREADABLE
        }
        return FetchResult.Fail(error, FetchResult.messageFor(error), diag)
    }

    private fun IgError.toFetchError() = when (this) {
        IgError.LOGIN_REQUIRED -> FetchError.LOGIN_REQUIRED
        IgError.RATE_LIMITED -> FetchError.RATE_LIMITED
        IgError.NOT_FOUND -> FetchError.NOT_FOUND
        IgError.NETWORK -> FetchError.NETWORK
        IgError.PRIVATE, IgError.UNREADABLE -> FetchError.UNREADABLE
    }
}

// --- TikTok ----------------------------------------------------------------------------------------

/** Profile page in the hidden WebView: user details from the embedded rehydration JSON, videos from what the page loads. */
object TikTokSource : Source {
    override val network = "TikTok"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        val user = "user: (function(){ try { var el = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__'); " +
            "if (!el) return null; var d = JSON.parse(el.textContent); var s = d.__DEFAULT_SCOPE__ || {}; " +
            "return s['webapp.user-detail'] || null; } catch (e) { return null; } })()"
        val req = PageReader.Request(
            url = "https://www.tiktok.com/$handle",
            script = SourceSupport.pageScript(env.extractJs, site(network), user),
            isDone = { it != null && (it.contains("\"cap\":[\"") || it.contains("\"links\":[\"")) },
            maxPolls = 14,
        )
        env.reader.read(req) { r -> done(interpret(r.value, handle, r.describe("profile page"), r.loginWall)) }
    }

    fun interpret(value: String?, handle: String, diag: String, loginWall: Boolean): FetchResult {
        val o = SourceSupport.parseObject(value) ?: return FetchResult.Fail(FetchError.NETWORK, FetchResult.messageFor(FetchError.NETWORK), diag)
        val detail = o.optJSONObject("user")
        val info = detail?.optJSONObject("userInfo")
        val u = info?.optJSONObject("user")
        val stats = info?.optJSONObject("stats")
        val posts = SourceSupport.postsFromPage(site(network), handle, o.optJSONArray("links"), o.optJSONArray("cap"))
            .map { it.copy(isVideo = "/video/" in it.url) }
        val fullDiag = diag + "\nuser detail: statusCode=${detail?.opt("statusCode")} · user=${u != null}\npage data: " + SourceSupport.summary(posts)
        if (u == null && posts.isEmpty()) {
            val code = detail?.optInt("statusCode", 0) ?: 0
            val error = when {
                code != 0 -> FetchError.NOT_FOUND
                loginWall -> FetchError.LOGIN_REQUIRED
                else -> FetchError.UNREADABLE
            }
            return FetchResult.Fail(error, FetchResult.messageFor(error), fullDiag)
        }
        val profile = Profile(
            displayName = u?.optString("nickname")?.takeIf { it.isNotEmpty() },
            avatarUrl = https(u?.optString("avatarLarger")) ?: https(u?.optString("avatarMedium")),
            bio = u?.optString("signature")?.takeIf { it.isNotEmpty() },
            followers = stats?.takeIf { it.has("followerCount") }?.optLong("followerCount"),
            postCount = stats?.takeIf { it.has("videoCount") }?.optLong("videoCount"),
            isPrivate = u?.optBoolean("privateAccount") == true,
            networkId = u?.optString("id")?.takeIf { it.isNotEmpty() },
            posts = posts,
        )
        return FetchResult.Ok(profile, "profile page", fullDiag)
    }
}

// --- Threads ---------------------------------------------------------------------------------------

/** Profile page in the hidden WebView: posts from what the page loads, name/picture from Open Graph tags. */
object ThreadsSource : Source {
    override val network = "Threads"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        val req = PageReader.Request(
            url = "https://www.threads.com/$handle",
            script = SourceSupport.pageScript(env.extractJs, site(network), SourceSupport.OG_FIELDS),
            isDone = { it != null && (it.contains("\"cap\":[\"") || it.contains("\"links\":[\"")) },
        )
        env.reader.read(req) { r -> done(interpret(r.value, handle, r.describe("profile page"), r.loginWall)) }
    }

    fun interpret(value: String?, handle: String, diag: String, loginWall: Boolean): FetchResult {
        val o = SourceSupport.parseObject(value) ?: return FetchResult.Fail(FetchError.NETWORK, FetchResult.messageFor(FetchError.NETWORK), diag)
        val og = o.optJSONObject("og")
        val posts = SourceSupport.postsFromPage(site(network), handle, o.optJSONArray("links"), o.optJSONArray("cap"))
        val fullDiag = diag + "\npage data: " + SourceSupport.summary(posts)
        val title = og?.optString("title").orEmpty()
        val name = Regex("^(.*?)\\s*\\(@").find(title)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        if (posts.isEmpty() && name == null) {
            val error = if (loginWall) FetchError.LOGIN_REQUIRED else FetchError.UNREADABLE
            return FetchResult.Fail(error, FetchResult.messageFor(error), fullDiag)
        }
        return FetchResult.Ok(
            Profile(displayName = name, avatarUrl = https(og?.optString("image")), bio = og?.optString("description")?.takeIf { it.isNotBlank() }, posts = posts),
            "profile page", fullDiag,
        )
    }
}

// --- Reddit ----------------------------------------------------------------------------------------

/** old.reddit.com is rendered on the server and readable without login; the new site in the WebView is the fallback. */
object RedditSource : Source {
    override val network = "Reddit"

    fun oldRedditUrl(handle: String) =
        if (handle.startsWith("r/")) "https://old.reddit.com/$handle/" else "https://old.reddit.com/user/${handle.removePrefix("u/")}/submitted/"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        env.background({
            try {
                val res = env.http.get(oldRedditUrl(handle))
                res to null
            } catch (e: IOException) {
                null to e
            }
        }) { (res, err) ->
            if (res != null && res.code == 200) {
                val parsed = parseOldReddit(res.body, handle)
                if (parsed.posts.isNotEmpty()) return@background done(FetchResult.Ok(parsed, "old.reddit.com", res.describe("old.reddit") + "\nparsed: " + SourceSupport.summary(parsed.posts)))
            }
            val httpDiag = res?.describe("old.reddit") ?: "old.reddit: ${err}"
            if (res?.code == 429) return@background done(FetchResult.Fail(FetchError.RATE_LIMITED, FetchResult.messageFor(FetchError.RATE_LIMITED), httpDiag))
            if (res?.code == 404) return@background done(FetchResult.Fail(FetchError.NOT_FOUND, FetchResult.messageFor(FetchError.NOT_FOUND), httpDiag))
            // Fallback: the new site in the WebView (shreddit posts carry links and timestamps).
            val req = PageReader.Request(
                url = "https://www.reddit.com/$handle/",
                script = SourceSupport.pageScript(env.extractJs, site(network)),
                isDone = { it != null && it.contains("\"links\":[\"") },
            )
            env.reader.read(req) { r ->
                val o = SourceSupport.parseObject(r.value)
                val posts = SourceSupport.postsFromPage(site(network), handle, o?.optJSONArray("links"), o?.optJSONArray("cap"))
                val diag = httpDiag + "\n" + r.describe("www.reddit page") + "\npage data: " + SourceSupport.summary(posts)
                done(
                    if (posts.isNotEmpty()) FetchResult.Ok(Profile(posts = posts), "reddit.com page", diag)
                    else FetchResult.Fail(FetchError.UNREADABLE, FetchResult.messageFor(FetchError.UNREADABLE), diag),
                )
            }
        }
    }

    /** Pure: posts from an old.reddit listing page (`<div class=" thing …" data-fullname="t3_…" …>`). */
    fun parseOldReddit(html: String, handle: String): Profile {
        val posts = html.split("<div class=\" thing").drop(1).mapNotNull { block ->
            val head = block.substringBefore('>')
            fun attr(name: String) = Regex("$name=\"([^\"]*)\"").find(head)?.groupValues?.get(1)?.let(SourceSupport::unescapeHtml)
            val id = attr("data-fullname")?.takeIf { it.startsWith("t3_") }?.removePrefix("t3_") ?: return@mapNotNull null
            if (attr("data-promoted") == "true") return@mapNotNull null
            val permalink = attr("data-permalink") ?: return@mapNotNull null
            val title = Regex("<a class=\"title[^\"]*\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(block)
                ?.groupValues?.get(1)?.let { SourceSupport.unescapeHtml(it.replace(Regex("<[^>]+>"), "")).trim() }
            val thumb = Regex("<a class=\"thumbnail[^\"]*\"[^>]*>\\s*<img src=\"([^\"]+)\"").find(block)
                ?.groupValues?.get(1)?.let(SourceSupport::unescapeHtml)?.let(::https)
            val url = attr("data-url").orEmpty()
            PostData(
                id = id,
                url = "https://www.reddit.com" + permalink,
                takenAt = attr("data-timestamp")?.toLongOrNull(),
                thumbUrl = thumb,
                text = title,
                isVideo = "v.redd.it" in url,
                isCarousel = "/gallery/" in url,
            )
        }.distinctBy { it.id }
        val title = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?.let(SourceSupport::unescapeHtml)?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("reddit") }
        return Profile(displayName = title, posts = posts)
    }
}

// --- X ---------------------------------------------------------------------------------------------

/** X's public embed timeline (syndication.twitter.com), which serves recent posts without login. */
object XSource : Source {
    override val network = "X"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        val url = "https://syndication.twitter.com/srv/timeline-profile/screen-name/$handle"
        env.background({
            try { env.http.get(url) to null } catch (e: IOException) { null to e }
        }) { (res, err) ->
            if (res == null) return@background done(FetchResult.Fail(FetchError.NETWORK, FetchResult.messageFor(FetchError.NETWORK), "embed timeline: $err"))
            val diag = res.describe("embed timeline")
            done(
                when {
                    res.code == 429 -> FetchResult.Fail(FetchError.RATE_LIMITED, FetchResult.messageFor(FetchError.RATE_LIMITED), diag)
                    res.code == 404 -> FetchResult.Fail(FetchError.NOT_FOUND, FetchResult.messageFor(FetchError.NOT_FOUND), diag)
                    else -> parseSyndication(res.body, handle)?.let { FetchResult.Ok(it, "embed timeline", diag + "\nparsed: " + SourceSupport.summary(it.posts)) }
                        ?: FetchResult.Fail(FetchError.UNREADABLE, FetchResult.messageFor(FetchError.UNREADABLE), diag)
                },
            )
        }
    }

    /** Pure: the `__NEXT_DATA__` JSON of the embed timeline page. Null if it's not there. */
    fun parseSyndication(html: String, handle: String): Profile? {
        val json = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return null
        val root = SourceSupport.parseObject(json) ?: return null
        val entries = root.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("timeline")?.optJSONArray("entries") ?: return null
        var user: JSONObject? = null
        val posts = (0 until entries.length()).mapNotNull { i ->
            val tweet = entries.optJSONObject(i)?.optJSONObject("content")?.optJSONObject("tweet") ?: return@mapNotNull null
            val id = tweet.optString("id_str").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val author = tweet.optJSONObject("user")
            // Keep the fullest user object: later posts may carry only the handle.
            if (author != null && author.optString("screen_name").equals(handle, ignoreCase = true) &&
                (user == null || author.length() > user!!.length())
            ) user = author
            val shown = tweet.optJSONObject("retweeted_status") ?: tweet
            val media = (shown.optJSONObject("extended_entities") ?: shown.optJSONObject("entities"))?.optJSONArray("media")?.optJSONObject(0)
            PostData(
                id = id,
                url = "https://x.com/$handle/status/$id",
                takenAt = parseDate(tweet.optString("created_at")) ?: dev.silas.instaview.PostTime.fromId(site(network), id, System.currentTimeMillis()),
                thumbUrl = https(media?.optString("media_url_https")),
                text = (shown.optString("full_text").ifEmpty { shown.optString("text") }).takeIf { it.isNotBlank() }
                    ?.let(SourceSupport::unescapeHtml)?.replace(Regex("\\s*https://t\\.co/\\w+$"), ""),
                isVideo = media?.optString("type") == "video" || media?.optString("type") == "animated_gif",
            )
        }.distinctBy { it.id }
        val u = user
        return Profile(
            displayName = u?.optString("name")?.takeIf { it.isNotEmpty() },
            avatarUrl = https(u?.optString("profile_image_url_https"))?.replace("_normal.", "_400x400."),
            bio = u?.optString("description")?.takeIf { it.isNotEmpty() },
            followers = u?.takeIf { it.has("followers_count") }?.optLong("followers_count"),
            postCount = u?.takeIf { it.has("statuses_count") }?.optLong("statuses_count"),
            networkId = u?.optString("id_str")?.takeIf { it.isNotEmpty() },
            posts = posts,
        )
    }

    private fun parseDate(s: String): Long? = try {
        SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.US).parse(s)?.time
    } catch (_: Exception) {
        null
    }
}

// --- Pinterest -------------------------------------------------------------------------------------

/** The profile's RSS feed (pinterest.com/<user>/feed.rss); the profile page in the WebView as fallback. */
object PinterestSource : Source {
    override val network = "Pinterest"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        env.background({
            try { env.http.get("https://www.pinterest.com/$handle/feed.rss") to null } catch (e: IOException) { null to e }
        }) { (res, err) ->
            val diag = res?.describe("RSS feed") ?: "RSS feed: $err"
            val parsed = if (res?.code == 200) parseRss(res.body, handle) else null
            if (parsed != null && parsed.posts.isNotEmpty()) return@background done(FetchResult.Ok(parsed, "RSS feed", diag + "\nparsed: " + SourceSupport.summary(parsed.posts)))
            if (res?.code == 404) return@background done(FetchResult.Fail(FetchError.NOT_FOUND, FetchResult.messageFor(FetchError.NOT_FOUND), diag))
            val req = PageReader.Request(
                url = "https://www.pinterest.com/$handle/",
                script = SourceSupport.pageScript(env.extractJs, site(network), SourceSupport.OG_FIELDS),
                isDone = { it != null && it.contains("\"links\":[\"") },
            )
            env.reader.read(req) { r ->
                val o = SourceSupport.parseObject(r.value)
                val posts = SourceSupport.postsFromPage(site(network), handle, o?.optJSONArray("links"), o?.optJSONArray("cap"))
                val all = diag + "\n" + r.describe("profile page") + "\npage data: " + SourceSupport.summary(posts)
                done(
                    if (posts.isNotEmpty()) FetchResult.Ok(Profile(displayName = parsed?.displayName, posts = posts), "profile page", all)
                    else FetchResult.Fail(FetchError.UNREADABLE, FetchResult.messageFor(FetchError.UNREADABLE), all),
                )
            }
        }
    }

    /** Pure: RSS 2.0 as Pinterest serves it (descriptions carry the image as escaped HTML). */
    fun parseRss(xml: String, handle: String): Profile? {
        if ("<rss" !in xml && "<channel" !in xml) return null
        fun text(block: String, tag: String) = Regex("<$tag(?:\\s[^>]*)?>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)
            ?.trim()?.removePrefix("<![CDATA[")?.removeSuffix("]]>")?.trim()
        val channel = xml.substringBefore("<item>")
        val items = xml.split("<item>").drop(1).map { it.substringBefore("</item>") }
        val posts = items.mapNotNull { item ->
            val link = text(item, "link") ?: return@mapNotNull null
            val id = Regex("/pin/(\\d+)").find(link)?.groupValues?.get(1) ?: return@mapNotNull null
            val description = SourceSupport.unescapeHtml(text(item, "description").orEmpty())
            val img = Regex("<img[^>]+src=\"([^\"]+)\"").find(description)?.groupValues?.get(1)
            val caption = description.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                .ifEmpty { text(item, "title")?.let(SourceSupport::unescapeHtml).orEmpty() }
            PostData(
                id = id,
                url = "https://www.pinterest.com/pin/$id/",
                takenAt = text(item, "pubDate")?.let(::parseRfc822),
                thumbUrl = https(img),
                text = caption.takeIf { it.isNotBlank() },
            )
        }.distinctBy { it.id }
        return Profile(
            displayName = text(channel, "title")?.let(SourceSupport::unescapeHtml)?.takeIf { it.isNotBlank() },
            avatarUrl = https(text(channel.substringAfter("<image>", ""), "url")),
            bio = text(channel, "description")?.let(SourceSupport::unescapeHtml)?.takeIf { it.isNotBlank() },
            posts = posts,
        )
    }

    private fun parseRfc822(s: String): Long? = try {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).parse(s)?.time
    } catch (_: Exception) {
        null
    }
}

// --- Facebook --------------------------------------------------------------------------------------

/** Best effort: the public page in the WebView, posts from its links. Facebook usually shows a login wall. */
object FacebookSource : Source {
    override val network = "Facebook"
    private const val POST_LINK = "/(?:posts|videos|reel|photos)/([A-Za-z0-9._-]{5,})"

    override fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit) {
        val script = "${env.extractJs}\n;(function(){ var o = {${SourceSupport.OG_FIELDS}}; " +
            "o.links = window.__ivExtract ? window.__ivExtract(${JSONObject.quote(POST_LINK)}) : []; return JSON.stringify(o); })()"
        val req = PageReader.Request("https://www.facebook.com/$handle", script, isDone = { it != null && it.contains("\"links\":[\"") })
        env.reader.read(req) { r -> done(interpret(r.value, r.describe("page"), r.loginWall)) }
    }

    fun interpret(value: String?, diag: String, loginWall: Boolean): FetchResult {
        val o = SourceSupport.parseObject(value)
        val links = o?.optJSONArray("links") ?: JSONArray()
        val posts = (0 until links.length()).mapNotNull { i ->
            val f = links.optString(i).split('\u001f')
            val url = f[0]
            val id = Regex(POST_LINK).find(url)?.groupValues?.get(1) ?: return@mapNotNull null
            PostData(id, url, null, https(f.getOrNull(1)), f.getOrNull(3)?.takeIf { it.isNotBlank() }, isVideo = "/videos/" in url || "/reel/" in url)
        }.distinctBy { it.id }
        val og = o?.optJSONObject("og")
        val fullDiag = diag + "\npage data: " + SourceSupport.summary(posts)
        if (posts.isEmpty()) {
            val error = if (loginWall || o == null) FetchError.LOGIN_REQUIRED else FetchError.UNREADABLE
            return FetchResult.Fail(error, FetchResult.messageFor(error), fullDiag)
        }
        return FetchResult.Ok(
            Profile(displayName = og?.optString("title")?.takeIf { it.isNotBlank() }, avatarUrl = https(og?.optString("image")), posts = posts),
            "public page", fullDiag,
        )
    }
}
