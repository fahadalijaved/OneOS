package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosConfLint
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.RootShell

/**
 * xnuhost's switches on this phone (docs/oneios.md, "UI (2026-11-25)"): root's `conf` verb, which runs the staged
 * runtime's oneios-tool on root's copy of config/xnuhost.conf. Reads can run alongside other jobs.
 * Writes require One UI and no conflicting OneiOS jobs. Checks only return findings for the submitted draft.
 */
object OneiosConfJob : BackgroundJob<OneiosConfJob.State>(State(), "oneos-oneios-conf") {
    data class State(
        val loading: Boolean = false,
        val writing: Boolean = false,
        /** The staged tool reads the file (`@@RESULT conf tool`); false: a runtime older than `conf`, the plain file. */
        val tool: Boolean = false,
        val loaded: Boolean = false,
        val catalog: OneiosConf.Catalog? = null,
        /** The runtime has no catalog (older than v0.1.31, or its tool has no `switches`). */
        val noCatalog: Boolean = false,
        val show: OneiosConf.Show? = null,
        /** Why the last call did not work, in root's or the app's words; null when it did. */
        val problem: String? = null,
        val saved: OneiosConfLint? = null,
        /** Exact input of a check or refused write, independent of the file root reads back. */
        val draft: OneiosConfLint? = null,
        /** The last operation (load, set, write, ...) and whether it went in. */
        val lastOp: String? = null,
        val lastOk: Boolean = false,
        /** Counts writes that went in, so a screen can say Saved once. */
        val saves: Int = 0,
    ) {
        val busy: Boolean get() = loading || writing
        val groups: List<OneiosConf.Group>
            get() = catalog?.let { c -> show?.let { OneiosConf.groups(c, it) } }.orEmpty()
    }

    @Volatile private var shell: RootShell? = null

    /** Nothing else of the iOS system runs that a write could race (OneiosJob's copy, switch, kernel; a tool flow). */
    fun canWrite(): Boolean {
        val job = OneiosJob.state
        return !state.busy && !job.busy && !OneiosToolJob.state.busy && !OneiosStorageJob.state.busy &&
            job.status?.sessionOpen != true && job.status?.sessionReturning != true
    }

    fun load(ctx: Context) = run(ctx, "load", "", write = false)

    /**
     * Synchronous read-only lookup of `config/xnuhost.conf` for background report/crash builders.
     * Uses cached [state.show] when already loaded; otherwise runs root `conf show` without mutating UI state.
     */
    fun readShowSync(ctx: Context): OneiosConf.Show? {
        state.show?.let { return it }
        val app = ctx.applicationContext
        return runCatching {
            val a = OneiosRootRunner.runWithStageRefresh(
                app = app,
                verb = OneiosRoot.Verb.CONF,
                args = listOf("show"),
                limitMs = 20_000L,
                maxLines = MAX_LINES,
                maxLine = MAX_LINE,
                keepProtocolLines = true,
            ) ?: return null
            OneiosConf.Reply.parse(a.lines).show
        }.getOrNull()
    }

    /** Changes from the Switches screen: the sets in one call, the unsets in another. */
    fun change(ctx: Context, changes: List<OneiosConf.Change>) {
        val puts = changes.filterIsInstance<OneiosConf.Change.Put>()
        val unsets = changes.filterIsInstance<OneiosConf.Change.Unset>()
        if (puts.isEmpty() && unsets.isEmpty()) return
        if (!canWrite()) return
        val app = ctx.applicationContext
        update(state.copy(writing = true, problem = null, draft = null))
        executor.execute {
            try {
                val ok = puts.isEmpty() || call(app, "set", OneiosConf.stdin(puts))
                if (ok && unsets.isNotEmpty()) call(app, "unset", OneiosConf.stdin(unsets))
            } catch (e: IllegalArgumentException) {
                update(state.copy(problem = e.message ?: "Invalid switch", lastOp = "set", lastOk = false))
            } finally {
                update(state.copy(writing = false))
            }
        }
    }

    fun write(ctx: Context, text: String, force: Boolean) = run(ctx, if (force) "write-force" else "write", text, write = true)

    fun check(ctx: Context, text: String) = run(ctx, "check", text, write = false)

    fun restore(ctx: Context) = run(ctx, "restore", "", write = true)

    /**
     * Switches the configured runtime engine (`xnu` vs `ikernel`) in `$STAGE/config/xnuhost.conf` atomically via
     * `oneios_root.sh conf engine`. Selecting [OneiosEngine.IKERNEL] writes `engine=ikernel` and
     * `session-mode=takeover` and removes hosted-XNU RAM reserve/cap overrides; selecting [OneiosEngine.XNU] restores
     * hosted XNU. Refreshes [OneiosJob] status afterwards so every screen reflects the new engine.
     */
    fun setEngine(ctx: Context, engine: OneiosEngine) {
        if (state.busy || !canWrite()) return
        val app = ctx.applicationContext
        update(state.copy(writing = true, problem = null, draft = null))
        executor.execute {
            val ok = call(app, "engine", "${engine.word}\n")
            update(state.copy(writing = false))
            if (ok) {
                OneiosIkernelPrefs.onEngineSet(app, engine)
                OneiosJob.refresh(app)
            }
        }
    }

    /**
     * Switches the iKernel guest OS in `$STAGE/config/xnuhost.conf` via `conf set` / `conf unset`.
     * Selecting iOS (default) unsets `ikernel-os`, `ikernel-root`, and `ikernel-scratch` so iOS 27 boots normally.
     * Selecting macOS (experimental) points iKernel at the separate macOS root and scratch directories.
     * Refreshes [OneiosJob] status afterwards so every screen reflects the active guest OS and readiness.
     */
    fun setGuestOs(ctx: Context, macos: Boolean) {
        if (state.busy || !canWrite()) return
        val app = ctx.applicationContext
        update(state.copy(writing = true, problem = null, draft = null))
        executor.execute {
            val ok = if (macos) {
                val puts = listOf(
                    OneiosConf.Change.Put("ikernel-os", OneiosStatus.GUEST_OS_MACOS),
                    OneiosConf.Change.Put("ikernel-root", OneiosStatus.MACOS_ROOT_PATH),
                    OneiosConf.Change.Put("ikernel-scratch", OneiosStatus.MACOS_SCRATCH_PATH),
                )
                call(app, "set", OneiosConf.stdin(puts))
            } else {
                val unsets = listOf(
                    OneiosConf.Change.Unset("ikernel-os"),
                    OneiosConf.Change.Unset("ikernel-root"),
                    OneiosConf.Change.Unset("ikernel-scratch"),
                )
                call(app, "unset", OneiosConf.stdin(unsets))
            }
            update(state.copy(writing = false))
            if (ok) OneiosJob.refresh(app)
        }
    }

    fun cancel() {
        shell?.cancel()
    }

    private fun run(ctx: Context, op: String, stdin: String, write: Boolean) {
        if (state.busy || (write && !canWrite())) return
        val app = ctx.applicationContext
        val pending = if (op == "load") State(saves = state.saves) else state
        update(pending.copy(loading = !write, writing = write, problem = null, draft = null))
        executor.execute {
            call(app, op, stdin)
            update(state.copy(loading = false, writing = false))
        }
    }

    /** One `conf <op>` as root; the state takes what came back. True when root answered OK. */
    private fun call(app: Context, op: String, stdin: String): Boolean {
        val bytes = stdin.toByteArray(Charsets.UTF_8)
        if (bytes.size > OneiosConf.MAX_TEXT_BYTES) {
            update(state.copy(problem = "The text is over ${OneiosConf.MAX_TEXT_BYTES / 1024} KiB.", lastOp = op, lastOk = false))
            return false
        }
        val a = try {
            OneiosRootRunner.runWithStageRefresh(
                app = app,
                verb = OneiosRoot.Verb.CONF,
                args = listOf(op),
                limitMs = LIMIT_MS,
                stdin = RootShell.Feed { it.write(bytes) },
                maxLines = MAX_LINES,
                maxLine = MAX_LINE,
                keepProtocolLines = true,
                trackShell = { shell = it },
            )
        } catch (e: Exception) {
            update(state.copy(problem = e.message ?: e.javaClass.simpleName, lastOp = op, lastOk = false))
            return false
        }
        if (a == null) {
            update(state.copy(problem = "OneiOS is not set up on this phone.", lastOp = op, lastOk = false))
            return false
        }
        val r = OneiosConf.Reply.parse(a.lines)
        val show = r.show
        val answer = if (op == "check" || !a.ok) r.answer else null
        val catalog = if (op == "load") r.catalog else state.catalog
        // The root script accepts exit 1 from check: validation errors are an ordinary result.
        // A refused write returns both the draft's errors and the *unchanged* file's show.
        val validation = (op == "check" || op == "write") && !answer?.errors.isNullOrEmpty()
        val problem = when {
            !a.ok && !validation -> answer?.error ?: a.problem
            op == "check" && answer?.ok != true && !validation -> answer?.error ?: "Missing conf check result"
            op != "check" && show == null && !validation -> "Missing conf show result"
            else -> null
        }
        val ok = a.ok && problem == null
        update(
            state.copy(
                loaded = state.loaded || show != null,
                tool = if (show != null) r.tool else state.tool,
                catalog = catalog,
                noCatalog = catalog == null,
                show = show ?: state.show,
                saved = if (show != null) OneiosConfLint.saved(show, catalog) else state.saved,
                draft = if (answer != null && (op == "check" || validation))
                    OneiosConfLint(stdin, catalog, answer.errors, answer.warnings) else null,
                problem = problem,
                lastOp = op,
                lastOk = ok,
                saves = state.saves + if (ok && op != "load" && op != "show" && op != "check") 1 else 0,
            ),
        )
        return ok
    }

    private const val LIMIT_MS = 60_000L
    private const val MAX_LINES = 20_000
    private const val MAX_LINE = 262_144
}
