package dev.silas.socialviewer.ig

import android.webkit.CookieManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/**
 * Talks to instagram.com the way its own web app does, from the user's device and IP, with the
 * WebView's cookies (so logging in inside A Social Viewer applies here too). Blocking: call off the main thread.
 */
class IgClient(private val userAgent: String) {

    data class Response(val code: Int, val body: String, val contentType: String?, val millis: Long)

    sealed class Result<out T> {
        data class Ok<T>(val value: T, val diagnostics: String) : Result<T>()
        data class Fail(val error: IgError, val message: String, val diagnostics: String) : Result<Nothing>()
    }

    val isLoggedIn: Boolean get() = cookies().contains("sessionid=")

    fun profile(username: String): Result<IgProfile> {
        val url = "https://www.instagram.com/api/v1/users/web_profile_info/?username=" + URLEncoder.encode(username, "UTF-8")
        val res = try {
            get(url, referer = "https://www.instagram.com/$username/")
        } catch (e: IOException) {
            return Result.Fail(IgError.NETWORK, "No connection (${e.javaClass.simpleName})", "GET $url → ${e}")
        }
        val diag = describe("profile JSON", url, res)
        httpError(res)?.let { (err, msg) -> return Result.Fail(err, msg, diag) }
        return when (val p = IgParser.parseProfile(res.body, username)) {
            is IgParser.Parsed.Ok -> Result.Ok(p.value, diag + "\nparsed: ${p.value.posts.size} posts, private=${p.value.isPrivate}")
            is IgParser.Parsed.Fail -> Result.Fail(p.error, messageFor(p.error), diag + "\nparse: ${p.detail}")
        }
    }

    /** Needs a login (Instagram serves stories to logged-in users only). */
    fun stories(userId: String): Result<List<IgStoryItem>> {
        val url = "https://www.instagram.com/api/v1/feed/reels_media/?reel_ids=" + URLEncoder.encode(userId, "UTF-8")
        val res = try {
            get(url, referer = "https://www.instagram.com/")
        } catch (e: IOException) {
            return Result.Fail(IgError.NETWORK, "No connection (${e.javaClass.simpleName})", "GET $url → ${e}")
        }
        val diag = describe("stories JSON", url, res)
        httpError(res)?.let { (err, msg) -> return Result.Fail(err, msg, diag) }
        return when (val p = IgParser.parseStories(res.body)) {
            is IgParser.Parsed.Ok -> Result.Ok(p.value, diag + "\nparsed: ${p.value.size} story items")
            is IgParser.Parsed.Fail -> Result.Fail(p.error, messageFor(p.error), diag + "\nparse: ${p.detail}")
        }
    }

    private fun get(url: String, referer: String): Response {
        val started = System.currentTimeMillis()
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = false // a redirect means "go log in"; we want to see it
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.8")
            conn.setRequestProperty("Accept-Encoding", "gzip")
            conn.setRequestProperty("X-IG-App-ID", WEB_APP_ID)
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            conn.setRequestProperty("Referer", referer)
            conn.setRequestProperty("DNT", "1")
            conn.setRequestProperty("Sec-GPC", "1")
            val cookies = cookies()
            if (cookies.isNotEmpty()) conn.setRequestProperty("Cookie", cookies)
            Regex("csrftoken=([^;]+)").find(cookies)?.let { conn.setRequestProperty("X-CSRFToken", it.groupValues[1]) }

            val code = conn.responseCode
            val stream = (if (code >= 400) conn.errorStream else conn.inputStream) ?: return Response(code, "", conn.contentType, 0)
            val input = if (conn.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(stream) else stream
            val body = input.bufferedReader().use { r ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0 || sb.length > MAX_BODY) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
            return Response(code, body, conn.contentType, System.currentTimeMillis() - started)
        } finally {
            conn.disconnect()
        }
    }

    private fun cookies(): String = try {
        CookieManager.getInstance().getCookie("https://www.instagram.com").orEmpty()
    } catch (_: Exception) {
        "" // WebView not available (e.g. being updated)
    }

    companion object {
        /** The public id Instagram's web app sends with its API calls. */
        const val WEB_APP_ID = "936619743392459"
        private const val MAX_BODY = 4_000_000

        fun httpError(res: Response): Pair<IgError, String>? = when {
            res.code == 429 -> IgError.RATE_LIMITED to messageFor(IgError.RATE_LIMITED)
            res.code in 300..399 || res.code == 401 || res.code == 403 -> IgError.LOGIN_REQUIRED to messageFor(IgError.LOGIN_REQUIRED)
            res.code == 404 -> IgError.NOT_FOUND to messageFor(IgError.NOT_FOUND)
            res.code >= 400 -> IgError.UNREADABLE to "Instagram answered HTTP ${res.code}"
            else -> null
        }

        fun messageFor(e: IgError) = when (e) {
            IgError.LOGIN_REQUIRED -> "Instagram wants a login for this right now"
            IgError.RATE_LIMITED -> "Instagram rate limit – try again later"
            IgError.NOT_FOUND -> "Account not found"
            IgError.PRIVATE -> "Private account"
            IgError.NETWORK -> "No connection"
            IgError.UNREADABLE -> "Couldn't read Instagram's answer"
        }

        /** What the diagnostics show: request, status, timing and the start of the body. */
        fun describe(what: String, url: String, res: Response) = buildString {
            append(what).append(": GET ").append(url.substringBefore('?')).append('\n')
            append("HTTP ").append(res.code).append(" · ").append(res.contentType ?: "-").append(" · ")
                .append(res.body.length).append(" chars · ").append(res.millis).append(" ms\n")
            append("body: ").append(res.body.take(300).replace(Regex("\\s+"), " "))
        }
    }
}
