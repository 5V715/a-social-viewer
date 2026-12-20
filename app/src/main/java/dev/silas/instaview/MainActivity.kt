package dev.silas.instaview

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import android.widget.Toolbar

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var progress: ProgressBar
    private lateinit var fullscreenContainer: FrameLayout

    private var embedMode = false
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

        embedMode = getPreferences(MODE_PRIVATE).getBoolean(PREF_EMBED, false)
        applySystemBarInsets(findViewById(R.id.root))
        setUpToolbar()
        setUpWebView()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            val url = urlFrom(intent)
            load(url ?: InstaUrls.HOME)
            if (url == null) maybeShowLinkSetupHint()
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
        Intent.ACTION_VIEW -> intent.dataString?.takeIf { InstaUrls.isInstagram(it) }
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { InstaUrls.extractFromText(it) }
            .also { if (it == null) toast(R.string.no_instagram_link) }
        else -> null
    }

    private fun load(rawUrl: String) {
        val clean = InstaUrls.clean(rawUrl)
        val target = if (embedMode) InstaUrls.embedUrl(clean) ?: clean else clean
        webView.loadUrl(target)
    }

    /** The canonical (non-embed) page currently shown, for sharing / opening elsewhere. */
    private fun currentPageUrl(): String {
        val url = webView.url ?: return InstaUrls.HOME
        return InstaUrls.clean(url.replace(Regex("/embed(/captioned)?/?$"), "/"))
    }

    // --- UI ------------------------------------------------------------------------------------

    private fun setUpToolbar() {
        toolbar.inflateMenu(R.menu.main)
        toolbar.menu.findItem(R.id.action_embed).isChecked = embedMode
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_reload -> webView.reload()
                R.id.action_home -> load(InstaUrls.HOME)
                R.id.action_embed -> {
                    embedMode = !embedMode
                    item.isChecked = embedMode
                    getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_EMBED, embedMode).apply()
                    load(currentPageUrl())
                }
                R.id.action_share -> share(currentPageUrl())
                R.id.action_browser -> openInOtherApp(currentPageUrl())
                R.id.action_link_settings -> openLinkSettings()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
    }

    private fun applySystemBarInsets(root: View) {
        // targetSdk 35 draws edge-to-edge; keep content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            // Instagram detects the WebView marker ("; wv") and pushes harder towards the app.
            userAgentString = userAgentString
                .replace("; wv", "")
                .replace(Regex("""Version/\d+(\.\d+)* """), "")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Leave iframes (e.g. login captchas) alone; only police top-level navigations.
                if (!request.isForMainFrame) return false
                val url = request.url.toString()
                return when (InstaUrls.classify(url)) {
                    InstaUrls.Action.LOAD_IN_APP -> false
                    InstaUrls.Action.BLOCK -> true // store / app-open redirects: swallow silently
                    InstaUrls.Action.OPEN_EXTERNALLY -> {
                        if (request.hasGesture() || request.isRedirect) openExternal(url)
                        true
                    }
                }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                toolbar.subtitle = title?.takeIf { it.isNotBlank() && !it.startsWith("http") }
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
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java)))
        startActivity(chooser)
    }

    private fun share(url: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        val chooser = Intent.createChooser(send, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java)))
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
     * Tell the user once how to switch them on.
     */
    private fun maybeShowLinkSetupHint() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean(PREF_HINT_DISMISSED, false)) return
        val state = try {
            getSystemService(DomainVerificationManager::class.java)
                ?.getDomainVerificationUserState(packageName)
        } catch (_: Exception) {
            null
        } ?: return
        val enabled = state.hostToStateMap.any { (host, s) ->
            host.endsWith("instagram.com") && s != DomainVerificationUserState.DOMAIN_STATE_NONE
        }
        if (enabled) return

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

    private companion object {
        const val REQUEST_FILE = 1
        const val PREF_EMBED = "embed_mode"
        const val PREF_HINT_DISMISSED = "link_hint_dismissed"
    }
}
