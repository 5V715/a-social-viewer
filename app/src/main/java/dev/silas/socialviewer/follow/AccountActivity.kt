package dev.silas.socialviewer.follow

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
import dev.silas.socialviewer.R
import dev.silas.socialviewer.padForSystemBars

/** One followed account: header (picture, name, bio, Stories for Instagram) and its posts. */
class AccountActivity : Activity(), Refresher.Listener {

    private lateinit var store: AccountStore
    private lateinit var images: ImageLoader
    private lateinit var refresher: Refresher
    private lateinit var reader: WebView
    private lateinit var toolbar: Toolbar
    private lateinit var header: View
    private lateinit var key: String
    private val adapter = PostsAdapter()
    private val onStoreChanged: () -> Unit = { runOnUiThread { refreshViews() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = intent.getStringExtra(EXTRA_KEY) ?: return finish()
        store = AccountStore.get(this)
        val account = store.account(key) ?: return finish()
        setContentView(R.layout.activity_account)
        findViewById<View>(R.id.root).padForSystemBars()
        images = FollowUi.images(this)
        reader = findViewById(R.id.reader)
        refresher = Refresher(this, store, reader, this)

        toolbar = findViewById<Toolbar>(R.id.toolbar).apply {
            title = account.label
            subtitle = account.network
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.account)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_refresh -> refresher.start(force = true, keys = listOf(key))
                    R.id.action_diagnostics -> store.account(key)?.let {
                        FollowUi.share(this@AccountActivity, "A Social Viewer diagnostics ${it.network} ${it.label}", FollowUi.diagnostics(this@AccountActivity, listOf(it), store))
                    }
                    R.id.action_unfollow -> store.account(key)?.let { FollowUi.confirmUnfollow(this@AccountActivity, store, it) { finish() } }
                }
                true
            }
        }

        val list = findViewById<ListView>(R.id.list)
        header = layoutInflater.inflate(R.layout.header_account, list, false)
        list.addHeaderView(header, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = pos - list.headerViewsCount
            if (i in 0 until adapter.count) FollowUi.openPost(this, store, adapter.getItem(i))
        }
        header.findViewById<Button>(R.id.head_stories).apply {
            visibility = if (account.network == "Instagram") View.VISIBLE else View.GONE
            setOnClickListener { store.account(key)?.let { FollowUi.openStories(this@AccountActivity, it) } }
        }
        header.findViewById<Button>(R.id.head_open).setOnClickListener {
            store.account(key)?.let { FollowUi.openProfile(this, it) }
        }
    }

    override fun onResume() {
        super.onResume()
        val a = store.account(key) ?: return finish()
        store.addListener(onStoreChanged)
        refreshViews()
        if (System.currentTimeMillis() - a.lastAttemptAt > Refresher.STALE_AFTER_MS) refresher.start(force = true, keys = listOf(key))
    }

    override fun onPause() {
        super.onPause()
        if (!::refresher.isInitialized) return
        store.removeListener(onStoreChanged)
        refresher.cancel()
        store.markAccountSeen(key) // seen now; NEW badges were shown while open
    }

    override fun onDestroy() {
        if (::refresher.isInitialized) refresher.shutdown()
        if (::reader.isInitialized) reader.destroy()
        super.onDestroy()
    }

    private fun refreshViews() {
        val a = store.account(key) ?: return
        val posts = store.posts(key)
        adapter.update(posts, a)
        val avatar = header.findViewById<ImageView>(R.id.head_avatar)
        FollowUi.roundAvatar(avatar)
        images.load(a.avatarUrl, avatar, FollowUi.px(this, 80), R.drawable.avatar_placeholder)
        header.findViewById<TextView>(R.id.head_name).text = a.displayName ?: a.label
        header.findViewById<TextView>(R.id.head_counts).text = listOfNotNull(
            a.postCount?.let { getString(R.string.ig_count_posts, it) },
            a.followers?.let { getString(R.string.ig_count_followers, it) },
            if (a.isPrivate) getString(R.string.ig_private) else null,
        ).joinToString(" · ")
        header.findViewById<TextView>(R.id.head_bio).apply {
            text = a.bio.orEmpty()
            visibility = if (a.bio.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        header.findViewById<Button>(R.id.head_stories).text = store.stories(key).let { st ->
            when {
                st.hasNew -> getString(R.string.stories_button_new, st.newCount)
                st.items.isNotEmpty() -> getString(R.string.stories_button_n, st.items.size)
                else -> getString(R.string.stories)
            }
        }
        header.findViewById<TextView>(R.id.head_status).text =
            FollowUi.status(this, a, refresher.isRefreshing(key), posts.size) +
                if (posts.isEmpty() && a.lastAttemptAt > 0) "\n" + getString(R.string.ig_account_no_posts_hint) else ""
    }

    override fun onRefreshProgress(done: Int, total: Int, current: List<Account>) = refreshViews()

    override fun onRefreshFinished(notes: List<String>) {
        refreshViews()
        notes.firstOrNull()?.let { FollowUi.toast(this, it) }
    }

    private inner class PostsAdapter : BaseAdapter() {
        private var items: List<Post> = emptyList()
        private var account: Account? = null

        fun update(posts: List<Post>, a: Account) {
            items = posts
            account = a
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].id.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_post, parent, false)
            FollowUi.bindPost(view, items[position], account, showHeader = false, images = images)
            return view
        }
    }

    companion object {
        const val EXTRA_KEY = "key"
    }
}
