package dev.silas.instaview

import android.content.Context
import java.net.URI

/** A post seen on a profile page. [id] is stable across URL variants (e.g. /user/p/X/ vs /p/X/). */
data class Post(val id: String, val url: String)

/** Extracts post links from a rendered profile page via JavaScript. */
object FeedExtract {

    /** JS returning the page's post links (absolute, query stripped) as a JSON array, in page order. */
    fun script(pattern: String): String = """
        (function (re) {
          var r = new RegExp(re), out = [], seen = {};
          var links = document.querySelectorAll('a[href]');
          for (var i = 0; i < links.length && out.length < 40; i++) {
            var u = links[i].href.split('#')[0].split('?')[0];
            if (r.test(u) && !seen[u]) { seen[u] = 1; out.push(u); }
          }
          return out;
        })(${jsString(pattern)})
    """.trimIndent()

    /** Parses evaluateJavascript's result (a JSON array of strings) into posts of [site]. */
    fun parse(result: String?, site: Site): List<Post> {
        val pattern = site.postPattern?.let(::Regex) ?: return emptyList()
        if (result.isNullOrBlank() || !result.trimStart().startsWith("[")) return emptyList()
        return Regex(""""((?:[^"\\]|\\.)*)"""").findAll(result)
            .map { it.groupValues[1].replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\") }
            .filter { belongsTo(it, site) }
            .mapNotNull { url -> pattern.find(url)?.groupValues?.get(1)?.let { Post(it, url) } }
            .distinctBy { it.id }
            .toList()
    }

    private fun belongsTo(url: String, site: Site): Boolean {
        val host = try { URI(url).host?.lowercase() } catch (_: Exception) { null } ?: return false
        return site.inAppDomains.any { host == it || host.endsWith(".$it") }
    }

    private fun jsString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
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

/** Per-account check state, stored on the device. */
class FeedStore(context: Context) {

    enum class Status { NEVER, OK, NOTHING_VISIBLE }

    data class State(val newPosts: List<Post>, val checkedAt: Long, val status: Status)

    private val prefs = context.getSharedPreferences("feed", Context.MODE_PRIVATE)

    fun state(f: Follow): State {
        val k = key(f)
        return State(
            newPosts = decodePosts(prefs.getString("$k.new", "")!!),
            checkedAt = prefs.getLong("$k.checked", 0L),
            status = prefs.getString("$k.status", null)?.let { runCatching { Status.valueOf(it) }.getOrNull() }
                ?: Status.NEVER,
        )
    }

    fun isStale(f: Follow, now: Long, maxAgeMs: Long) = now - state(f).checkedAt > maxAgeMs

    /** Records a check result; returns how many posts are new in total. */
    fun record(f: Follow, latest: List<Post>, now: Long): Int {
        val k = key(f)
        val seen = prefs.getString("$k.seen", "")!!.split(' ').filter { it.isNotEmpty() }
        val result = FeedDiff.apply(seen, state(f).newPosts, latest)
        prefs.edit()
            .putString("$k.seen", result.seen.joinToString(" "))
            .putString("$k.new", encodePosts(result.newPosts))
            .putLong("$k.checked", now)
            .putString("$k.status", (if (latest.isEmpty()) Status.NOTHING_VISIBLE else Status.OK).name)
            .apply()
        return result.newPosts.size
    }

    fun clearNew(f: Follow) {
        prefs.edit().putString("${key(f)}.new", "").apply()
    }

    fun forget(f: Follow) {
        val k = key(f)
        prefs.edit().remove("$k.seen").remove("$k.new").remove("$k.checked").remove("$k.status").apply()
    }

    private fun key(f: Follow) = "${f.site}|${f.handle}"

    private companion object {
        fun encodePosts(posts: List<Post>) = posts.joinToString("\n") { "${it.id}\t${it.url}" }
        fun decodePosts(s: String) = s.lines().mapNotNull { line ->
            line.split('\t').takeIf { it.size == 2 }?.let { Post(it[0], it[1]) }
        }
    }
}
