package com.fahadali.oneos.guest

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import com.fahadali.oneos.core.model.Reports
import com.fahadali.oneos.guest.GuestAgent.LogsStatus
import java.io.File
import java.io.IOException

/**
 * Share logs from inside the system (docs/guest-live-spec.md section 2.2): asks the session's [GuestAgent] for a
 * zip, follows its answer, copies the zip into this app's cache and shares it, to a Telegram app first (the
 * OneOSReports group takes logs from the user's own Telegram, as the OneOS app's Share does), else the share sheet.
 *
 * The job is remembered in prefs (when it was asked for, which kind, which zip was already shared), so the tile,
 * the shortcut and the card all follow the same one: the agent does one job at a time, and a second request while
 * one runs would only be refused.
 */
object ShareLogs {
    private const val PREFS = "share_logs"
    private const val KEY_AT = "asked_at"
    private const val KEY_MODE = "mode"
    private const val KEY_SHARED = "shared"
    private const val SHARE_DIR = "share"

    /** The agent looks every 2 seconds: no answer in this long means it is busy or gone. */
    const val SLOW_MS = 15_000L

    /** A request still untaken after this long is dropped and the user is told why. */
    const val GIVE_UP_MS = 60_000L

    /** The agent stops a collection after 900 s; a status line older than this is a job that died. */
    private const val STALE_MS = 16 * 60_000L

    /** A finished zip not shared yet is offered again for this long. */
    const val READY_KEEP_MS = 30 * 60_000L

    /** A status file written this much before the request still counts (clock steps, coarse mtimes). */
    private const val CLOCK_SLACK_MS = 2_000L

    sealed class Job {
        object None : Job()
        /** Asked, no answer yet; [slow] after [SLOW_MS]. */
        class Waiting(val slow: Boolean) : Job()
        /** Asked [GIVE_UP_MS] ago and never taken. */
        object NoAnswer : Job()
        class Collecting(val done: Int, val total: Int) : Job()
        class Ready(val name: String, val bytes: Long, val at: Long, val mode: GuestAgent.Mode?) : Job()
        class Failed(val why: String) : Job()
        object Shared : Job()

        /** The agent is still on it: a new request now would only be refused. */
        val running: Boolean get() = this is Waiting || this is Collecting
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    class NotReady : IOException("the session is still starting")

    /** Writes the request and remembers it. [NotReady] while the agent has not given this app its folder yet. */
    @Throws(IOException::class)
    fun start(ctx: Context, mode: GuestAgent.Mode) {
        if (!GuestAgent.ready()) throw NotReady()
        GuestAgent.requestLogs(mode)
        prefs(ctx).edit().putLong(KEY_AT, System.currentTimeMillis()).putString(KEY_MODE, mode.word).remove(KEY_SHARED).apply()
    }

    /** The last job as it stands now, from the request file and the agent's status. */
    fun job(ctx: Context, now: Long = System.currentTimeMillis()): Job {
        val p = prefs(ctx)
        val at = p.getLong(KEY_AT, 0L)
        if (at <= 0L || at > now + CLOCK_SLACK_MS) return Job.None
        val age = now - at
        if (GuestAgent.logsPending()) {
            return when {
                age > GIVE_UP_MS -> Job.NoAnswer
                else -> Job.Waiting(age > SLOW_MS)
            }
        }
        // Taken: only a status written for this request counts, not the one an earlier job left.
        val (status, written) = GuestAgent.readLogsStatus()?.takeIf { it.second >= at - CLOCK_SLACK_MS }
            ?: return if (age > GIVE_UP_MS) Job.NoAnswer else Job.Waiting(age > SLOW_MS)
        return when (status) {
            is LogsStatus.Collecting ->
                if (now - written > STALE_MS) Job.Failed("the collection stopped") else Job.Collecting(status.done, status.total)
            is LogsStatus.Working ->
                if (now - written > STALE_MS) Job.Failed("the collection stopped") else Job.Waiting(false)
            is LogsStatus.Failed -> Job.Failed(status.why)
            is LogsStatus.Done -> when {
                p.getString(KEY_SHARED, null) == status.name -> Job.Shared
                else -> Job.Ready(status.name, status.bytes, written, GuestAgent.Mode.byWord(p.getString(KEY_MODE, null)))
            }
        }
    }

    /** A finished zip that was not shared yet and is recent enough to offer, else null. */
    fun unshared(ctx: Context, now: Long = System.currentTimeMillis()): Job.Ready? =
        (job(ctx, now) as? Job.Ready)?.takeIf { now - it.at in 0..READY_KEEP_MS && (handedOver(it.name).isFile || cached(ctx, it.name).isFile) }

    /** Forget a request the agent never took (and remove it, so it cannot start later). */
    fun abandon(ctx: Context) {
        GuestAgent.cancelLogs()
        prefs(ctx).edit().remove(KEY_AT).apply()
    }

    private fun handedOver(name: String) = File(GuestAgent.DIR, name)
    private fun shareDir(ctx: Context) = File(ctx.cacheDir, SHARE_DIR)
    private fun cached(ctx: Context, name: String) = File(shareDir(ctx), name)

    /**
     * The zip in this app's cache, ready to share. Blocking (up to 190 MB): call it off the main thread.
     *
     * A copy, not a rename: the agent's file keeps the label of the folder it was made in, which Telegram may not
     * be allowed to read through the descriptor it gets; a file this app writes in its own cache has this app's.
     * The handed-over file is deleted afterwards, and older zips here are dropped. One copy at a time: a screen
     * recreated mid-copy (rotation) waits for the first copy and gets its result.
     */
    @Synchronized
    @Throws(IOException::class)
    fun prepare(ctx: Context, name: String, bytes: Long): File {
        require(GuestAgent.ZIP_NAME.matches(name)) { "not a logs zip: $name" }
        val dir = shareDir(ctx)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("could not create $dir")
        val out = File(dir, name)
        val src = handedOver(name)
        if (src.isFile) {
            val tmp = File(dir, "$name.tmp")
            src.inputStream().use { input -> tmp.outputStream().use { o -> input.copyTo(o, 1 shl 16); o.fd.sync() } }
            if (bytes >= 0 && tmp.length() != bytes) {
                tmp.delete()
                throw IOException("the zip is incomplete (${tmp.length()} of $bytes bytes)")
            }
            if (!tmp.renameTo(out)) {
                tmp.delete()
                throw IOException("could not create $out")
            }
            src.delete()
        } else if (!out.isFile) {
            throw IOException("the zip is gone")
        }
        dir.listFiles()?.forEach { if (it.name != name) it.delete() }
        return out
    }

    /** Remembers that [name] went out, so the card and the tile do not offer it again. */
    fun markShared(ctx: Context, name: String) {
        prefs(ctx).edit().putString(KEY_SHARED, name).apply()
    }

    private fun intent(file: File, caption: String): Intent {
        val uri = LogsProvider.uri(file.name)
        return Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, caption).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .also { it.clipData = ClipData.newRawUri(file.name, uri) }
    }

    /** To the first Telegram app installed, in the OneOS app's order; false when there is none. */
    fun toTelegram(activity: Activity, file: File, caption: String): Boolean {
        for (pkg in Reports.TELEGRAM_PACKAGES) {
            try {
                activity.startActivity(intent(file, caption).setPackage(pkg))
                return true
            } catch (_: ActivityNotFoundException) {
            }
        }
        return false
    }

    /** The share sheet; false when nothing here takes a file. */
    fun toAnyApp(activity: Activity, file: File, caption: String, title: String): Boolean = try {
        activity.startActivity(Intent.createChooser(intent(file, caption), title))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
