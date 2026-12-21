package dev.silas.socialviewer.follow

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Decides what a refresh run does. Pure, so it is unit-tested. */
object RefreshPlan {
    /** Automatic runs refresh at most this many accounts per network; the rest come next time. */
    const val AUTO_CAP_PER_NETWORK = 20

    data class Plan(
        /** Network → account keys, least recently tried first. */
        val lanes: Map<String, List<String>>,
        val notes: List<String>,
    ) {
        val total: Int get() = lanes.values.sumOf { it.size }
    }

    /**
     * [explicit]: the user asked for exactly these accounts.
     * [force]: the user tapped refresh (everything, no staleness check, no cap).
     * [coolingUntil]: network → time until which it is paused after a rate limit (always respected).
     */
    fun plan(
        accounts: List<Account>,
        explicit: Set<String>?,
        force: Boolean,
        now: Long,
        maxAgeMs: Long,
        coolingUntil: Map<String, Long>,
        formatTime: (Long) -> String = { it.toString() },
    ): Plan {
        val wanted = accounts.filter { a ->
            if (explicit != null) a.key in explicit else force || now - a.lastAttemptAt > maxAgeMs
        }
        val notes = mutableListOf<String>()
        val lanes = linkedMapOf<String, List<String>>()
        for ((network, list) in wanted.groupBy { it.network }) {
            val until = coolingUntil[network] ?: 0
            if (until > now) {
                notes += "$network is paused until ${formatTime(until)} after a rate limit (${list.size} accounts waiting)."
                continue
            }
            val ordered = list.sortedBy { it.lastAttemptAt }
            val capped = if (explicit == null && !force) ordered.take(AUTO_CAP_PER_NETWORK) else ordered
            if (capped.size < ordered.size) notes += "$network: ${capped.size} of ${ordered.size} accounts this time, the rest next time."
            lanes[network] = capped.map { it.key }
        }
        return Plan(lanes, notes)
    }

    /** Pause after a rate limit: 30 min, doubling with each one in a row, at most 6 h. */
    fun cooldownMs(strikes: Int): Long =
        ((30L * 60_000) shl (strikes - 1).coerceIn(0, 4)).coerceAtMost(6L * 3_600_000)
}

/**
 * Refreshes followed accounts while its screen is open (the owner calls [cancel] in onPause).
 *
 * Different networks run in parallel (up to [MAX_LANES] at once, each with its own hidden WebView);
 * within one network accounts go one at a time with a pause, because parallel requests to the same
 * site are what gets a connection rate limited. A rate limit pauses that network for a while
 * (remembered across app starts); the other networks continue.
 */
class Refresher(
    private val context: Context,
    private val store: AccountStore,
    readerView: WebView,
    private val listener: Listener,
) {
    interface Listener {
        fun onRefreshProgress(done: Int, total: Int, current: List<Account>)
        fun onRefreshFinished(notes: List<String>)
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(3)
    private val http = Http(FollowUi.userAgent(context))
    private val pageJs = listOf("extract.js", "page.js").joinToString("\n;") { name ->
        context.assets.open(name).bufferedReader().use { it.readText() }
    }
    private val prefs = context.getSharedPreferences("refresh", Context.MODE_PRIVATE)
    private val container = readerView.parent as? ViewGroup
    private val extraViews = mutableListOf<WebView>()
    /** One reading environment per parallel lane; the first uses the layout's WebView. */
    private val envs = mutableListOf(env(readerView))
    private val freeEnvs = ArrayDeque<SourceEnv>()

    private val pending = linkedMapOf<String, ArrayDeque<String>>() // network → keys still to do
    private val active = linkedMapOf<String, String>()               // network → key being read
    private val waiting = mutableSetOf<String>()                      // networks pausing between accounts
    private val notes = mutableListOf<String>()
    private var total = 0
    private var done = 0
    private var generation = 0
    private var finished = true

    val isRunning get() = !finished

    fun isRefreshing(key: String) = active.containsValue(key)

    /** Refreshes [keys], or every account not tried within [maxAgeMs] (all of them if [force]). */
    fun start(force: Boolean, keys: List<String>? = null, maxAgeMs: Long = STALE_AFTER_MS) {
        if (isRunning) return
        val now = System.currentTimeMillis()
        val cooling = store.networks().associateWith { prefs.getLong("until.$it", 0) }
        val plan = RefreshPlan.plan(store.accounts(), keys?.toSet(), force, now, maxAgeMs, cooling, ::clock)
        pending.clear()
        plan.lanes.forEach { (network, list) -> pending[network] = ArrayDeque(list) }
        notes.clear()
        notes += plan.notes
        total = plan.total
        done = 0
        generation++
        if (total == 0) {
            listener.onRefreshFinished(notes.toList())
            return
        }
        finished = false
        while (envs.size < minOf(MAX_LANES, pending.size) && container != null) envs += env(extraReader())
        freeEnvs.clear()
        freeEnvs.addAll(envs)
        pump(generation)
    }

    fun cancel() {
        generation++
        finished = true
        pending.clear()
        active.clear()
        waiting.clear()
        main.removeCallbacksAndMessages(null)
        envs.forEach { it.reader.cancel() }
    }

    fun shutdown() {
        cancel()
        io.shutdownNow()
        extraViews.forEach { container?.removeView(it); it.destroy() }
        extraViews.clear()
    }

    /** Starts the next account on every idle network, as far as lanes are free. */
    private fun pump(gen: Int) {
        if (gen != generation || finished) return
        for (network in pending.keys.toList()) {
            if (freeEnvs.isEmpty()) break
            if (network in active || network in waiting) continue
            val queue = pending[network] ?: continue
            var account: Account? = null
            while (account == null && queue.isNotEmpty()) {
                account = store.account(queue.removeFirst())
                if (account == null) done++ // unfollowed meanwhile
            }
            if (queue.isEmpty()) pending.remove(network)
            val source = account?.let { Sources.of(it.network) } ?: continue
            val env = freeEnvs.removeFirst()
            active[network] = account!!.key
            fetch(gen, env, source, account)
        }
        listener.onRefreshProgress(done, total, active.values.mapNotNull(store::account))
        if (active.isEmpty() && pending.isEmpty() && waiting.isEmpty()) {
            finished = true
            listener.onRefreshFinished(notes.toList())
        }
    }

    private fun fetch(gen: Int, env: SourceEnv, source: Source, account: Account) {
        val network = account.network
        source.fetch(account.handle, env) { result ->
            if (gen != generation) return@fetch
            when (result) {
                is FetchResult.Ok -> {
                    store.applyResult(account.key, result)
                    if (result.profile.posts.isNotEmpty()) prefs.edit().remove("strikes.$network").apply()
                }
                is FetchResult.Fail -> {
                    store.applyFailure(account.key, result)
                    if (result.error == FetchError.RATE_LIMITED) coolDown(network)
                }
            }
            done++
            active.remove(network)
            freeEnvs.addLast(env)
            if (pending.containsKey(network)) {
                // Same site again: wait first. Other networks may use the free lane meanwhile.
                waiting += network
                main.postDelayed({ waiting -= network; pump(gen) }, PAUSE_SAME_NETWORK_MS)
            }
            pump(gen)
        }
    }

    private fun coolDown(network: String) {
        val strikes = prefs.getInt("strikes.$network", 0) + 1
        val until = System.currentTimeMillis() + RefreshPlan.cooldownMs(strikes)
        prefs.edit().putInt("strikes.$network", strikes).putLong("until.$network", until).apply()
        val skipped = pending.remove(network)?.size ?: 0
        total -= skipped
        notes += "$network rate limit: paused until ${clock(until)}" +
            if (skipped > 0) " ($skipped accounts not refreshed)." else "."
    }

    private fun clock(t: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))

    private fun env(view: WebView) = SourceEnv(http, PageReader(view), io, main, pageJs)

    /** Another hidden WebView behind the lists, for a parallel lane. */
    private fun extraReader(): WebView = WebView(context).also {
        it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        container!!.addView(it, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        extraViews += it
    }

    companion object {
        const val STALE_AFTER_MS = 20 * 60 * 1000L
        const val MAX_LANES = 3
        private const val PAUSE_SAME_NETWORK_MS = 4_000L
    }
}
