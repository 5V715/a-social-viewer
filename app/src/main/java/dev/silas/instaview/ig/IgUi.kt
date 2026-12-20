package dev.silas.instaview.ig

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
import android.webkit.WebSettings
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import dev.silas.instaview.MainActivity
import dev.silas.instaview.R
import dev.silas.instaview.StoryViewer
import dev.silas.instaview.StoryViewerPrefs
import dev.silas.instaview.cleanUserAgent

/** An ImageView as tall as it is wide (feed cards). */
class SquareImageView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ImageView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** UI helpers shared by the Instagram screens. */
object IgUi {

    fun userAgent(context: Context): String = cleanUserAgent(
        try { WebSettings.getDefaultUserAgent(context) } catch (_: Exception) { "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36" },
    )

    fun client(context: Context) = IgClient(userAgent(context))

    fun images(context: Context) = ImageLoader.get(context).also { it.userAgent = userAgent(context) }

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
    fun bindPost(view: View, post: IgPost, account: IgAccount?, showHeader: Boolean, images: ImageLoader) {
        val ctx = view.context
        view.findViewById<View>(R.id.post_header).visibility = if (showHeader) View.VISIBLE else View.GONE
        if (showHeader) {
            val avatar = view.findViewById<ImageView>(R.id.post_avatar)
            roundAvatar(avatar)
            images.load(account?.avatarUrl, avatar, px(ctx, 32), R.drawable.avatar_placeholder)
            view.findViewById<TextView>(R.id.post_user).text = "@" + post.username
        }
        view.findViewById<TextView>(R.id.post_new).visibility = if (post.isNew) View.VISIBLE else View.GONE
        images.load(post.thumbUrl, view.findViewById(R.id.post_image), ctx.resources.displayMetrics.widthPixels)
        view.findViewById<TextView>(R.id.post_kind).text = when {
            post.isVideo -> "▶"
            post.isCarousel -> "❐"
            else -> ""
        }
        view.findViewById<TextView>(R.id.post_time).text =
            post.takenAt?.let { ago(it) } ?: ctx.getString(R.string.ig_seen_ago, ago(post.firstSeen))
        view.findViewById<TextView>(R.id.post_caption).apply {
            text = post.caption.orEmpty()
            visibility = if (post.caption.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    /** One line about the account's last refresh, for the list and the account header. */
    fun status(ctx: Context, a: IgAccount, refreshingNow: Boolean, postsStored: Int): String = when {
        refreshingNow -> ctx.getString(R.string.ig_status_refreshing)
        a.lastAttemptAt == 0L -> ctx.getString(R.string.ig_status_never)
        a.lastError != null && postsStored > 0 ->
            ctx.getString(R.string.ig_status_error_kept, a.lastStatus ?: a.lastError.name, postsStored, ago(a.lastAttemptAt))
        a.lastError != null -> ctx.getString(R.string.ig_status_error, a.lastStatus ?: a.lastError.name, ago(a.lastAttemptAt))
        else -> ctx.getString(R.string.ig_status_ok, a.lastStatus ?: "", ago(a.lastAttemptAt))
    }

    fun openPost(activity: Activity, store: IgStore, post: IgPost) {
        store.markSeen(post.shortcode)
        openInApp(activity, post.url)
    }

    fun openInApp(activity: Activity, url: String) {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), activity, MainActivity::class.java))
    }

    /**
     * Native player when logged in (Instagram serves stories only to logged-in users); otherwise the
     * configured viewer site, else Instagram's own stories page.
     */
    fun openStories(activity: Activity, account: IgAccount, client: IgClient) {
        val viewer = StoryViewerPrefs(activity).address
        when {
            client.isLoggedIn && account.userId != null ->
                activity.startActivity(Intent(activity, StoryActivity::class.java)
                    .putExtra(StoryActivity.EXTRA_USERNAME, account.username)
                    .putExtra(StoryActivity.EXTRA_USER_ID, account.userId))
            StoryViewer.isValid(viewer) ->
                activity.startActivity(Intent(MainActivity.ACTION_VIEW_STORIES).setClass(activity, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_HANDLE, account.username))
            else -> openInApp(activity, "https://www.instagram.com/stories/${account.username}/")
        }
    }

    fun login(activity: Activity) = openInApp(activity, "https://www.instagram.com/accounts/login/")

    /** Ends the Instagram session inside InstaView (only Instagram's cookies). */
    fun logout() {
        val cm = android.webkit.CookieManager.getInstance()
        for (name in listOf("sessionid", "ds_user_id", "csrftoken", "rur", "shbid", "shbts")) {
            cm.setCookie("https://www.instagram.com", "$name=; Max-Age=0; Domain=.instagram.com; Path=/")
        }
        cm.flush()
    }

    fun showAddDialog(activity: Activity, store: IgStore, onAdded: (String) -> Unit) {
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.ig_add_hint)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val box = FrameLayout(activity).apply {
            setPadding(px(activity, 20), px(activity, 8), px(activity, 20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.ig_add_title)
            .setView(box)
            .setPositiveButton(R.string.action_follow, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        fun submit() {
            val text = input.text.toString()
            val name = IgStore.normalize(text)
            when {
                name == null -> input.error = activity.getString(R.string.add_invalid, "Instagram")
                store.isFollowed(name) -> input.error = activity.getString(R.string.add_exists, "@$name")
                else -> {
                    store.follow(name)
                    dialog.dismiss()
                    onAdded(name)
                }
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

    fun confirmUnfollow(activity: Activity, store: IgStore, username: String, then: () -> Unit = {}) {
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.unfollow_confirm, "@$username", "Instagram"))
            .setPositiveButton(R.string.action_unfollow) { _, _ -> store.unfollow(username); then() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Everything needed to see why an account doesn't load — no cookies or passwords. */
    fun diagnostics(ctx: Context, accounts: List<IgAccount>, store: IgStore, client: IgClient): String = buildString {
        append("InstaView ").append(versionName(ctx)).append(" · logged in to Instagram: ").append(client.isLoggedIn).append('\n')
        append("User agent: ").append(userAgent(ctx)).append("\n\n")
        for (a in accounts) {
            append("@").append(a.username).append(" · userId=").append(a.userId ?: "-")
                .append(" · private=").append(a.isPrivate).append(" · stored posts=").append(store.posts(a.username).size).append('\n')
            append("last attempt: ").append(if (a.lastAttemptAt == 0L) "never" else ago(a.lastAttemptAt))
                .append(" · last success: ").append(if (a.lastSuccessAt == 0L) "never" else ago(a.lastSuccessAt))
                .append(" · error: ").append(a.lastError ?: "-").append('\n')
            append("status: ").append(a.lastStatus ?: "-").append('\n')
            append(a.diagnostics ?: "(no request yet)").append("\n\n")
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
