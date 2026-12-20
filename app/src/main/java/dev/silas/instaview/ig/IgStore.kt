package dev.silas.instaview.ig

import android.content.Context
import dev.silas.instaview.FollowCodec
import dev.silas.instaview.Sites
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Followed Instagram accounts and their posts, in one JSON file on the device.
 *
 * - The account list is only changed by follow / unfollow / import; refreshes never remove accounts.
 * - Writes go to a temp file that is renamed over the old one, so a crash can't leave a broken file.
 * - Thread-safe; listeners are called on the thread that made the change.
 */
class IgStore(private val file: File) {

    private val accounts = linkedMapOf<String, IgAccount>()
    private val posts = mutableMapOf<String, MutableMap<String, IgPost>>()
    private val listeners = mutableListOf<() -> Unit>()

    init {
        load()
    }

    // --- reading ---------------------------------------------------------------------------------------

    @Synchronized fun accounts(): List<IgAccount> = accounts.values.sortedBy { it.username }

    @Synchronized fun account(username: String): IgAccount? = accounts[username.lowercase()]

    @Synchronized fun isFollowed(username: String) = username.lowercase() in accounts

    @Synchronized fun posts(username: String): List<IgPost> =
        posts[username.lowercase()].orEmpty().values.sortedByDescending { it.sortTime }

    /** Everyone's posts, newest first. */
    @Synchronized fun feed(limit: Int = 400): List<IgPost> =
        posts.filterKeys { it in accounts }.values.flatMap { it.values }.sortedByDescending { it.sortTime }.take(limit)

    @Synchronized fun newCount(username: String) = posts[username.lowercase()].orEmpty().values.count { it.isNew }

    @Synchronized fun newCount() = feed().count { it.isNew }

    // --- follow list -------------------------------------------------------------------------------

    /** Returns the normalised username if newly followed, null if invalid or already followed. */
    fun follow(input: String, now: Long = System.currentTimeMillis()): String? {
        val name = normalize(input) ?: return null
        synchronized(this) {
            if (name in accounts) return null
            accounts[name] = IgAccount(name, addedAt = now)
            save()
        }
        notifyChanged()
        return name
    }

    fun unfollow(username: String) {
        synchronized(this) {
            val name = username.lowercase()
            if (accounts.remove(name) == null) return
            posts.remove(name)
            save()
        }
        notifyChanged()
    }

    /** Old InstaView export (`[{"site":"Instagram","handle":"x"}]`), usernames, or profile links. */
    fun import(text: String, now: Long = System.currentTimeMillis()): Int {
        val fromJson = FollowCodec.decode(text).filter { it.site == "Instagram" }.map { it.handle }
        val candidates = fromJson.ifEmpty { text.split(Regex("[\\s,;]+")).filter { it.isNotBlank() } }
        var added = 0
        synchronized(this) {
            for (c in candidates) {
                val name = normalize(c) ?: continue
                if (name !in accounts) {
                    accounts[name] = IgAccount(name, addedAt = now)
                    added++
                }
            }
            if (added > 0) save()
        }
        if (added > 0) notifyChanged()
        return added
    }

    /** Same format as before, so old and new versions can read each other's exports. */
    @Synchronized fun export(): String =
        FollowCodec.encode(accounts.keys.sorted().map { dev.silas.instaview.Follow("Instagram", it) })

    // --- refresh results ---------------------------------------------------------------------------

    /** Stores a successful read; new posts are flagged NEW unless this is the account's first read. */
    fun applyProfile(username: String, profile: IgProfile, source: String, diagnostics: String, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val name = username.lowercase()
            val acc = accounts[name] ?: return // unfollowed meanwhile
            val firstRead = acc.lastSuccessAt == 0L
            val mine = posts.getOrPut(name) { linkedMapOf() }
            for (p in profile.posts) {
                val old = mine[p.shortcode]
                mine[p.shortcode] = IgPost(
                    shortcode = p.shortcode,
                    username = name,
                    takenAt = p.takenAt ?: old?.takenAt,
                    thumbUrl = p.thumbUrl ?: old?.thumbUrl, // CDN links are signed and change; take the fresh one
                    caption = p.caption ?: old?.caption,
                    isVideo = p.isVideo || old?.isVideo == true,
                    isCarousel = p.isCarousel || old?.isCarousel == true,
                    firstSeen = old?.firstSeen ?: now,
                    isNew = old?.isNew ?: !firstRead,
                )
            }
            // Keep the most recent ones.
            mine.values.sortedByDescending { it.sortTime }.drop(MAX_POSTS).forEach { mine.remove(it.shortcode) }

            val status = when {
                profile.isPrivate && profile.posts.isEmpty() -> "Private account"
                profile.posts.isEmpty() -> "Profile read, but Instagram showed no posts ($source)"
                else -> "${profile.posts.size} posts via $source"
            }
            accounts[name] = acc.copy(
                userId = profile.userId ?: acc.userId,
                fullName = profile.fullName ?: acc.fullName,
                avatarUrl = profile.avatarUrl ?: acc.avatarUrl,
                bio = profile.bio ?: acc.bio,
                followers = profile.followers ?: acc.followers,
                postCount = profile.postCount ?: acc.postCount,
                isPrivate = profile.isPrivate,
                lastAttemptAt = now,
                lastSuccessAt = if (profile.posts.isNotEmpty() || profile.isPrivate) now else acc.lastSuccessAt,
                lastStatus = status,
                lastError = if (profile.posts.isEmpty() && !profile.isPrivate) IgError.UNREADABLE else null,
                diagnostics = diagnostics,
            )
            save()
        }
        notifyChanged()
    }

    /** Stores a failed read; posts from earlier reads stay. */
    fun applyFailure(username: String, error: IgError, status: String, diagnostics: String, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val name = username.lowercase()
            val acc = accounts[name] ?: return
            accounts[name] = acc.copy(lastAttemptAt = now, lastStatus = status, lastError = error, diagnostics = diagnostics)
            save()
        }
        notifyChanged()
    }

    fun markSeen(shortcode: String) = updatePosts { p -> if (p.shortcode == shortcode && p.isNew) p.copy(isNew = false) else p }

    fun markAccountSeen(username: String) =
        updatePosts { p -> if (p.username == username.lowercase() && p.isNew) p.copy(isNew = false) else p }

    fun markAllSeen() = updatePosts { p -> if (p.isNew) p.copy(isNew = false) else p }

    private fun updatePosts(f: (IgPost) -> IgPost) {
        var changed = false
        synchronized(this) {
            for (mine in posts.values) {
                for ((k, p) in mine.entries.toList()) {
                    val n = f(p)
                    if (n != p) { mine[k] = n; changed = true }
                }
            }
            if (changed) save()
        }
        if (changed) notifyChanged()
    }

    // --- listeners ---------------------------------------------------------------------------------

    @Synchronized fun addListener(l: () -> Unit) { listeners += l }

    @Synchronized fun removeListener(l: () -> Unit) { listeners -= l }

    private fun notifyChanged() {
        val ls = synchronized(this) { listeners.toList() }
        ls.forEach { it() }
    }

    // --- persistence -------------------------------------------------------------------------------

    private fun load() {
        if (!file.exists()) return
        val root = try { JSONObject(file.readText()) } catch (_: Exception) { return }
        root.optJSONArray("accounts")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(::readAccount)?.let { accounts[it.username] = it }
        }
        root.optJSONObject("posts")?.let { all ->
            for (name in all.keys()) {
                val arr = all.optJSONArray(name) ?: continue
                val mine = linkedMapOf<String, IgPost>()
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { readPost(it, name) }?.let { mine[it.shortcode] = it }
                posts[name] = mine
            }
        }
    }

    private fun save() {
        val root = JSONObject()
        root.put("version", 2)
        root.put("accounts", JSONArray().apply { accounts.values.forEach { put(writeAccount(it)) } })
        root.put("posts", JSONObject().apply {
            for ((name, mine) in posts) if (name in accounts) put(name, JSONArray().apply { mine.values.forEach { put(writePost(it)) } })
        })
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun writeAccount(a: IgAccount) = JSONObject().apply {
        put("username", a.username); put("addedAt", a.addedAt)
        putOpt("userId", a.userId); putOpt("fullName", a.fullName); putOpt("avatarUrl", a.avatarUrl); putOpt("bio", a.bio)
        putOpt("followers", a.followers); putOpt("postCount", a.postCount); put("isPrivate", a.isPrivate)
        put("lastAttemptAt", a.lastAttemptAt); put("lastSuccessAt", a.lastSuccessAt)
        putOpt("lastStatus", a.lastStatus); putOpt("lastError", a.lastError?.name); putOpt("diagnostics", a.diagnostics)
    }

    private fun readAccount(o: JSONObject): IgAccount? {
        val name = o.optString("username").takeIf { it.isNotEmpty() } ?: return null
        return IgAccount(
            username = name, addedAt = o.optLong("addedAt"),
            userId = o.str("userId"), fullName = o.str("fullName"), avatarUrl = o.str("avatarUrl"), bio = o.str("bio"),
            followers = o.long("followers"), postCount = o.long("postCount"), isPrivate = o.optBoolean("isPrivate"),
            lastAttemptAt = o.optLong("lastAttemptAt"), lastSuccessAt = o.optLong("lastSuccessAt"),
            lastStatus = o.str("lastStatus"), lastError = o.str("lastError")?.let { runCatching { IgError.valueOf(it) }.getOrNull() },
            diagnostics = o.str("diagnostics"),
        )
    }

    private fun writePost(p: IgPost) = JSONObject().apply {
        put("code", p.shortcode); putOpt("takenAt", p.takenAt); putOpt("thumb", p.thumbUrl); putOpt("caption", p.caption)
        put("video", p.isVideo); put("carousel", p.isCarousel); put("firstSeen", p.firstSeen); put("new", p.isNew)
    }

    private fun readPost(o: JSONObject, name: String): IgPost? {
        val code = o.optString("code").takeIf { it.isNotEmpty() } ?: return null
        return IgPost(code, name, o.long("takenAt"), o.str("thumb"), o.str("caption"), o.optBoolean("video"),
            o.optBoolean("carousel"), o.optLong("firstSeen"), o.optBoolean("new"))
    }

    private fun JSONObject.str(k: String) = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null
    private fun JSONObject.long(k: String) = if (has(k) && !isNull(k)) optLong(k) else null

    companion object {
        const val MAX_POSTS = 48
        private val INSTAGRAM = Sites.byName("Instagram")!!

        /** "@Pascal.Weick", "pascal.weick" or a profile link → "pascal.weick"; null if not a username. */
        fun normalize(input: String): String? =
            Sites.followFromInput(INSTAGRAM, input.trim())?.takeIf { it.site == "Instagram" }?.handle?.lowercase()

        @Volatile private var instance: IgStore? = null

        /** App-wide store; on first start it takes over Instagram follows from the old list. */
        fun get(context: Context): IgStore = instance ?: synchronized(this) {
            instance ?: run {
                val file = File(context.filesDir, "instagram.json")
                val fresh = !file.exists()
                IgStore(file).also { store ->
                    if (fresh) {
                        val old = context.getSharedPreferences("follows", Context.MODE_PRIVATE).getString("list", null)
                        if (old != null) store.import(old)
                    }
                    instance = store
                }
            }
        }
    }
}
