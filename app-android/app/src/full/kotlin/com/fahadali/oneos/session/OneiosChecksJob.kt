package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.OneiosCheck
import com.fahadali.oneos.core.model.OneiosCheckOutcome
import com.fahadali.oneos.core.model.OneiosCheckResult
import com.fahadali.oneos.core.model.OneiosChecks
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.RootShell
import java.io.File

/**
 * The hardware checks of the iOS 27 (OneiOS) system (docs/oneios.md, "Hardware
 * checks"): each is one `check <id>` of `oneios_root.sh`, which runs a tool of
 * the staged runtime beside One UI under a time limit of root's own. Nothing
 * here starts a session.
 *
 * The app keeps a limit of its own a little past root's. When that ends the
 * root command, or the owner stops it, `uncheck <id>` runs the put-back step
 * again (the tool and its helpers ended, the backlight and the light sensor as
 * they were).
 */
object OneiosChecksJob : BackgroundJob<OneiosChecksJob.State>(State(), "oneos-oneios-checks") {
    data class Row(
        val result: OneiosCheckResult? = null,
        val output: List<String> = emptyList(),
        /** The picture a camera check wrote, copied into the app's cache. */
        val picture: File? = null,
        val pictureProblem: String? = null,
    )

    data class State(
        /** Reading what is staged. */
        val checking: Boolean = false,
        /** The check that runs now. */
        val running: String? = null,
        /** The checks still to run after it. */
        val queued: List<String> = emptyList(),
        val rows: Map<String, Row> = emptyMap(),
        /** What root last reported; null until the first read. */
        val status: OneiosStatus? = null,
        /** Why nothing could be read or run (no root, an open session). */
        val problem: String? = null,
        /** The running check's latest output line as root passes it on (once a second), and how many came so far. */
        val liveLine: String? = null,
        val liveLines: Int = 0,
        /** When the running check started ([android.os.SystemClock.elapsedRealtime]); 0 when none runs. */
        val startedAt: Long = 0,
    ) {
        val busy: Boolean get() = checking || running != null
    }

    @Volatile private var cancelled = false

    @Volatile private var shell: RootShell? = null

    fun canStart(): Boolean = !state.busy && OneiosJob.canStart() && !OneiosToolJob.state.busy

    /** Stops the running check (its put-back step still runs) and leaves the rest. */
    fun cancel() {
        cancelled = true
        shell?.cancel()
    }

    /** Read only: which runtime is staged, whether a session is open. */
    fun refresh(ctx: Context) {
        if (!canStart()) return
        val app = ctx.applicationContext
        update(state.copy(checking = true, problem = null))
        executor.execute {
            val (status, problem) = readStatus(app)
            update(state.copy(checking = false, status = status ?: state.status, problem = problem))
        }
    }

    private fun readStatus(app: Context): Pair<OneiosStatus?, String?> = try {
        val a = OneiosRootRunner.run(app, OneiosRoot.Verb.STATUS, limitMs = 180_000, trackShell = { shell = it })
        if (a.ok) OneiosStatus.parse(a.reply.results) to null else null to a.problem
    } catch (e: Exception) {
        null to OneiosFailure.cause(e)
    }

    /**
     * Runs [ids] in order. [skip] names the ones whose condition is not met
     * (Bluetooth on, adaptive brightness on) with the reason: they are marked
     * skipped and not run.
     */
    fun run(ctx: Context, ids: List<String>, skip: Map<String, String> = emptyMap()) {
        val checks = ids.mapNotNull(OneiosChecks::byId)
        if (checks.isEmpty() || !canStart()) return
        val app = ctx.applicationContext
        cancelled = false
        update(state.copy(running = checks.first().id, queued = checks.drop(1).map { it.id }, problem = null,
            rows = state.rows - checks.map { it.id }.toSet()))
        executor.execute {
            // The staged script is this build's after a status (which may install it), and the runtime is known.
            val (status, problem) = readStatus(app)
            if (status == null || status.runtime == null || status.sessionOpen || status.sessionReturning) {
                val why = problem ?: if (status?.sessionOpen == true || status?.sessionReturning == true) "An iOS session is open: the checks only run beside One UI." else "No OneiOS runtime is staged."
                update(state.copy(running = null, queued = emptyList(), status = status ?: state.status, problem = why))
                return@execute
            }
            update(state.copy(status = status))
            for ((i, check) in checks.withIndex()) {
                val rest = checks.drop(i + 1).map { it.id }
                update(state.copy(running = check.id, queued = rest, liveLine = null, liveLines = 0, startedAt = android.os.SystemClock.elapsedRealtime()))
                val row = when {
                    cancelled -> Row(OneiosChecks.skipped("Not run: stopped"))
                    skip[check.id] != null -> Row(OneiosChecks.skipped(skip.getValue(check.id)))
                    else -> one(app, check)
                }
                update(state.copy(rows = state.rows + (check.id to row)))
            }
            update(state.copy(running = null, queued = emptyList(), liveLine = null, liveLines = 0, startedAt = 0))
        }
    }

    private fun one(app: Context, check: OneiosCheck): Row {
        // Root ends the tool at the check's limit, then 2 s to SIGKILL and its put-back step; this is the backstop.
        val limitMs = (check.limitSeconds + 20) * 1000L
        val a = try {
            // The tool's lines as root passes them on: the screen shows the latest, at most twice a second.
            var shown = 0L
            OneiosRootRunner.runWithStageRefresh(
                app = app,
                verb = OneiosRoot.Verb.CHECK,
                args = listOf(check.id),
                limitMs = limitMs,
                maxLines = MAX_LINES,
                maxLine = MAX_LINE,
                trackShell = { shell = it },
                onLine = { line, _, n ->
                    if (line.startsWith("| ")) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - shown >= 500) {
                            shown = now
                            update(state.copy(liveLine = line.removePrefix("| ").trim().take(200).ifEmpty { null } ?: state.liveLine, liveLines = n))
                        }
                    }
                },
            ) ?: return Row(OneiosChecks.skipped("OneiOS is not set up on this phone."))
        } catch (e: Exception) {
            return Row(OneiosCheckResult(OneiosCheckOutcome.FAIL, OneiosFailure.cause(e)))
        }
        val run = if (a.ok) OneiosChecks.parseRun(check.id, a.reply.results, a.lines) else null
        val output = run?.output ?: a.lines.map { it.removePrefix("| ") }
        if (run == null) {
            // Root's command ended without a result: stopped here, killed by the backstop, or refused.
            val refused = a.reply.refused
            val restoreIssue = if (refused == null) putBack(app, check) else null
            val result = when {
                refused != null -> OneiosChecks.skipped(refused)
                restoreIssue != null -> {
                    cancelled = true // Do not continue the batch after a failed restore.
                    OneiosCheckResult(OneiosCheckOutcome.FAIL, "${a.problem}\nRestoring the phone failed: $restoreIssue",
                        "Check the phone settings in One UI before running another check.")
                }
                a.end.cancelled || cancelled -> OneiosChecks.skipped("Stopped by you; what the tool changed was put back")
                a.end.killed -> OneiosCheckResult(OneiosCheckOutcome.FAIL, "Root did not answer within ${limitMs / 1000} s; the tool was ended and what it changed was put back")
                a.ok -> OneiosCheckResult(OneiosCheckOutcome.FAIL, "Root returned no result for ${check.title}.")
                else -> OneiosCheckResult(OneiosCheckOutcome.FAIL, a.problem)
            }
            return Row(result, output)
        }
        val result = OneiosChecks.classify(check, run)
        val picture = if (check.picture && result.outcome == OneiosCheckOutcome.PASS) runCatching { picture(app, check) } else null
        return Row(result, output + a.reply.infos, picture?.getOrNull(), picture?.exceptionOrNull()?.let(OneiosFailure::cause))
    }

    private fun putBack(app: Context, check: OneiosCheck): String? = try {
        // This shell is separate from the cancellable check. Never clear a pending Stop.
        val restore = OneiosRootRunner.run(app, OneiosRoot.Verb.UNCHECK, listOf(check.id), limitMs = 30_000)
        if (restore.ok) null else restore.problem
    } catch (e: Exception) {
        OneiosFailure.cause(e)
    }

    /** The PNG of a camera check: base64 from root, checked by size, SHA-256 and its first bytes. */
    private fun picture(app: Context, check: OneiosCheck): File {
        val a = OneiosRootRunner.runWithStageRefresh(
            app = app, verb = OneiosRoot.Verb.CHECKFILE, args = listOf(check.id), limitMs = 60_000,
            maxLines = MAX_LINES, maxLine = MAX_LINE, trackShell = { shell = it },
        ) ?: error("OneiOS is not set up on this phone.")
        check(a.ok) { a.problem }
        val w = a.reply.results.firstOrNull { it.startsWith("file ${check.id} ") }?.split(' ') ?: error("No camera preview was returned.")
        val text = a.lines.filter { it.startsWith("| ") }.joinToString("") { it.removePrefix("| ").trim() }
        val bytes = android.util.Base64.decode(text, android.util.Base64.DEFAULT)
        check(bytes.size.toString() == w.getOrNull(2) && Hashes.sha256(bytes) == w.getOrNull(3)) { "The preview size or checksum did not match." }
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        check(bytes.size >= 8 && bytes.copyOfRange(0, 4).contentEquals(png)) { "Invalid camera preview format." }
        val dir = File(app.cacheDir, "oneios-checks").apply { mkdirs() }
        return File(dir, "${check.id}.png").also { it.writeBytes(bytes) }
    }

    /** Every check's log in one text. */
    fun report(header: List<String>): String {
        val s = state
        return OneiosChecks.report(header, OneiosChecks.ALL.map { c -> Triple(c, s.rows[c.id]?.result, s.rows[c.id]?.output.orEmpty()) })
    }

    // A picture in base64 is the longest answer: 8 MiB in 76-character lines.
    private const val MAX_LINES = 160_000
    private const val MAX_LINE = 2000
}
