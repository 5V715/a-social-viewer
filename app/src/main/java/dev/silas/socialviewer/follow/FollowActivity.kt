package dev.silas.socialviewer.follow

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import dev.silas.socialviewer.Navigation
import dev.silas.socialviewer.R
import dev.silas.socialviewer.ViewerDialog
import dev.silas.socialviewer.padForSystemBars
import java.time.LocalDate

/**
 * Followed accounts on all networks, in native lists:
 * - Feed: everyone's posts newest first, filterable by network. Tap opens the post.
 * - Accounts: every followed account, always (straight from the store). Tap opens the account.
 * Refreshes only while this screen is open.
 */
class FollowActivity : Activity(), Refresher.Listener {

    private lateinit var store: AccountStore
    private lateinit var images: ImageLoader
    private lateinit var refresher: Refresher
    private lateinit var reader: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var banner: TextView
    private lateinit var chips: LinearLayout
    private lateinit var chipBar: View
    private lateinit var feedList: ListView
    private lateinit var accountsList: ListView
    private lateinit var empty: TextView
    private lateinit var tabFeed: TextView
    private lateinit var tabAccounts: TextView
    private lateinit var storiesStrip: View
    private val viewerPrefs by lazy { dev.silas.socialviewer.StoryViewerPrefs(this) }
    private val feedAdapter = FeedAdapter()
    private val accountsAdapter = AccountsAdapter()

    private var showingFeed = true
    /** Network the feed is filtered to, or null for all. */
    private var filter: String? = null
    private var progressText: String? = null
    private var notes: List<String> = emptyList()
    private var accentColor = 0
    private var normalColor = 0
    private val onStoreChanged: () -> Unit = { runOnUiThread { refreshViews() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_follow)
        findViewById<View>(R.id.root).padForSystemBars()
        store = AccountStore.get(this)
        images = FollowUi.images(this)
        reader = findViewById(R.id.reader)
        refresher = Refresher(this, store, reader, this)
        accentColor = obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).run { getColor(0, 0xFFE1306C.toInt()).also { recycle() } }

        toolbar = findViewById<Toolbar>(R.id.toolbar).apply {
            inflateMenu(R.menu.follow)
            menu.findItem(R.id.action_story_check)?.isChecked = viewerPrefs.checkDuringRefresh
            setOnMenuItemClickListener { onMenu(it.itemId); true }
        }
        banner = findViewById(R.id.banner)
        empty = findViewById(R.id.empty)
        chips = findViewById(R.id.network_chips)
        chipBar = findViewById(R.id.network_bar)
        normalColor = empty.currentTextColor
        feedList = findViewById<ListView>(R.id.feed_list).apply {
            storiesStrip = layoutInflater.inflate(R.layout.stories_strip, this, false)
            addHeaderView(storiesStrip, null, false)
            adapter = feedAdapter
            setOnItemClickListener { _, _, pos, _ ->
                val i = pos - headerViewsCount
                if (i in 0 until feedAdapter.count) FollowUi.openPost(this@FollowActivity, store, feedAdapter.getItem(i))
            }
        }
        accountsList = findViewById<ListView>(R.id.accounts_list).apply {
            adapter = accountsAdapter
            setOnItemClickListener { _, _, pos, _ -> openAccount(accountsAdapter.getItem(pos).key) }
            setOnItemLongClickListener { _, _, pos, _ ->
                FollowUi.confirmUnfollow(this@FollowActivity, store, accountsAdapter.getItem(pos))
                true
            }
        }
        tabFeed = findViewById<TextView>(R.id.tab_feed).apply { setOnClickListener { selectTab(true) } }
        tabAccounts = findViewById<TextView>(R.id.tab_accounts).apply { setOnClickListener { selectTab(false) } }
        filter = getPreferences(MODE_PRIVATE).getString(PREF_FILTER, null)
        selectTab(getPreferences(MODE_PRIVATE).getBoolean(PREF_FEED_TAB, true))
        images.trim()
    }

    override fun onResume() {
        super.onResume()
        Navigation.bindBottomBar(this, Navigation.Tab.FOLLOWING)
        store.addListener(onStoreChanged)
        refreshViews()
        refresher.start(force = false)
    }

    override fun onPause() {
        super.onPause()
        store.removeListener(onStoreChanged)
        refresher.cancel()
        progressText = null
    }

    override fun onDestroy() {
        refresher.shutdown()
        reader.destroy()
        super.onDestroy()
    }

    private fun onMenu(id: Int) {
        when (id) {
            R.id.action_add -> FollowUi.showAddDialog(this, store, filter) { key ->
                store.account(key)?.let { FollowUi.toast(this, getString(R.string.followed, it.label)) }
                if (!refresher.isRunning) refresher.start(force = true, keys = listOf(key))
            }
            R.id.action_refresh -> { notes = emptyList(); refresher.start(force = true) }
            R.id.action_login -> FollowUi.showLoginDialog(this) { refreshViews() }
            R.id.action_mark_seen -> store.markAllSeen(filter)
            R.id.action_viewer -> ViewerDialog.show(this)
            R.id.action_story_check -> {
                viewerPrefs.checkDuringRefresh = !viewerPrefs.checkDuringRefresh
                toolbar.menu.findItem(R.id.action_story_check)?.isChecked = viewerPrefs.checkDuringRefresh
                if (viewerPrefs.checkDuringRefresh) {
                    FollowUi.toast(this, getString(R.string.story_check_on))
                    if (!refresher.isRunning) refresher.start(force = false)
                }
            }
            R.id.action_diagnostics -> FollowUi.share(this, "A Social Viewer diagnostics", FollowUi.diagnostics(this, store.accounts(filter), store))
            R.id.action_export -> exportList()
            R.id.action_import -> importList()
        }
    }

    private fun openAccount(key: String) {
        startActivity(Intent(this, AccountActivity::class.java).putExtra(AccountActivity.EXTRA_KEY, key))
    }

    private fun selectTab(feed: Boolean) {
        showingFeed = feed
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_FEED_TAB, feed).apply()
        for ((tab, selected) in listOf(tabFeed to feed, tabAccounts to !feed)) {
            tab.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            tab.setTextColor(if (selected) accentColor else normalColor)
        }
        refreshViews()
    }

    private fun setFilter(network: String?) {
        filter = network
        getPreferences(MODE_PRIVATE).edit().putString(PREF_FILTER, network).apply()
        refreshViews()
        feedList.setSelection(0)
    }

    /** Network filter chips: "All" plus every network with followed accounts. */
    private fun drawChips(networks: List<String>) {
        chips.removeAllViews()
        chipBar.visibility = if (networks.size > 1) View.VISIBLE else View.GONE
        for (n in listOf<String?>(null) + networks) {
            val selected = n == filter
            val count = store.newCount(n)
            val chip = layoutInflater.inflate(R.layout.chip, chips, false) as TextView
            chip.text = (n ?: getString(R.string.follow_all)) + if (count > 0) " ($count)" else ""
            chip.isSelected = selected
            chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            chip.setTextColor(if (selected) accentColor else normalColor)
            chip.setOnClickListener { setFilter(n) }
            chips.addView(chip)
        }
    }

    /** Redraws everything from the store; cheap enough to call on every change. */
    private fun refreshViews() {
        val all = store.accounts()
        val networks = store.networks()
        if (filter != null && filter !in networks) filter = null
        feedAdapter.update(store.feed(filter), all.associateBy { it.key })
        val showStories = filter == null || filter == "Instagram"
        if (showStories) FollowUi.bindStoriesStrip(this, storiesStrip, store, images) else storiesStrip.visibility = View.GONE
        accountsAdapter.update(store.accounts(filter))
        drawChips(networks)

        val newTotal = store.newCount(filter)
        tabFeed.text = if (newTotal > 0) getString(R.string.ig_tab_feed_new, newTotal) else getString(R.string.tab_feed)
        tabAccounts.text = getString(R.string.ig_tab_accounts_n, accountsAdapter.count)

        val hasStories = showStories && storiesStrip.visibility == View.VISIBLE
        val listEmpty = if (showingFeed) feedAdapter.count == 0 && !hasStories else accountsAdapter.count == 0
        feedList.visibility = if (showingFeed && !listEmpty) View.VISIBLE else View.GONE
        accountsList.visibility = if (!showingFeed && !listEmpty) View.VISIBLE else View.GONE
        empty.visibility = if (listEmpty) View.VISIBLE else View.GONE
        empty.text = getString(if (all.isEmpty() || !showingFeed) R.string.follow_empty_no_accounts else R.string.ig_empty_feed)

        Navigation.bindBottomBar(this, Navigation.Tab.FOLLOWING)

        val text = (notes + listOfNotNull(progressText)).joinToString("\n").ifEmpty { null }
        banner.visibility = if (text != null) View.VISIBLE else View.GONE
        banner.text = text
    }

    override fun onRefreshProgress(done: Int, total: Int, current: List<Account>) {
        if (current.isNotEmpty()) {
            progressText = getString(R.string.follow_banner_refreshing, done, total, current.joinToString(", ") { "${it.network} ${it.label}" })
        }
        refreshViews()
    }

    override fun onRefreshFinished(notes: List<String>) {
        progressText = null
        this.notes = notes
        refreshViews()
    }

    // --- import / export ---------------------------------------------------------------------------

    private fun exportList() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "social-viewer-follows-${LocalDate.now()}.json")
        @Suppress("DEPRECATION") startActivityForResult(intent, REQUEST_EXPORT)
    }

    private fun importList() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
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
                    FollowUi.toast(this, getString(R.string.export_done, store.accounts().size))
                }
                REQUEST_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val added = store.import(text)
                    FollowUi.toast(this, getString(R.string.import_done, added))
                    if (added > 0 && !refresher.isRunning) refresher.start(force = false)
                }
            }
        } catch (e: Exception) {
            FollowUi.toast(this, getString(R.string.file_error, e.message ?: e.javaClass.simpleName))
        }
    }

    // --- adapters ------------------------------------------------------------------------------------

    private inner class FeedAdapter : BaseAdapter() {
        private var items: List<Post> = emptyList()
        private var accounts: Map<String, Account> = emptyMap()

        fun update(posts: List<Post>, byKey: Map<String, Account>) {
            items = posts
            accounts = byKey
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = (items[position].accountKey + items[position].id).hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_post, parent, false)
            val post = items[position]
            FollowUi.bindPost(view, post, accounts[post.accountKey], showHeader = true, images = images)
            view.findViewById<View>(R.id.post_header).setOnClickListener { openAccount(post.accountKey) }
            return view
        }
    }

    private inner class AccountsAdapter : BaseAdapter() {
        private var items: List<Account> = emptyList()

        fun update(accounts: List<Account>) {
            items = accounts
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].key.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_account, parent, false)
            val a = items[position]
            val avatar = view.findViewById<ImageView>(R.id.acc_avatar)
            FollowUi.roundAvatar(avatar)
            images.load(a.avatarUrl, avatar, FollowUi.px(this@FollowActivity, 48), R.drawable.avatar_placeholder)
            view.findViewById<TextView>(R.id.acc_user).text = a.label
            view.findViewById<TextView>(R.id.acc_name).text = listOfNotNull(a.network, a.displayName?.takeIf { it.isNotBlank() }).joinToString(" · ")
            view.findViewById<TextView>(R.id.acc_status).apply {
                text = FollowUi.status(this@FollowActivity, a, refresher.isRefreshing(a.key), store.posts(a.key).size)
                setTextColor(if (a.lastError != null) accentColor else normalColor)
            }
            val st = store.stories(a.key)
            view.findViewById<TextView>(R.id.acc_story).apply {
                visibility = if (st.items.isNotEmpty()) View.VISIBLE else View.GONE
                text = if (st.hasNew) getString(R.string.story_badge_new, st.newCount) else getString(R.string.story_badge, st.items.size)
                alpha = if (st.hasNew) 1f else 0.55f
                setOnClickListener { FollowUi.openStories(this@FollowActivity, a) }
            }
            val n = store.newCountFor(a.key)
            view.findViewById<TextView>(R.id.acc_new).apply {
                text = getString(R.string.ig_new_n, n)
                visibility = if (n > 0) View.VISIBLE else View.GONE
            }
            return view
        }
    }

    private companion object {
        const val REQUEST_EXPORT = 10
        const val REQUEST_IMPORT = 11
        const val PREF_FEED_TAB = "feed_tab"
        const val PREF_FILTER = "network_filter"
    }
}
