package dev.silas.instaview.ig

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
import dev.silas.instaview.FeedExtract
import dev.silas.instaview.Privacy
import dev.silas.instaview.Sites
import dev.silas.instaview.blockedResponse
import dev.silas.instaview.cleanUserAgent

/**
 * Fallback reader: loads the profile page in a hidden WebView (like a visitor would) and reads the
 * posts from the page's own JSON (assets/capture.js) and its post links (assets/extract.js).
 * Main thread only.
 */
class IgWebFallback(private val webView: WebView) {

    data class Outcome(val posts: List<IgPostData>, val diagnostics: String)

    private val handler = Handler(Looper.getMainLooper())
    private val assets = webView.context.assets
    private val capture by lazy { assets.open("capture.js").bufferedReader().use { it.readText() } }
    private val extract by lazy { assets.open("extract.js").bufferedReader().use { it.readText() } }
    private val privacy by lazy { assets.open("privacy.js").bufferedReader().use { it.readText() } }
    private var documentStart = false
    private var current: String? = null
    private var callback: ((Outcome) -> Unit)? = null
    private var polls = 0
    private var last: List<IgPostData>? = null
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
            WebViewCompat.addDocumentStartJavaScript(webView, capture, setOf("https://www.instagram.com"))
            documentStart = true
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && Sites.classify(request.url.toString()) != Sites.Action.LOAD_IN_APP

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

    fun load(username: String, done: (Outcome) -> Unit) {
        cancel()
        current = username
        callback = done
        polls = 0
        last = null
        finalUrl = null
        startedAt = System.currentTimeMillis()
        webView.loadUrl("https://www.instagram.com/$username/", Privacy.HEADERS)
        handler.postDelayed(::poll, FIRST_POLL_MS)
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        current = null
        callback = null
        webView.stopLoading()
    }

    private fun poll() {
        val name = current ?: return
        val site = Sites.byName("Instagram")!!
        webView.evaluateJavascript(FeedExtract.script(extract, site.postPattern!!)) { result ->
            if (current != name) return@evaluateJavascript
            val posts = FeedExtract.parse(result, site, handle = name).map {
                IgPostData(it.id, it.time ?: IgIds.timeFromShortcode(it.id), it.thumb, it.text, isVideo = false, isCarousel = false)
            }
            val stable = posts.isNotEmpty() && posts == last
            if (stable || ++polls >= MAX_POLLS) finish(name, posts) else {
                last = posts
                handler.postDelayed(::poll, POLL_MS)
            }
        }
    }

    private fun finish(name: String, posts: List<IgPostData>) {
        val cb = callback ?: return
        val loginWall = finalUrl?.contains("/accounts/login") == true
        val diag = "web page: ${finalUrl ?: "(not loaded)"} · ${System.currentTimeMillis() - startedAt} ms · " +
            "document-start capture=${documentStart} · login page=${loginWall} · posts=${posts.size}" +
            (if (posts.isNotEmpty()) " (with dates: ${posts.count { it.takenAt != null }}, thumbs: ${posts.count { it.thumbUrl != null }})" else "")
        current = null
        callback = null
        webView.loadUrl("about:blank")
        cb(Outcome(posts, diag))
    }

    private companion object {
        const val FIRST_POLL_MS = 3_000L
        const val POLL_MS = 1_000L
        const val MAX_POLLS = 10
    }
}
