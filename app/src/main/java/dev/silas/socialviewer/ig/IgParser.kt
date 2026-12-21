package dev.silas.socialviewer.ig

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Parses Instagram's web JSON. Formats drift, so everything is optional and several known shapes are
 * accepted; anything unexpected yields fewer fields rather than an exception.
 */
object IgParser {

    sealed class Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>()
        data class Fail(val error: IgError, val detail: String) : Parsed<Nothing>()
    }

    /**
     * `/api/v1/users/web_profile_info/?username=…` → profile with up to 12 recent posts.
     * Also accepts `{"user": …}` and `{"graphql": {"user": …}}` (older shapes).
     */
    fun parseProfile(body: String, username: String): Parsed<IgProfile> {
        val root = parseObject(body) ?: return failFor(body)
        if (root.optString("status") == "fail") return Parsed.Fail(errorFor(root.optString("message")), root.optString("message"))
        val user = root.optJSONObject("data")?.optJSONObject("user")
            ?: root.optJSONObject("graphql")?.optJSONObject("user")
            ?: root.optJSONObject("user")
            ?: return Parsed.Fail(IgError.NOT_FOUND, "no user in response")

        val media = user.optJSONObject("edge_owner_to_timeline_media")
        val posts = media?.optJSONArray("edges").objects().mapNotNull { it.optJSONObject("node")?.let(::graphNode) }
        return Parsed.Ok(
            IgProfile(
                userId = user.optStringOrNull("id"),
                username = user.optStringOrNull("username")?.lowercase() ?: username,
                fullName = user.optStringOrNull("full_name"),
                avatarUrl = https(user.optStringOrNull("profile_pic_url_hd")) ?: https(user.optStringOrNull("profile_pic_url")),
                bio = user.optStringOrNull("biography"),
                followers = user.optJSONObject("edge_followed_by")?.optLongOrNull("count"),
                postCount = media?.optLongOrNull("count"),
                isPrivate = user.optBoolean("is_private", false),
                posts = posts,
            ),
        )
    }

    /** A GraphQL media node (GraphImage / GraphVideo / GraphSidecar). */
    fun graphNode(n: JSONObject): IgPostData? {
        val code = n.optStringOrNull("shortcode") ?: n.optStringOrNull("code") ?: return null
        if (!SHORTCODE.matches(code)) return null
        val caption = n.optJSONObject("edge_media_to_caption")?.optJSONArray("edges").objects()
            .firstOrNull()?.optJSONObject("node")?.optStringOrNull("text")
            ?: n.optJSONObject("caption")?.optStringOrNull("text")
            ?: n.optStringOrNull("accessibility_caption")
        val type = n.optString("__typename")
        return IgPostData(
            shortcode = code,
            takenAt = (n.optLongOrNull("taken_at_timestamp") ?: n.optLongOrNull("taken_at"))?.let { it * 1000 }
                ?: IgIds.timeFromShortcode(code),
            thumbUrl = https(n.optStringOrNull("thumbnail_src")) ?: https(n.optStringOrNull("display_url")) ?: candidate(n),
            caption = caption?.trim()?.takeIf { it.isNotEmpty() },
            isVideo = n.optBoolean("is_video", false) || type == "GraphVideo" || n.optInt("media_type") == 2,
            isCarousel = type == "GraphSidecar" || n.optInt("media_type") == 8 || n.has("edge_sidecar_to_children") ||
                n.has("carousel_media"),
        )
    }

    /** REST/GraphQL v1 item (`image_versions2.candidates`). */
    private fun candidate(n: JSONObject): String? {
        val list = n.optJSONObject("image_versions2")?.optJSONArray("candidates").objects()
            .ifEmpty { n.optJSONArray("carousel_media").objects().firstOrNull()?.optJSONObject("image_versions2")?.optJSONArray("candidates").objects() }
        // Candidates are largest first; a mid-sized one is plenty for a feed card.
        return list.sortedBy { it.optInt("width", 0) }.firstOrNull { it.optInt("width", 0) >= 480 }?.optStringOrNull("url")?.let(::https)
            ?: list.firstOrNull()?.optStringOrNull("url")?.let(::https)
    }

    /**
     * `/api/v1/feed/reels_media/?reel_ids=<userId>` (logged in) → story items, oldest first.
     * Accepts `{"reels": {"<id>": {"items": …}}}` and `{"reels_media": [{"items": …}]}`.
     */
    fun parseStories(body: String): Parsed<List<IgStoryItem>> {
        val root = parseObject(body) ?: return failFor(body)
        if (root.optString("status") == "fail") return Parsed.Fail(errorFor(root.optString("message")), root.optString("message"))
        val reels = mutableListOf<JSONObject>()
        root.optJSONObject("reels")?.let { r -> r.keys().forEach { k -> r.optJSONObject(k)?.let(reels::add) } }
        if (reels.isEmpty()) reels += root.optJSONArray("reels_media").objects()
        val items = reels.flatMap { it.optJSONArray("items").objects() }.mapNotNull { item ->
            val id = item.optStringOrNull("pk") ?: item.optStringOrNull("id") ?: return@mapNotNull null
            val image = item.optJSONObject("image_versions2")?.optJSONArray("candidates").objects()
                .maxByOrNull { it.optInt("width", 0) }?.optStringOrNull("url")?.let(::https)
            val video = item.optJSONArray("video_versions").objects()
                .maxByOrNull { it.optInt("width", 0) }?.optStringOrNull("url")?.let(::https)
            if (image == null && video == null) return@mapNotNull null
            IgStoryItem(id, item.optLongOrNull("taken_at")?.let { it * 1000 }, image, video)
        }.distinctBy { it.id }.sortedBy { it.takenAt ?: 0 }
        return Parsed.Ok(items)
    }

    /** Posts from the WebView fallback (assets/capture.js strings "id␟time␟thumb␟text"). */
    fun parseCaptured(entries: List<String>): List<IgPostData> = entries.mapNotNull { e ->
        val f = e.split('\u001f')
        val code = f.getOrNull(0)?.takeIf { SHORTCODE.matches(it) } ?: return@mapNotNull null
        val time = f.getOrNull(1)?.toDoubleOrNull()?.toLong()?.let { if (it < 100_000_000_000L) it * 1000 else it }
        IgPostData(code, time ?: IgIds.timeFromShortcode(code), https(f.getOrNull(2)), f.getOrNull(3)?.takeIf { it.isNotBlank() }, false, false)
    }.distinctBy { it.shortcode }

    // --- helpers -------------------------------------------------------------------------------------

    private val SHORTCODE = Regex("^[A-Za-z0-9_-]{5,}$")

    private fun parseObject(body: String): JSONObject? = try {
        JSONTokener(body.trim().removePrefix("for (;;);")).nextValue() as? JSONObject
    } catch (_: Exception) {
        null
    }

    /** Non-JSON answers: Instagram's login page or an HTML error page. */
    private fun failFor(body: String): Parsed.Fail {
        val head = body.take(2000).lowercase()
        return when {
            "please wait a few minutes" in head -> Parsed.Fail(IgError.RATE_LIMITED, "rate limited")
            "login" in head || "<html" in head -> Parsed.Fail(IgError.LOGIN_REQUIRED, "HTML instead of JSON (login page)")
            else -> Parsed.Fail(IgError.UNREADABLE, "not JSON: " + body.take(80).replace('\n', ' '))
        }
    }

    private fun errorFor(message: String): IgError {
        val m = message.lowercase()
        return when {
            "wait" in m || "rate" in m || "too many" in m -> IgError.RATE_LIMITED
            "login" in m || "require" in m || "checkpoint" in m -> IgError.LOGIN_REQUIRED
            "not found" in m || "find" in m -> IgError.NOT_FOUND
            else -> IgError.UNREADABLE
        }
    }

    private fun https(u: String?) = u?.takeIf { it.startsWith("https://") }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } else null
}

/** Instagram ids: media ids embed their creation time; shortcodes are base64 of the media id. */
object IgIds {
    private const val EPOCH = 1314220021721L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun timeFromShortcode(code: String, now: Long = System.currentTimeMillis()): Long? {
        if (code.length < 9) return null
        var n = java.math.BigInteger.ZERO
        val b64 = java.math.BigInteger.valueOf(64)
        for (c in code.take(11)) {
            val v = ALPHABET.indexOf(c).takeIf { it >= 0 } ?: return null
            n = n.multiply(b64).add(java.math.BigInteger.valueOf(v.toLong()))
        }
        val t = n.shiftRight(23).toLong() + EPOCH
        return t.takeIf { it in 1_262_304_000_000L..(now + 86_400_000L) }
    }
}
