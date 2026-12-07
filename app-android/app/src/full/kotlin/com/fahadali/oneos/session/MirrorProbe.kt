package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.model.DownloadSources
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The user's download source choice and the speed probe behind "Auto" (0.5.57).
 *
 * Auto asks each in-app source for the first 2 MiB of the file (a GET with Range, a few seconds at most, all
 * sources at once) and puts the one that answered fastest first. A source that answers a page or an error
 * has no speed and goes last: it stays a fallback.
 */
object MirrorProbe {
    private const val PREFS = "download_source"
    private const val KEY = "source"
    private const val PROBE_BYTES = 2L * 1024 * 1024
    private const val PROBE_MS = 4_000L

    fun preference(ctx: Context): String =
        DownloadSources.normalize(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    fun setPreference(ctx: Context, value: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, DownloadSources.normalize(value)).apply()
    }

    /** Speeds measured in this app process for set files, by source (one probe per source and process). */
    private val setSpeeds = ConcurrentHashMap<String, Double>()

    /** Speed (bytes per second) of [url], or null when it did not hand out file bytes within [PROBE_MS]. */
    internal fun measure(url: String): Double? {
        val started = System.nanoTime()
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = PROBE_MS.toInt()
        c.readTimeout = PROBE_MS.toInt()
        c.instanceFollowRedirects = true
        c.setRequestProperty("Range", "bytes=0-${PROBE_BYTES - 1}")
        return try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) return null
            if (c.contentType.orEmpty().startsWith("text/html")) return null
            var got = 0L
            c.inputStream.use { input ->
                val buf = ByteArray(1 shl 16)
                while (got < PROBE_BYTES && (System.nanoTime() - started) / 1_000_000 < PROBE_MS) {
                    val n = input.read(buf)
                    if (n < 0) break
                    got += n
                }
            }
            val seconds = (System.nanoTime() - started) / 1e9
            if (got <= 0 || seconds <= 0) null else got / seconds
        } catch (_: java.io.IOException) {
            null
        } finally {
            c.disconnect()
        }
    }

    /** Probes every source of [urls] (source -> url) at once; the answer holds the ones that handed out bytes. */
    fun probe(urls: Map<String, String>): Map<String, Double> {
        val out = ConcurrentHashMap<String, Double>()
        val threads = urls.map { (source, url) ->
            Thread { measure(url)?.let { out[source] = it } }.apply { isDaemon = true; start() }
        }
        // Each probe stops itself at PROBE_MS; the extra second is for a connect that ignores its timeout.
        threads.forEach { it.join(PROBE_MS + 1_000) }
        return out.toMap()
    }

    /**
     * The speeds of set-file [sources] for [sha256], probing the ones not measured yet in this process once
     * (a source that failed counts as measured: it stays last for the run). Only used when the choice is Auto.
     */
    @Synchronized
    fun setSpeeds(sources: List<String>, sha256: String): Map<String, Double> {
        val fresh = sources.filter { !setSpeeds.containsKey(it) }
        if (fresh.isNotEmpty()) {
            val speeds = probe(fresh.associateWith { SetDownloader.url(it, sha256) })
            fresh.forEach { setSpeeds[it] = speeds[it] ?: 0.0 }
        }
        return sources.associateWith { setSpeeds[it] ?: 0.0 }
    }
}
