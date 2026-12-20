package dev.silas.instaview

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.Toolbar
import org.json.JSONObject
import java.time.LocalDate

/**
 * Followed accounts, with two tabs:
 * - Feed: everyone's latest posts, newest first (or one account's, after tapping it in Accounts).
 * - Accounts: the list itself; tap shows that account's posts, long-press unfollows.
 * While the screen is open it checks the public profile pages (never in the background).
 */
class FollowingActivity : Activity(), FeedChecker.Listener {

    private lateinit var store: FollowStore
    private lateinit var feeds: FeedStore
    private val viewerPrefs by lazy { StoryViewerPrefs(this) }
    private lateinit var checker: FeedChecker
    private lateinit var toolbar: Toolbar
    private lateinit var adapter: FollowAdapter
    private lateinit var feedView: WebView
    private lateinit var accountsTab: View
    private lateinit var tabFeed: TextView
    private lateinit var tabAccounts: TextView
    private var accentColor = 0

    private var showingFeed = true
    /** Account the feed is narrowed to, or null for everyone. */
    private var feedFilter: Follow? = null
    private var feedLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_following)
        findViewById<View>(R.id.root).padForSystemBars()
        store = FollowStore(this)
        feeds = FeedStore(this)
        checker = FeedChecker(findViewById<WebView>(R.id.checker), feeds, this)
        accentColor = obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).run {
            getColor(0, 0xFFE1306C.toInt()).also { recycle() }
        }

        toolbar = findViewById<Toolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { onBack() }
            inflateMenu(R.menu.following)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add -> showAddDialog()
                    R.id.action_check -> startCheck(force = true)
                    R.id.action_viewer -> showViewerDialog()
                    R.id.action_export -> exportList()
                    R.id.action_import -> importList()
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
        }

        adapter = FollowAdapter()
        findViewById<ListView>(R.id.list).apply {
            adapter = this@FollowingActivity.adapter
            emptyView = findViewById(R.id.empty)
            setOnItemClickListener { _, _, pos, _ -> showAccount(this@FollowingActivity.adapter.getItem(pos)) }
            setOnItemLongClickListener { _, _, pos, _ ->
                confirmRemove(this@FollowingActivity.adapter.getItem(pos))
                true
            }
        }

        accountsTab = findViewById(R.id.accounts_tab)
        tabFeed = findViewById(R.id.tab_feed)
        tabAccounts = findViewById(R.id.tab_accounts)
        tabFeed.setOnClickListener { feedFilter = null; selectTab(feed = true); renderFeed(inPlace = false) }
        tabAccounts.setOnClickListener { selectTab(feed = false) }

        feedView = findViewById(R.id.feed)
        setUpFeedView()
        selectTab(feed = getPreferences(MODE_PRIVATE).getBoolean(PREF_TAB_FEED, true))
    }

    override fun onResume() {
        super.onResume()
        adapter.reload()
        renderFeed(inPlace = feedLoaded)
        startCheck(force = false)
    }

    override fun onPause() {
        super.onPause()
        checker.cancel()
        toolbar.subtitle = null
    }

    override fun onDestroy() {
        checker.cancel()
        findViewById<WebView>(R.id.checker).destroy()
        feedView.destroy()
        super.onDestroy()
    }

    @Deprecated("Still delivered: the app does not opt into OnBackInvokedCallback")
    override fun onBackPressed() = onBack()

    private fun onBack() {
        if (showingFeed && feedFilter != null) {
            feedFilter = null
            renderFeed(inPlace = false)
        } else {
            finish()
        }
    }

    // --- Tabs & feed ---------------------------------------------------------------------------------

    private fun selectTab(feed: Boolean) {
        showingFeed = feed
        feedView.visibility = if (feed) View.VISIBLE else View.GONE
        accountsTab.visibility = if (feed) View.GONE else View.VISIBLE
        for ((tab, selected) in listOf(tabFeed to feed, tabAccounts to !feed)) {
            tab.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            tab.setTextColor(if (selected) accentColor else tabTextColor)
        }
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_TAB_FEED, feed).apply()
    }

    private val tabTextColor by lazy { findViewById<TextView>(R.id.empty).currentTextColor }

    private fun showAccount(f: Follow) {
        feedFilter = f
        selectTab(feed = true)
        renderFeed(inPlace = false)
        feeds.clearNew(f) // shown now; the badges disappear on the next redraw
        adapter.notifyDataSetChanged()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpFeedView() {
        CookieManager.getInstance().setAcceptThirdPartyCookies(feedView, false)
        feedView.settings.apply {
            javaScriptEnabled = true // only for in-place updates of our own page
            allowFileAccess = false
            setGeolocationEnabled(false)
        }
        feedView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("iv:")) {
                    onFeedAction(url.removePrefix("iv:"))
                } else if (url.startsWith("http")) {
                    markSeen(url)
                    open(url)
                }
                return true // the feed page itself never navigates
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (Privacy.shouldBlock(request.url.toString())) blockedResponse() else null
        }
    }

    private fun onFeedAction(action: String) {
        val f = feedFilter
        when (action) {
            "all" -> { feedFilter = null; renderFeed(inPlace = false) }
            "profile" -> f?.profileUrl?.let(::open)
            "stories" -> f?.let(::openStories)
            "seen" -> { store.all().forEach(feeds::clearNew); renderFeed(inPlace = true); adapter.notifyDataSetChanged() }
            "add" -> showAddDialog()
            "check" -> startCheck(force = true)
        }
    }

    private fun markSeen(url: String) {
        for (f in store.all()) {
            feeds.posts(f).firstOrNull { it.post.url == url }?.let { feeds.markSeen(f, it.post.id); return }
        }
    }

    /** Draws the feed; [inPlace] keeps the scroll position (used while checks come in). */
    private fun renderFeed(inPlace: Boolean) {
        val follows = store.all()
        if (feedFilter != null && feedFilter !in follows) feedFilter = null
        val now = System.currentTimeMillis()
        val body = FeedRenderer.body(
            items = feeds.feed(follows),
            filter = feedFilter,
            hasFollows = follows.isNotEmpty(),
            labels = labels,
            formatTime = { t ->
                DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                    .toString()
            },
        )
        if (inPlace && feedLoaded) {
            feedView.evaluateJavascript("document.getElementById('feed').innerHTML=${JSONObject.quote(body)};", null)
        } else {
            val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            feedView.loadDataWithBaseURL(null, FeedRenderer.page(body, dark), "text/html", "utf-8", null)
            feedLoaded = true
        }
    }

    private val labels by lazy {
        FeedRenderer.Labels(
            emptyNoFollows = getString(R.string.feed_empty_no_follows),
            emptyNoPosts = getString(R.string.feed_empty_no_posts),
            emptyAccount = getString(R.string.feed_empty_account),
            newBadge = getString(R.string.feed_new),
            openProfile = getString(R.string.feed_open_profile),
            stories = getString(R.string.stories),
            allAccounts = getString(R.string.feed_all_accounts),
            markSeen = getString(R.string.feed_mark_seen),
            addAccount = getString(R.string.action_add),
            checkNow = getString(R.string.action_check),
        )
    }

    // --- Add by username --------------------------------------------------------------------------

    private fun showAddDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_add_follow, null)
        val network = view.findViewById<Spinner>(R.id.network)
        val username = view.findViewById<EditText>(R.id.username)
        network.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Sites.ALL.map { it.name })
        network.setSelection(Sites.ALL.indexOfFirst { it.name == lastAddSite }.coerceAtLeast(0))
        network.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                username.hint = getString(
                    if (Sites.ALL[pos].name == "Reddit") R.string.add_hint_reddit else R.string.add_username_hint,
                )
                username.error = null
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_title)
            .setView(view)
            .setPositiveButton(R.string.action_follow, null) // set below so invalid input keeps the dialog open
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun submit() {
            val site = Sites.ALL[network.selectedItemPosition]
            val follow = Sites.followFromInput(site, username.text.toString())
            when {
                follow == null -> username.error = getString(R.string.add_invalid, site.name)
                store.contains(follow) -> username.error = getString(R.string.add_exists, follow.label)
                else -> {
                    lastAddSite = site.name
                    store.add(follow)
                    adapter.reload()
                    toast(getString(R.string.followed, follow.label))
                    dialog.dismiss()
                    renderFeed(inPlace = true)
                    // Load the account's posts right away.
                    if (!checker.isRunning) checker.start(listOf(follow), force = true)
                }
            }
        }

        username.setOnEditorActionListener { _, actionId, _ ->
            (actionId == EditorInfo.IME_ACTION_DONE).also { if (it) submit() }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
            username.requestFocus()
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    private var lastAddSite: String?
        get() = getPreferences(MODE_PRIVATE).getString("last_add_site", null)
        set(value) { getPreferences(MODE_PRIVATE).edit().putString("last_add_site", value).apply() }

    // --- Checks ------------------------------------------------------------------------------------

    private fun startCheck(force: Boolean) {
        if (checker.isRunning) return
        checker.start(store.all(), force)
    }

    override fun onCheckProgress(done: Int, total: Int, current: Follow?) {
        toolbar.subtitle = getString(R.string.checking_progress, done + 1, total)
        adapter.notifyDataSetChanged()
    }

    override fun onChecked(follow: Follow) {
        adapter.notifyDataSetChanged()
        renderFeed(inPlace = true)
    }

    override fun onCheckFinished() {
        toolbar.subtitle = null
        adapter.notifyDataSetChanged()
    }

    /** Instagram stories via the configured viewer (no login needed), else Instagram's own page. */
    private fun openStories(f: Follow) {
        if (f.site == "Instagram" && StoryViewer.isValid(viewerPrefs.address)) {
            startActivity(
                Intent(MainActivity.ACTION_VIEW_STORIES).setClass(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_HANDLE, f.handle),
            )
        } else {
            f.storyUrl?.let(::open)
        }
    }

    private fun showViewerDialog() {
        val input = EditText(this).apply {
            setText(viewerPrefs.address)
            hint = getString(R.string.viewer_hint)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.viewer_title)
            .setMessage(R.string.viewer_message)
            .setView(box)
            .setPositiveButton(R.string.viewer_save, null) // validated below
            .setNeutralButton(R.string.viewer_use_instagram) { _, _ -> viewerPrefs.address = "" }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = input.text.toString().trim()
                if (address.isNotEmpty() && !StoryViewer.isValid(address)) {
                    input.error = getString(R.string.viewer_invalid)
                } else {
                    viewerPrefs.address = address
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun open(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, MainActivity::class.java))
    }

    private fun confirmRemove(f: Follow) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.unfollow_confirm, f.label, f.site))
            .setPositiveButton(R.string.action_unfollow) { _, _ ->
                store.remove(f)
                feeds.forget(f)
                adapter.reload()
                renderFeed(inPlace = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- Import / export via the system file picker ----------------------------------------------

    private fun exportList() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "instaview-follows-${LocalDate.now()}.json")
        @Suppress("DEPRECATION") startActivityForResult(intent, REQUEST_EXPORT)
    }

    private fun importList() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        @Suppress("DEPRECATION") startActivityForResult(intent, REQUEST_IMPORT)
    }

    @Deprecated("Framework Activity API; fine for two pickers")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                REQUEST_EXPORT -> {
                    contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(store.export()) }
                    toast(getString(R.string.export_done, store.all().size))
                }
                REQUEST_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    toast(getString(R.string.import_done, store.import(text)))
                    adapter.reload()
                    renderFeed(inPlace = true)
                }
            }
        } catch (e: Exception) {
            toast(getString(R.string.file_error, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private inner class FollowAdapter : BaseAdapter() {
        private var items: List<Follow> = emptyList()

        fun reload() {
            items = store.all()
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_follow, parent, false)
            val f = items[position]
            view.findViewById<TextView>(R.id.handle).text = f.label
            val site = view.findViewById<TextView>(R.id.site)
            site.text = f.site
            view.findViewById<TextView>(R.id.status).apply {
                val text = statusText(f)
                visibility = if (text != null) View.VISIBLE else View.GONE
                this.text = text
                setTextColor(if (feeds.state(f).newPosts.isNotEmpty()) accentColor else site.currentTextColor)
            }
            view.findViewById<Button>(R.id.stories).apply {
                val story = f.storyUrl
                visibility = if (story != null) View.VISIBLE else View.GONE
                setOnClickListener { openStories(f) }
            }
            return view
        }
    }

    private fun statusText(f: Follow): String? {
        if (checker.checking == f) return getString(R.string.checking_now)
        if (f.siteOrNull?.postPattern == null) return getString(R.string.status_unsupported)
        val st = feeds.state(f)
        if (st.status == FeedStore.Status.NEVER) return null
        val ago = DateUtils.getRelativeTimeSpanString(
            st.checkedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        val count = feeds.posts(f).size
        return when {
            st.newPosts.isNotEmpty() -> getString(R.string.status_new, st.newPosts.size, ago)
            st.status == FeedStore.Status.NOTHING_VISIBLE && count == 0 -> getString(R.string.status_nothing, ago)
            st.status == FeedStore.Status.NOTHING_VISIBLE -> getString(R.string.status_stale, count, ago)
            else -> getString(R.string.status_posts, count, ago)
        }
    }

    private companion object {
        const val REQUEST_EXPORT = 10
        const val REQUEST_IMPORT = 11
        const val PREF_TAB_FEED = "tab_feed"
    }
}
