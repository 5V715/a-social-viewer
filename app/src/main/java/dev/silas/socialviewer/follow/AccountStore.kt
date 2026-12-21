package dev.silas.socialviewer.follow

import android.content.Context
import dev.silas.socialviewer.Follow
import dev.silas.socialviewer.FollowCodec
import dev.silas.socialviewer.Sites
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Followed accounts on all networks and their posts, in one JSON file on the device.
 *
 * - The account list only changes through follow / unfollow / import; refreshes never remove accounts.
 * - Writes go to a temp file renamed over the old one, so a crash can't leave a broken file.
 * - Thread-safe; listeners run on the thread that made the change.
 */
class AccountStore(private val file: File) {

    private val accounts = linkedMapOf<String, Account>()
    private val posts = mutableMapOf<String, MutableMap<String, Post>>() // account key → post id → post
    private val stories = mutableMapOf<String, StoryState>()            // account key → last story check
    private val listeners = mutableListOf<() -> Unit>()

    init {
        load()
    }

    // --- reading ---------------------------------------------------------------------------------------

    @Synchronized fun accounts(network: String? = null): List<Account> =
        accounts.values.filter { network == null || it.network == network }.sortedWith(compareBy({ it.network }, { it.handle }))

    @Synchronized fun account(key: String): Account? = accounts[key]

    @Synchronized fun isFollowed(network: String, handle: String) = Account.keyOf(network, handle) in accounts

    @Synchronized fun posts(key: String): List<Post> = posts[key].orEmpty().values.sortedByDescending { it.sortTime }

    /** Everyone's posts (or one network's), newest first. */
    @Synchronized fun feed(network: String? = null, limit: Int = 500): List<Post> =
        posts.filterKeys { it in accounts }.values.flatMap { it.values }
            .filter { network == null || it.network == network }
            .sortedByDescending { it.sortTime }.take(limit)

    /** NEW posts of one account. */
    @Synchronized fun newCountFor(key: String) = posts[key].orEmpty().values.count { it.isNew }

    /** NEW posts of all accounts, or of one network's. */
    @Synchronized fun newCount(network: String? = null) = feed(network).count { it.isNew }

    @Synchronized fun stories(key: String): StoryState = stories[key] ?: StoryState()

    /** Accounts with current stories, those with unseen ones first, then by newest check. */
    @Synchronized fun accountsWithStories(): List<Account> =
        accounts.values.filter { stories[it.key]?.items?.isNotEmpty() == true }
            .sortedWith(compareByDescending<Account> { stories[it.key]!!.hasNew }.thenByDescending { stories[it.key]!!.checkedAt })

    @Synchronized fun newStoryCount(): Int = accounts.keys.count { stories[it]?.hasNew == true }

    /** Stores a story check. A failed check keeps the previous items (they may still be current). */
    fun applyStories(key: String, check: StoryCheck, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            if (key !in accounts) return
            val old = stories[key] ?: StoryState()
            val items = when (check.status) {
                StoryCheck.Status.OK -> check.items
                StoryCheck.Status.NONE, StoryCheck.Status.PRIVATE, StoryCheck.Status.NOT_FOUND -> emptyList()
                else -> old.items
            }
            // Seen keys only need to remember what is still around.
            val current = items.map { it.key }.toSet()
            stories[key] = StoryState(items, now, check.status, old.seenKeys intersect current, check.diagnostics)
            save()
        }
        notifyChanged()
    }

    fun markStoriesSeen(key: String) {
        synchronized(this) {
            val s = stories[key] ?: return
            if (!s.hasNew) return
            stories[key] = s.copy(seenKeys = s.items.map { it.key }.toSet())
            save()
        }
        notifyChanged()
    }

    /** Networks that have at least one followed account, in Sites order. */
    @Synchronized fun networks(): List<String> =
        Sites.ALL.map { it.name }.filter { n -> accounts.values.any { it.network == n } }

    // --- follow list -------------------------------------------------------------------------------

    /** Returns the new account's key, or null if the input is invalid or already followed. */
    fun follow(network: String, input: String, now: Long = System.currentTimeMillis()): String? {
        val handle = normalize(network, input) ?: return null
        val key = Account.keyOf(network, handle)
        synchronized(this) {
            if (key in accounts) return null
            accounts[key] = Account(network, handle, addedAt = now)
            save()
        }
        notifyChanged()
        return key
    }

    fun unfollow(key: String) {
        synchronized(this) {
            if (accounts.remove(key) == null) return
            posts.remove(key)
            stories.remove(key)
            save()
        }
        notifyChanged()
    }

    /** A Social Viewer exports (`[{"site":"…","handle":"…"}]`, any version) or profile links, one per line. */
    fun import(text: String, now: Long = System.currentTimeMillis()): Int {
        val fromJson = FollowCodec.decode(text)
        val follows = fromJson.ifEmpty {
            text.split(Regex("\\s+")).filter { it.startsWith("http") }.mapNotNull { Sites.profileOf(it) }
        }
        var added = 0
        synchronized(this) {
            for (f in follows) {
                val handle = normalize(f.site, f.handle) ?: continue
                val key = Account.keyOf(f.site, handle)
                if (key !in accounts) {
                    accounts[key] = Account(f.site, handle, addedAt = now)
                    added++
                }
            }
            if (added > 0) save()
        }
        if (added > 0) notifyChanged()
        return added
    }

    /** Readable by every A Social Viewer version. */
    @Synchronized fun export(): String = FollowCodec.encode(accounts().map { Follow(it.network, it.handle) })

    // --- refresh results ---------------------------------------------------------------------------

    /** Stores a successful read; new posts are NEW unless this is the account's first successful read. */
    fun applyResult(key: String, result: FetchResult.Ok, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val acc = accounts[key] ?: return // unfollowed meanwhile
            val p = result.profile
            val firstRead = acc.lastSuccessAt == 0L
            val mine = posts.getOrPut(key) { linkedMapOf() }
            for (d in p.posts) {
                val old = mine[d.id]
                mine[d.id] = Post(
                    network = acc.network, handle = acc.handle, id = d.id, url = d.url,
                    takenAt = d.takenAt ?: old?.takenAt,
                    thumbUrl = d.thumbUrl ?: old?.thumbUrl, // CDN links are signed and change: prefer fresh
                    text = d.text ?: old?.text,
                    isVideo = d.isVideo || old?.isVideo == true,
                    isCarousel = d.isCarousel || old?.isCarousel == true,
                    firstSeen = old?.firstSeen ?: now,
                    isNew = old?.isNew ?: !firstRead,
                )
            }
            mine.values.sortedByDescending { it.sortTime }.drop(MAX_POSTS).forEach { mine.remove(it.id) }

            val gotPosts = p.posts.isNotEmpty()
            accounts[key] = acc.copy(
                displayName = p.displayName ?: acc.displayName,
                avatarUrl = p.avatarUrl ?: acc.avatarUrl,
                bio = p.bio ?: acc.bio,
                followers = p.followers ?: acc.followers,
                postCount = p.postCount ?: acc.postCount,
                isPrivate = p.isPrivate,
                networkId = p.networkId ?: acc.networkId,
                lastAttemptAt = now,
                lastSuccessAt = if (gotPosts || p.isPrivate) now else acc.lastSuccessAt,
                lastStatus = when {
                    p.isPrivate && !gotPosts -> "Private account"
                    !gotPosts -> "Profile read, but no posts visible (${result.via})"
                    else -> "${p.posts.size} posts via ${result.via}"
                },
                lastError = if (!gotPosts && !p.isPrivate) FetchError.UNREADABLE else null,
                diagnostics = result.diagnostics,
            )
            save()
        }
        notifyChanged()
    }

    /** Stores a failed read; posts and details from earlier reads stay. */
    fun applyFailure(key: String, result: FetchResult.Fail, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val acc = accounts[key] ?: return
            accounts[key] = acc.copy(lastAttemptAt = now, lastStatus = result.message, lastError = result.error,
                diagnostics = result.diagnostics)
            save()
        }
        notifyChanged()
    }

    fun markSeen(accountKey: String, postId: String) =
        updatePosts { p -> if (p.accountKey == accountKey && p.id == postId && p.isNew) p.copy(isNew = false) else p }

    fun markAccountSeen(key: String) = updatePosts { p -> if (p.accountKey == key && p.isNew) p.copy(isNew = false) else p }

    fun markAllSeen(network: String? = null) =
        updatePosts { p -> if (p.isNew && (network == null || p.network == network)) p.copy(isNew = false) else p }

    private fun updatePosts(f: (Post) -> Post) {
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
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(::readAccount)?.let { accounts[it.key] = it }
        }
        root.optJSONObject("stories")?.let { all ->
            for (key in all.keys()) {
                if (key !in accounts) continue
                all.optJSONObject(key)?.let { stories[key] = readStories(it) }
            }
        }
        root.optJSONObject("posts")?.let { all ->
            for (key in all.keys()) {
                val acc = accounts[key] ?: continue
                val arr = all.optJSONArray(key) ?: continue
                val mine = linkedMapOf<String, Post>()
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { readPost(it, acc) }?.let { mine[it.id] = it }
                posts[key] = mine
            }
        }
    }

    private fun save() {
        val root = JSONObject()
        root.put("version", 3)
        root.put("accounts", JSONArray().apply { accounts.values.forEach { put(writeAccount(it)) } })
        root.put("stories", JSONObject().apply {
            for ((key, st) in stories) if (key in accounts) put(key, writeStories(st))
        })
        root.put("posts", JSONObject().apply {
            for ((key, mine) in posts) if (key in accounts) put(key, JSONArray().apply { mine.values.forEach { put(writePost(it)) } })
        })
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun writeAccount(a: Account) = JSONObject().apply {
        put("network", a.network); put("handle", a.handle); put("addedAt", a.addedAt)
        putOpt("displayName", a.displayName); putOpt("avatarUrl", a.avatarUrl); putOpt("bio", a.bio)
        putOpt("followers", a.followers); putOpt("postCount", a.postCount); put("isPrivate", a.isPrivate)
        putOpt("networkId", a.networkId); put("lastAttemptAt", a.lastAttemptAt); put("lastSuccessAt", a.lastSuccessAt)
        putOpt("lastStatus", a.lastStatus); putOpt("lastError", a.lastError?.name); putOpt("diagnostics", a.diagnostics)
    }

    private fun readAccount(o: JSONObject): Account? {
        val network = o.str("network") ?: return null
        val handle = o.str("handle") ?: return null
        if (Sites.byName(network) == null) return null
        return Account(
            network = network, handle = handle, addedAt = o.optLong("addedAt"),
            displayName = o.str("displayName"), avatarUrl = o.str("avatarUrl"), bio = o.str("bio"),
            followers = o.long("followers"), postCount = o.long("postCount"), isPrivate = o.optBoolean("isPrivate"),
            networkId = o.str("networkId"), lastAttemptAt = o.optLong("lastAttemptAt"), lastSuccessAt = o.optLong("lastSuccessAt"),
            lastStatus = o.str("lastStatus"),
            lastError = o.str("lastError")?.let { runCatching { FetchError.valueOf(it) }.getOrNull() },
            diagnostics = o.str("diagnostics"),
        )
    }

    private fun writePost(p: Post) = JSONObject().apply {
        put("id", p.id); put("url", p.url); putOpt("takenAt", p.takenAt); putOpt("thumb", p.thumbUrl); putOpt("text", p.text)
        put("video", p.isVideo); put("carousel", p.isCarousel); put("firstSeen", p.firstSeen); put("new", p.isNew)
    }

    private fun readPost(o: JSONObject, acc: Account): Post? {
        val id = o.str("id") ?: return null
        val url = o.str("url") ?: return null
        return Post(acc.network, acc.handle, id, url, o.long("takenAt"), o.str("thumb"), o.str("text"),
            o.optBoolean("video"), o.optBoolean("carousel"), o.optLong("firstSeen"), o.optBoolean("new"))
    }

    private fun writeStories(st: StoryState) = JSONObject().apply {
        put("items", JSONArray().apply {
            st.items.forEach { put(JSONObject().put("video", it.isVideo).put("url", it.url).putOpt("thumb", it.thumb)) }
        })
        put("checkedAt", st.checkedAt); putOpt("status", st.status?.name)
        put("seen", JSONArray(st.seenKeys.toList())); putOpt("diagnostics", st.diagnostics)
    }

    private fun readStories(o: JSONObject): StoryState {
        val items = o.optJSONArray("items")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { i ->
                i.str("url")?.let { StoryMedia(i.optBoolean("video"), it, i.str("thumb")) }
            }
        }.orEmpty()
        val seen = o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        return StoryState(items, o.optLong("checkedAt"), o.str("status")?.let { runCatching { StoryCheck.Status.valueOf(it) }.getOrNull() },
            seen, o.str("diagnostics"))
    }

    private fun JSONObject.str(k: String) = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null
    private fun JSONObject.long(k: String) = if (has(k) && !isNull(k)) optLong(k) else null

    companion object {
        const val MAX_POSTS = 48

        /** Typed username / handle / profile link → the network's handle form, lower-case; null if invalid. */
        fun normalize(network: String, input: String): String? {
            val site = Sites.byName(network) ?: return null
            val f = Sites.followFromInput(site, input.trim()) ?: return null
            return f.takeIf { it.site == network }?.handle?.lowercase()
        }

        /**
         * Takes over the accounts from the earlier Instagram-only store (instagram.json) and from the
         * first follow list (shared preferences). Posts are re-read on the next refresh.
         */
        fun migrate(store: AccountStore, igFile: File, oldList: String?) {
            if (igFile.exists()) {
                val root = try { JSONObject(igFile.readText()) } catch (_: Exception) { null }
                root?.optJSONArray("accounts")?.let { arr ->
                    val names = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("username")?.takeIf { n -> n.isNotEmpty() } }
                    store.import(FollowCodec.encode(names.map { Follow("Instagram", it) }))
                }
            }
            if (oldList != null) store.import(oldList)
        }

        @Volatile private var instance: AccountStore? = null

        fun get(context: Context): AccountStore = instance ?: synchronized(this) {
            instance ?: run {
                val file = File(context.filesDir, "follows.json")
                val fresh = !file.exists()
                AccountStore(file).also { store ->
                    if (fresh) {
                        migrate(store, File(context.filesDir, "instagram.json"),
                            context.getSharedPreferences("follows", Context.MODE_PRIVATE).getString("list", null))
                    }
                    instance = store
                }
            }
        }
    }
}
