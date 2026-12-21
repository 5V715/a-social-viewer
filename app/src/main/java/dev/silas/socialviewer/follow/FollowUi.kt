package dev.silas.socialviewer.follow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.net.Uri
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.silas.socialviewer.MainActivity
import dev.silas.socialviewer.R
import dev.silas.socialviewer.Sites
import dev.silas.socialviewer.StoryViewer
import dev.silas.socialviewer.StoryViewerPrefs
import dev.silas.socialviewer.cleanUserAgent
import dev.silas.socialviewer.ig.StoryActivity

/** An ImageView as tall as it is wide (feed cards). */
class SquareImageView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ImageView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** UI helpers shared by the follow screens. */
object FollowUi {

    /** Where to log in, per network (inside A Social Viewer; cookies then apply to the page reading). */
    private val LOGIN_URLS = mapOf(
        "Instagram" to "https://www.instagram.com/accounts/login/",
        "TikTok" to "https://www.tiktok.com/login",
        "X" to "https://x.com/i/flow/login",
        "Threads" to "https://www.threads.com/login",
        "Reddit" to "https://www.reddit.com/login/",
        "Facebook" to "https://www.facebook.com/login/",
        "Pinterest" to "https://www.pinterest.com/login/",
    )

    private val SESSION_COOKIES = mapOf(
        "Instagram" to ("https://www.instagram.com" to "sessionid="),
        "TikTok" to ("https://www.tiktok.com" to "sessionid="),
        "X" to ("https://x.com" to "auth_token="),
        "Threads" to ("https://www.threads.com" to "sessionid="),
        "Reddit" to ("https://www.reddit.com" to "reddit_session="),
        "Facebook" to ("https://www.facebook.com" to "c_user="),
        "Pinterest" to ("https://www.pinterest.com" to "_pinterest_sess="),
    )

    fun userAgent(context: Context): String = cleanUserAgent(
        try { WebSettings.getDefaultUserAgent(context) } catch (_: Exception) {
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        },
    )

    fun images(context: Context) = ImageLoader.get(context).also { it.userAgent = userAgent(context) }

    fun isLoggedIn(network: String): Boolean {
        val (url, marker) = SESSION_COOKIES[network] ?: return false
        return try { CookieManager.getInstance().getCookie(url).orEmpty().contains(marker) } catch (_: Exception) { false }
    }

    fun roundAvatar(view: ImageView) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) = outline.setOval(0, 0, v.width, v.height)
        }
        view.clipToOutline = true
    }

    fun px(context: Context, dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

    fun ago(t: Long, now: Long = System.currentTimeMillis()): String =
        DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

    /** Feed card / account post card. */
    fun bindPost(view: View, post: Post, account: Account?, showHeader: Boolean, images: ImageLoader) {
        val ctx = view.context
        view.findViewById<View>(R.id.post_header).visibility = if (showHeader) View.VISIBLE else View.GONE
        if (showHeader) {
            val avatar = view.findViewById<ImageView>(R.id.post_avatar)
            roundAvatar(avatar)
            images.load(account?.avatarUrl, avatar, px(ctx, 32), R.drawable.avatar_placeholder)
            view.findViewById<TextView>(R.id.post_user).text = account?.label ?: post.handle
        }
        view.findViewById<TextView>(R.id.post_new).visibility = if (post.isNew) View.VISIBLE else View.GONE
        val image = view.findViewById<ImageView>(R.id.post_image)
        image.visibility = if (post.thumbUrl != null) View.VISIBLE else View.GONE
        images.load(post.thumbUrl, image, ctx.resources.displayMetrics.widthPixels)
        view.findViewById<TextView>(R.id.post_kind).text = when {
            post.isVideo -> "▶"
            post.isCarousel -> "❐"
            else -> ""
        }
        val time = post.takenAt?.let { ago(it) } ?: ctx.getString(R.string.ig_seen_ago, ago(post.firstSeen))
        view.findViewById<TextView>(R.id.post_time).text = "${post.network} · $time"
        view.findViewById<TextView>(R.id.post_caption).apply {
            text = post.text.orEmpty()
            visibility = if (post.text.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    /** One line about the account's last refresh, for the list and the account header. */
    fun status(ctx: Context, a: Account, refreshingNow: Boolean, postsStored: Int): String = when {
        refreshingNow -> ctx.getString(R.string.ig_status_refreshing)
        a.lastAttemptAt == 0L -> ctx.getString(R.string.ig_status_never)
        a.lastError != null && postsStored > 0 ->
            ctx.getString(R.string.ig_status_error_kept, a.lastStatus ?: a.lastError.name, postsStored, ago(a.lastAttemptAt))
        a.lastError != null -> ctx.getString(R.string.ig_status_error, a.lastStatus ?: a.lastError.name, ago(a.lastAttemptAt))
        else -> ctx.getString(R.string.ig_status_ok, a.lastStatus ?: "", ago(a.lastAttemptAt))
    }

    fun openPost(activity: Activity, store: AccountStore, post: Post) {
        store.markSeen(post.accountKey, post.id)
        openInApp(activity, post.url)
    }

    fun openProfile(activity: Activity, account: Account) {
        Sites.byName(account.network)?.profileUrl?.invoke(account.handle)?.let { openInApp(activity, it) }
    }

    fun openInApp(activity: Activity, url: String) {
        dev.silas.socialviewer.Navigation.view(activity, url)
    }

    /**
     * Instagram stories: native player when logged in (Instagram serves stories only to logged-in
     * users); otherwise the configured viewer site, else Instagram's own stories page.
     */
    fun openStories(activity: Activity, account: Account) {
        if (account.network != "Instagram") return
        val viewer = StoryViewerPrefs(activity).address
        val store = AccountStore.get(activity)
        val checked = store.stories(account.key)
        val fresh = System.currentTimeMillis() - checked.checkedAt < STORY_ITEMS_VALID_MS
        when {
            // Read by the last story check: play natively, no login needed.
            checked.items.isNotEmpty() && fresh -> {
                store.markStoriesSeen(account.key)
                activity.startActivity(Intent(activity, StoryActivity::class.java)
                    .putExtra(StoryActivity.EXTRA_USERNAME, account.handle)
                    .putExtra(StoryActivity.EXTRA_MEDIA_URLS, checked.items.map { it.url }.toTypedArray())
                    .putExtra(StoryActivity.EXTRA_MEDIA_VIDEO, checked.items.map { it.isVideo }.toBooleanArray()))
            }
            isLoggedIn("Instagram") && account.networkId != null ->
                activity.startActivity(Intent(activity, StoryActivity::class.java)
                    .putExtra(StoryActivity.EXTRA_USERNAME, account.handle)
                    .putExtra(StoryActivity.EXTRA_USER_ID, account.networkId))
            StoryViewer.isValid(viewer) ->
                activity.startActivity(Intent(MainActivity.ACTION_VIEW_STORIES).setClass(activity, dev.silas.socialviewer.ViewerActivity::class.java)
                    .putExtra(MainActivity.EXTRA_HANDLE, account.handle))
            else -> openInApp(activity, "https://www.instagram.com/stories/${account.handle}/")
        }
    }

    /** Story links from the viewer site are usually signed and expire after some hours. */
    private const val STORY_ITEMS_VALID_MS = 3 * 60 * 60 * 1000L

    /** Feed header: one bubble per account with current stories; a coloured ring means unseen. */
    fun bindStoriesStrip(activity: Activity, strip: View, store: AccountStore, images: ImageLoader) {
        val row = strip.findViewById<android.widget.LinearLayout>(R.id.stories_row)
        val accounts = store.accountsWithStories()
        row.removeAllViews()
        strip.visibility = if (accounts.isEmpty()) View.GONE else View.VISIBLE
        for (a in accounts) {
            val bubble = activity.layoutInflater.inflate(R.layout.story_bubble, row, false)
            val st = store.stories(a.key)
            bubble.findViewById<View>(R.id.bubble_ring).setBackgroundResource(if (st.hasNew) R.drawable.ring_new else R.drawable.ring_seen)
            val avatar = bubble.findViewById<ImageView>(R.id.bubble_avatar)
            roundAvatar(avatar)
            images.load(a.avatarUrl, avatar, px(activity, 58), R.drawable.avatar_placeholder)
            bubble.findViewById<TextView>(R.id.bubble_name).text = a.handle
            bubble.setOnClickListener { openStories(activity, a) }
            row.addView(bubble)
        }
    }

    /** Lets the user log in (or out) on a network inside A Social Viewer; optional for every network. */
    fun showLoginDialog(activity: Activity, onChange: () -> Unit) {
        val networks = Sites.ALL.map { it.name }
        val labels = networks.map { n -> if (isLoggedIn(n)) activity.getString(R.string.follow_logged_in_as, n) else n }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle(R.string.follow_login_title)
            .setItems(labels) { _, i ->
                val n = networks[i]
                if (isLoggedIn(n)) {
                    AlertDialog.Builder(activity)
                        .setMessage(activity.getString(R.string.follow_logout_confirm, n))
                        .setPositiveButton(R.string.ig_logout) { _, _ -> logout(n); onChange() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    LOGIN_URLS[n]?.let { openInApp(activity, it) }
                }
            }
            .show()
    }

    /** Ends a network's session inside A Social Viewer by expiring its session cookie. */
    fun logout(network: String) {
        val (url, marker) = SESSION_COOKIES[network] ?: return
        val cm = CookieManager.getInstance()
        val domain = Uri.parse(url).host?.removePrefix("www.") ?: return
        cm.setCookie(url, "${marker.removeSuffix("=")}=; Max-Age=0; Domain=.$domain; Path=/")
        cm.flush()
    }

    fun showAddDialog(activity: Activity, store: AccountStore, preselect: String?, onAdded: (String) -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_add_follow, null)
        val network = view.findViewById<Spinner>(R.id.network)
        val input = view.findViewById<EditText>(R.id.username)
        val names = Sites.ALL.map { it.name }
        network.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, names)
        network.setSelection(names.indexOf(preselect).coerceAtLeast(0))
        network.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                input.hint = activity.getString(if (names[pos] == "Reddit") R.string.add_hint_reddit else R.string.add_username_hint)
                input.error = null
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.add_title)
            .setView(view)
            .setPositiveButton(R.string.action_follow, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        fun submit() {
            val text = input.text.toString()
            // A pasted profile link decides the network itself.
            val fromLink = if (text.trim().startsWith("http")) Sites.profileOf(text.trim()) else null
            val chosen = fromLink?.site ?: names[network.selectedItemPosition]
            val handle = AccountStore.normalize(chosen, fromLink?.handle ?: text)
            when {
                handle == null -> input.error = activity.getString(R.string.add_invalid, chosen)
                store.isFollowed(chosen, handle) -> input.error = activity.getString(R.string.add_exists, handle)
                else -> store.follow(chosen, handle)?.let { key -> dialog.dismiss(); onAdded(key) }
            }
        }
        input.setOnEditorActionListener { _, id, _ -> (id == EditorInfo.IME_ACTION_DONE).also { if (it) submit() } }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
            input.requestFocus()
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    fun confirmUnfollow(activity: Activity, store: AccountStore, account: Account, then: () -> Unit = {}) {
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.unfollow_confirm, account.label, account.network))
            .setPositiveButton(R.string.action_unfollow) { _, _ -> store.unfollow(account.key); then() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Everything needed to see why an account doesn't load — no cookies or passwords. */
    fun diagnostics(ctx: Context, accounts: List<Account>, store: AccountStore): String = buildString {
        append("A Social Viewer ").append(versionName(ctx)).append('\n')
        append("Logged in: ").append(Sites.ALL.map { it.name }.filter(::isLoggedIn).ifEmpty { listOf("none") }.joinToString()).append('\n')
        append("User agent: ").append(userAgent(ctx)).append("\n\n")
        for (a in accounts) {
            append(a.network).append(' ').append(a.label).append(" · id=").append(a.networkId ?: "-")
                .append(" · private=").append(a.isPrivate).append(" · stored posts=").append(store.posts(a.key).size).append('\n')
            append("last attempt: ").append(if (a.lastAttemptAt == 0L) "never" else ago(a.lastAttemptAt))
                .append(" · last success: ").append(if (a.lastSuccessAt == 0L) "never" else ago(a.lastSuccessAt))
                .append(" · error: ").append(a.lastError ?: "-").append('\n')
            append("status: ").append(a.lastStatus ?: "-").append('\n')
            append(a.diagnostics ?: "(no request yet)").append('\n')
            if (a.network == "Instagram") {
                val st = store.stories(a.key)
                append("stories: ").append(st.items.size).append(" (new ").append(st.newCount).append(") · status ")
                    .append(st.status ?: "never checked")
                    .append(if (st.checkedAt > 0) " · checked " + ago(st.checkedAt) else "").append('\n')
                st.diagnostics?.let { append(it).append('\n') }
            }
            append('\n')
        }
    }

    fun share(activity: Activity, subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, subject))
    }

    fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    private fun versionName(ctx: Context) = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    } catch (_: Exception) { "?" }
}
