package dev.silas.instaview.follow

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import java.util.concurrent.Executors

/**
 * Refreshes followed accounts one at a time, a few seconds apart, only while its screen is open
 * (the owner calls [cancel] in onPause). Each network's [Source] decides how to read it.
 * A rate limit skips that network's remaining accounts for this run; other networks continue.
 */
class Refresher(
    context: Context,
    private val store: AccountStore,
    readerView: WebView,
    private val listener: Listener,
) {
    interface Listener {
        fun onRefreshProgress(done: Int, total: Int, current: Account?)
        fun onRefreshFinished(notes: List<String>)
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private val reader = PageReader(readerView)
    private val env = SourceEnv(
        http = Http(FollowUi.userAgent(context)),
        reader = reader,
        io = io,
        main = main,
        pageJs = listOf("extract.js", "page.js").joinToString("\n;") { name ->
            context.assets.open(name).bufferedReader().use { it.readText() }
        },
    )
    private val queue = ArrayDeque<String>()
    private val notes = mutableListOf<String>()
    private var total = 0
    private var generation = 0

    /** Key of the account being refreshed right now. */
    var current: String? = null
        private set

    val isRunning get() = current != null || queue.isNotEmpty()

    /** Refreshes [keys], or every account not tried within [maxAgeMs] (all of them if [force]). */
    fun start(force: Boolean, keys: List<String>? = null, maxAgeMs: Long = STALE_AFTER_MS) {
        if (isRunning) return
        val now = System.currentTimeMillis()
        val targets = keys ?: store.accounts().filter { force || now - it.lastAttemptAt > maxAgeMs }.map { it.key }
        queue.clear()
        queue.addAll(targets)
        notes.clear()
        total = queue.size
        if (total == 0) {
            listener.onRefreshFinished(emptyList())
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
        reader.cancel()
    }

    fun shutdown() {
        cancel()
        io.shutdownNow()
    }

    private fun next(gen: Int) {
        if (gen != generation) return
        val key = queue.removeFirstOrNull()
        val account = key?.let(store::account)
        if (key == null) {
            current = null
            listener.onRefreshFinished(notes.toList())
            return
        }
        val source = account?.let { Sources.of(it.network) }
        if (account == null || source == null) return next(gen) // unfollowed meanwhile / unknown network
        current = key
        listener.onRefreshProgress(total - queue.size - 1, total, account)
        source.fetch(account.handle, env) { result ->
            if (gen != generation) return@fetch
            when (result) {
                is FetchResult.Ok -> store.applyResult(key, result)
                is FetchResult.Fail -> {
                    store.applyFailure(key, result)
                    if (result.error == FetchError.RATE_LIMITED) skipNetwork(account.network)
                }
            }
            current = null
            listener.onRefreshProgress(total - queue.size, total, null)
            main.postDelayed({ next(gen) }, if (queue.isEmpty()) 0 else PAUSE_MS)
        }
    }

    private fun skipNetwork(network: String) {
        val skipped = queue.filter { store.account(it)?.network == network }
        if (skipped.isEmpty()) return
        queue.removeAll(skipped.toSet())
        notes += "$network rate limit: ${skipped.size} more ${network} accounts skipped this time. Try again later."
    }

    companion object {
        const val STALE_AFTER_MS = 20 * 60 * 1000L
        private const val PAUSE_MS = 3_000L
    }
}
