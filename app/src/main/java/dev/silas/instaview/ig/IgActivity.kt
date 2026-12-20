package dev.silas.instaview.ig

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import dev.silas.instaview.R
import dev.silas.instaview.padForSystemBars
import java.time.LocalDate

/**
 * Followed Instagram accounts, in native lists:
 * - Feed: everyone's posts, newest first. Tap opens the post.
 * - Accounts: every followed account, always (straight from the store). Tap opens the account.
 * Refreshes only while this screen is open.
 */
class IgActivity : Activity(), IgRefresher.Listener {

    private lateinit var store: IgStore
    private lateinit var client: IgClient
    private lateinit var images: ImageLoader
    private lateinit var refresher: IgRefresher
    private lateinit var reader: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var banner: TextView
    private lateinit var feedList: ListView
    private lateinit var accountsList: ListView
    private lateinit var empty: TextView
    private lateinit var tabFeed: TextView
    private lateinit var tabAccounts: TextView
    private val feedAdapter = FeedAdapter()
    private val accountsAdapter = AccountsAdapter()

    private var showingFeed = true
    private var progressText: String? = null
    private var stopReason: String? = null
    private var accentColor = 0
    private var normalColor = 0
    private val onStoreChanged: () -> Unit = { runOnUiThread { refreshViews() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ig)
        findViewById<View>(R.id.root).padForSystemBars()
        store = IgStore.get(this)
        client = IgUi.client(this)
        images = IgUi.images(this)
        reader = findViewById(R.id.reader)
        refresher = IgRefresher(store, client, IgWebFallback(reader), this)
        accentColor = obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).run { getColor(0, 0xFFE1306C.toInt()).also { recycle() } }

        toolbar = findViewById<Toolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.ig)
            setOnMenuItemClickListener { onMenu(it.itemId); true }
        }
        banner = findViewById(R.id.banner)
        empty = findViewById(R.id.empty)
        normalColor = empty.currentTextColor
        feedList = findViewById<ListView>(R.id.feed_list).apply {
            adapter = feedAdapter
            setOnItemClickListener { _, _, pos, _ -> IgUi.openPost(this@IgActivity, store, feedAdapter.getItem(pos)) }
        }
        accountsList = findViewById<ListView>(R.id.accounts_list).apply {
            adapter = accountsAdapter
            setOnItemClickListener { _, _, pos, _ -> openAccount(accountsAdapter.getItem(pos).username) }
            setOnItemLongClickListener { _, _, pos, _ ->
                IgUi.confirmUnfollow(this@IgActivity, store, accountsAdapter.getItem(pos).username)
                true
            }
        }
        tabFeed = findViewById<TextView>(R.id.tab_feed).apply { setOnClickListener { selectTab(true) } }
        tabAccounts = findViewById<TextView>(R.id.tab_accounts).apply { setOnClickListener { selectTab(false) } }
        selectTab(getPreferences(MODE_PRIVATE).getBoolean(PREF_FEED_TAB, true))
        images.trim()
    }

    override fun onResume() {
        super.onResume()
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
            R.id.action_add -> IgUi.showAddDialog(this, store) { name ->
                IgUi.toast(this, getString(R.string.followed, "@$name"))
                if (!refresher.isRunning) refresher.start(force = true, usernames = listOf(name))
            }
            R.id.action_refresh -> { stopReason = null; refresher.start(force = true) }
            R.id.action_login -> if (client.isLoggedIn) confirmLogout() else IgUi.login(this)
            R.id.action_mark_seen -> store.markAllSeen()
            R.id.action_viewer -> dev.silas.instaview.ViewerDialog.show(this)
            R.id.action_diagnostics -> IgUi.share(this, "InstaView diagnostics", IgUi.diagnostics(this, store.accounts(), store, client))
            R.id.action_export -> exportList()
            R.id.action_import -> importList()
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setMessage(R.string.ig_logout_confirm)
            .setPositiveButton(R.string.ig_logout) { _, _ -> IgUi.logout(); refreshViews() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openAccount(username: String) {
        startActivity(Intent(this, IgAccountActivity::class.java).putExtra(IgAccountActivity.EXTRA_USERNAME, username))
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

    /** Redraws everything from the store; cheap enough to call on every change. */
    private fun refreshViews() {
        val accounts = store.accounts()
        feedAdapter.update(store.feed(), accounts.associateBy { it.username })
        accountsAdapter.update(accounts)

        val newTotal = store.newCount()
        tabFeed.text = if (newTotal > 0) getString(R.string.ig_tab_feed_new, newTotal) else getString(R.string.tab_feed)
        tabAccounts.text = getString(R.string.ig_tab_accounts_n, accounts.size)
        toolbar.menu.findItem(R.id.action_login)?.title =
            getString(if (client.isLoggedIn) R.string.ig_logged_in else R.string.ig_login)

        val listEmpty = if (showingFeed) feedAdapter.count == 0 else accountsAdapter.count == 0
        feedList.visibility = if (showingFeed && !listEmpty) View.VISIBLE else View.GONE
        accountsList.visibility = if (!showingFeed && !listEmpty) View.VISIBLE else View.GONE
        empty.visibility = if (listEmpty) View.VISIBLE else View.GONE
        empty.text = getString(
            when {
                accounts.isEmpty() -> R.string.ig_empty_no_accounts
                showingFeed -> R.string.ig_empty_feed
                else -> R.string.ig_empty_no_accounts
            },
        )

        val text = stopReason ?: progressText ?: if (!client.isLoggedIn && accounts.isNotEmpty()) getString(R.string.ig_banner_logged_out) else null
        banner.visibility = if (text != null) View.VISIBLE else View.GONE
        banner.text = text
        banner.setOnClickListener(if (text != null && stopReason == null && progressText == null) View.OnClickListener { IgUi.login(this) } else null)
    }

    override fun onRefreshProgress(done: Int, total: Int, current: String?) {
        progressText = if (current != null) getString(R.string.ig_banner_refreshing, done + 1, total, current) else progressText
        refreshViews()
    }

    override fun onRefreshFinished(stoppedReason: String?) {
        progressText = null
        stopReason = stoppedReason
        refreshViews()
    }

    // --- import / export ---------------------------------------------------------------------------

    private fun exportList() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "instaview-follows-${LocalDate.now()}.json")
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
                    IgUi.toast(this, getString(R.string.export_done, store.accounts().size))
                }
                REQUEST_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val added = store.import(text)
                    IgUi.toast(this, getString(R.string.import_done, added))
                    if (added > 0 && !refresher.isRunning) refresher.start(force = false)
                }
            }
        } catch (e: Exception) {
            IgUi.toast(this, getString(R.string.file_error, e.message ?: e.javaClass.simpleName))
        }
    }

    // --- adapters ------------------------------------------------------------------------------------

    private inner class FeedAdapter : BaseAdapter() {
        private var items: List<IgPost> = emptyList()
        private var accounts: Map<String, IgAccount> = emptyMap()

        fun update(posts: List<IgPost>, byName: Map<String, IgAccount>) {
            items = posts
            accounts = byName
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].shortcode.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_ig_post, parent, false)
            val post = items[position]
            IgUi.bindPost(view, post, accounts[post.username], showHeader = true, images = images)
            view.findViewById<View>(R.id.post_header).setOnClickListener { openAccount(post.username) }
            return view
        }
    }

    private inner class AccountsAdapter : BaseAdapter() {
        private var items: List<IgAccount> = emptyList()

        fun update(accounts: List<IgAccount>) {
            items = accounts
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].username.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_ig_account, parent, false)
            val a = items[position]
            val avatar = view.findViewById<ImageView>(R.id.acc_avatar)
            IgUi.roundAvatar(avatar)
            images.load(a.avatarUrl, avatar, IgUi.px(this@IgActivity, 48), R.drawable.avatar_placeholder)
            view.findViewById<TextView>(R.id.acc_user).text = "@" + a.username
            view.findViewById<TextView>(R.id.acc_name).apply {
                text = a.fullName.orEmpty()
                visibility = if (a.fullName.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            view.findViewById<TextView>(R.id.acc_status).apply {
                text = IgUi.status(this@IgActivity, a, refresher.current == a.username, store.posts(a.username).size)
                setTextColor(if (a.lastError != null) accentColor else normalColor)
            }
            val n = store.newCount(a.username)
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
    }
}
