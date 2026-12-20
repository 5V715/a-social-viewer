package dev.silas.instaview.ig

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Refreshes followed accounts one at a time, a few seconds apart, only while its screen is open
 * (the owner calls [cancel] in onPause). Per account: profile JSON first, the hidden-WebView page
 * as fallback. A rate limit stops the run instead of hammering Instagram.
 */
class IgRefresher(
    private val store: IgStore,
    private val client: IgClient,
    private val fallback: IgWebFallback?,
    private val listener: Listener,
) {
    interface Listener {
        fun onRefreshProgress(done: Int, total: Int, current: String?)
        fun onRefreshFinished(stoppedReason: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val queue = ArrayDeque<String>()
    private var total = 0
    private var generation = 0

    /** Username being refreshed right now. */
    var current: String? = null
        private set

    val isRunning get() = current != null || queue.isNotEmpty()

    /** Refreshes [usernames], or all accounts older than [maxAgeMs] (all of them if [force]). */
    fun start(force: Boolean, usernames: List<String>? = null, maxAgeMs: Long = STALE_AFTER_MS) {
        if (isRunning) return
        val now = System.currentTimeMillis()
        val targets = usernames ?: store.accounts().filter { force || now - it.lastAttemptAt > maxAgeMs }.map { it.username }
        queue.clear()
        queue.addAll(targets)
        total = queue.size
        if (total == 0) {
            listener.onRefreshFinished(null)
            return
        }
        generation++
        next(generation)
    }

    fun cancel() {
        generation++
        queue.clear()
        current = null
        main.removeCallbacksAndMessages(null)
        fallback?.cancel()
    }

    fun shutdown() {
        cancel()
        io.shutdownNow()
    }

    private fun next(gen: Int) {
        if (gen != generation) return
        val name = queue.removeFirstOrNull()
        if (name == null) {
            current = null
            listener.onRefreshFinished(null)
            return
        }
        current = name
        listener.onRefreshProgress(total - queue.size - 1, total, name)
        io.execute {
            val result = client.profile(name)
            main.post { if (gen == generation) handleJson(gen, name, result) }
        }
    }

    private fun handleJson(gen: Int, name: String, result: IgClient.Result<IgProfile>) {
        when (result) {
            is IgClient.Result.Ok -> {
                val p = result.value
                if (p.posts.isNotEmpty() || p.isPrivate || fallback == null) {
                    store.applyProfile(name, p, "profile JSON", result.diagnostics)
                    done(gen, rateLimited = false)
                } else {
                    // Profile came back without posts (happens logged out): try reading the page.
                    tryFallback(gen, name, result.diagnostics, base = p, jsonError = null)
                }
            }
            is IgClient.Result.Fail -> {
                if (result.error == IgError.NOT_FOUND || fallback == null) {
                    store.applyFailure(name, result.error, result.message, result.diagnostics)
                    done(gen, rateLimited = result.error == IgError.RATE_LIMITED)
                } else {
                    tryFallback(gen, name, result.diagnostics, base = null, jsonError = result)
                }
            }
        }
    }

    private fun tryFallback(gen: Int, name: String, jsonDiag: String, base: IgProfile?, jsonError: IgClient.Result.Fail?) {
        fallback!!.load(name) { outcome ->
            if (gen != generation) return@load
            val diag = jsonDiag + "\n" + outcome.diagnostics
            if (outcome.posts.isNotEmpty()) {
                val profile = (base ?: IgProfile(null, name, null, null, null, null, null, false, emptyList()))
                    .copy(posts = outcome.posts)
                store.applyProfile(name, profile, "web page", diag)
                done(gen, rateLimited = false)
            } else if (base != null) {
                store.applyProfile(name, base, "profile JSON", diag)
                done(gen, rateLimited = false)
            } else {
                val err = jsonError!!
                store.applyFailure(name, err.error, err.message, diag)
                done(gen, rateLimited = err.error == IgError.RATE_LIMITED)
            }
        }
    }

    private fun done(gen: Int, rateLimited: Boolean) {
        current = null
        if (rateLimited && queue.isNotEmpty()) {
            val skipped = queue.size
            queue.clear()
            listener.onRefreshFinished("Instagram rate limit: stopped, $skipped accounts not refreshed. Try again later.")
            return
        }
        main.postDelayed({ next(gen) }, if (queue.isEmpty()) 0 else PAUSE_MS)
        listener.onRefreshProgress(total - queue.size, total, null)
    }

    companion object {
        const val STALE_AFTER_MS = 20 * 60 * 1000L
        private const val PAUSE_MS = 3_000L
    }
}
