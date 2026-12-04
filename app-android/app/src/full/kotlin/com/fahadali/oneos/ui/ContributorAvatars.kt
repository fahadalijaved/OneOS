package com.fahadali.oneos.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Avatars for the Contributors bubbles (0.5.57): https://github.com/<login>.png?size=200 fetched once in the
 * background and kept in cacheDir/contributors/<login>.png, so later opens work offline. The app has no image
 * loader, so this is a plain HttpURLConnection and a downsampled decode. A failure only leaves the initials
 * circle; it is not retried until the process restarts.
 */
internal object ContributorAvatars {
    private const val MAX_BYTES = 2L * 1024 * 1024
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Calls [onLoaded] on the main thread with the decoded avatar (at most [maxPx] wide), if there is one. */
    fun load(context: Context, login: String, maxPx: Int, onLoaded: (Bitmap) -> Unit) {
        val dir = File(context.applicationContext.cacheDir, "contributors")
        val file = File(dir, "$login.png")
        pool.execute {
            if (!file.isFile) {
                if (login in failed) return@execute
                if (!download(login, dir, file)) {
                    failed += login
                    return@execute
                }
            }
            val bmp = decode(file, maxPx)
            if (bmp == null) {
                file.delete()
                return@execute
            }
            main.post { onLoaded(bmp) }
        }
    }

    private fun download(login: String, dir: File, target: File): Boolean {
        // Logins are letters, digits and "-"; anything else never reaches the URL.
        if (!login.all { it.isLetterOrDigit() || it == '-' }) return false
        dir.mkdirs()
        val tmp = File(dir, "$login.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://github.com/$login.png?size=200").openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
            }
            if (conn.responseCode != 200) return false
            var total = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return false
                        out.write(buf, 0, n)
                    }
                }
            }
            return tmp.renameTo(target)
        } catch (_: Exception) {
            return false
        } finally {
            conn?.disconnect()
            tmp.delete()
        }
    }

    private fun decode(file: File, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
