package dev.silas.socialviewer.follow

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.silas.socialviewer.Privacy
import dev.silas.socialviewer.Sites
import dev.silas.socialviewer.blockedResponse
import dev.silas.socialviewer.cleanUserAgent
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Plain HTTP for sites that serve readable data to visitors (RSS, server-rendered HTML). Blocking. */
class Http(private val userAgent: String) {

    data class Response(val url: String, val code: Int, val body: String, val contentType: String?, val millis: Long) {
        /** One line plus the start of the body, for diagnostics. */
        fun describe(what: String) = "$what: GET ${url.substringBefore('?')} → HTTP $code · ${contentType ?: "-"} · " +
            "${body.length} chars · $millis ms\nbody: " + body.take(300).replace(Regex("\\s+"), " ")
    }

    @Throws(IOException::class)
    fun get(url: String, headers: Map<String, String> = emptyMap(), followRedirects: Boolean = true): Response {
        val started = System.currentTimeMillis()
        var current = url
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = false // handled below, so cookies follow along
                conn.setRequestProperty("User-Agent", userAgent)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.8")
                conn.setRequestProperty("Accept-Encoding", "gzip")
                conn.setRequestProperty("DNT", "1")
                conn.setRequestProperty("Sec-GPC", "1")
                cookies(current).takeIf { it.isNotEmpty() }?.let { conn.setRequestProperty("Cookie", it) }
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                val code = conn.responseCode
                if (followRedirects && code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (location != null) {
                        current = URL(URL(current), location).toString()
                        return@repeat
                    }
                }
                val stream = (if (code >= 400) conn.errorStream else conn.inputStream)
                    ?: return Response(current, code, "", conn.contentType, System.currentTimeMillis() - started)
                val input = if (conn.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(stream) else stream
                val body = input.bufferedReader().use { r ->
                    val sb = StringBuilder()
                    val buf = CharArray(8192)
                    while (sb.length < MAX_BODY) {
                        val n = r.read(buf)
                        if (n < 0) break
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                }
                return Response(current, code, body, conn.contentType, System.currentTimeMillis() - started)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    private fun cookies(url: String): String = try {
        CookieManager.getInstance().getCookie(url).orEmpty()
    } catch (_: Exception) {
        ""
    }

    private companion object {
        const val MAX_BODY = 4_000_000
    }
}

/**
 * Loads a page in a hidden WebView, the way a visitor would, and evaluates [Request.script] every
 * second until its result stops changing and [Request.isDone] accepts it (or time runs out).
 * Main thread only. assets/capture.js runs at document start on every page.
 */
class PageReader(private val webView: WebView) {

    data class Request(
        val url: String,
        /** JS expression whose value is a string (usually JSON.stringify(...)). */
        val script: String,
        val isDone: (String?) -> Boolean = { !it.isNullOrEmpty() },
        val firstPollMs: Long = 2_500,
        val maxPolls: Int = 12,
    )

    data class Result(val value: String?, val finalUrl: String?, val millis: Long, val polls: Int) {
        val loginWall: Boolean get() = finalUrl?.let { "/login" in it || "/accounts/login" in it || "/i/flow/login" in it } == true

        fun describe(what: String) = "$what: ${finalUrl ?: "(not loaded)"} · $millis ms · $polls polls · login page=$loginWall · " +
            "result ${value?.length ?: 0} chars: " + (value ?: "-").take(300)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val assets = webView.context.assets
    private val capture by lazy { assets.open("capture.js").bufferedReader().use { it.readText() } }
    private val privacy by lazy { assets.open("privacy.js").bufferedReader().use { it.readText() } }
    private var documentStart = false
    private var request: Request? = null
    private var callback: ((Result) -> Unit)? = null
    private var polls = 0
    private var last: String? = null
    private var startedAt = 0L
    private var finalUrl: String? = null

    init {
        setUp()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkImage = true
            mediaPlaybackRequiresUserGesture = true
            setGeolocationEnabled(false)
            userAgentString = cleanUserAgent(userAgentString)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, capture, setOf("*"))
            documentStart = true
        }
        webView.webViewClient = object : WebViewClient() {
            // Redirects within the requested site are followed (e.g. storiesig.info/ → /en8tf/);
            // other sites only if the app handles them.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && !sameSite(request.url.toString(), this@PageReader.request?.url) &&
                    Sites.classify(request.url.toString()) != Sites.Action.LOAD_IN_APP

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (Privacy.shouldBlock(request.url.toString())) blockedResponse() else null

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (!url.startsWith("http")) return
                finalUrl = url
                view.evaluateJavascript(privacy, null)
                if (!documentStart) view.evaluateJavascript(capture, null)
            }
        }
    }

    val userAgent: String get() = webView.settings.userAgentString

    fun read(req: Request, done: (Result) -> Unit) {
        cancel()
        request = req
        callback = done
        polls = 0
        last = null
        finalUrl = null
        startedAt = System.currentTimeMillis()
        webView.loadUrl(req.url, Privacy.HEADERS)
        handler.postDelayed(::poll, req.firstPollMs)
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        request = null
        callback = null
        webView.stopLoading()
    }

    private fun poll() {
        val req = request ?: return
        webView.evaluateJavascript(req.script) { raw ->
            if (request !== req) return@evaluateJavascript
            val value = decode(raw)
            polls++
            val stable = value != null && value == last && req.isDone(value)
            if (stable || polls >= req.maxPolls) finish(value) else {
                last = value
                handler.postDelayed(::poll, POLL_MS)
            }
        }
    }

    private fun finish(value: String?) {
        val cb = callback ?: return
        val result = Result(value, finalUrl, System.currentTimeMillis() - startedAt, polls)
        request = null
        callback = null
        webView.loadUrl("about:blank")
        cb(result)
    }

    companion object {
        private const val POLL_MS = 1_000L

        /** Same host, or one is a subdomain of the other (www., m., …). */
        fun sameSite(target: String, requested: String?): Boolean {
            fun host(u: String?) = u?.let { runCatching { java.net.URI(it).host?.lowercase()?.removePrefix("www.") }.getOrNull() }
            val a = host(target) ?: return false
            val b = host(requested) ?: return false
            return a == b || a.endsWith(".$b") || b.endsWith(".$a")
        }

        /** evaluateJavascript returns the value JSON-encoded; a string result arrives quoted. */
        fun decode(raw: String?): String? = try {
            if (raw == null || raw == "null") null else (JSONTokener(raw).nextValue() as? String)
        } catch (_: Exception) {
            null
        }
    }
}

/** What a source can use; all callbacks run on the main thread. */
class SourceEnv(
    val http: Http,
    val reader: PageReader,
    val io: java.util.concurrent.Executor,
    val main: Handler,
    /** assets/extract.js + assets/page.js: the functions the page scripts call. */
    val pageJs: String,
) {
    /** Runs [work] off the main thread and delivers its result on the main thread. */
    fun <T> background(work: () -> T, then: (T) -> Unit) {
        io.execute {
            val r = work()
            main.post { then(r) }
        }
    }
}

/** One network's way of reading a profile. */
interface Source {
    val network: String
    fun fetch(handle: String, env: SourceEnv, done: (FetchResult) -> Unit)
}
