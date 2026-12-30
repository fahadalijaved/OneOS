package com.fahadali.oneos.session

import android.content.Context
import android.os.SystemClock
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.root.HotfixRevert
import com.fahadali.oneos.core.root.OutcomeKind
import com.fahadali.oneos.core.root.ReturnOutcome
import com.fahadali.oneos.core.root.ReturnOutcomes
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The auto-revert of a OneOS fix after a failed start (docs/hotfix-spec.md, 12-20). The decision is
 * [HotfixRevert.decide]; this keeps which session it was made for and Home's one-time notice, in the
 * app-private prefs `hotfix_revert`. Never throws to its callers: a log save must not fail because of a fix.
 *
 * Two places decide, once per session: [checkPending] from Readiness right after the return, reading only the
 * return logs (review 12-20: with the decision only inside a full log save, "Save logs after each session" off,
 * Skip, or a save that failed never turned a broken fix off), and [LogJob] when it collects the logs anyway.
 * The fix blamed is the one the session launched with ([SessionPrefs.Launch.hotfixSerial]), never the one a
 * later setup staged.
 */
object HotfixNotice {
    private const val PREFS = "hotfix_revert"
    private const val HANDLED = "handled_session"
    private const val HANDLED_SERIAL = "handled_serial"
    private const val NOTICE = "notice_serial"

    /** The session whose live-fix journal and state were read (12-20, docs/guest-live-spec.md 3.5): once per session. */
    private const val LIVE_HANDLED = "live_handled_session"

    /** The return logs only: boot reason, the session record, the watcher and switch logs (assets/logs/return.list). */
    private val returnLogs = ReadOnlyRun("logs/return.list", "return-read")
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "oneos-hotfix-revert") }
    private val reading = AtomicBoolean(false)

    /** The session read last in this process and when (a failed read is tried again after [RETRY_MS]). */
    @Volatile private var triedFor: String? = null
    @Volatile private var triedAt = 0L
    private const val RETRY_MS = 2 * 60_000L

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * After [launch]'s return logs were read: marks the fix that session launched with bad when it failed to start;
     * the serial turned off for that session (also when an earlier call decided it), or null. [autoReturn]: the
     * watcher's log when it was read (a soft restart before the end means the system had started: guest-live-spec.md
     * section 8).
     */
    @Synchronized
    fun afterSession(ctx: Context, launch: SessionPrefs.Launch?, outcome: ReturnOutcome, autoReturn: String? = null): Long? = runCatching {
        val l = launch ?: return null
        val sid = l.sessionId
        val prefs = p(ctx)
        if (prefs.getString(HANDLED, null) == sid) {
            return if (prefs.contains(HANDLED_SERIAL)) prefs.getLong(HANDLED_SERIAL, 0L) else null
        }
        val d = HotfixRevert.decide(
            activeSerial = l.hotfixSerial,
            sessionId = sid,
            handledSession = prefs.getString(HANDLED, null),
            kind = outcome.kind,
            afterSeconds = outcome.afterSeconds,
            launchWallMs = l.wallMs.takeIf { it > 0 },
            bootWallMs = System.currentTimeMillis() - SystemClock.elapsedRealtime(),
            softRestarted = HotfixRevert.softRestarted(autoReturn),
        )
        // Decided once per session, fix or not: collecting the same session's logs again from Last session (perhaps
        // after a new setup staged another fix) must not mark anything.
        val edit = prefs.edit().putString(HANDLED, sid).remove(HANDLED_SERIAL)
        if (d != null) {
            HotfixStore.markBad(ctx, d.serial, d.reason)
            edit.putLong(NOTICE, d.serial).putLong(HANDLED_SERIAL, d.serial)
        }
        edit.commit()
        d?.serial
    }.getOrNull()

    /**
     * After [launch]'s return logs and its live-fix files were read (spec 3.5): imports the agent's state (the fixes it
     * turned off and the ones it applied; never "highest seen"), then turns off each fix applied live that the session's
     * end points at ([HotfixRevert.decideLive]). Never the staged fix: [afterSession] judges that one. Once per session.
     */
    @Synchronized
    fun afterLive(ctx: Context, launch: SessionPrefs.Launch?, read: ReturnRead) {
        runCatching {
            val l = launch ?: return
            val prefs = p(ctx)
            if (prefs.getString(LIVE_HANDLED, null) == l.sessionId) return
            HotfixStore.importLive(ctx, read.liveState)
            val bootWall = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            val endEpoch = if (read.outcome.kind == OutcomeKind.HARD_RESET) bootWall / 1000 else HotfixRevert.returnEpoch(read.autoReturn)
            val decisions = HotfixRevert.decideLive(
                read.journal, read.outcome.kind, endEpoch, HotfixRevert.softRebootFailed(read.autoReturn), l.hotfixSerial,
            )
            val edit = prefs.edit().putString(LIVE_HANDLED, l.sessionId)
            for (d in decisions) {
                if (HotfixStore.isBad(ctx, d.serial)) continue
                HotfixStore.markBad(ctx, d.serial, "${d.reason} (session ${l.sessionId})")
                edit.putLong(NOTICE, d.serial)
            }
            edit.commit()
        }.onFailure { android.util.Log.w("OneOS", "live fix check: ${it.message}") }
    }

    /** The session's live-fix files are still to be read: it could have had live fixes and was not judged yet. */
    private fun livePending(ctx: Context, launch: SessionPrefs.Launch): Boolean =
        launch.liveFixes && p(ctx).getString(LIVE_HANDLED, null) != launch.sessionId

    /** Something about [launch] is still to be judged from its return logs: its staged fix, or its live fixes. */
    private fun pending(ctx: Context, launch: SessionPrefs.Launch): Boolean =
        (launch.hotfixSerial != null && p(ctx).getString(HANDLED, null) != launch.sessionId) || livePending(ctx, launch)

    /**
     * Readiness, once a check finished with root after a return: when the session launched with a fix (or could take
     * fixes while it ran) and is not decided yet, reads its return logs as root (read-only, a few small files) on a
     * thread of its own and decides. Other sessions read nothing. [onDecided] runs on that thread when a fix was
     * turned off.
     */
    fun checkPending(ctx: Context, onDecided: () -> Unit = {}) {
        runCatching {
            val app = ctx.applicationContext
            val launch = SessionPrefs.lastLaunch(app) ?: return
            if (!launch.endedSince() || !pending(app, launch)) return
            val now = SystemClock.elapsedRealtime()
            if (triedFor == launch.sessionId && now - triedAt < RETRY_MS) return
            if (!reading.compareAndSet(false, true)) return
            triedFor = launch.sessionId
            triedAt = now
            executor.execute {
                try {
                    if (judge(app, launch)) runCatching(onDecided)
                } catch (e: Throwable) {
                    android.util.Log.w("OneOS", "hotfix revert check: ${e.message}")
                } finally {
                    reading.set(false)
                }
            }
        }.onFailure { android.util.Log.w("OneOS", "hotfix revert check not started: ${it.message}") }
    }

    /**
     * LaunchJob, before its gates (12-20: a fix the last session's failure turns off is then no longer the one this
     * start uses or adds) and so before root's launch clears `$STAGE/live` (oneos_switch.sh): the last session is
     * judged and its live-fix state imported now if Readiness has not yet (spec 3.5: "LaunchJob imports live state
     * before a launch"). Blocks for a few seconds at most (the return list's own limits); never throws, never stops
     * the launch.
     */
    fun beforeLaunch(ctx: Context) {
        runCatching {
            val app = ctx.applicationContext
            val launch = SessionPrefs.lastLaunch(app) ?: return
            if (!launch.endedSince() || !pending(app, launch)) return
            // Readiness's read may be running: wait for it a little rather than reading twice.
            val until = SystemClock.elapsedRealtime() + 20_000L
            while (!reading.compareAndSet(false, true)) {
                if (SystemClock.elapsedRealtime() > until) return
                Thread.sleep(250)
            }
            try {
                if (pending(app, launch)) judge(app, launch)
            } finally {
                reading.set(false)
            }
        }.onFailure { android.util.Log.w("OneOS", "live fix import before launch: ${it.message}") }
    }

    /** Reads and decides for [launch]; true when a fix was turned off. */
    private fun judge(app: Context, launch: SessionPrefs.Launch): Boolean {
        val read = readReturn(app) ?: return false
        // The logs may belong to a later launch by now (a switch while this read ran): decide only for its own.
        if (SessionPrefs.lastLaunch(app)?.sessionId != launch.sessionId) return false
        val before = p(app).getLong(NOTICE, -1L)
        val stagedPending = launch.hotfixSerial != null && p(app).getString(HANDLED, null) != launch.sessionId
        val staged = if (stagedPending) afterSession(app, launch, read.outcome, read.autoReturn) else null
        if (launch.liveFixes) afterLive(app, launch, read)
        return staged != null || p(app).getLong(NOTICE, -1L) != before
    }

    /** What the return list read: how the session ended, the watcher's log, the live-fix journal and state. */
    class ReturnRead(val outcome: ReturnOutcome, val autoReturn: String?, val journal: String?, val liveState: String?)

    /** The return logs alone (as LogJob reads them), plus the live-fix files; null when root did not answer. */
    private fun readReturn(app: Context): ReturnRead? {
        val dir = File(app.cacheDir, "return-read").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val out = returnLogs.run(app, returnLogs.fileSink(dir))
            if (out.stopped) return null
            fun text(prefix: String, suffix: String): String? = LogCollect.text(dir, prefix, suffix)
            val bootReason = ReturnOutcomes.currentBootReason(text("boot/", "reason.txt"), text("stage/", "current.json"))
            val auto = text("stage/", "_auto_return.log")
            return ReturnRead(
                ReturnOutcomes.parse(auto, text("stage/", "_takeover_app.log"), bootReason),
                auto,
                text("live/", "journal.txt"),
                text("live/", "state.json"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /** hotfix.txt of the log bundle: [HotfixStore.status], and the fix this collection turned off. */
    fun logText(ctx: Context, turnedOff: Long?): String = buildString {
        if (turnedOff != null) append("Turned off after this session (failed start): serial $turnedOff\n")
        append(runCatching { HotfixStore.status(ctx) }.getOrElse { "status not readable: ${it.javaClass.simpleName}" })
        if (isNotEmpty() && last() != '\n') append('\n')
    }

    /** Home's redraw: the notice once, then never again for that fix (taken before it shows, so a redraw cannot repeat it). */
    fun show(activity: android.app.Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val prefs = p(activity)
        if (!prefs.contains(NOTICE)) return
        prefs.edit().remove(NOTICE).apply()
        AlertDialog.Builder(activity)
            .setTitle(R.string.hotfix_notice_title)
            .setMessage(R.string.hotfix_notice_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
