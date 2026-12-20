package dev.silas.instaview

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

/**
 * Checks followed profiles for new posts by loading each public profile page in a (hidden) WebView,
 * one at a time with a pause in between, the way a person scrolling through them would.
 * Runs only while its screen is open: the owner calls [cancel] in onPause.
 */
class FeedChecker(
    private val webView: WebView,
    private val store: FeedStore,
    private val listener: Listener,
) {
    interface Listener {
        fun onCheckProgress(done: Int, total: Int, current: Follow?)
        fun onChecked(follow: Follow)
        fun onCheckFinished()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Follow>()
    private var total = 0
    private var current: Follow? = null
    private var polls = 0
    private var lastLinks: List<Post>? = null
    private val captureScript by lazy {
        webView.context.assets.open("capture.js").bufferedReader().use { it.readText() }
    }
    /** True if capture.js runs before the page's own scripts (androidx.webkit DOCUMENT_START_SCRIPT). */
    private var documentStartCapture = false
    private val extractScript by lazy {
        webView.context.assets.open("extract.js").bufferedReader().use { it.readText() }
    }
    private val privacyScript by lazy {
        webView.context.assets.open("privacy.js").bufferedReader().use { it.readText() }
    }

    val isRunning get() = current != null || queue.isNotEmpty()

    /** The account being loaded right now, for showing "checking…" in the list. */
    val checking: Follow? get() = current

    init {
        setUp()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkImage = true // only links are needed; saves data
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            userAgentString = cleanUserAgent(userAgentString)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // Reads the JSON the profile page loads itself (posts with exact dates and captions).
            WebViewCompat.addDocumentStartJavaScript(webView, captureScript, setOf("*"))
            documentStartCapture = true
        }
        webView.webViewClient = object : WebViewClient() {
            // Never leave the site or open anything: app/store redirects and outside links are ignored.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && Sites.classify(request.url.toString()) != Sites.Action.LOAD_IN_APP

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (Privacy.shouldBlock(request.url.toString())) blockedResponse() else null

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (!url.startsWith("http")) return
                view.evaluateJavascript(privacyScript, null)
                // Without document-start scripts, capture late: misses early requests, still reads
                // embedded JSON and anything the page fetches afterwards (guarded against double runs).
                if (!documentStartCapture) view.evaluateJavascript(captureScript, null)
            }
        }
    }

    /** Checks [follows] that support it; unless [force], skips accounts checked within [maxAgeMs]. */
    fun start(follows: List<Follow>, force: Boolean, maxAgeMs: Long = STALE_AFTER_MS) {
        if (isRunning) return
        val now = System.currentTimeMillis()
        queue.clear()
        follows.filter { it.siteOrNull?.postPattern != null && it.profileUrl != null }
            .filter { force || store.isStale(it, now, maxAgeMs) }
            .forEach { queue.addLast(it) }
        total = queue.size
        if (total == 0) {
            listener.onCheckFinished()
            return
        }
        next()
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        queue.clear()
        current = null
        webView.stopLoading()
        webView.loadUrl("about:blank")
    }

    private fun next() {
        val f = queue.removeFirstOrNull()
        if (f == null) {
            current = null
            webView.loadUrl("about:blank")
            listener.onCheckFinished()
            return
        }
        current = f
        polls = 0
        lastLinks = null
        listener.onCheckProgress(total - queue.size - 1, total, f)
        webView.loadUrl(f.profileUrl!!, Privacy.HEADERS)
        handler.postDelayed(::poll, FIRST_POLL_MS)
    }

    /** Polls the page until the post links stop changing (single-page apps render late) or time runs out. */
    private fun poll() {
        val f = current ?: return
        val site = f.siteOrNull ?: return finish(f, emptyList())
        webView.evaluateJavascript(FeedExtract.script(extractScript, site.postPattern!!)) { result ->
            if (current != f) return@evaluateJavascript // cancelled meanwhile
            val links = FeedExtract.parse(result, site, handle = f.handle)
            val stable = links.isNotEmpty() && links == lastLinks
            if (stable || ++polls >= MAX_POLLS) {
                finish(f, links)
            } else {
                lastLinks = links
                handler.postDelayed(::poll, POLL_MS)
            }
        }
    }

    private fun finish(f: Follow, links: List<Post>) {
        store.record(f, links, System.currentTimeMillis())
        listener.onChecked(f)
        current = null
        handler.postDelayed(::next, if (queue.isEmpty()) 0 else PAUSE_BETWEEN_MS)
    }

    companion object {
        const val STALE_AFTER_MS = 30 * 60 * 1000L
        private const val FIRST_POLL_MS = 2_500L
        private const val POLL_MS = 1_000L
        private const val MAX_POLLS = 10
        private const val PAUSE_BETWEEN_MS = 4_000L
    }
}

/** Drops the WebView markers ("; wv", "Version/4.0") that make sites push their apps harder. */
fun cleanUserAgent(ua: String): String =
    ua.replace("; wv", "").replace(Regex("""Version/\d+(\.\d+)* """), "")

/** Empty response for blocked tracker requests. */
fun blockedResponse() = android.webkit.WebResourceResponse(
    "text/plain", "utf-8", 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)),
)
