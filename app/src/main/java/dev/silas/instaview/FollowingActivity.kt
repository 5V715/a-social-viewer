package dev.silas.instaview

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.Button
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.Toolbar
import android.webkit.WebView
import java.time.LocalDate

/**
 * Local list of followed accounts: tap opens the profile, "Stories" opens Instagram stories.
 * While the screen is open it checks public profile pages for new posts (never in the background).
 */
class FollowingActivity : Activity(), FeedChecker.Listener {

    private lateinit var store: FollowStore
    private lateinit var feeds: FeedStore
    private lateinit var checker: FeedChecker
    private lateinit var toolbar: Toolbar
    private lateinit var adapter: FollowAdapter
    private var accentColor = 0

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
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.following)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add -> showAddDialog()
                    R.id.action_check -> startCheck(force = true)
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
            setOnItemClickListener { _, _, pos, _ ->
                val f = this@FollowingActivity.adapter.getItem(pos)
                feeds.clearNew(f) // new posts show at the top of the profile
                f.profileUrl?.let(::open)
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                confirmRemove(this@FollowingActivity.adapter.getItem(pos))
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        adapter.reload()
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
        super.onDestroy()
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
                    // Record the baseline right away so the next check can report new posts.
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

    // --- New-post checks -------------------------------------------------------------------------

    private fun startCheck(force: Boolean) {
        if (checker.isRunning) return
        checker.start(store.all(), force)
    }

    override fun onCheckProgress(done: Int, total: Int, current: Follow?) {
        toolbar.subtitle = getString(R.string.checking_progress, done + 1, total)
        adapter.notifyDataSetChanged()
    }

    override fun onChecked(follow: Follow) = adapter.notifyDataSetChanged()

    override fun onCheckFinished() {
        toolbar.subtitle = null
        adapter.notifyDataSetChanged()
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
            view.findViewById<TextView>(R.id.site).text = f.site
            val site = view.findViewById<TextView>(R.id.site)
            view.findViewById<TextView>(R.id.status).apply {
                val text = statusText(f)
                visibility = if (text != null) View.VISIBLE else View.GONE
                this.text = text
                setTextColor(if (feeds.state(f).newPosts.isNotEmpty()) accentColor else site.currentTextColor)
            }
            view.findViewById<Button>(R.id.stories).apply {
                val story = f.storyUrl
                visibility = if (story != null) View.VISIBLE else View.GONE
                setOnClickListener { story?.let(::open) }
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
        return when {
            st.newPosts.isNotEmpty() -> getString(R.string.status_new, st.newPosts.size, ago)
            st.status == FeedStore.Status.NOTHING_VISIBLE -> getString(R.string.status_nothing, ago)
            else -> getString(R.string.status_ok, ago)
        }
    }

    private companion object {
        const val REQUEST_EXPORT = 10
        const val REQUEST_IMPORT = 11
    }
}
