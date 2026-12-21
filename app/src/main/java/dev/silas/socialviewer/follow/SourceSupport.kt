package dev.silas.socialviewer.follow

import dev.silas.socialviewer.FeedExtract
import dev.silas.socialviewer.Site
import dev.silas.socialviewer.Sites
import org.json.JSONArray
import org.json.JSONObject

/** Helpers shared by the sources. Pure (org.json + Kotlin), so they're unit-tested on the JVM. */
object SourceSupport {

    /**
     * Posts from a page: its post links (assets/extract.js strings) merged with what assets/capture.js
     * read from the page's own JSON (captured details win; captured-only posts get links via Site.postUrl).
     */
    fun postsFromPage(site: Site, handle: String, links: JSONArray?, captured: JSONArray?): List<PostData> {
        val entries = JSONArray()
        links?.let { for (i in 0 until it.length()) it.optString(i).takeIf(String::isNotEmpty)?.let(entries::put) }
        captured?.let { for (i in 0 until it.length()) it.optString(i).takeIf(String::isNotEmpty)?.let { s -> entries.put("C\u001f$s") } }
        return FeedExtract.parse(entries.toString(), site, handle = handle).map {
            PostData(it.id, it.url, it.time, it.thumb, it.text, isVideo = "/video/" in it.url || "/reel/" in it.url)
        }
    }

    /**
     * JS for a page read: [pageJs] (assets/extract.js + assets/page.js) followed by a call of
     * `__ivPage(pattern, extra)`. [extra] is a JS expression for network-specific fields, e.g.
     * `{ og: window.__ivOg() }`. The result is a JSON string with `cap`, `links`, `title`, `seen` and the extras.
     */
    fun pageScript(pageJs: String, pattern: String?, extra: String = "{}"): String =
        "$pageJs\n;window.__ivPage(${JSONObject.quote(pattern ?: "^$")}, $extra)"

    const val OG = "{ og: window.__ivOg() }"

    fun parseObject(s: String?): JSONObject? = try { s?.let(::JSONObject) } catch (_: Exception) { null }

    fun https(u: String?): String? = when {
        u == null -> null
        u.startsWith("https://") -> u
        u.startsWith("//") -> "https:$u"
        else -> null
    }

    /** Decodes the HTML entities found in titles and attributes. */
    fun unescapeHtml(s: String): String = s
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")

    fun site(name: String) = Sites.byName(name)!!

    /** For diagnostics: page title and the data requests the page made (from assets/capture.js). */
    fun pageFacts(o: JSONObject?): String {
        val seen = o?.optJSONArray("seen")
        val list = if (seen == null) emptyList() else (0 until seen.length()).map { seen.optString(it) }
        return "title: ${o?.optString("title").orEmpty().take(80)}\ndata requests (${list.size}): " + list.takeLast(15).joinToString(" | ").ifEmpty { "none" }
    }

    /** "1,234", "12.3K", "1.2M", "3 Mio." → number; null if it isn't one. */
    fun parseCount(text: String): Long? {
        val m = Regex("^([\\d.,]+)\\s*([KkMm]|Mio\\.?|Tsd\\.?)?$").find(text.trim()) ?: return null
        val digits = m.groupValues[1]
        val unit = m.groupValues[2].lowercase()
        if (unit.isEmpty()) return digits.replace(Regex("[.,]"), "").toLongOrNull()
        val value = digits.replace(',', '.').toDoubleOrNull() ?: return null
        return (value * if (unit.startsWith("m")) 1_000_000 else 1_000).toLong()
    }

    /** Counts for diagnostics: "12 posts (dates 12, thumbs 11)". */
    fun summary(posts: List<PostData>) =
        "${posts.size} posts (dates ${posts.count { it.takenAt != null }}, thumbs ${posts.count { it.thumbUrl != null }})"
}
