package com.fahadali.oneos.guest

import com.fahadali.oneos.core.model.LiveAgent
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The session's guest agent (switcher/assets/guest_agent.sh, docs/guest-live-spec.md section 2): a root loop on
 * One UI's side that takes this app's requests while the system runs. Share logs asks it for this session's logs
 * (or the previous session's), and it hands back the same redacted `oneos-logs-*.zip` the OneOS app makes after
 * a return, so the logs can be sent without going back.
 *
 * - [INFO]: written by the agent when it starts, `key=value` words (`v=1 sid=.. vc=.. logs=1 fix=off apply=0 ..`).
 *   No file means a OneOS too old for this (or the agent is off), and Share logs is hidden.
 * - [DIR]: the requests folder, the guest's /data/oneos_guest_agent. The agent makes it root's, then gives it to
 *   this app's uid (as bring_watch does), so only this app and root can write there. A request is one word in
 *   [LOGS_REQUEST], written to a temporary name and renamed so the agent never reads half of it.
 * - [LOGS_STATUS]: the agent's answer, in its own root-owned folder (a link planted here cannot redirect its
 *   writes): `collecting N/M`, `done <zip name> <bytes>` or `failed <reason>`. The zip itself arrives in [DIR],
 *   already owned by this app.
 *
 * - Live fixes (guest-live-spec 3.6 and 3.7, [LiveAgent] reads the agent's files): agent.info's `fix`, `apply`,
 *   `soft`, `live` words ([fixInfo]); the downloads (`in-envelope`, `in-<sha256>`) and one word in fix.req
 *   ([requestFix]); the answers fix.status, fix.plan and fix.live in the same root-owned folder as logs.status.
 *
 * No root and no Android classes here: plain files, readable by this app's uid.
 */
object GuestAgent {
    const val DIR = "/data/oneos_guest_agent"
    const val STATE_DIR = "/data/oneos_bootui/agent"
    const val INFO = "$STATE_DIR/agent.info"
    const val LOGS_STATUS = "$STATE_DIR/logs.status"
    const val LOGS_REQUEST = "logs.req"

    /** What can be asked for; [word] is the request file's content (at most 8 bytes, the agent's limit). */
    enum class Mode(val word: String) {
        SHORT("short"),
        FULL("full"),
        PREV("prev"),
        ;

        companion object {
            fun byWord(word: String?): Mode? = entries.firstOrNull { it.word == word }
        }
    }

    /** The names the agent hands over: what the OneOS app and the reports bot use (reports/tgbot.py LOGS). */
    val ZIP_NAME = Regex("^oneos-logs-[A-Za-z0-9-]{4,60}\\.zip$")

    /** agent.info as key -> value, or null when there is none (or it is not a small plain file). */
    fun info(): Map<String, String>? =
        runCatching { File(INFO).takeIf { it.isFile && it.length() in 1..4096 }?.readText() }.getOrNull()?.let(::parseInfo)

    /** `key=value` words on any number of lines; anything else is skipped (a newer agent may add more). */
    fun parseInfo(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (word in text.split(Regex("\\s+"))) {
            val k = word.substringBefore('=', "")
            if (k.isEmpty() || !k.all { it.isLetterOrDigit() || it == '_' }) continue
            out.putIfAbsent(k, word.substringAfter('=').take(200))
        }
        return out
    }

    /** Share logs is offered: the agent runs in this session and did not turn logs off (`logs=0`). */
    fun logsOffered(): Boolean = info()?.let { it["logs"] != "0" } == true

    /** The agent gave the requests folder to this app (it can take a few seconds after the system starts). */
    fun ready(): Boolean = File(DIR).let { it.isDirectory && it.canWrite() }

    /** A logs request the agent has not taken yet. */
    fun logsPending(): Boolean = File(DIR, LOGS_REQUEST).isFile

    /** Drops a request the agent never took, so it cannot start minutes later when nobody waits for it. */
    fun cancelLogs() {
        File(DIR, LOGS_REQUEST).delete()
    }

    /** Written to a temporary name and renamed, so the agent never reads half of it. */
    @Throws(IOException::class)
    fun requestLogs(mode: Mode) = writeRequest(LOGS_REQUEST, "${mode.word}\n".toByteArray())

    /**
     * [bytes] as [name] in the requests folder: a temporary name first (never one the agent takes: it reads only
     * its fixed names, `in-envelope` and `in-<sha256>`), synced, then renamed over [name].
     */
    @Throws(IOException::class)
    fun writeRequest(name: String, bytes: ByteArray) {
        val dir = File(DIR)
        val tmp = File(dir, ".$name.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(File(dir, name))) {
            tmp.delete()
            throw IOException("could not create ${File(dir, name)}")
        }
    }

    /** One logs job's progress, from the first line of [LOGS_STATUS]. */
    sealed class LogsStatus {
        class Collecting(val done: Int, val total: Int) : LogsStatus()
        /** A line this app does not know yet (a newer agent): still working. */
        object Working : LogsStatus()
        class Done(val name: String, val bytes: Long) : LogsStatus()
        class Failed(val why: String) : LogsStatus()
    }

    /** [line] blank: null (no answer yet). `failed` takes `failed why` and `failed: why`. */
    fun parseLogsStatus(line: String?): LogsStatus? {
        val l = line?.trim().orEmpty()
        if (l.isEmpty()) return null
        val word = l.substringBefore(' ')
        val rest = l.substringAfter(' ', "").trim()
        return when {
            word == "collecting" -> {
                val n = rest.substringBefore('/').toIntOrNull()
                val m = rest.substringAfter('/', "").toIntOrNull()
                if (n != null && m != null && m > 0 && n in 0..m) LogsStatus.Collecting(n, m) else LogsStatus.Working
            }
            word == "done" -> {
                val name = rest.substringBefore(' ')
                val bytes = rest.substringAfter(' ', "").trim().toLongOrNull() ?: -1L
                if (ZIP_NAME.matches(name)) LogsStatus.Done(name, bytes) else LogsStatus.Failed("the agent named no file")
            }
            l.startsWith("failed") ->
                LogsStatus.Failed(l.removePrefix("failed").removePrefix(":").trim().ifEmpty { "no reason given" }.take(200))
            else -> LogsStatus.Working
        }
    }

    /** The status and when it was written (ms), or null when there is none. */
    fun readLogsStatus(): Pair<LogsStatus, Long>? {
        val f = File(LOGS_STATUS)
        return runCatching {
            if (f.isFile && f.length() <= 4096) parseLogsStatus(f.useLines { it.firstOrNull() })?.let { it to f.lastModified() } else null
        }.getOrNull()
    }

    // ------------------------------------------------------------------ live fixes (guest-live-spec 3.6, 3.7)

    /** The live-fix words of agent.info ([LiveAgent]); null when this session's agent says nothing about fixes. */
    data class FixInfo(
        /** `fix=on`: OneOS fixes are on for this phone ("Use built-in files only" is off). */
        val on: Boolean,
        /** `apply=1`: this agent applies fixes while the system runs (0: off, or a kill switch). */
        val apply: Boolean,
        /** `soft=1`: this session can restart the system's Android in place, so soft-scope fixes apply now. */
        val soft: Boolean,
        /** The OneOS app's versionCode on One UI's side: fixes are published per version. */
        val versionCode: Int?,
        /** `stable` or `testing` ("Get testing fixes early"); null when the launch gave none. */
        val channel: String?,
        /** This system's set id (its fix block), or null (only the start scripts' block applies). */
        val set: String?,
        /** The fix the start added (0: none). */
        val staged: Long,
        /** The fix applied live in this session (0: none). */
        val live: Long,
    )

    private val SET_ID = Regex("^[a-z0-9-]{1,40}$")

    fun parseFixInfo(kv: Map<String, String>): FixInfo? {
        val fix = kv["fix"] ?: return null
        return FixInfo(
            on = fix == "on",
            apply = kv["apply"] == "1",
            soft = kv["soft"] == "1",
            versionCode = kv["vc"]?.toIntOrNull()?.takeIf { it > 0 },
            channel = kv["channel"]?.takeIf { it == "stable" || it == "testing" },
            set = kv["set"]?.takeIf { it != "-" && SET_ID.matches(it) },
            staged = kv["staged"]?.toLongOrNull()?.takeIf { it > 0 } ?: 0L,
            live = kv["live"]?.toLongOrNull()?.takeIf { it > 0 } ?: 0L,
        )
    }

    fun fixInfo(): FixInfo? = info()?.let(::parseFixInfo)

    /** The OneOS fixes screen is offered: the agent runs here and fixes are on for this phone. */
    fun fixesOffered(): Boolean = fixInfo()?.on == true

    private fun small(path: String, max: Int): Pair<String, Long>? = runCatching {
        val f = File(path)
        if (f.isFile && f.length() in 1..max) f.readText() to f.lastModified() else null
    }.getOrNull()

    /** fix.status and when it was written (ms), or null when there is none. */
    fun fixStatus(): Pair<LiveAgent.FixStatus, Long>? =
        small("$STATE_DIR/${LiveAgent.FIX_STATUS}", 4096)?.let { (t, at) -> LiveAgent.parseStatus(t.lineSequence().firstOrNull())?.let { it to at } }

    /** The last checked fix (fix.plan) and when it was written (ms). */
    fun fixPlan(): Pair<LiveAgent.PlanSummary, Long>? =
        small("$STATE_DIR/${LiveAgent.FIX_PLAN}", 64 * 1024)?.let { (t, at) -> LiveAgent.parsePlan(t)?.let { it to at } }

    /** The fix applied while this system runs (fix.live), or null. */
    fun fixLive(): LiveAgent.Live? = small("$STATE_DIR/${LiveAgent.FIX_LIVE}", 4096)?.let { LiveAgent.parseLive(it.first) }

    /** A fix request the agent has not taken yet. */
    fun fixPending(): Boolean = File(DIR, LiveAgent.FIX_REQUEST).exists()

    /** Drops a fix request the agent never took. */
    fun cancelFix() {
        File(DIR, LiveAgent.FIX_REQUEST).delete()
    }

    /** One word in fix.req (`plan`, `apply`, `undo`). */
    @Throws(IOException::class)
    fun requestFix(request: LiveAgent.Request) = writeRequest(LiveAgent.FIX_REQUEST, "${request.word}\n".toByteArray())

    /** A download's temporary name in the requests folder (the agent never takes it). */
    fun downloadTmp(sha256: String): File = File(DIR, ".dl-$sha256")

    /**
     * Downloads the agent did not take (a check that stopped halfway) and this app's temporary files: a new check
     * starts from an empty folder, so the agent copies only what that check downloaded.
     */
    fun clearFixDownloads() {
        File(DIR).listFiles()?.forEach { f ->
            val n = f.name
            if (n == LiveAgent.ENVELOPE_IN || n.startsWith("in-") || n.startsWith(".dl-") || n == ".${LiveAgent.ENVELOPE_IN}.tmp") f.delete()
        }
    }
}
