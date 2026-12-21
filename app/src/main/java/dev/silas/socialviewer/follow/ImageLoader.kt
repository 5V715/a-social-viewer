package dev.silas.socialviewer.follow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Small image loader for thumbnails and profile pictures: memory + disk cache, decoded to the size
 * shown, no cookies sent. Views are matched by tag, so recycled list rows never show a wrong image.
 */
class ImageLoader private constructor(context: Context) {

    private val dir = File(context.cacheDir, "images").apply { mkdirs() }
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val io = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    var userAgent: String = "Mozilla/5.0"

    fun load(url: String?, view: ImageView, targetPx: Int, placeholder: Int = 0) {
        view.tag = url
        if (url == null) {
            view.setImageResource(placeholder)
            return
        }
        val key = "$targetPx|$url"
        memory.get(key)?.let { view.setImageBitmap(it); return }
        view.setImageResource(placeholder)
        io.execute {
            val bmp = try { fetch(url, targetPx) } catch (_: Exception) { null }
            if (bmp != null) memory.put(key, bmp)
            main.post { if (view.tag == url) { if (bmp != null) view.setImageBitmap(bmp) else view.setImageResource(placeholder) } }
        }
    }

    private fun fetch(url: String, targetPx: Int): Bitmap? {
        // Signed CDN links differ per refresh for the same image; the path identifies the image.
        val file = File(dir, sha1(url.substringBefore('?')))
        if (!file.exists() || file.length() == 0L) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", userAgent)
                if (conn.responseCode != 200) return null
                val tmp = File(file.path + ".tmp")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                tmp.renameTo(file)
            } finally {
                conn.disconnect()
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Keeps the disk cache bounded (oldest files go first). */
    fun trim(maxBytes: Long = 80L * 1024 * 1024) {
        io.execute {
            val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return@execute
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= maxBytes) break
                total -= f.length()
                f.delete()
            }
        }
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        @Volatile private var instance: ImageLoader? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: ImageLoader(context.applicationContext).also { instance = it }
        }
    }
}
