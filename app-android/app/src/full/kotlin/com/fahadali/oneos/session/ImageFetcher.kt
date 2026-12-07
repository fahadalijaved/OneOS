package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import com.fahadali.oneos.core.model.ByteMeter
import com.fahadali.oneos.core.model.DownloadMath
import com.fahadali.oneos.core.model.DownloadSources
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Units
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest

/**
 * The in-app download of a system image (0.5.57), run by PrepareJob's first step ("Download the system"); before,
 * "Download" only opened a browser link and the file had to be imported by hand.
 *
 * The file goes to the app's own folder (no storage permission): `systems/<gzName>.part` until it is whole and its
 * SHA-256 is the catalogue's, then `systems/<gzName>`. Sources are tried fastest first ([MirrorProbe]) or the one
 * the user chose in Settings; a stalled or failed source hands over to the next, which resumes the same `.part`
 * ([SetDownloader.download] sends the Range). A cancel keeps the `.part`; the next run resumes it.
 */
object ImageFetcher {
    class Failed(message: String) : IOException(message)

    enum class Phase { PICKING, DOWNLOADING, VERIFYING }

    data class Progress(
        val phase: Phase,
        val done: Long,
        val total: Long,
        /** Smoothed bytes per second (0 until known). */
        val speed: Double = 0.0,
        val etaSeconds: Long? = null,
        /** "hf" / "sf": where the bytes come from now. */
        val source: String? = null,
        val fellBack: Boolean = false,
    ) {
        /** "6.6 GB of 11.4 GB (58%) · 15.2 MB/s · about 3 min left · from Hugging Face". */
        fun line(): String = when (phase) {
            Phase.PICKING -> AppText.get(R.string.job_fetch_picking)
            Phase.VERIFYING -> AppText.get(R.string.job_fetch_verifying, DownloadMath.percent(done, total))
            Phase.DOWNLOADING -> listOfNotNull(
                AppText.get(R.string.job_fetch_progress, Units.bytes(done), Units.bytes(total), DownloadMath.percent(done, total)),
                speed.takeIf { it > 0 }?.let { DownloadMath.speedText(it) },
                etaSeconds?.let { AppText.get(R.string.job_fetch_eta_left, etaText(it)) },
                source?.let { AppText.get(R.string.job_fetch_from, sourceName(it)) },
            ).joinToString(" · ") + if (fellBack) AppText.get(R.string.job_fetch_fell_back) else ""
        }
    }

    fun sourceName(code: String): String = if (code == DownloadSources.SF) "SourceForge" else "Hugging Face"

    internal fun etaText(seconds: Long): String = when {
        seconds < 60 -> AppText.get(R.string.job_eta_under_minute)
        seconds < 3600 -> AppText.get(R.string.job_eta_minutes, (seconds + 30) / 60)
        else -> AppText.get(R.string.job_eta_hours, seconds / 3600, (seconds % 3600) / 60)
    }

    /** Where the images go: the app's own external folder, else its internal files. */
    fun dir(ctx: Context): File {
        val app = ctx.applicationContext
        return (app.getExternalFilesDir("systems") ?: File(app.filesDir, "systems")).apply { mkdirs() }
    }

    fun file(ctx: Context, image: ImageRef) = File(dir(ctx), image.gzName)
    private fun part(ctx: Context, image: ImageRef) = File(dir(ctx), image.gzName + ".part")

    /** Bytes of [image] already on the phone (a whole file counts in full): what a resume starts from. */
    fun haveBytes(ctx: Context, image: ImageRef): Long =
        file(ctx, image).takeIf { it.length() == image.gzBytes }?.length() ?: part(ctx, image).length()

    fun free(ctx: Context): Long = dir(ctx).usableSpace

    /**
     * "Download in OneOS" chosen: the file-to-be is registered as the picked image (name and size, no hash yet) with
     * the source DOWNLOAD, so Home, the confirm dialog and the setup treat it like a picked file; PrepareJob's first
     * step fetches it.
     */
    fun register(ctx: Context, image: ImageRef) {
        SessionPrefs.setPicked(ctx, Uri.fromFile(file(ctx, image)), image.gzName, image.gzBytes)
        SessionPrefs.setSource(ctx, SessionPrefs.Source.DOWNLOAD)
    }

    /** True for a file this fetcher downloaded (deleted after a successful setup). */
    fun isDownloaded(ctx: Context, uri: Uri): Boolean =
        uri.scheme == "file" && uri.path?.let { File(it).parentFile?.canonicalPath == dir(ctx).canonicalPath } == true

    /**
     * Downloads and verifies [image] unless the whole file is here. [progress] hears of each change (the caller
     * limits how often it redraws); [cancelled] is checked between reads and [connections] lets the caller close
     * a blocked read at once. Throws [Failed] with a plain message (also "stopped" after a cancel).
     */
    fun fetch(app: Context, image: ImageRef, cancelled: () -> Boolean, connections: MutableSet<HttpURLConnection>, progress: (Progress) -> Unit) {
        val file = file(app, image)
        if (file.length() == image.gzBytes) { progress(Progress(Phase.VERIFYING, image.gzBytes, image.gzBytes)); return }
        file.delete()
        val part = part(app, image)
        if (part.length() > image.gzBytes) part.delete()
        progress(Progress(Phase.PICKING, part.length(), image.gzBytes))
        val order = pickSources(app, image, cancelled)
        downloadFrom(app, image, part, order, cancelled, connections, progress)
        if (cancelled()) throw Failed("stopped")
        verify(image, part, cancelled, progress)
        if (!part.renameTo(file)) throw Failed(AppText.get(R.string.job_fetch_keep_failed, image.gzName))
    }

    /** The sources in the order to try: the user's choice first, or by measured speed on Auto. */
    private fun pickSources(app: Context, image: ImageRef, cancelled: () -> Boolean): List<String> {
        val pref = MirrorProbe.preference(app)
        val speeds = if (pref == DownloadSources.AUTO) {
            MirrorProbe.probe(DownloadSources.IMAGE_SOURCES.associateWith { DownloadSources.imageUrl(it, image.gzName) })
        } else emptyMap()
        if (cancelled()) throw Failed("stopped")
        if (pref == DownloadSources.AUTO && speeds.isEmpty() && !online(app)) {
            throw Failed(AppText.get(R.string.job_fetch_offline_retry))
        }
        return DownloadSources.order(pref, DownloadSources.IMAGE_SOURCES, speeds)
    }

    private fun online(app: Context): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.activeNetwork != null
    }

    private fun downloadFrom(
        app: Context, image: ImageRef, part: File, order: List<String>,
        cancelled: () -> Boolean, connections: MutableSet<HttpURLConnection>, progress: (Progress) -> Unit,
    ) {
        val meter = ByteMeter()
        var lastPush = 0L
        var last: Exception? = null
        for ((index, source) in order.withIndex()) {
            for (attempt in 1..2) {
                if (cancelled()) throw Failed("stopped")
                meter.reset()
                val fellBack = index > 0
                progress(Progress(Phase.DOWNLOADING, part.length(), image.gzBytes, source = source, fellBack = fellBack))
                try {
                    // 30 s without a byte is a stall (the read times out): the next try or source resumes the .part.
                    SetDownloader.download(part, DownloadSources.imageUrl(source, image.gzName), image.gzBytes, image.gzName, cancelled, connections, 30_000) { done ->
                        val now = SystemClock.elapsedRealtime()
                        meter.add(now, done)
                        if (now - lastPush >= 250 || done == image.gzBytes) {
                            lastPush = now
                            progress(Progress(Phase.DOWNLOADING, done, image.gzBytes, meter.speed(), meter.etaSeconds(image.gzBytes, done), source, fellBack))
                        }
                    }
                    return
                } catch (e: SetDownloader.Refused) {
                    // A page or a missing file: this source will not hand it out, the next one may.
                    last = e
                    break
                } catch (e: SetDownloader.Failed) {
                    if (cancelled()) throw Failed("stopped")
                    throw Failed(e.message ?: AppText.get(R.string.job_dl_failed))
                } catch (e: IOException) {
                    if (cancelled()) throw Failed("stopped")
                    if (diskFull(app, e)) throw Failed(AppText.get(R.string.job_fetch_disk_full))
                    last = e
                    try { Thread.sleep(1_500L * attempt) } catch (_: InterruptedException) { throw Failed("stopped") }
                }
            }
        }
        val why = if (!online(app)) AppText.get(R.string.job_fetch_offline)
            else AppText.get(R.string.job_fetch_no_server, image.gzName, last?.message ?: AppText.get(R.string.job_update_no_answer))
        throw Failed(why)
    }

    private fun diskFull(app: Context, e: IOException): Boolean =
        e.message.orEmpty().let { it.contains("ENOSPC") || it.contains("No space left") } || free(app) < 1L shl 20

    /** SHA-256 of [part] against the catalogue's; a wrong file is deleted so the next try starts clean. */
    private fun verify(image: ImageRef, part: File, cancelled: () -> Boolean, progress: (Progress) -> Unit) {
        if (part.length() != image.gzBytes) {
            part.delete()
            throw Failed(AppText.get(R.string.job_fetch_short, image.gzName, part.length(), image.gzBytes))
        }
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var lastPush = 0L
        part.inputStream().use { input ->
            val buf = ByteArray(1 shl 18)
            while (true) {
                if (cancelled()) throw Failed("stopped")
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                done += n
                val now = SystemClock.elapsedRealtime()
                if (now - lastPush >= 250) { lastPush = now; progress(Progress(Phase.VERIFYING, done, image.gzBytes)) }
            }
        }
        if (Hashes.hex(md.digest()) != image.gzSha256) {
            part.delete()
            throw Failed(AppText.get(R.string.job_fetch_damaged))
        }
    }
}
