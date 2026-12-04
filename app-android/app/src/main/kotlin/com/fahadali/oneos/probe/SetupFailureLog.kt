package com.fahadali.oneos.probe

import android.content.Context
import java.io.File

/**
 * The last setup failure, kept in the app's files (0.5.56). The setup screen showed only a plain line ("One UI wasn't
 * changed. Try again, or send a report"), the reason itself lived in memory, and "Send report" opened an older
 * session's logs or the tests without it: nobody could see why a setup stopped (owner, A36 Evolution X update after a
 * Wi-Fi drop, 2026-11-30). The probe's findings carry this file (app/setup_failed.txt) when it is recent.
 */
object SetupFailureLog {
    private const val NAME = "setup_failed.txt"
    /** A failure older than this is not put into a new report. */
    private const val RECENT_MS = 2L * 24 * 60 * 60 * 1000

    fun file(ctx: Context): File = File(File(ctx.filesDir, "logs"), NAME)

    /** Records why setup stopped; never throws. */
    fun write(ctx: Context, lines: List<Pair<String, String?>>) {
        runCatching {
            val f = file(ctx)
            f.parentFile?.mkdirs()
            val text = buildString {
                append("OneOS setup failure, ").append(java.time.OffsetDateTime.now()).append('\n')
                for ((k, v) in lines) if (!v.isNullOrBlank()) append(k).append(": ").append(v.replace('\n', ' ').take(2000)).append('\n')
            }
            val tmp = File(f.parentFile, "$NAME.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            tmp.renameTo(f)
        }
    }

    /** The recorded failure when it is recent, else null. */
    fun recent(ctx: Context, now: Long = System.currentTimeMillis()): File? =
        file(ctx).takeIf { it.isFile && now - it.lastModified() in 0..RECENT_MS }

    /** Copies a recent failure into a probe capture folder as app/setup_failed.txt; never throws. */
    fun copyInto(ctx: Context, captureDir: File) {
        runCatching {
            val f = recent(ctx) ?: return
            val dst = File(File(captureDir, "app"), NAME)
            dst.parentFile?.mkdirs()
            f.copyTo(dst, overwrite = true)
        }
    }
}
