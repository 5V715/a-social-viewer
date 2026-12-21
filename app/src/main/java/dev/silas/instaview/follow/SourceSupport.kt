package dev.silas.instaview.follow

import dev.silas.instaview.FeedExtract
import dev.silas.instaview.Site
import dev.silas.instaview.Sites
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

    /** JS that evaluates to JSON.stringify({ ...extra, cap, links }) on a page. */
    fun pageScript(extractJs: String, site: Site, extraFields: String = ""): String {
        val pattern = JSONObject.quote(site.postPattern ?: "^$")
        return "$extractJs\n;(function(){ var o = {$extraFields}; " +
            "o.cap = window.__ivCaptured || []; o.links = window.__ivExtract ? window.__ivExtract($pattern) : []; " +
            "o.path = location.pathname; return JSON.stringify(o); })()"
    }

    /** JS fields reading Open Graph tags (name, picture, description) – most profile pages have them. */
    const val OG_FIELDS = "og: { title: (document.querySelector('meta[property=\"og:title\"]') || {}).content || '', " +
        "image: (document.querySelector('meta[property=\"og:image\"]') || {}).content || '', " +
        "description: (document.querySelector('meta[property=\"og:description\"]') || {}).content || '' }"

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

    /** Counts for diagnostics: "12 posts (dates 12, thumbs 11)". */
    fun summary(posts: List<PostData>) =
        "${posts.size} posts (dates ${posts.count { it.takenAt != null }}, thumbs ${posts.count { it.thumbUrl != null }})"
}
