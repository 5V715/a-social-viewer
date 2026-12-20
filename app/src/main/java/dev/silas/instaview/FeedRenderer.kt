package dev.silas.instaview

/**
 * Builds the feed page (HTML) from stored posts. Pure: all text comes in via [Labels] and
 * [formatTime], so escaping and layout can be unit-tested on the JVM.
 *
 * Internal actions are links with the `iv:` scheme, handled by the activity:
 * `iv:all`, `iv:profile`, `iv:stories`, `iv:seen`, `iv:add`, `iv:check`.
 */
object FeedRenderer {

    data class Labels(
        val emptyNoFollows: String,
        val emptyNoPosts: String,
        val emptyAccount: String,
        val newBadge: String,
        val openProfile: String,
        val stories: String,
        val allAccounts: String,
        val markSeen: String,
        val addAccount: String,
        val checkNow: String,
    )

    fun page(body: String, dark: Boolean): String {
        val (bg, fg, card, line) = if (dark) listOf("#000", "#eee", "#121212", "#ffffff22")
        else listOf("#fff", "#111", "#fafafa", "#00000018")
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<style>
body{margin:0;font-family:sans-serif;background:$bg;color:$fg}
#feed{max-width:640px;margin:0 auto;padding:8px 0 32px}
.bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:8px 12px}
.bar b{font-size:17px;margin-right:auto}
.btn{padding:6px 12px;border:1px solid $line;border-radius:16px;color:inherit;text-decoration:none;font-size:14px}
.card{display:block;margin:10px 8px;background:$card;border:1px solid $line;border-radius:12px;overflow:hidden;color:inherit;text-decoration:none}
.card img{display:block;width:100%;aspect-ratio:4/5;object-fit:cover;background:$line}
.meta{display:flex;gap:6px;align-items:center;padding:8px 12px 0;font-size:13px;opacity:.75}
.meta .who{font-weight:bold;opacity:1}
.new{background:#E1306C;color:#fff;border-radius:8px;padding:1px 6px;font-size:11px;font-weight:bold}
.txt{padding:4px 12px 12px;font-size:15px;line-height:1.35;display:-webkit-box;-webkit-line-clamp:4;-webkit-box-orient:vertical;overflow:hidden}
.empty{padding:48px 24px;text-align:center;opacity:.75;line-height:1.5}
</style></head><body><div id="feed">$body</div></body></html>"""
    }

    /**
     * [filter]: show only this account (with profile/stories links), or null for everyone.
     * [hasFollows]: whether any account is followed at all (for the empty state).
     */
    fun body(
        items: List<FeedItem>,
        filter: Follow?,
        hasFollows: Boolean,
        labels: Labels,
        formatTime: (Long) -> String,
    ): String = buildString {
        val shown = if (filter == null) items else items.filter { it.follow == filter }
        if (filter != null) {
            append("<div class=\"bar\"><b>").append(esc(filter.label)).append(" · ").append(esc(filter.site)).append("</b>")
            append(btn("iv:profile", labels.openProfile))
            if (filter.storyUrl != null) append(btn("iv:stories", labels.stories))
            append(btn("iv:all", labels.allAccounts)).append("</div>")
        } else if (shown.any { it.isNew }) {
            append("<div class=\"bar\"><b></b>").append(btn("iv:seen", labels.markSeen)).append("</div>")
        }

        if (shown.isEmpty()) {
            val (msg, action) = when {
                !hasFollows -> labels.emptyNoFollows to btn("iv:add", labels.addAccount)
                filter != null -> labels.emptyAccount to btn("iv:check", labels.checkNow)
                else -> labels.emptyNoPosts to btn("iv:check", labels.checkNow)
            }
            append("<div class=\"empty\">").append(esc(msg)).append("<br><br>").append(action).append("</div>")
            return@buildString
        }

        for (item in shown) {
            val p = item.stored.post
            append("<a class=\"card\" href=\"").append(escAttr(p.url)).append("\">")
            if (p.thumb != null) {
                append("<img loading=\"lazy\" referrerpolicy=\"no-referrer\" alt=\"\" src=\"")
                    .append(escAttr(p.thumb)).append("\" onerror=\"this.remove()\">")
            }
            append("<div class=\"meta\">")
            if (filter == null) append("<span class=\"who\">").append(esc(item.follow.label)).append("</span><span>·</span>")
            append("<span>").append(esc(item.follow.site)).append(" · ").append(esc(formatTime(item.stored.sortTime))).append("</span>")
            if (item.isNew) append("<span class=\"new\">").append(esc(labels.newBadge)).append("</span>")
            append("</div>")
            val text = p.text ?: if (p.thumb == null) p.url else null
            if (text != null) append("<div class=\"txt\">").append(esc(text)).append("</div>") else append("<div style=\"height:10px\"></div>")
            append("</a>")
        }
    }

    private fun btn(href: String, label: String) = "<a class=\"btn\" href=\"$href\">${esc(label)}</a>"

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    /** Attribute values: escaped, and only http(s) URLs (no javascript: or data: smuggled in via a page). */
    private fun escAttr(url: String) = if (url.startsWith("https://") || url.startsWith("http://")) esc(url) else "#"
}
