package dev.silas.socialviewer

/**
 * The browser for a single page on top of another screen: posts opened from the feed or an account,
 * links from other apps, stories via the viewer site. Same browser as [MainActivity] (filters,
 * privacy, embed view), but with a back arrow instead of the bottom bar; Back returns to where it came from.
 */
class ViewerActivity : MainActivity() {
    override val isViewer = true
}
