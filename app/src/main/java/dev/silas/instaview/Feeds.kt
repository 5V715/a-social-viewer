package dev.silas.instaview

import android.content.Context
import java.math.BigInteger
import java.net.URI

/**
 * A post seen on a profile page. [id] is stable across URL variants (e.g. /user/p/X/ vs /p/X/).
 * [thumb], [time] (epoch ms) and [text] are best effort and may be missing.
 */
data class Post(
    val id: String,
    val url: String,
    val thumb: String? = null,
    val time: Long? = null,
    val text: String? = null,
)

/** Extracts posts from a rendered profile page via JavaScript. */
object FeedExtract {

    private const val SEP = '\u001f'

    /**
     * JS that calls assets/extract.js (passed in as [extractJs]) with this site's post pattern and adds
     * what assets/capture.js collected from the page's own JSON. Result: JSON array of strings, either
     * "url␟thumbnail␟time␟text" (from links, page order) or "C␟id␟time␟thumbnail␟text" (captured).
     */
    fun script(extractJs: String, pattern: String): String =
        "$extractJs\n;window.__ivExtract(${jsString(pattern)})" +
            ".concat((window.__ivCaptured || []).map(function (s) { return 'C\u001f' + s; }))"

    /**
     * Parses evaluateJavascript's result into posts of [site] (account [handle], used to link posts
     * known only from captured JSON). Captured details win over what the rendered links show, since
     * they come straight from the site's data. Also accepts plain URL strings.
     */
    fun parse(result: String?, site: Site, now: Long = System.currentTimeMillis(), handle: String? = null): List<Post> {
        val pattern = site.postPattern?.let(::Regex) ?: return emptyList()
        if (result.isNullOrBlank() || !result.trimStart().startsWith("[")) return emptyList()
        val entries = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(result).map { unescape(it.groupValues[1]).split(SEP) }.toList()

        val captured = entries.filter { it.size >= 2 && it[0] == "C" && it[1].isNotEmpty() }.map { f ->
            val id = f[1]
            Post(
                id = id,
                url = "",
                thumb = f.getOrNull(3)?.takeIf { it.startsWith("https://") },
                time = PostTime.fromId(site, id, now) ?: f.getOrNull(2)?.let { PostTime.parse(it, now) },
                text = f.getOrNull(4)?.takeIf { it.isNotBlank() },
            )
        }.associateBy { it.id }

        val fromLinks = entries.filter { it[0] != "C" }.mapNotNull { f ->
            val url = f[0]
            if (!belongsTo(url, site)) return@mapNotNull null
            val id = pattern.find(url)?.groupValues?.get(1) ?: return@mapNotNull null
            val c = captured[id]
            Post(
                id = id,
                url = url,
                thumb = c?.thumb ?: f.getOrNull(1)?.takeIf { it.startsWith("https://") },
                time = c?.time ?: PostTime.fromId(site, id, now) ?: f.getOrNull(2)?.let { PostTime.parse(it, now) },
                text = c?.text ?: f.getOrNull(3)?.takeIf { it.isNotBlank() },
            )
        }.distinctBy { it.id }

        val linkIds = fromLinks.mapTo(mutableSetOf()) { it.id }
        val onlyCaptured = if (handle == null || site.postUrl == null) emptyList() else
            captured.values.filter { it.id !in linkIds }.map { it.copy(url = site.postUrl.invoke(handle, it.id)) }
        return fromLinks + onlyCaptured
    }

    /** Decodes a JSON string literal body (without the quotes). */
    fun unescape(s: String): String {
        if ('\\' !in s) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) {
                out.append(c); i++; continue
            }
            when (val e = s[i + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                'u' -> if (i + 6 <= s.length) {
                    s.substring(i + 2, i + 6).toIntOrNull(16)?.let { out.append(it.toChar()) }
                    i += 4
                }
                else -> out.append(e) // \" \\ \/
            }
            i += 2
        }
        return out.toString()
    }

    private fun belongsTo(url: String, site: Site): Boolean {
        val host = try { URI(url).host?.lowercase() } catch (_: Exception) { null } ?: return false
        return site.inAppDomains.any { host == it || host.endsWith(".$it") }
    }

    private fun jsString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/** Post dates: decoded from ids where the id embeds a timestamp, else parsed from the page. */
object PostTime {
    private const val INSTAGRAM_EPOCH = 1314220021721L // ms, from Instagram's id scheme
    private const val X_EPOCH = 1288834974657L         // ms, Twitter snowflake epoch
    private const val SHORTCODE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val EARLIEST = 1262304000000L        // 2010-01-01; anything earlier is a decoding miss

    fun fromId(site: Site, id: String, now: Long): Long? = try {
        when (site.name) {
            "Instagram", "Threads" -> shortcodeToMediaId(id)?.shiftRight(23)?.toLong()?.plus(INSTAGRAM_EPOCH)
            "TikTok" -> id.toBigIntegerOrNull()?.shiftRight(32)?.toLong()?.times(1000)
            "X" -> id.toBigIntegerOrNull()?.shiftRight(22)?.toLong()?.plus(X_EPOCH)
            else -> null
        }?.takeIf { sane(it, now) }
    } catch (_: Exception) {
        null
    }

    /** Public post shortcodes are 11 base64 chars; longer ones carry extra data after them. */
    fun shortcodeToMediaId(shortcode: String): BigInteger? {
        if (shortcode.length < 9) return null
        var n = BigInteger.ZERO
        val b64 = BigInteger.valueOf(64)
        for (c in shortcode.take(11)) {
            val v = SHORTCODE_ALPHABET.indexOf(c).takeIf { it >= 0 } ?: return null
            n = n.multiply(b64).add(BigInteger.valueOf(v.toLong()))
        }
        return n
    }

    /** ISO-8601 (with offset or Z) or epoch seconds/ms from the page. */
    fun parse(raw: String, now: Long): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return (if (it < 100_000_000_000L) it * 1000 else it).takeIf { t -> sane(t, now) } }
        return try {
            java.time.OffsetDateTime.parse(s.replace("+0000", "+00:00")).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try { java.time.Instant.parse(s).toEpochMilli() } catch (_: Exception) { null }
        }?.takeIf { sane(it, now) }
    }

    private fun sane(t: Long, now: Long) = t in EARLIEST..(now + 86_400_000L)
}

/** Pure bookkeeping of which posts are new since the last look. */
object FeedDiff {
    const val MAX_SEEN = 150

    data class Result(val seen: List<String>, val newPosts: List<Post>)

    /**
     * [seen]: ids already known (newest first). [pending]: new posts not opened yet. [latest]: what the
     * profile shows now. The first successful check only records a baseline (nothing is "new").
     * An empty [latest] (login wall, network error) changes nothing.
     */
    fun apply(seen: List<String>, pending: List<Post>, latest: List<Post>): Result {
        if (latest.isEmpty()) return Result(seen, pending)
        val latestIds = latest.map { it.id }
        if (seen.isEmpty()) return Result(latestIds.take(MAX_SEEN), pending)
        val pendingIds = pending.mapTo(mutableSetOf()) { it.id }
        val fresh = latest.filter { it.id !in seen && it.id !in pendingIds }
        return Result((latestIds + seen).distinct().take(MAX_SEEN), fresh + pending)
    }
}

/** A stored post with the time the app first saw it (used for ordering when the post has no date). */
data class StoredPost(val post: Post, val firstSeen: Long) {
    val sortTime: Long get() = post.time ?: firstSeen
}

/** One entry of the combined feed. */
data class FeedItem(val follow: Follow, val stored: StoredPost, val isNew: Boolean)

/** Merges what a profile shows now into what's stored, newest first. Pure, for testing. */
object FeedMerge {
    const val MAX_POSTS = 30

    fun merge(stored: List<StoredPost>, latest: List<Post>, now: Long): List<StoredPost> {
        if (latest.isEmpty()) return stored
        val old = stored.associateBy { it.post.id }
        val fresh = latest.map { p ->
            val prev = old[p.id]
            StoredPost(
                post = p.copy(
                    thumb = p.thumb ?: prev?.post?.thumb, // thumbnail URLs are signed and refresh
                    time = p.time ?: prev?.post?.time,
                    text = p.text ?: prev?.post?.text,
                ),
                firstSeen = prev?.firstSeen ?: now,
            )
        }
        val freshIds = fresh.mapTo(mutableSetOf()) { it.post.id }
        // Stable sort: posts without dates keep page order (newest first, pinned aside).
        return (fresh + stored.filter { it.post.id !in freshIds })
            .sortedByDescending { it.sortTime }
            .take(MAX_POSTS)
    }

    /** All accounts' posts combined, newest first. */
    fun feed(entries: List<Pair<Follow, List<StoredPost>>>, newIds: (Follow) -> Set<String>, limit: Int = 300) =
        entries.flatMap { (f, posts) ->
            val fresh = newIds(f)
            posts.map { FeedItem(f, it, it.post.id in fresh) }
        }.sortedByDescending { it.stored.sortTime }.take(limit)
}

/** Per-account check state and posts, stored on the device. */
class FeedStore(context: Context) {

    enum class Status { NEVER, OK, NOTHING_VISIBLE }

    data class State(val newPosts: List<Post>, val checkedAt: Long, val status: Status)

    private val prefs = context.getSharedPreferences("feed", Context.MODE_PRIVATE)

    fun state(f: Follow): State {
        val k = key(f)
        return State(
            newPosts = decodeNew(prefs.getString("$k.new", "")!!),
            checkedAt = prefs.getLong("$k.checked", 0L),
            status = prefs.getString("$k.status", null)?.let { runCatching { Status.valueOf(it) }.getOrNull() }
                ?: Status.NEVER,
        )
    }

    fun posts(f: Follow): List<StoredPost> = decodePosts(prefs.getString("${key(f)}.posts", "")!!)

    fun isStale(f: Follow, now: Long, maxAgeMs: Long) = now - state(f).checkedAt > maxAgeMs

    /** Records a check result; returns how many posts are new in total. */
    fun record(f: Follow, latest: List<Post>, now: Long): Int {
        val k = key(f)
        val seen = prefs.getString("$k.seen", "")!!.split(' ').filter { it.isNotEmpty() }
        val result = FeedDiff.apply(seen, state(f).newPosts, latest)
        prefs.edit()
            .putString("$k.seen", result.seen.joinToString(" "))
            .putString("$k.new", encodeNew(result.newPosts))
            .putString("$k.posts", encodePosts(FeedMerge.merge(posts(f), latest, now)))
            .putLong("$k.checked", now)
            .putString("$k.status", (if (latest.isEmpty()) Status.NOTHING_VISIBLE else Status.OK).name)
            .apply()
        return result.newPosts.size
    }

    fun feed(follows: List<Follow>): List<FeedItem> =
        FeedMerge.feed(follows.map { it to posts(it) }, { f -> state(f).newPosts.mapTo(mutableSetOf()) { it.id } })

    fun clearNew(f: Follow) {
        prefs.edit().putString("${key(f)}.new", "").apply()
    }

    fun markSeen(f: Follow, postId: String) {
        val remaining = state(f).newPosts.filter { it.id != postId }
        prefs.edit().putString("${key(f)}.new", encodeNew(remaining)).apply()
    }

    fun forget(f: Follow) {
        val k = key(f)
        prefs.edit().remove("$k.seen").remove("$k.new").remove("$k.checked").remove("$k.status")
            .remove("$k.posts").apply()
    }

    private fun key(f: Follow) = "${f.site}|${f.handle}"

    internal companion object {
        private fun field(s: String?) = s.orEmpty().replace('\t', ' ').replace('\n', ' ')

        fun encodeNew(posts: List<Post>) = posts.joinToString("\n") { "${it.id}\t${it.url}" }
        fun decodeNew(s: String) = s.lines().mapNotNull { line ->
            line.split('\t').takeIf { it.size >= 2 }?.let { Post(it[0], it[1]) }
        }

        fun encodePosts(posts: List<StoredPost>) = posts.joinToString("\n") {
            listOf(it.post.id, it.post.url, field(it.post.thumb), it.post.time?.toString().orEmpty(),
                field(it.post.text), it.firstSeen.toString()).joinToString("\t") { f -> field(f) }
        }

        fun decodePosts(s: String) = s.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 6 || f[0].isEmpty()) return@mapNotNull null
            StoredPost(
                Post(f[0], f[1], f[2].ifEmpty { null }, f[3].toLongOrNull(), f[4].ifEmpty { null }),
                f[5].toLongOrNull() ?: 0L,
            )
        }
    }
}
