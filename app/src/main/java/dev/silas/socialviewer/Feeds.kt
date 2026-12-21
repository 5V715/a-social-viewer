package dev.silas.socialviewer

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
