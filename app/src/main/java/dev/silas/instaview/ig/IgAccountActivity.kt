package dev.silas.instaview.ig

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import dev.silas.instaview.R
import dev.silas.instaview.padForSystemBars

/** One followed account: header (picture, name, bio, Stories) and its posts. */
class IgAccountActivity : Activity(), IgRefresher.Listener {

    private lateinit var store: IgStore
    private lateinit var client: IgClient
    private lateinit var images: ImageLoader
    private lateinit var refresher: IgRefresher
    private lateinit var reader: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var header: View
    private lateinit var username: String
    private val adapter = PostsAdapter()
    private val onStoreChanged: () -> Unit = { runOnUiThread { refreshViews() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        username = intent.getStringExtra(EXTRA_USERNAME)?.lowercase() ?: return finish()
        setContentView(R.layout.activity_ig_account)
        findViewById<View>(R.id.root).padForSystemBars()
        store = IgStore.get(this)
        client = IgUi.client(this)
        images = IgUi.images(this)
        reader = findViewById(R.id.reader)
        refresher = IgRefresher(store, client, IgWebFallback(reader), this)

        toolbar = findViewById<Toolbar>(R.id.toolbar).apply {
            title = "@$username"
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.ig_account)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_refresh -> refresher.start(force = true, usernames = listOf(username))
                    R.id.action_diagnostics -> store.account(username)?.let {
                        IgUi.share(this@IgAccountActivity, "InstaView diagnostics @$username", IgUi.diagnostics(this@IgAccountActivity, listOf(it), store, client))
                    }
                    R.id.action_unfollow -> IgUi.confirmUnfollow(this@IgAccountActivity, store, username) { finish() }
                }
                true
            }
        }

        val list = findViewById<ListView>(R.id.list)
        header = layoutInflater.inflate(R.layout.header_ig_account, list, false)
        list.addHeaderView(header, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = pos - list.headerViewsCount
            if (i in 0 until adapter.count) IgUi.openPost(this, store, adapter.getItem(i))
        }
        header.findViewById<Button>(R.id.head_stories).setOnClickListener {
            store.account(username)?.let { IgUi.openStories(this, it, client) }
        }
        header.findViewById<Button>(R.id.head_open).setOnClickListener {
            IgUi.openInApp(this, "https://www.instagram.com/$username/")
        }
    }

    override fun onResume() {
        super.onResume()
        if (!store.isFollowed(username)) return finish()
        store.addListener(onStoreChanged)
        refreshViews()
        val a = store.account(username)
        if (a != null && System.currentTimeMillis() - a.lastAttemptAt > IgRefresher.STALE_AFTER_MS) {
            refresher.start(force = true, usernames = listOf(username))
        }
    }

    override fun onPause() {
        super.onPause()
        store.removeListener(onStoreChanged)
        refresher.cancel()
        store.markAccountSeen(username) // seen now; NEW badges were shown while open
    }

    override fun onDestroy() {
        if (::refresher.isInitialized) refresher.shutdown()
        if (::reader.isInitialized) reader.destroy()
        super.onDestroy()
    }

    private fun refreshViews() {
        val a = store.account(username) ?: return
        val posts = store.posts(username)
        adapter.update(posts, a)
        val avatar = header.findViewById<ImageView>(R.id.head_avatar)
        IgUi.roundAvatar(avatar)
        images.load(a.avatarUrl, avatar, IgUi.px(this, 80), R.drawable.avatar_placeholder)
        header.findViewById<TextView>(R.id.head_name).text = a.fullName ?: "@$username"
        header.findViewById<TextView>(R.id.head_counts).text = listOfNotNull(
            a.postCount?.let { getString(R.string.ig_count_posts, it) },
            a.followers?.let { getString(R.string.ig_count_followers, it) },
            if (a.isPrivate) getString(R.string.ig_private) else null,
        ).joinToString(" · ")
        header.findViewById<TextView>(R.id.head_bio).apply {
            text = a.bio.orEmpty()
            visibility = if (a.bio.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        header.findViewById<TextView>(R.id.head_status).text =
            IgUi.status(this, a, refresher.current == username, posts.size) +
                if (posts.isEmpty() && a.lastAttemptAt > 0) "\n" + getString(R.string.ig_account_no_posts_hint) else ""
    }

    override fun onRefreshProgress(done: Int, total: Int, current: String?) = refreshViews()

    override fun onRefreshFinished(stoppedReason: String?) {
        refreshViews()
        stoppedReason?.let { IgUi.toast(this, it) }
    }

    private inner class PostsAdapter : BaseAdapter() {
        private var items: List<IgPost> = emptyList()
        private var account: IgAccount? = null

        fun update(posts: List<IgPost>, a: IgAccount) {
            items = posts
            account = a
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].shortcode.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_ig_post, parent, false)
            IgUi.bindPost(view, items[position], account, showHeader = false, images = images)
            return view
        }
    }

    companion object {
        const val EXTRA_USERNAME = "username"
    }
}
