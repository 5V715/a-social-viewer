package dev.silas.socialviewer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.widget.TextView
import dev.silas.socialviewer.follow.AccountStore
import dev.silas.socialviewer.follow.FollowActivity

/**
 * Navigation between the two main screens (Browse and Following) and the viewer.
 *
 * - Browse ([MainActivity]) and Following ([FollowActivity]) are single top-level screens; the bottom
 *   bar brings the other one to the front, so neither loses its page or scroll position.
 * - Posts opened from the feed or an account, and links from other apps, open in [ViewerActivity]
 *   on top; Back returns to where they came from.
 * - The app icon opens the tab used last.
 */
object Navigation {
    enum class Tab { BROWSE, FOLLOWING }

    private const val PREFS = "navigation"
    private const val LAST_TAB = "last_tab"

    fun lastTab(context: Context): Tab =
        runCatching { Tab.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LAST_TAB, null)!!) }
            .getOrDefault(Tab.BROWSE)

    /** Sets up the bottom bar of a top-level screen; call again in onResume to refresh the NEW count. */
    fun bindBottomBar(activity: Activity, current: Tab) {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LAST_TAB, current.name).apply()
        val browse = activity.findViewById<TextView>(R.id.nav_browse) ?: return
        val following = activity.findViewById<TextView>(R.id.nav_following) ?: return
        val accent = activity.obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).run {
            getColor(0, 0xFFE1306C.toInt()).also { recycle() }
        }
        val normal = activity.obtainStyledAttributes(intArrayOf(android.R.attr.textColorSecondary)).run {
            getColor(0, 0xFF808080.toInt()).also { recycle() }
        }
        val store = AccountStore.get(activity)
        val newPosts = store.newCount() + store.newStoryCount()
        following.text = if (newPosts > 0) activity.getString(R.string.nav_following_new, newPosts) else activity.getString(R.string.nav_following)
        for ((view, tab) in listOf(browse to Tab.BROWSE, following to Tab.FOLLOWING)) {
            val selected = tab == current
            view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            view.setTextColor(if (selected) accent else normal)
            view.isSelected = selected
            view.setOnClickListener { if (!selected) open(activity, tab) }
        }
    }

    /** Brings a top-level screen to the front (creating it if needed), without animation. */
    fun open(activity: Activity, tab: Tab) {
        val target = when (tab) {
            Tab.BROWSE -> MainActivity::class.java
            Tab.FOLLOWING -> FollowActivity::class.java
        }
        activity.startActivity(Intent(activity, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
    }

    /** Opens a page in the viewer on top of the current screen. */
    fun view(activity: Activity, url: String) {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), activity, ViewerActivity::class.java))
    }

    fun hideBottomBar(activity: Activity) {
        activity.findViewById<View>(R.id.bottom_nav)?.visibility = View.GONE
    }
}
