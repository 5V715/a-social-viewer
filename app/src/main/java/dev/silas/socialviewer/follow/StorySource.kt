package dev.silas.socialviewer.follow

import dev.silas.socialviewer.StoryViewer
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/** One story item read from the viewer site. */
data class StoryMedia(val isVideo: Boolean, val url: String, val thumb: String?) {
    /** Stable identity across checks (viewer links are often signed or proxied and change). */
    val key: String get() = StorySource.identity(url, thumb)
}

/** Result of checking one account's stories. */
data class StoryCheck(val items: List<StoryMedia>, val status: Status, val diagnostics: String) {
    enum class Status { OK, NONE, PRIVATE, NOT_FOUND, RATE_LIMITED, UNREADABLE }
}

/**
 * Instagram stories without a login, via the configured story viewer site, read in the hidden WebView:
 * the app types the username in (assets/viewerfill.js) and reads the result page (assets/viewerstories.js).
 * The viewer site sees which usernames are checked.
 */
object StorySource {

    fun request(address: String, handle: String, scripts: String): PageReader.Request {
        val needsSearch = StoryViewer.needsSearch(address)
        val user = JSONObject.quote(handle.removePrefix("@"))
        return PageReader.Request(
            url = StoryViewer.urlFor(address, handle),
            // The page's structure rides along, so diagnostics can show it when no stories were found.
            script = "$scripts\n;(function(){ var r = window.__ivViewerStories($user, $needsSearch); " +
                "try { r.structure = window.__ivPageReport ? JSON.parse(window.__ivPageReport()) : null; } catch (e) {} " +
                "return JSON.stringify(r); })()",
            isDone = ::settled,
            firstPollMs = 2_500,
            maxPolls = 20,
        )
    }

    /** Done once stories are listed, or the page says there are none / it can't show them. */
    fun settled(value: String?): Boolean {
        val o = SourceSupport.parseObject(value) ?: return false
        return storyItems(o).isNotEmpty() || listOf("none", "priv", "missing", "limited").any { o.optBoolean(it) }
    }

    /** Pure: the page script's result → story check. */
    fun interpret(value: String?, pageDiag: String): StoryCheck {
        val o = SourceSupport.parseObject(value)
            ?: return StoryCheck(emptyList(), StoryCheck.Status.UNREADABLE, "$pageDiag\nviewer: no answer from the page")
        val items = storyItems(o)
        val all = o.optJSONArray("items")?.length() ?: 0
        val sections = o.optJSONArray("sections")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val diag = pageDiag + "\nviewer: search=${o.optString("filled")} · stories tab=${o.optString("tab").ifEmpty { "-" }} · " +
            "media on page=$all · stories=${items.size} · headings=${sections.joinToString(" | ").ifEmpty { "-" }}" +
            " · none=${o.optBoolean("none")} private=${o.optBoolean("priv")} missing=${o.optBoolean("missing")} limited=${o.optBoolean("limited")}" +
            // Without stories, include the result page's structure (forms, headings, media hosts, repeated cards),
            // so the reading can be fitted to the real page.
            (if (items.isEmpty()) o.optJSONObject("structure")?.let { "\nviewer page structure: " + it.toString().take(6000) }.orEmpty() else "")
        val status = when {
            items.isNotEmpty() -> StoryCheck.Status.OK
            o.optBoolean("limited") -> StoryCheck.Status.RATE_LIMITED
            o.optBoolean("priv") -> StoryCheck.Status.PRIVATE
            o.optBoolean("missing") -> StoryCheck.Status.NOT_FOUND
            o.optBoolean("none") -> StoryCheck.Status.NONE
            else -> StoryCheck.Status.UNREADABLE
        }
        return StoryCheck(items, status, diag)
    }

    /**
     * Media in a section labelled "Stories" (the page script labels result cards "Stories" while that tab
     * is active). If nothing is labelled but the Stories tab is active, everything shown is taken as stories.
     */
    private fun storyItems(o: JSONObject): List<StoryMedia> {
        val arr = o.optJSONArray("items") ?: return emptyList()
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val labelled = all.filter { STORIES.containsMatchIn(it.optString("section")) }
        val chosen = labelled.ifEmpty {
            // On pages with result cards, loose media (feature images, banners) never count.
            val candidates = if (o.optBoolean("cards")) all.filter { it.optInt("card") == 1 } else all
            val unlabelled = candidates.all { it.optString("section").isEmpty() }
            // Only once the Stories tab is really active: right after the click the page may still show posts.
            if (unlabelled && o.optString("tab") == "active") candidates else emptyList()
        }
        return chosen.mapNotNull { m ->
            val url = SourceSupport.https(m.optString("src").takeIf { it.isNotEmpty() })
                ?: SourceSupport.https(m.optString("dl").takeIf { it.isNotEmpty() }) ?: return@mapNotNull null
            StoryMedia(m.optString("type") == "video", url, SourceSupport.https(m.optString("thumb").takeIf { it.isNotEmpty() }))
        }.distinctBy { it.key }
    }

    private val STORIES = Regex("stor(y|ies|ys)", RegexOption.IGNORE_CASE)

    /**
     * Viewer links are often signed (`?sig=…`) or proxied (`/proxy?url=<Instagram CDN link>`): identity is
     * the inner link's host + path if there is one, else host + path.
     */
    /**
     * Identity of a story item: the Instagram link inside the media or preview link if there is one;
     * a viewer's generic download endpoint (`/get?…`) keeps its query, since that is what tells items apart.
     */
    fun identity(url: String, thumb: String?): String {
        inner(url)?.let { return key(it) }
        thumb?.let { inner(it) }?.let { return key(it) }
        return stableKey(url)
    }

    private fun inner(url: String): URI? {
        val uri = try { URI(url) } catch (_: Exception) { return null }
        return uri.rawQuery?.split('&')?.map { it.substringAfter('=', "") }
            ?.map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            ?.let { runCatching { URI(it) }.getOrNull() }
    }

    private fun key(u: URI) = u.host.orEmpty() + u.rawPath.orEmpty()

    private val VOLATILE = Regex("^(_?_?sig|signature|token|exp|expires|ts|t|oh|oe|_nc_.*)$", RegexOption.IGNORE_CASE)

    fun stableKey(url: String): String {
        val uri = try { URI(url) } catch (_: Exception) { return url }
        val inner = uri.rawQuery?.split('&')?.map { it.substringAfter('=', "") }
            ?.map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
        val target = inner?.let { runCatching { URI(it) }.getOrNull() } ?: uri
        val base = (target.host.orEmpty() + target.rawPath.orEmpty()).ifEmpty { return url }
        // A file-like path identifies the item; a generic endpoint ("/get") needs its (non-signature) query.
        if (inner != null || target.rawPath.orEmpty().substringAfterLast('/').contains('.')) return base
        val query = target.rawQuery?.split('&')?.filter { !VOLATILE.matches(it.substringBefore('=')) }?.sorted()?.joinToString("&")
        return if (query.isNullOrEmpty()) base else "$base?$query"
    }
}
