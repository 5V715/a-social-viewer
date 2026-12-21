package dev.silas.socialviewer

import android.content.Context
import java.net.URI
import java.net.URLEncoder

/**
 * Optional third-party viewer for Instagram stories. The address either contains `{user}` (opened
 * directly) or is a page with a search box, which the app fills in (assets/viewerfill.js).
 * Empty = use Instagram's own stories page (needs a login).
 */
object StoryViewer {
    const val DEFAULT = "https://storiesig.info/"

    fun isValid(address: String): Boolean = address.startsWith("https://") && host(address) != null

    fun host(address: String): String? = try { URI(address.trim()).host?.lowercase() } catch (_: Exception) { null }

    fun needsSearch(address: String) = "{user}" !in address

    fun urlFor(address: String, handle: String): String {
        val user = handle.removePrefix("@")
        return if (needsSearch(address)) address else address.replace("{user}", URLEncoder.encode(user, "UTF-8"))
    }
}

/** The configured viewer address, stored on the device. */
class StoryViewerPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("story_viewer", Context.MODE_PRIVATE)

    /** Empty means "Instagram's own stories". */
    var address: String
        get() = prefs.getString(KEY, StoryViewer.DEFAULT)!!
        set(value) = prefs.edit().putString(KEY, value.trim()).apply()

    val host: String? get() = address.takeIf { StoryViewer.isValid(it) }?.let(StoryViewer::host)

    /** Check followed Instagram accounts for stories during refreshes (via the viewer site). */
    var checkDuringRefresh: Boolean
        get() = prefs.getBoolean(KEY_CHECK, true)
        set(value) = prefs.edit().putBoolean(KEY_CHECK, value).apply()

    /** True if story checks can run: switched on and a usable viewer address is set. */
    val storyChecksActive: Boolean get() = checkDuringRefresh && StoryViewer.isValid(address)

    private companion object {
        const val KEY = "address"
        const val KEY_CHECK = "check_during_refresh"
    }
}
