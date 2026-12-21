package dev.silas.socialviewer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import android.widget.Toolbar
import org.json.JSONObject

/**
 * The Browse tab: start page and browsing. [ViewerActivity] reuses this browser for single pages
 * opened on top of other screens (see [Navigation]).
 */
open class MainActivity : Activity() {

    /** True in [ViewerActivity]: back arrow, no bottom bar, no start page. */
    protected open val isViewer = false

    private lateinit var webView: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var progress: ProgressBar
    private lateinit var fullscreenContainer: FrameLayout

    private var embedMode = false
    /** True while the local start page is shown, so it can be redrawn with the current follow list. */
    private var onStartPage = false
    private var filterOverlays = true
    private var desktopMode = false
    private lateinit var mobileUserAgent: String
    private val followStore by lazy { dev.silas.socialviewer.follow.AccountStore.get(this) }
    private val viewerPrefs by lazy { StoryViewerPrefs(this) }
    private val fillScript by lazy { assets.open("viewerfill.js").bufferedReader().use { it.readText() } }
    private val pageReportScript by lazy { assets.open("pagereport.js").bufferedReader().use { it.readText() } }
    /** Username to type into the story viewer's search box once its page has loaded. */
    private var pendingFill: String? = null
    private var fillTries = 0
    private val cleanupScript by lazy { assets.open("cleanup.js").bufferedReader().use { it.readText() } }
    private val privacyScript by lazy { assets.open("privacy.js").bufferedReader().use { it.readText() } }
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toolbar = findViewById(R.id.toolbar)
        progress = findViewById(R.id.progress)
        fullscreenContainer = findViewById(R.id.fullscreen_container)
        webView = findViewById(R.id.webview)

        // Shared by Browse and the viewer, so both behave the same.
        prefs.let {
            embedMode = it.getBoolean(PREF_EMBED, false)
            filterOverlays = it.getBoolean(PREF_FILTER, true)
            desktopMode = it.getBoolean(PREF_DESKTOP, false)
        }
        findViewById<View>(R.id.root).padForSystemBars()
        setUpToolbar()
        setUpWebView()
        if (isViewer) {
            Navigation.hideBottomBar(this)
            toolbar.navigationIcon = obtainStyledAttributes(intArrayOf(android.R.attr.homeAsUpIndicator)).run {
                getDrawable(0).also { recycle() }
            }
            toolbar.setNavigationOnClickListener { finish() }
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            val url = urlFrom(intent)
            when {
                url != null -> load(url)
                isViewer -> finish() // nothing to show (e.g. shared text without a supported link)
                else -> {
                    showStartPage()
                    maybeShowLinkSetupHint()
                    // The app icon opens the tab used last.
                    if (intent?.action == Intent.ACTION_MAIN && Navigation.lastTab(this) == Navigation.Tab.FOLLOWING) {
                        Navigation.open(this, Navigation.Tab.FOLLOWING)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        urlFrom(intent)?.let { load(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        if (!isViewer) Navigation.bindBottomBar(this, Navigation.Tab.BROWSE)
        if (onStartPage) showStartPage(inPlace = true) // follows may have changed on the Following screen
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    @Deprecated("Still delivered: the app does not opt into OnBackInvokedCallback")
    override fun onBackPressed() {
        when {
            customView != null -> hideCustomView()
            webView.canGoBack() -> webView.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    @Deprecated("Framework Activity API; fine for a single picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
            return
        }
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
    }

    // --- Loading -------------------------------------------------------------------------------

    private fun urlFrom(intent: Intent?): String? = when (intent?.action) {
        ACTION_VIEW_STORIES -> intent.getStringExtra(EXTRA_HANDLE)?.let { handle ->
            val address = viewerPrefs.address
            pendingFill = if (StoryViewer.needsSearch(address)) handle.removePrefix("@") else null
            StoryViewer.urlFor(address, handle)
        }
        Intent.ACTION_VIEW -> intent.dataString?.takeIf { Sites.isHandled(it) }
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Sites.extractFromText(it) }
            .also { if (it == null) toast(R.string.no_instagram_link) }
        else -> null
    }

    private fun load(rawUrl: String) {
        val clean = Privacy.cleanLink(rawUrl)
        val target = if (embedMode) Sites.embedUrl(clean) ?: clean else clean
        webView.loadUrl(target, Privacy.HEADERS)
    }

    /** Local launcher page with one link per supported site. */
    private fun showStartPage(inPlace: Boolean = false) {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val (bg, fg) = if (dark) "#000" to "#eee" else "#fff" to "#111"
        fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        val followed = followStore.accounts().mapNotNull { a ->
            Sites.byName(a.network)?.profileUrl?.invoke(a.handle)?.let { url ->
                "<a href=\"${esc(url)}\">${esc(a.label)} <small>${esc(a.network)}</small></a>"
            }
        }
        val links = (if (followed.isEmpty()) "" else "<h3>${getString(R.string.following_title)}</h3>" + followed.joinToString("")) +
            "<h3>${getString(R.string.sites)}</h3>" +
            Sites.ALL.joinToString("") { "<a href=\"${it.home}\">${it.name}</a>" }
        val html = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{font-family:sans-serif;background:$bg;color:$fg;margin:24px}
            a{display:block;padding:16px;margin:8px 0;border:1px solid #8884;border-radius:12px;color:inherit;text-decoration:none;font-size:18px}
            p,small{opacity:.7}h3{margin:24px 0 4px;font-size:14px;opacity:.7}</style><p>${getString(R.string.start_hint)}</p>$links"""
        toolbar.title = getString(R.string.app_name)
        updateFollowItem(null)
        onStartPage = true
        if (inPlace) {
            // Rewrite the current document instead of loading again: no duplicate back-history entry.
            webView.evaluateJavascript("document.open();document.write(${JSONObject.quote(html)});document.close();", null)
        } else {
            webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    }

    /** The canonical (non-embed) page currently shown, for sharing / opening elsewhere. */
    private fun currentPageUrl(): String? {
        val url = webView.url?.takeIf { it.startsWith("http") } ?: return null
        return Sites.clean(Sites.unembed(url))
    }

    // --- UI ------------------------------------------------------------------------------------

    private fun setUpToolbar() {
        toolbar.inflateMenu(R.menu.main)
        toolbar.menu.findItem(R.id.action_embed).isChecked = embedMode
        toolbar.menu.findItem(R.id.action_filter).isChecked = filterOverlays
        toolbar.menu.findItem(R.id.action_desktop).isChecked = desktopMode
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_reload -> webView.reload()
                R.id.action_home -> currentPageUrl()?.let { Sites.siteFor(it) }?.let { load(it.home) } ?: showStartPage()
                R.id.action_embed -> {
                    embedMode = !embedMode
                    item.isChecked = embedMode
                    savePref(PREF_EMBED, embedMode)
                    currentPageUrl()?.let { load(it) }
                }
                R.id.action_filter -> {
                    filterOverlays = !filterOverlays
                    item.isChecked = filterOverlays
                    savePref(PREF_FILTER, filterOverlays)
                    webView.reload()
                }
                R.id.action_desktop -> {
                    desktopMode = !desktopMode
                    item.isChecked = desktopMode
                    savePref(PREF_DESKTOP, desktopMode)
                    applyUserAgent()
                    webView.reload()
                }
                R.id.action_follow -> currentPageUrl()?.let { Sites.profileOf(it) }?.let { f ->
                    // Explicit state, no blind toggle: the title always says what tapping will do.
                    val key = dev.silas.socialviewer.follow.Account.keyOf(f.site, f.handle)
                    if (followStore.isFollowed(f.site, f.handle)) {
                        followStore.unfollow(key)
                        toast(getString(R.string.unfollowed, f.label))
                    } else if (followStore.follow(f.site, f.handle) != null) {
                        toast(getString(R.string.followed, f.label))
                    }
                    updateFollowItem(f)
                }
                R.id.action_following -> Navigation.open(this, Navigation.Tab.FOLLOWING)
                R.id.action_share -> currentPageUrl()?.let { share(it) }
                R.id.action_browser -> currentPageUrl()?.let { openInOtherApp(it) }
                R.id.action_link_settings -> openLinkSettings()
                R.id.action_report -> reportOverlay()
                R.id.action_report_page -> reportPage()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, false) // no cross-site tracking cookies
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        // Sites detect the WebView marker ("; wv") and push harder towards their apps.
        mobileUserAgent = cleanUserAgent(webView.settings.userAgentString)
        applyUserAgent()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Leave iframes (e.g. login captchas) alone; only police top-level navigations.
                if (!request.isForMainFrame) return false
                val raw = request.url.toString()
                // Skip redirect wrappers (l.instagram.com/?u=…) and strip tracking parameters.
                val url = Privacy.cleanLink(raw)
                return when (Sites.classify(url, setOfNotNull(viewerPrefs.host))) {
                    Sites.Action.LOAD_IN_APP -> {
                        // Short links (vm.tiktok.com, pin.it, …) only reveal the post after a redirect.
                        val embed = if (embedMode && request.isRedirect) Sites.embedUrl(url) else null
                        when {
                            embed != null && embed != raw -> { view.loadUrl(embed, Privacy.HEADERS); true }
                            // Clean taps, not server redirects: a server re-adding a parameter would loop.
                            url != raw && !request.isRedirect -> { view.loadUrl(url, Privacy.HEADERS); true }
                            else -> false
                        }
                    }
                    Sites.Action.BLOCK -> true // store / app-open redirects: swallow silently
                    Sites.Action.OPEN_EXTERNALLY -> {
                        if (request.hasGesture() || request.isRedirect) openExternal(url)
                        true
                    }
                }
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (Privacy.shouldBlock(request.url.toString())) blockedResponse() else null

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                onStartPage = !url.startsWith("http") // also true when going back to the start page
                progress.visibility = View.VISIBLE
            }

            override fun onPageCommitVisible(view: WebView, url: String) = injectCleanup(view)

            // Also fires for in-page (pushState) navigation, which these single-page sites use.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                updateFollowItem(url.takeIf { it.startsWith("http") }?.let { Sites.profileOf(Sites.clean(it)) })
            }

            override fun onPageFinished(view: WebView, url: String) {
                injectCleanup(view)
                progress.visibility = View.GONE
                if (url.startsWith("http")) {
                    val onViewer = viewerPrefs.host?.let { Uri.parse(url).host?.endsWith(it) } == true
                    toolbar.title = if (onViewer) getString(R.string.stories)
                    else Sites.siteFor(Sites.unembed(url))?.name ?: getString(R.string.app_name)
                    if (onViewer && pendingFill != null) startFill()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                // Inject as early as the new document exists; the script guards against double runs.
                if (newProgress >= 10) injectCleanup(view)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                toolbar.subtitle = title?.takeIf {
                    view.url?.startsWith("http") == true && it.isNotBlank() && !it.startsWith("http")
                }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view)
                fullscreenContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() = hideCustomView()

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(fileChooserParams.createIntent(), REQUEST_FILE)
                    true
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }
    }

    /** Anti-tracking shim (always) and the overlay filter (if enabled); see assets/privacy.js, cleanup.js. */
    private fun injectCleanup(view: WebView) {
        if (view.url?.startsWith("http") != true) return
        view.evaluateJavascript(privacyScript, null) // always; guarded against double runs
        if (filterOverlays) view.evaluateJavascript(cleanupScript, null)
    }

    /** Desktop pages don't nag about apps; derived from the real UA so the Chrome version stays current. */
    private fun applyUserAgent() {
        webView.settings.apply {
            if (desktopMode) {
                val chrome = Regex("""Chrome/[\d.]+""").find(mobileUserAgent)?.value ?: "Chrome/131.0.0.0"
                userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
            } else {
                userAgentString = mobileUserAgent
            }
            useWideViewPort = desktopMode
            loadWithOverviewMode = desktopMode
        }
    }

    /** Story viewer: types the username into the viewer's search box; retries while the page renders. */
    private fun startFill() {
        fillTries = 0
        fillStep()
    }

    private fun fillStep() {
        val name = pendingFill ?: return
        webView.evaluateJavascript("$fillScript\n;window.__ivFill(${JSONObject.quote(name)})") { result ->
            when {
                result?.contains("submitted") == true -> pendingFill = null
                ++fillTries < FILL_TRIES -> webView.postDelayed(::fillStep, FILL_DELAY_MS)
                else -> {
                    pendingFill = null
                    toast(getString(R.string.viewer_no_search_box, name))
                }
            }
        }
    }

    /** Debug: summary of the page's forms, buttons, media and link patterns (see pagereport.js). */
    private fun reportPage() {
        if (webView.url?.startsWith("http") != true) return
        webView.evaluateJavascript("$pageReportScript\n;window.__ivPageReport()") { result ->
            val report = runCatching { org.json.JSONTokener(result).nextValue() as? String }.getOrNull()
            if (report == null) toast(R.string.report_failed) else shareReport("A Social Viewer page report", report)
        }
    }

    private fun shareReport(subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(
            Intent.createChooser(send, subject)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownComponents()),
        )
    }

    /** Debug: collects the page's floating elements (see cleanup.js) and opens the share sheet. */
    private fun reportOverlay() {
        if (webView.url?.startsWith("http") != true) return
        if (!filterOverlays) webView.evaluateJavascript(cleanupScript, null) // report needs the script loaded
        webView.evaluateJavascript("window.__iv && window.__iv.report ? window.__iv.report() : null") { result ->
            // evaluateJavascript returns the string JSON-encoded; decode one level.
            val report = runCatching { org.json.JSONTokener(result).nextValue() as? String }.getOrNull()
            if (report == null) {
                toast(R.string.report_failed)
                return@evaluateJavascript
            }
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "A Social Viewer overlay report")
                .putExtra(Intent.EXTRA_TEXT, report)
            startActivity(
                Intent.createChooser(send, getString(R.string.action_report))
                    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownComponents()),
            )
        }
    }

    /** Shows "Follow @x" / "Unfollow @x" while a profile page of any supported network is open. */
    private fun updateFollowItem(profile: Follow?) {
        val item = toolbar.menu.findItem(R.id.action_follow) ?: return
        item.isVisible = profile != null
        if (profile != null) {
            val res = if (followStore.isFollowed(profile.site, profile.handle)) R.string.action_unfollow_x else R.string.action_follow_x
            item.title = getString(res, profile.label)
        }
    }

    private fun savePref(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    private val prefs get() = getSharedPreferences("browser", MODE_PRIVATE)

    /** This app's screens that accept links, left out of "open with" and share choosers. */
    private fun ownComponents() = arrayOf(ComponentName(this, MainActivity::class.java), ComponentName(this, ViewerActivity::class.java))

    private fun hideCustomView() {
        fullscreenContainer.removeAllViews()
        fullscreenContainer.visibility = View.GONE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
    }

    // --- Intents -------------------------------------------------------------------------------

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            toast(R.string.no_app_for_link)
        }
    }

    /** Open an Instagram URL elsewhere (e.g. a browser) without the system routing it back here. */
    private fun openInOtherApp(url: String) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        val chooser = Intent.createChooser(view, getString(R.string.open_with))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownComponents())
        startActivity(chooser)
    }

    private fun share(url: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        val chooser = Intent.createChooser(send, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownComponents())
        startActivity(chooser)
    }

    private fun openLinkSettings() {
        val pkg = Uri.parse("package:$packageName")
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, pkg)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }

    /**
     * On Android 12+ unverified domains are off by default, so links would keep opening in the browser.
     * If any supported host is still off, tell the user (until dismissed) how to switch them on.
     */
    private fun maybeShowLinkSetupHint() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val prefs = prefs
        if (prefs.getBoolean(PREF_HINT_DISMISSED, false)) return
        val state = try {
            getSystemService(DomainVerificationManager::class.java)
                ?.getDomainVerificationUserState(packageName)
        } catch (_: Exception) {
            null
        } ?: return
        val allEnabled = state.hostToStateMap.all { (_, s) -> s != DomainVerificationUserState.DOMAIN_STATE_NONE }
        if (allEnabled) return

        AlertDialog.Builder(this)
            .setTitle(R.string.link_hint_title)
            .setMessage(R.string.link_hint_message)
            .setPositiveButton(R.string.link_hint_open) { _, _ -> openLinkSettings() }
            .setNegativeButton(R.string.link_hint_later, null)
            .setNeutralButton(R.string.link_hint_never) { _, _ ->
                prefs.edit().putBoolean(PREF_HINT_DISMISSED, true).apply()
            }
            .show()
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        /** Opens Instagram stories of [EXTRA_HANDLE] in the configured viewer (see [StoryViewer]). */
        const val ACTION_VIEW_STORIES = "dev.silas.socialviewer.VIEW_STORIES"
        const val EXTRA_HANDLE = "handle"
        private const val FILL_TRIES = 15
        private const val FILL_DELAY_MS = 800L
        private const val REQUEST_FILE = 1
        private const val PREF_EMBED = "embed_mode"
        private const val PREF_FILTER = "filter_overlays"
        private const val PREF_DESKTOP = "desktop_mode"
        private const val PREF_HINT_DISMISSED = "link_hint_dismissed"
    }
}
