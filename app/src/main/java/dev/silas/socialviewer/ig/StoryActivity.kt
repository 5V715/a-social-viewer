package dev.silas.socialviewer.ig

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import dev.silas.socialviewer.R
import java.util.concurrent.Executors

/**
 * Native story player for a followed account (needs an Instagram login inside A Social Viewer).
 * Tap the right side for the next item, the left side for the previous one; images show for 5 s.
 */
class StoryActivity : Activity() {

    private lateinit var image: ImageView
    private lateinit var video: VideoView
    private lateinit var progress: ProgressBar
    private lateinit var label: TextView
    private lateinit var message: TextView
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var items: List<IgStoryItem> = emptyList()
    private var index = 0
    private var shownAt = 0L
    private var username = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_story)
        image = findViewById(R.id.story_image)
        video = findViewById(R.id.story_video)
        progress = findViewById(R.id.story_progress)
        label = findViewById(R.id.story_label)
        message = findViewById(R.id.story_message)
        username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
        label.text = "@$username"
        message.text = getString(R.string.ig_stories_loading)

        findViewById<View>(R.id.root).setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP && items.isNotEmpty()) {
                if (e.x < v.width / 3f) show(index - 1) else show(index + 1)
            }
            true
        }
        video.setOnCompletionListener { show(index + 1) }
        video.setOnErrorListener { _, _, _ ->
            message.text = getString(R.string.story_media_failed)
            main.postDelayed({ show(index + 1) }, 2500)
            true
        }

        // Items already read from the viewer site (no login needed): play them directly.
        val urls = intent.getStringArrayExtra(EXTRA_MEDIA_URLS)
        val videos = intent.getBooleanArrayExtra(EXTRA_MEDIA_VIDEO)
        if (urls != null && videos != null && urls.size == videos.size && urls.isNotEmpty()) {
            items = urls.indices.map { i ->
                IgStoryItem("v$i", null, imageUrl = if (videos[i]) null else urls[i], videoUrl = if (videos[i]) urls[i] else null)
            }
            show(0)
            return
        }

        val userId = intent.getStringExtra(EXTRA_USER_ID) ?: return finish()
        val client = IgClient(dev.silas.socialviewer.follow.FollowUi.userAgent(this))
        io.execute {
            val result = client.stories(userId)
            main.post {
                if (isFinishing) return@post
                when (result) {
                    is IgClient.Result.Ok -> {
                        items = result.value
                        if (items.isEmpty()) message.text = getString(R.string.ig_stories_none, username) else show(0)
                    }
                    is IgClient.Result.Fail -> message.text = getString(R.string.ig_stories_failed, result.message)
                }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val item = items.getOrNull(index) ?: return
            val fraction = if (item.videoUrl != null) {
                val d = video.duration
                if (d > 0) video.currentPosition.toFloat() / d else 0f
            } else {
                val f = (System.currentTimeMillis() - shownAt) / IMAGE_MS.toFloat()
                if (f >= 1f) { show(index + 1); return }
                f
            }
            progress.progress = (1000 * (index + fraction.coerceIn(0f, 1f)) / items.size).toInt()
            main.postDelayed(this, 50)
        }
    }

    private fun show(i: Int) {
        main.removeCallbacks(tick)
        if (i >= items.size) return finish()
        index = i.coerceAtLeast(0)
        val item = items[index]
        message.text = ""
        shownAt = System.currentTimeMillis()
        label.text = "@$username" + (item.takenAt?.let { " · " + dev.silas.socialviewer.follow.FollowUi.ago(it) } ?: "") + " · ${index + 1}/${items.size}"
        if (item.videoUrl != null) {
            image.visibility = View.GONE
            video.visibility = View.VISIBLE
            video.setVideoURI(Uri.parse(item.videoUrl))
            video.start()
        } else {
            video.stopPlayback()
            video.visibility = View.GONE
            image.visibility = View.VISIBLE
            dev.silas.socialviewer.follow.FollowUi.images(this).load(item.imageUrl, image, resources.displayMetrics.widthPixels)
        }
        main.post(tick)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
        video.pause()
    }

    override fun onResume() {
        super.onResume()
        if (items.isNotEmpty()) {
            if (items[index].videoUrl != null) video.start() else shownAt = System.currentTimeMillis()
            main.post(tick)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_USERNAME = "username"
        const val EXTRA_USER_ID = "user_id"
        const val EXTRA_MEDIA_URLS = "media_urls"
        const val EXTRA_MEDIA_VIDEO = "media_video"
        private const val IMAGE_MS = 5_000L
    }
}
