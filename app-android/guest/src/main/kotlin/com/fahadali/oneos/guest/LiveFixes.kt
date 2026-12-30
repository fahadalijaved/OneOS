package com.fahadali.oneos.guest

import android.content.Context
import com.fahadali.oneos.core.model.Hotfix
import com.fahadali.oneos.core.model.HotfixHosts
import com.fahadali.oneos.core.model.Hotfixes
import com.fahadali.oneos.core.model.LiveAgent
import com.fahadali.oneos.core.model.LiveScope
import com.fahadali.oneos.core.model.LiveScopes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * OneOS fixes while this system runs (docs/guest-live-spec.md 3.3, 3.6 and 3.7): "Check for fixes" here, the check
 * and the apply on One UI's side ([GuestAgent], the session's root agent).
 *
 * The check: the signed fix for this OneOS version (`hotfix-<vc>-<channel>.json`, stable and, with "Get testing
 * fixes early", testing too) from every host, the highest serial whose signature verifies with the keys built into
 * this app ([Hotfixes.open], for what to show only: the agent checks it again with the OneOS app's own keys and
 * never trusts this app). Then the files of it that may apply now (a payload scope that is not `next`, in the start
 * scripts' block or this system's set block) are downloaded straight into the requests folder (a temporary name,
 * size and sha256 checked, then `in-<sha256>`), the envelope as `in-envelope`, and the agent is asked to `plan`.
 * Nothing is downloaded when nothing can apply now: the fix is then added at the next start from One UI anyway.
 *
 * What runs on this side ([local]) lives in this process; a request the agent took is remembered in prefs (when,
 * which, and the status file it replaced), because an applied fix may restart this app (its own fix) or the whole
 * system's Android, and the screen opened again afterwards still shows how it ended.
 */
object LiveFixes {
    private const val PREFS = "live_fixes"
    private const val KEY_AT = "asked_at"
    private const val KEY_REQUEST = "request"
    private const val KEY_PREV = "prev_status"

    /** The agent looks every 2 seconds: no answer in this long means it is busy (a logs collection) or gone. */
    const val SLOW_MS = 15_000L

    /** A request still untaken after this long (and no logs collection holding the agent) is dropped. */
    const val GIVE_UP_MS = 60_000L

    /** A status file written this much before the request still counts (clock steps, coarse mtimes). */
    private const val CLOCK_SLACK_MS = 2_000L

    /**
     * A working line older than this is an agent that stopped (it writes the watch every 3 s; the longest single
     * step, a soft restart until the home screen is back, ends after about 5 minutes).
     */
    const val STALE_MS = 10 * 60_000L

    /** A finished line is shown on the screen for this long, and a request's answer is followed this long. */
    const val RESULT_KEEP_MS = 30 * 60_000L

    private const val CONNECT_MS = 10_000
    private const val READ_MS = 30_000

    /** Room left on /data besides the downloads. */
    private const val SPARE_BYTES = 64L * 1024 * 1024

    class NotReady : IOException("the session is still starting")

    /** What runs in this app (before the agent has the request), or the check's own answer. */
    sealed class Local {
        object Looking : Local()

        class Downloading(val done: Int, val total: Int, val bytes: Long, val totalBytes: Long) : Local()

        /** The check ended here, without the agent; shown once. [serial]/[notes]/[testing] of the fix found, if any. */
        class Answer(val kind: Kind, val serial: Long = 0, val notes: String = "", val testing: Boolean = false, val detail: String = "") : Local()
    }

    enum class Kind {
        /** No fix published for this OneOS version. */
        NONE_PUBLISHED,

        /** No host answered ([Local.Answer.detail]: the last problem). */
        OFFLINE,

        /** The fix found is the one the start added. */
        ALREADY_STAGED,

        /** The fix found (or a newer one) is applied live already. */
        ALREADY_LIVE,

        /** The fix found has no block for the start scripts or this system's set. */
        NOT_THIS_SYSTEM,

        /** The fix found is a revert to the built-in files: only a start does that. */
        REVERT,

        /** Nothing in the fix may apply while the system runs: it is added at the next start. */
        NEXT_ONLY,

        /** This session's agent does not apply fixes (agent.info apply=0). */
        APPLY_OFF,

        /** The agent has not given this app its folder yet. */
        NOT_READY,

        /** The agent is on another fix request. */
        BUSY,

        /** A file of the fix could not be downloaded ([Local.Answer.detail]). */
        DOWNLOAD_FAILED,

        /** Not enough room on /data for the downloads. */
        NO_SPACE,

        /** The request could not be written ([Local.Answer.detail]). */
        FAILED,
    }

    @Volatile
    var local: Local? = null

    @Volatile
    private var cancelled = false

    @Volatile
    private var running = false

    /** The check or its downloads run in this app now. */
    val localBusy: Boolean get() = running

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ requests to the agent

    /** This app's last request to the agent, while it is not answered. */
    class Asked(val request: LiveAgent.Request, val at: Long, val prevStatus: Long)

    fun asked(ctx: Context): Asked? {
        val p = prefs(ctx)
        val at = p.getLong(KEY_AT, 0L).takeIf { it > 0 } ?: return null
        val request = LiveAgent.Request.entries.firstOrNull { it.word == p.getString(KEY_REQUEST, null) } ?: return null
        return Asked(request, at, p.getLong(KEY_PREV, 0L))
    }

    fun forget(ctx: Context) {
        prefs(ctx).edit().remove(KEY_AT).remove(KEY_REQUEST).remove(KEY_PREV).apply()
    }

    /** Writes [request] for the agent and remembers it. [NotReady] while the folder is not this app's yet. */
    @Throws(IOException::class)
    fun ask(ctx: Context, request: LiveAgent.Request) {
        if (!GuestAgent.ready()) throw NotReady()
        val prev = GuestAgent.fixStatus()?.second ?: 0L
        GuestAgent.requestFix(request)
        prefs(ctx).edit().putLong(KEY_AT, System.currentTimeMillis()).putString(KEY_REQUEST, request.word).putLong(KEY_PREV, prev).commit()
    }

    /** Where this app's last request stands. */
    sealed class Follow {
        object None : Follow()

        /** Not taken yet; [slow] after [SLOW_MS]. */
        class Waiting(val request: LiveAgent.Request, val slow: Boolean) : Follow()

        /** Never taken: dropped, say so. */
        class NoAnswer(val request: LiveAgent.Request) : Follow()

        /** The agent's answer to it (finished or still working). */
        class Agent(val request: LiveAgent.Request, val status: LiveAgent.FixStatus, val written: Long) : Follow()
    }

    fun follow(ctx: Context, now: Long = System.currentTimeMillis()): Follow {
        val a = asked(ctx) ?: return Follow.None
        val age = now - a.at
        // Asked in the future (a clock step), or so long ago that its answer is no news: the page shows the status.
        if (age < -CLOCK_SLACK_MS || age > RESULT_KEEP_MS) {
            forget(ctx)
            return Follow.None
        }
        // A logs collection holds the agent's loop (up to 15 minutes): the request waits, it is not lost.
        val logsBusy = ShareLogs.job(ctx, now).running
        val giveUp = age > GIVE_UP_MS && !logsBusy
        if (GuestAgent.fixPending()) return if (giveUp) Follow.NoAnswer(a.request) else Follow.Waiting(a.request, age > SLOW_MS)
        // Taken: only a status written for this request counts, not the line it replaced.
        val (status, written) = GuestAgent.fixStatus()?.takeIf { it.second != a.prevStatus && it.second >= a.at - CLOCK_SLACK_MS }
            ?: return if (giveUp) Follow.NoAnswer(a.request) else Follow.Waiting(a.request, age > SLOW_MS)
        // A checked fix answers only "plan": during an apply or undo it is a step on the way, never the answer (the
        // agent writes it only for plan now; an older one also did partway through an apply).
        val step = if (status is LiveAgent.FixStatus.Planned && a.request != LiveAgent.Request.PLAN) LiveAgent.FixStatus.Checking else status
        if (!step.finished && now - written > STALE_MS) return Follow.Agent(a.request, LiveAgent.FixStatus.Failed("OneOS stopped answering"), written)
        return Follow.Agent(a.request, step, written)
    }

    /** The agent is on a fix (anyone's request) now, from its status alone. */
    fun agentWorking(now: Long = System.currentTimeMillis()): Pair<LiveAgent.FixStatus, Long>? =
        GuestAgent.fixStatus()?.takeIf { !it.first.finished && now - it.second in -CLOCK_SLACK_MS..STALE_MS }

    /** Something about fixes runs now: a check here, a request not answered, or the agent's own work. */
    fun busy(ctx: Context): Boolean =
        localBusy || GuestAgent.fixPending() || agentWorking() != null ||
            (follow(ctx) as? Follow.Agent)?.status?.finished == false

    // ------------------------------------------------------------------ the check

    /** Starts "Check for fixes" on a thread of its own; false when one runs already. */
    @Synchronized
    fun check(ctx: Context): Boolean {
        if (running) return false
        running = true
        cancelled = false
        local = Local.Looking
        val app = ctx.applicationContext
        Thread {
            val answer = try {
                run(app)
            } catch (e: Cancelled) {
                null
            } catch (e: Exception) {
                GuestAgent.clearFixDownloads()
                Local.Answer(Kind.FAILED, detail = e.message ?: e.javaClass.simpleName)
            }
            local = if (cancelled) null else answer
            running = false
        }.apply { name = "oneos-live-fix" }.start()
        return true
    }

    /** Stops the check; what it downloaded goes. */
    fun cancel() {
        cancelled = true
    }

    private class Cancelled : IOException("cancelled")

    private fun checkCancel() {
        if (cancelled) throw Cancelled()
    }

    /** The check itself; null when it handed the fix to the agent (the request is followed from then on). */
    private fun run(ctx: Context): Local.Answer? {
        val info = GuestAgent.fixInfo() ?: return Local.Answer(Kind.NOT_READY)
        val vc = info.versionCode ?: return Local.Answer(Kind.NOT_READY)
        val (envelope, h) = when (val found = find(vc, info.channel)) {
            is Found.Got -> found.bytes to found.hotfix
            is Found.None -> return Local.Answer(Kind.NONE_PUBLISHED)
            is Found.Failed -> return Local.Answer(Kind.OFFLINE, detail = found.why)
        }
        val testing = h.channel == "testing"
        fun answer(kind: Kind, serial: Long = h.serial) = Local.Answer(kind, serial, h.notes, testing)
        val live = maxOf(info.live, GuestAgent.fixLive()?.serial ?: 0L)
        if (live > 0 && h.serial <= live) return answer(Kind.ALREADY_LIVE, live)
        if (info.staged > 0 && h.serial <= info.staged) return answer(Kind.ALREADY_STAGED, info.staged)
        if (h.empty) return answer(Kind.REVERT)
        val blocks = listOfNotNull(h.scripts?.let { Hotfixes.SCRIPTS to it }, info.set?.let { s -> h.sets[s]?.let { s to it } })
        if (blocks.isEmpty()) return answer(Kind.NOT_THIS_SYSTEM)
        // Only what may apply now is downloaded; the rest comes with the next start's setup.
        val files = LinkedHashMap<String, Long>()
        for ((id, block) in blocks) {
            for ((name, f) in block.files) {
                val scope: LiveScope = h.live?.scope(id, name) ?: continue
                if (scope.level == LiveScope.Level.NEXT || LiveScopes.neverLive(name)) continue
                files[f.sha256] = f.bytes
            }
        }
        if (files.isEmpty()) return answer(Kind.NEXT_ONLY)
        if (!info.apply) return answer(Kind.APPLY_OFF)
        if (!GuestAgent.ready()) return answer(Kind.NOT_READY)
        if (GuestAgent.fixPending() || agentWorking() != null) return answer(Kind.BUSY)
        val total = files.values.sum()
        val free = runCatching { File(GuestAgent.DIR).usableSpace }.getOrDefault(0L)
        if (free < total + SPARE_BYTES) return answer(Kind.NO_SPACE)
        GuestAgent.clearFixDownloads()
        try {
            var done = 0
            var bytes = 0L
            for ((sha, size) in files) {
                checkCancel()
                local = Local.Downloading(done, files.size, bytes, total)
                val base = bytes
                val why = download(h, sha, size) { n -> local = Local.Downloading(done, files.size, base + n, total) }
                if (why != null) {
                    GuestAgent.clearFixDownloads()
                    return Local.Answer(Kind.DOWNLOAD_FAILED, h.serial, h.notes, testing, why)
                }
                done++
                bytes += size
            }
            checkCancel()
            GuestAgent.writeRequest(LiveAgent.ENVELOPE_IN, envelope)
            checkCancel()
            ask(ctx, LiveAgent.Request.PLAN)
        } catch (e: Cancelled) {
            GuestAgent.clearFixDownloads()
            return null
        } catch (e: NotReady) {
            GuestAgent.clearFixDownloads()
            return answer(Kind.NOT_READY)
        } catch (e: IOException) {
            GuestAgent.clearFixDownloads()
            return Local.Answer(Kind.FAILED, h.serial, h.notes, testing, e.message ?: e.javaClass.simpleName)
        }
        return null
    }

    private sealed class Found {
        class Got(val bytes: ByteArray, val hotfix: Hotfix) : Found()
        object None : Found()
        class Failed(val why: String) : Found()
    }

    /**
     * Every host of every channel this phone takes, and the highest serial that verifies and is for this version.
     * Not the first answer: a mirror can still serve a fix a revert took back (HotfixStore does the same).
     */
    private fun find(vc: Int, channel: String?): Found {
        val channels = if (channel == "testing") listOf("stable", "testing") else listOf("stable")
        var best: Pair<ByteArray, Hotfix>? = null
        var problem: String? = null
        var missing = 0
        for (ch in channels) {
            for ((label, url) in HotfixHosts.hosts(HotfixHosts.envelopeName(vc, ch))) {
                checkCancel()
                val bytes = try {
                    envelope(url, pageIsMissing = label == "SourceForge")
                } catch (e: Cancelled) {
                    throw e
                } catch (e: IOException) {
                    problem = "$label: ${e.message ?: e.javaClass.simpleName}"
                    continue
                }
                if (bytes == null) {
                    missing++
                    continue
                }
                val h = try {
                    Hotfixes.open(bytes)
                } catch (e: Exception) {
                    problem = "$label: ${e.message ?: e.javaClass.simpleName}"
                    continue
                }
                if (h.app != vc || h.channel != ch) {
                    problem = "$label: not for this OneOS version"
                    continue
                }
                if (best == null || h.serial > best.second.serial) best = bytes to h
            }
        }
        best?.let { return Found.Got(it.first, it.second) }
        return if (problem == null && missing > 0) Found.None else Found.Failed(problem ?: "no answer")
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = CONNECT_MS
        c.readTimeout = READ_MS
        c.instanceFollowRedirects = true
        c.useCaches = false
        c.setRequestProperty("User-Agent", "OneOS-Guest/1")
        return c
    }

    /** The envelope at [url] (null: not published there), at most [Hotfixes.MAX_ENVELOPE] bytes. */
    private fun envelope(url: String, pageIsMissing: Boolean): ByteArray? {
        val c = open(url)
        try {
            val code = c.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            // SourceForge answers a missing file with its download page.
            if (c.contentType.orEmpty().startsWith("text/html")) {
                if (pageIsMissing) return null
                throw IOException("a page instead of the file")
            }
            return c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    checkCancel()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > Hotfixes.MAX_ENVELOPE) throw IOException("larger than ${Hotfixes.MAX_ENVELOPE} bytes")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    /**
     * One file of [h] into the requests folder as `in-<sha256>`: from each of the fix's sources in turn, to a
     * temporary name, checked for its size and sha256, then renamed. Null when it is there; else the last problem.
     */
    private fun download(h: Hotfix, sha: String, size: Long, progress: (Long) -> Unit): String? {
        val tmp = GuestAgent.downloadTmp(sha)
        var problem = "no source for it"
        for (source in h.sources) {
            val url = HotfixHosts.fileUrl(source, sha) ?: continue
            checkCancel()
            tmp.delete()
            val why = try {
                fetchTo(url, tmp, sha, size, progress)
            } catch (e: Cancelled) {
                tmp.delete()
                throw e
            } catch (e: IOException) {
                e.message ?: e.javaClass.simpleName
            }
            if (why == null) {
                if (tmp.renameTo(File(GuestAgent.DIR, LiveAgent.fileIn(sha)))) return null
                problem = "could not keep the file"
            } else {
                problem = why
            }
            tmp.delete()
        }
        return problem
    }

    private fun fetchTo(url: String, target: File, sha: String, size: Long, progress: (Long) -> Unit): String? {
        val c = open(url)
        try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) return "HTTP $code"
            if (c.contentType.orEmpty().startsWith("text/html")) return "a page instead of the file"
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var shown = 0L
            c.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        checkCancel()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > size) return "larger than the fix says"
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        if (total - shown >= 256 * 1024) {
                            shown = total
                            progress(total)
                        }
                    }
                    out.fd.sync()
                }
            }
            if (total != size) return "incomplete ($total of $size bytes)"
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != sha) return "the file does not match the fix"
            progress(total)
            return null
        } finally {
            c.disconnect()
        }
    }
}
