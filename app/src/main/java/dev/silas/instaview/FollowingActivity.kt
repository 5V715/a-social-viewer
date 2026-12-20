package dev.silas.instaview

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.widget.Toolbar
import java.time.LocalDate

/** Local list of followed accounts: tap opens the profile, "Stories" opens Instagram stories. */
class FollowingActivity : Activity() {

    private lateinit var store: FollowStore
    private lateinit var adapter: FollowAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_following)
        findViewById<View>(R.id.root).padForSystemBars()
        store = FollowStore(this)

        findViewById<Toolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { finish() }
            inflateMenu(R.menu.following)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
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
            setOnItemClickListener { _, _, pos, _ -> this@FollowingActivity.adapter.getItem(pos).profileUrl?.let(::open) }
            setOnItemLongClickListener { _, _, pos, _ ->
                confirmRemove(this@FollowingActivity.adapter.getItem(pos))
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        adapter.reload()
    }

    private fun open(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, MainActivity::class.java))
    }

    private fun confirmRemove(f: Follow) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.unfollow_confirm, f.label, f.site))
            .setPositiveButton(R.string.action_unfollow) { _, _ ->
                store.remove(f)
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
            view.findViewById<Button>(R.id.stories).apply {
                val story = f.storyUrl
                visibility = if (story != null) View.VISIBLE else View.GONE
                setOnClickListener { story?.let(::open) }
            }
            return view
        }
    }

    private companion object {
        const val REQUEST_EXPORT = 10
        const val REQUEST_IMPORT = 11
    }
}
