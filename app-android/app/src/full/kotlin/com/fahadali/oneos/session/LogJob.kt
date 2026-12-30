package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.content.Context
import com.fahadali.oneos.core.model.SuState
import com.fahadali.oneos.core.root.LogBundle
import com.fahadali.oneos.core.root.ReturnOutcome
import com.fahadali.oneos.core.root.RootProbeRunner
import com.fahadali.oneos.core.root.RootScript
import com.fahadali.oneos.core.root.StageStatus
import com.fahadali.oneos.core.root.SuProbe
import com.fahadali.oneos.probe.ProbeSession
import com.fahadali.oneos.ui.FindingsActivity
import java.io.File

/**
 * Last session (AA19, AA20): Collect logs runs the read-only list
 * assets/logs/collect.list as root. Every line is redacted as it arrives
 * (LogRules' drop tags, Redactor's masks, the saved Wi-Fi names learned first
 * and kept in memory only) before it reaches the app's cache; recordings and
 * screenshots are never taken. Then `oneos-logs-<session>.zip` is built in
 * cache/logs/ for Share or Save. Restore One UI's settings runs the root
 * script's `recover` after a session that never returned.
 */
object LogJob : BackgroundJob<LogJob.State>(State(), "oneos-logs") {
    enum class Phase { IDLE, RUNNING, DONE, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val detail: String? = null,
        val message: String? = null,
        val outcome: ReturnOutcome? = null,
        val zip: File? = null,
        val status: StageStatus? = null,
        val recovered: String? = null,
        /** Started by itself after a return (Readiness), not from Last session. */
        val auto: Boolean = false,
        /** The session these logs are of. */
        val sessionId: String? = null,
        /** [recover] runs (Restore One UI's settings), not a collection. */
        val recovering: Boolean = false,
        /** The last [recover] did not restore (its reason is [message]); Last session says so in the restore card. */
        val restoreFailed: Boolean = false,
        /** [skip] was tapped and the collection is ending: the pages say so at once (the stop itself takes a moment). */
        val stopping: Boolean = false,
    ) {
        val busy: Boolean get() = phase == Phase.RUNNING
    }

    private val collect = ReadOnlyRun(ReadOnlyRun.COLLECT_LIST, "log-lists")

    fun logsDir(ctx: Context) = FindingsActivity.logsDir(ctx)

    fun latestZip(ctx: Context): File? =
        logsDir(ctx).listFiles { f -> f.isFile && f.name.startsWith("oneos-logs-") && f.name.endsWith(".zip") }?.maxByOrNull { it.lastModified() }

    @Volatile private var skipping = false

    /**
     * Stops a collection that runs (owner, 11-08: "these session logs take ages"). Nothing is
     * saved for that session and it is not collected by itself again; Last session can still
     * collect it until the next switch rotates the capture. Not for a restore.
     */
    fun skip() {
        if (!state.busy || state.recovering || state.stopping) return
        skipping = true
        change { it.copy(detail = AppText.get(R.string.job_logs_stopping), stopping = true) }
        collect.cancel()
    }

    /** A change to the running state: [skip] (main thread) and the collection's progress (its own thread) do not overwrite each other. */
    @Synchronized private fun change(f: (State) -> State) = update(f(state))

    /** The end of a skipped collection: nothing kept, and not collected by itself again. */
    private fun skipped(app: Context) {
        val launch = SessionPrefs.lastLaunch(app)
        val sid = launch?.sessionId ?: "unknown"
        runCatching { File(logsDir(app), LogBundle.name(sid)).deleteRecursively() }
        if (launch != null) SessionPrefs.setLogsCollected(app, launch.sessionId)
        update(State(Phase.IDLE, message = AppText.get(R.string.job_logs_skipped), sessionId = sid))
    }

    /** [auto]: Readiness started it after a return (no dialog: read-only, redacted, kept on the phone until shared). */
    fun start(ctx: Context, auto: Boolean = false) {
        if (state.busy || StageCheck.state.busy || PrepareJob.state.busy || LaunchJob.state.busy) return
        val app = ctx.applicationContext
        skipping = false
        update(State(Phase.RUNNING, AppText.get(R.string.job_prepare_checking_root), auto = auto, sessionId = SessionPrefs.lastLaunch(app)?.sessionId))
        executor.execute {
            runCatching { run(app) }.exceptionOrNull()?.let { e ->
                // A collection cut by Skip is a skipped one, whatever the cut made it throw.
                if (skipping) runCatching { skipped(app) }.onFailure { update(State(Phase.IDLE, message = AppText.get(R.string.job_logs_skipped))) }
                else update(state.copy(phase = Phase.FAILED, detail = null, message = e.message ?: e.javaClass.simpleName))
            }
        }
    }

    /** [onDone]: on the main thread once the restore ran, true when root said OK (0.5.59: the screen that asked carries on). */
    fun recover(ctx: Context, onDone: ((Boolean) -> Unit)? = null) {
        if (state.busy) return
        val app = ctx.applicationContext
        update(state.copy(phase = Phase.RUNNING, detail = AppText.get(R.string.job_logs_restoring), recovering = true, restoreFailed = false))
        executor.execute {
            val r = runCatching {
                val su = SuProbe.runId()
                check(su.state == SuState.GRANTED) { ProbeSession.suText(app, su) }
                RootVerbs.run(app, RootScript.Verb.RECOVER, emptyList(), silenceMs = 5 * 60_000L)
            }
            val reply = r.getOrNull()
            val status = runCatching { StageCheck.readStatus(app) }.getOrNull()
            status?.let(::refreshCheck)
            update(
                state.copy(
                    phase = if (reply?.ok == true) Phase.DONE else Phase.FAILED,
                    detail = null,
                    recovering = false,
                    restoreFailed = reply?.ok != true,
                    status = status ?: state.status,
                    recovered = reply?.reply?.ok,
                    message = when {
                        reply == null -> r.exceptionOrNull()?.message
                        reply.ok -> AppText.get(R.string.job_logs_oneui_settings, reply.reply.ok?.removePrefix("recover "))
                        else -> AppText.get(R.string.job_logs_restore_failed, reply.problem)
                    },
                ),
            )
            if (onDone != null) {
                val ok = reply?.ok == true
                android.os.Handler(android.os.Looper.getMainLooper()).post { onDone(ok) }
            }
        }
    }

    /** The stage read again after a restore or a collection: Home and Switch go by it (the rest of the last check stays). */
    private fun refreshCheck(status: StageStatus) {
        StageCheck.state.result?.let { StageCheck.publish(it.copy(status = status)) }
    }

    private fun run(app: Context) {
        val su = SuProbe.runId()
        check(su.state == SuState.GRANTED) { ProbeSession.suText(app, su) }
        val launch = SessionPrefs.lastLaunch(app)
        val sid = launch?.sessionId ?: "unknown"
        val root = logsDir(app).apply { mkdirs() }
        val name = LogBundle.name(sid)
        // (0.4.42) Only the newest bundle is kept: every earlier one (its zip and its unpacked
        // folder, 200-300 MB each on the owner's Fold) goes before collecting. The newest keeps its
        // folder: Send and the log preview read report.json and the checklist from it.
        root.listFiles { f -> f.name.startsWith("oneos-logs-") && f.name != name && f.name != "$name.zip" }
            ?.forEach { it.deleteRecursively() }
        val folder = File(root, name)
        File(root, "$name.zip").delete()
        val b = collect.bundled(app)
        // 12-20: the collection itself is LogCollect (no Context), shared with the host CLI that shares logs from
        // inside the running system; this keeps the app's parts: Skip, the progress line, the fix's hotfix.txt.
        val result = LogCollect.run(
            b.listText, b.runnerText, File(app.filesDir, "log-lists"), folder,
            LogCollect.Meta(ProbeSession.appInfo(app), sid, launch?.profileId, launch?.imageId, launch?.dryRun == true),
            RootProbeRunner.SU,
            onProgress = { n, total, id ->
                change { if (it.stopping) it else it.copy(detail = AppText.get(R.string.job_logs_collecting, n, total, id)) }
            },
            cancelled = { skipping },
            runner = collect,
            extra = { sink, outcome ->
                // 12-20, OneOS fixes (docs/hotfix-spec.md): a session that launched with a fix and failed to start turns
                // that fix off for this phone (HotfixNotice; mostly decided already by Readiness from the return logs
                // alone, then this only reads that decision). Then hotfix.txt: the fix state, through the same
                // redaction as every entry.
                val turnedOff = HotfixNotice.afterSession(app, launch, outcome, LogCollect.text(folder, "stage/", "_auto_return.log"))
                runCatching { sink("hotfix.txt").use { it.write(HotfixNotice.logText(app, turnedOff).toByteArray(Charsets.UTF_8)) } }
                emptyList()
            },
        )
        if (result == null || skipping) {
            skipped(app)
            return
        }
        val zip = result.zip
        val outcome = result.outcome
        if (launch != null) SessionPrefs.setLogsCollected(app, launch.sessionId, outcome.kind.name, outcome.afterSeconds)
        update(state.copy(detail = AppText.get(R.string.job_logs_reading_stage)))
        val status = runCatching { StageCheck.readStatus(app) }.getOrNull()
        status?.let(::refreshCheck)
        update(
            State(
                Phase.DONE, outcome = outcome, zip = zip, status = status, auto = state.auto, sessionId = sid,
                message = AppText.get(R.string.job_logs_done, result.redactions, result.droppedLines),
            ),
        )
    }
}
