package com.fahadali.oneos.session

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosUpgrade
import com.fahadali.oneos.core.model.OneiosUpgrade.Stage
import com.fahadali.oneos.ui.OneiosUpgradeReports
import com.fahadali.oneos.core.model.OneiosImageChoice
import com.fahadali.oneos.core.model.OneiosKb
import com.fahadali.oneos.core.model.OneiosManifests
import com.fahadali.oneos.core.model.OneiosMessage
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.model.OneiosTool
import com.fahadali.oneos.core.model.OneiosToolFlow
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.OneiosKernelUpdate
import com.fahadali.oneos.core.root.OneiosMakeImage
import com.fahadali.oneos.core.root.OneiosNativeKit
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.OneiosToolPause
import com.fahadali.oneos.core.root.OneiosToolSession
import com.fahadali.oneos.core.root.RootShell

/**
 * The flows OneiOS's Rust tools run on the phone (docs/oneios.md, "oneios-tool in the app"): one
 * `oneios-tool serve` of the staged runtime per flow ([OneiosToolSession], root's `tool work|read`), its requests
 * sent in a fixed order, every line shown as it comes ([OneiosToolFlow]). The tool does the work, the checks and
 * the step decisions, on all cores at nice 10 with its own heat stop; this job only starts it on its own thread,
 * sends the requests, passes on what it says, and ends it: when the flow ends, on Stop (the tool's cancel; the
 * session is ended if the tool does not answer within [CANCEL_WAIT_MS]), and when [OneiosService] stops. A tool
 * that does not end by itself is ended by root's `untool`. A flow stops at the first request that does not end
 * with `ok`, and shows that request's reason ([Flow.showAll]: every request's answer is shown).
 *
 * Pause and Resume: the user's buttons and Android's default network ([OneiosToolPause]) send the tool `pause` and
 * `resume` for the running request; how a download waits, retries and keeps its parts is the tool's. A flow that was
 * running when the app was ended is remembered ([interrupted]); started again, its requests carry `resume` where the
 * tool takes it, so the tool goes on from what it kept.
 *
 * While a flow runs [OneiosService] keeps the app alive (and the CPU awake), as for an import.
 */
object OneiosToolJob : BackgroundJob<OneiosToolJob.State>(State(), "oneos-oneios-tool") {
    private const val S = OneiosSystem.STAGE
    private const val PREFS = "oneios-tool"
    private const val KEY_RUNNING = "running"
    private const val KEY_BUILD = "build"

    /** One request of a flow: the tool's command and its keys (the tool's README). */
    data class Request(val cmd: String, val keys: Map<String, Any?> = emptyMap())

    /** What the app asks the tool for; [mode] is root's `tool` argument (read: allowed during a session). */
    enum class Flow(val mode: String, val requests: List<Request>, val showAll: Boolean = false) {
        /**
         * Make iOS image, with no PC ([OneiosMakeImage]; docs/oneios.md, "Make iOS image"): root's `status` (and the
         * latest OneiOS runtime first when the staged one carries no kernel, none for the picked build, or a tool
         * without `make-image`), the pairing files into `kb/` (`kb-24B156/` for iOS 27.2.1; root's `kbinput`, one a
         * file), root's `begin image`, then the tool's one `make-image`
         * (fetch from Apple, decrypt, the volumes, the root tweaks, the seed, the kernelcache, the prelink with its
         * audit, the manifest, verify, the lists) into `image.new`, and root's `finish image` with its result's four
         * fields. No `fetch` before it (make-image fetches, after its one room check) and no `tweaks` after it
         * (make-image runs them). [requests] is the tool's part; the run itself is [OneiosMakeImage]'s.
         */
        MAKE_IMAGE("work", listOf(OneiosTool.makeImageRequest(S).let { (cmd, keys) -> Request(cmd, keys) })),

        /** Every file of the staged runtime and image set hashed again against the lists root wrote at staging. */
        SUMS("read", listOf(
            Request(OneiosTool.Cmd.SUMS, mapOf("dir" to "$S/runtime", "list" to "$S/runtime.sha256", "strict" to true)),
            Request(OneiosTool.Cmd.SUMS, mapOf("dir" to "$S/image", "list" to "$S/image.sha256", "strict" to true)),
        )),

        /** `phone cpu` on the phone: cores, domains, clocks and their caps, cpusets, xnuhost in a session. */
        CPU("read", listOf(Request(OneiosTool.Cmd.CPU))),

        /** `phone log` on the phone: the stage's logs, then the last session's xnuhost log. */
        LOG("read", listOf(Request(OneiosTool.Cmd.LOG_LIST), Request(OneiosTool.Cmd.LOG, mapOf("file" to "xnuhost", "tail" to 4000)))),

        /** iOS's own log (the unified log in iOS's Data store): the boots it holds. */
        IOSLOG_BOOTS("read", listOf(Request(OneiosTool.Cmd.IOSLOG_BOOTS, mapOf("source" to "$S/data/data.img")))),

        /** iOS's own log of its last boot, as text lines. */
        IOSLOG_SHOW("read", listOf(Request(OneiosTool.Cmd.IOSLOG_SHOW, mapOf("source" to "$S/data/data.img", "boot" to "last", "format" to "text")))),

        /**
         * Update the kernel, with no PC ([OneiosKernelUpdate]; docs/oneios.md, "Kernel updates"): root's `kbinput`
         * of the app's pairing files, then, unless `kb/kernelcache.macho` is already the pinned one, the tool's
         * `fetch` of the profile's kernelcache member from Apple and its `im4p`, the pin, root's `kbcache`; then
         * the tool's `prelink` into `make-kernel/out` (the audit and the stub check gate what lands there). The
         * kernel is activated by [OneiosJob.activateKernel], never by this flow: the screen shows the build's
         * result first. [requests] is the run with no kernelcache on the phone yet. Not run on the phone yet.
         */
        KERNEL("work", kernelRequests("kernel/xnu.macho", S)),
    }

    data class State(
        /** The flow that runs now; null when idle. */
        val flow: Flow? = null,
        /** The flow that ran last (or runs now). */
        val last: Flow? = null,
        /** The request that runs now (1-based) of the flow's [Flow.requests]. */
        val request: Int = 0,
        val view: OneiosToolFlow = OneiosToolFlow(),
        /** The tool's version and threads (its hello). */
        val toolVersion: String? = null,
        /** The tool takes `pause` and `resume` (its hello's `cmds`). */
        val canPause: Boolean = false,
        /** The user's Pause holds the running request. */
        val pausedByUser: Boolean = false,
        /** Android has no default network now (the tool says its own in [OneiosToolFlow.netWaiting]). */
        val noNetwork: Boolean = false,
        val starting: Boolean = false,
        val stopping: Boolean = false,
        /** Why the flow could not start or root's own step refused (its words). */
        val problem: String? = null,
        val failureAt: String? = null,
        /** Each finished request's last line for the screen: its `text`. */
        val results: List<String> = emptyList(),
        /** Each request that did not end with `ok`: "cmd: code: the tool's text". */
        val refusals: List<String> = emptyList(),
        /** The last request's result object (the `ok`'s fields): the kernel build's `sha256`, `bytes`. */
        val lastResult: Map<String, Any?> = emptyMap(),
        /** Update the kernel: what runs now (the tool's request, or root's step of it); null for other flows. */
        val kernelPhase: OneiosKernelUpdate.Phase? = null,
        /** Update the kernel or Make iOS image: why it stopped, in plain words ([OneiosPlain.kernelUpdate], [OneiosPlain.makeImage]); null while it runs or when it ended well. */
        val plain: OneiosMessage? = null,
        /** Update the kernel: the SHA-256 of the kernel.kc it built (in `make-kernel/out`, for root's `finish kernel`). */
        val builtKc: String? = null,
        /** Make iOS image: the build it makes (the user's pick); null for other flows and for the recommended one by default. */
        val makeBuild: String? = null,
        /** Make iOS image: what runs now (root's step, the runtime's download, the tool's make-image); null for other flows. */
        val makePhase: OneiosMakeImage.Phase? = null,
        /** When this flow started ([SystemClock.elapsedRealtime]), for live elapsed-time display. */
        val startedAt: Long = 0,
        /** Live detail for starting/root phases (e.g. "Reading staged status…", "Pairing file 3 of 9: reviewed.json"). */
        val stepDetail: String? = null,
        /** Fractional progress during a non-tool phase (e.g. pairing files), or null. */
        val stepFraction: Float? = null,
    ) {
        val busy: Boolean get() = flow != null

        /** Whole seconds since this flow started (null when idle or unset). */
        fun elapsedSeconds(): Int? = if (busy && startedAt > 0) ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt().coerceAtLeast(0) else null
    }

    @Volatile private var session: OneiosToolSession? = null

    @Volatile private var requestId: String? = null

    @Volatile private var stop = false

    @Volatile private var pause: OneiosToolPause? = null

    fun canStart(): Boolean = !AppUpdater.replacingApp && !state.busy && OneiosJob.canStart() && !OneiosChecksJob.state.busy && !OneiosConfJob.state.writing

    /** The flow that was running when the app was last ended (by Android, a crash, a swipe); null when none. */
    fun interrupted(ctx: Context): Flow? = if (state.busy) null else
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RUNNING, null)
            ?.let { name -> Flow.entries.firstOrNull { it.name == name } }

    /** The build an interrupted Make iOS image was making (the user's pick), for its Resume; null: the recommended one. */
    fun interruptedBuild(ctx: Context): String? =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BUILD, null)

    /** Forget an interrupted flow without starting it again. */
    fun forget(ctx: Context) = remember(ctx.applicationContext, null, null)

    private fun remember(app: Context, flow: Flow?, build: String?) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (flow == null) remove(KEY_RUNNING) else putString(KEY_RUNNING, flow.name)
            if (build == null) remove(KEY_BUILD) else putString(KEY_BUILD, build)
        }.commit()
    }

    /**
     * Starts [flow]. [build]: Make iOS image's pick ([OneiosImageChoice.build], "24A446" or "24B156"); null for every
     * other flow, and for the Resume of an interrupted Make iOS image, which makes the build it was making.
     */
    fun run(ctx: Context, flow: Flow, build: String? = null) {
        if (!canStart()) return
        val app = ctx.applicationContext
        // OneiOS #549: on a GPU iOS cannot run on (Mali without what hardware Metal needs) a work flow (Make iOS
        // image, the kernel) makes and stages nothing; the read flows (logs, sums, CPU) still run.
        if (flow.mode == "work") OneiosGpu.unsupported(app)?.let { u ->
            update(State(last = flow, problem = u.message))
            return
        }
        stop = false
        requestId = null
        val pick = if (flow == Flow.MAKE_IMAGE) build ?: interruptedBuild(app) else null
        remember(app, flow, pick)
        update(State(flow = flow, last = flow, starting = true, makeBuild = pick, startedAt = SystemClock.elapsedRealtime(), stepDetail = "Reading staged status…"))
        // From the screen the user tapped: Android lets only a visible app start the service.
        OneiosService.start(app)
        executor.execute { work(app, flow, pick) }
    }

    private var upgrade: OneiosUpgradeReports.Trace? = null

    private fun work(app: Context, flow: Flow, build: String?) {
        val kind = when (flow) {
            Flow.KERNEL -> OneiosUpgrade.Kind.KERNEL
            Flow.MAKE_IMAGE -> OneiosUpgrade.Kind.IMAGE
            else -> null
        }
        val opName = when (flow) {
            Flow.KERNEL -> "Update the kernel"
            Flow.MAKE_IMAGE -> "Make iOS image"
            else -> flow.name.lowercase()
        }
        upgrade = kind?.let {
            OneiosUpgradeReports.Trace(
                app = app,
                kind = it,
                before = OneiosJob.state.status,
                target = build,
                operation = opName,
                engine = OneiosJob.state.status?.engine?.word,
            )
        }
        var watch: (() -> Unit)? = null
        // False only when the tool went away in the middle of a request: then the flow stays remembered for a Resume.
        var answered = true
        try {
            // This build's root script in the stage first (status installs it, as the checks do).
            val (statusProblem, statusLines) = rootReply(app, OneiosRoot.Verb.STATUS, emptyList(), 180_000)
            statusProblem?.let { return problem(it) }
            // Update the kernel: what it needs before the tool starts (an image set of the pinned build, a runtime with a kernel).
            val status = OneiosStatus.parse(statusLines)
            upgrade?.installed(status)
            if (flow == Flow.KERNEL) update(state.copy(stepDetail = "Checking kernel pairing files…"))
            val kernel = if (flow == Flow.KERNEL) kernelUpdate(app, status) ?: return else null
            // Make iOS image: its own order, its tool sessions its own ([OneiosMakeImage]).
            if (flow == Flow.MAKE_IMAGE) {
                answered = runMake(app, status, build)
                return
            }
            update(state.copy(stepDetail = "Starting oneios-tool…"))
            val s = OneiosRootRunner.openToolSession(flow.mode, backstop = { root(app, OneiosRoot.Verb.UNTOOL, emptyList(), 60_000) })
            session = s
            try {
                if (stop) return problem("stopped")
                when (val st = s.start()) {
                    is OneiosToolSession.Start.Refused -> return problem(st.reason)
                    is OneiosToolSession.Start.Failed -> return problem(st.reason)
                    is OneiosToolSession.Start.Ready -> {
                        // Update the kernel prelinks with this app's pairing files: a tool of an older format cannot read them.
                        if (kernel != null && st.hello.kb < OneiosKb.FORMAT) {
                            return problem("the staged runtime's oneios-tool reads pairing files of format ${st.hello.kb}; this app's are format ${OneiosKb.FORMAT}: get the latest OneiOS runtime, then update the kernel")
                        }
                        update(state.copy(
                            starting = false, stepDetail = null, stepFraction = null,
                            canPause = st.hello.cmds.containsAll(listOf(OneiosTool.Cmd.PAUSE, OneiosTool.Cmd.RESUME)),
                            toolVersion = listOfNotNull(st.hello.tool, st.hello.jobs?.let { "$it threads" }).joinToString(" · "),
                        ))
                    }
                }
                if (state.canPause) watch = watchNetwork(app)
                if (kernel != null) {
                    answered = runKernel(app, s, kernel, status)
                    return
                }
                for ((i, r) in flow.requests.withIndex()) {
                    if (stop) break
                    val view = one(s, i + 1, r)
                    if (view.end != OneiosToolFlow.End.OK) {
                        // The tool's own words for what it would not or could not do, with its code.
                        update(state.copy(refusals = state.refusals + listOfNotNull(r.cmd, view.code, view.text).joinToString(": ")))
                        if (view.end == OneiosToolFlow.End.LOST) { answered = false; return }
                        if (!flow.showAll || view.end == OneiosToolFlow.End.CANCELLED) return
                        continue
                    }
                    update(state.copy(results = state.results + (view.text ?: r.cmd), lastResult = view.result.orEmpty()))
                }
            } finally {
                watch?.invoke()
                pause = null
                s.close()
                session = null
                requestId = null
            }
        } catch (e: Exception) {
            // A transport, parser or storage exception must also end the busy state with a reason.
            // Keep a refusal that arrived before a close error.
            if (state.problem == null && state.plain == null && state.refusals.isEmpty()) problem(OneiosFailure.cause(e))
        } finally {
            val why = state.problem ?: state.refusals.lastOrNull() ?: state.plain?.title
            val phase = state.failureAt ?: state.makePhase?.words ?: state.kernelPhase?.words ?: state.view.current
            val tail = state.view.lines.takeLast(24)
            runCatching {
                upgrade?.end(
                    reason = why,
                    refreshed = null,
                    stopped = stop || state.view.end == OneiosToolFlow.End.CANCELLED,
                    phaseLabel = phase,
                    logTail = tail,
                )
            }
            upgrade = null
            if (answered) remember(app, null, null)
            update(state.copy(flow = null, starting = false, stopping = false, pausedByUser = false, stepDetail = null, stepFraction = null))
        }
    }

    /** One request, its lines folded into the screen's view: steps and the end at once, progress four times a second. */
    private fun one(s: OneiosToolSession, n: Int, r: Request): OneiosToolFlow {
        var view = OneiosToolFlow(cmd = r.cmd)
        var shown = 0L
        val step = if (state.flow == Flow.SUMS) {
            if (n == 1) "Checking the runtime files" else "Checking the image files"
        } else null
        update(state.copy(request = n, view = view, failureAt = step))
        val end = s.call(r.cmd, r.keys, onId = { id ->
            requestId = id
            pause = OneiosToolPause { hold -> if (hold) s.pause(id) else s.resume(id) }.also { p ->
                if (state.pausedByUser) p.userPause()
                if (state.noNetwork) p.networkLost()
            }
            if (stop) s.cancel(id)
        }) { e ->
            view = view.with(e)
            val now = SystemClock.elapsedRealtime()
            if (e !is OneiosTool.Event.Progress || now - shown >= 250) {
                shown = now
                update(state.copy(view = view))
            }
        }
        if (end == null) view = view.lost(s.ended ?: "the tool ended")
        update(state.copy(view = view))
        return view
    }

    /**
     * Android's default network for the flow's length: lost, the running request is paused; back, it is resumed
     * unless the user paused it ([OneiosToolPause]). Returns the call that stops watching.
     */
    private fun watchNetwork(app: Context): () -> Unit {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return {}
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                update(state.copy(noNetwork = false))
                pause?.networkBack()
            }

            override fun onLost(network: Network) {
                // The default network is gone; when another takes over, onAvailable comes again.
                update(state.copy(noNetwork = true))
                pause?.networkLost()
            }
        }
        if (cm.activeNetwork == null) update(state.copy(noNetwork = true))
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: RuntimeException) {
            return {}
        }
        return { runCatching { cm.unregisterNetworkCallback(cb) }; Unit }
    }

    /**
     * Update the kernel for the staged pair, or null (and the reason on the screen) when it cannot start. It pairs the
     * staged set's kernel build ([OneiosImageChoice.kernelBuildOf]): 24A446 with `assets/kb/`, the runtime's `kernel`
     * and the 27.0.1 profile's kernelcache, exactly as before; 24B156 (an iOS 27.2.1 set) with `assets/kb-24B156/`,
     * the runtime's `kernels[]` 24B156 path and the 27.2.1 profile's kernelcache, into the stage's `kb-24B156/`.
     */
    private fun kernelUpdate(app: Context, st: OneiosStatus): OneiosKernelUpdate? {
        val build = OneiosImageChoice.kernelBuildOf(st.image?.build ?: OneiosImageChoice.IOS_27.build)
        val kb = try {
            OneiosJob.kbInputs(st, build)
        } catch (e: Exception) {
            problem(e.message ?: "the staged runtime has no kernel-build pairing files: update the runtime first")
            return null
        }
        val kernel = OneiosJob.stagedKernel(app, st, build)
        OneiosManifests.updateProblem(st.image?.build, kb, kernel != null)?.let { problem(it); return null }
        val profile = OneiosImageChoice.ipswProfileOf(build) ?: run {
            problem("this OneOS knows no IPSW profile for $build, whose kernelcache the update fetches: update OneOS")
            return null
        }
        return OneiosKernelUpdate(S, kb, kernel!!.path, OneiosImageChoice.kbDirOf(build), profile)
    }

    /**
     * Update the kernel on the open tool session ([OneiosKernelUpdate] decides the steps): each tool request shown
     * as any flow's, root's steps on their own `su`. Returns false when the tool went away in a request (the flow
     * stays remembered, and its next run goes on from the download's parts).
     */
    private fun runKernel(app: Context, s: OneiosToolSession, kernel: OneiosKernelUpdate, st: OneiosStatus): Boolean {
        var n = 0
        val io = object : OneiosKernelUpdate.Io {
            override fun tool(cmd: String, keys: Map<String, Any?>): OneiosToolFlow {
                n += 1
                update(state.copy(stepDetail = null, stepFraction = null))
                val view = one(s, n, Request(cmd, keys))
                if (view.end == OneiosToolFlow.End.OK) update(state.copy(results = state.results + (view.text ?: cmd)))
                return view
            }

            override fun root(verb: OneiosRoot.Verb, args: List<String>, data: ByteArray?): String? =
                rootReply(app, verb, args, 10 * 60_000L, data).first

            override fun phase(phase: OneiosKernelUpdate.Phase) {
                upgrade?.step(when (phase) {
                    OneiosKernelUpdate.Phase.DOWNLOAD -> Stage.DOWNLOAD
                    OneiosKernelUpdate.Phase.BUILD -> Stage.BUILD
                    OneiosKernelUpdate.Phase.DECODE -> Stage.VERIFY
                    else -> Stage.STAGE
                })
                update(state.copy(kernelPhase = phase, stepDetail = null, stepFraction = null))
            }

            override fun detail(text: String, done: Long, total: Long) = update(
                state.copy(
                    stepDetail = text.takeIf { it.isNotBlank() },
                    stepFraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null,
                ),
            )

            override fun done(line: String) = update(state.copy(results = state.results + line))

            override val stopped: Boolean get() = stop
        }
        return when (val o = kernel.run(io, st.kbOf(kernel.build).kernelcacheSha256)) {
            is OneiosKernelUpdate.Outcome.Built -> {
                update(state.copy(builtKc = o.sha256, lastResult = mapOf("sha256" to o.sha256, "bytes" to o.bytes), kernelPhase = null))
                true
            }
            is OneiosKernelUpdate.Outcome.Stopped -> {
                update(state.copy(
                    refusals = state.refusals + listOfNotNull(o.step, o.code, o.text).joinToString(": "),
                    plain = OneiosPlain.kernelUpdate(o.step, o.end, o.code, o.text, o.cleaned, o.plainTitle, o.plainLine),
                    lastResult = emptyMap(), kernelPhase = null,
                ))
                o.end != OneiosToolFlow.End.LOST
            }
        }
    }

    /**
     * Make iOS image ([OneiosMakeImage] decides the order): root's steps on their own `su`, the latest runtime by
     * [OneiosJob.stageLatestForMakeImage] (no tool session is open then), each tool request shown as any flow's.
     * [first] is the status [work] read (it installed this build's root script); [build] the user's pick
     * ([OneiosImageChoice.of] the phone's profile and it: iOS 27.2.1 when none). Returns false when the tool went
     * away in a request (the flow stays remembered; its next run goes on from the fetched parts).
     */
    private fun runMake(app: Context, first: OneiosStatus, build: String?): Boolean {
        // The image this phone makes: the user's pick of the phone's choices (iOS 27.0.1 or 27.2.1; iOS 16.5 on the
        // Galaxy A56, untested there).
        val image = OneiosImageChoice.of(OneiosJob.phoneProfile(app), build)
        var cached: OneiosStatus? = first
        var watch: (() -> Unit)? = null
        var n = 0
        fun close() {
            watch?.invoke()
            watch = null
            pause = null
            session?.close()
            session = null
            requestId = null
        }
        val io = object : OneiosMakeImage.Io {
            override fun status(): Result<OneiosStatus> {
                cached?.let { cached = null; return Result.success(it) }
                val (why, lines) = rootReply(app, OneiosRoot.Verb.STATUS, emptyList(), 180_000)
                return if (why != null) Result.failure(java.io.IOException(why)) else Result.success(OneiosStatus.parse(lines))
            }

            override fun latestRuntime(unless: String?): OneiosMakeImage.Runtime = OneiosJob.stageLatestForMakeImage(app, unless)

            override fun kernelPath(st: OneiosStatus, kernelBuild: String): String? = OneiosJob.stagedKernel(app, st, kernelBuild)?.path

            override fun root(verb: OneiosRoot.Verb, args: List<String>, data: ByteArray?): String? =
                rootReply(app, verb, args, 10 * 60_000L, data).first

            override fun openTool(): Result<List<String>> {
                val s = OneiosRootRunner.openToolSession(Flow.MAKE_IMAGE.mode, backstop = { root(app, OneiosRoot.Verb.UNTOOL, emptyList(), 60_000) })
                session = s
                if (stop) return Result.failure(java.io.IOException("stopped"))
                return when (val st = s.start()) {
                    is OneiosToolSession.Start.Refused -> Result.failure(java.io.IOException(st.reason))
                    is OneiosToolSession.Start.Failed -> Result.failure(java.io.IOException(st.reason))
                    is OneiosToolSession.Start.Ready -> {
                        update(state.copy(
                            canPause = st.hello.cmds.containsAll(listOf(OneiosTool.Cmd.PAUSE, OneiosTool.Cmd.RESUME)),
                            toolVersion = listOfNotNull(st.hello.tool, st.hello.jobs?.let { "$it threads" }).joinToString(" · "),
                        ))
                        if (state.canPause && watch == null) watch = watchNetwork(app)
                        // A tool that cannot read this app's pairing files (an older kb format) cannot make the image
                        // either: it counts as one without make-image, so the newest runtime is staged once.
                        Result.success(if (st.hello.kb < OneiosKb.FORMAT) st.hello.cmds - OneiosTool.Cmd.MAKE_IMAGE else st.hello.cmds)
                    }
                }
            }

            override fun closeTool() = close()

            override fun tool(cmd: String, keys: Map<String, Any?>): OneiosToolFlow {
                val s = session ?: return OneiosToolFlow(cmd = cmd).lost("the tool is not running")
                n += 1
                val view = one(s, n, Request(cmd, keys))
                if (view.end == OneiosToolFlow.End.OK) update(state.copy(results = state.results + (view.text ?: cmd), lastResult = view.result.orEmpty()))
                return view
            }

            override fun phase(phase: OneiosMakeImage.Phase) {
                upgrade?.step(when (phase) {
                    OneiosMakeImage.Phase.STATUS -> Stage.CHECK
                    OneiosMakeImage.Phase.RUNTIME -> Stage.RUNTIME
                    OneiosMakeImage.Phase.KERNELCACHE -> Stage.DOWNLOAD
                    OneiosMakeImage.Phase.BUILD -> Stage.BUILD
                    OneiosMakeImage.Phase.FINISH -> Stage.ACTIVATE
                    else -> Stage.STAGE
                }, image.build)
                update(state.copy(makePhase = phase, starting = false))
            }

            override fun done(line: String) = update(state.copy(results = state.results + line))

            override val stopped: Boolean get() = stop
        }
        try {
            return when (val o = OneiosMakeImage(S, image).run(io)) {
                is OneiosMakeImage.Outcome.Staged -> {
                    update(state.copy(
                        results = state.results + "iOS ${o.version} (${o.build}) is staged: ${o.files} files${o.bytes?.let { ", ${Units.bytes(it)}" }.orEmpty()}.",
                        makePhase = null,
                    ))
                    close()
                    // The iOS screens: the new image set, and what is next (the switch).
                    val status = io.status()
                    OneiosJob.statusRead(app, status)
                    status.getOrNull()?.takeUnless { stop }?.let { installed ->
                        runCatching {
                            OneiosNativeKit.ensure(installed) { verb, args ->
                                if (stop) throw java.io.IOException("stopped")
                                if (verb == OneiosRoot.Verb.SAPD_KIT) io.done("Fetching native iOS services…")
                                val (why, lines) = rootReply(app, verb, args, 10 * 60_000L)
                                if (why != null) throw java.io.IOException(why)
                                lines
                            }
                        }.onSuccess { line -> line?.let(io::done) }.onFailure {
                            if (!stop) io.done("Native services: ${OneiosFailure.cause(it)}")
                        }
                    }
                    true
                }
                is OneiosMakeImage.Outcome.Stopped -> {
                    update(state.copy(
                        refusals = state.refusals + listOfNotNull(o.step, o.code, o.text).joinToString(": "),
                        plain = OneiosPlain.makeImage(o.step, o.end, o.code, o.text, o.need, o.free, o.plainTitle, o.plainLine),
                        makePhase = null,
                    ))
                    o.end != OneiosToolFlow.End.LOST
                }
            }
        } finally {
            close()
        }
    }

    private fun problem(why: String) {
        val at = state.kernelPhase?.words ?: state.makePhase?.words ?: state.stepDetail ?: state.view.current
        update(state.copy(problem = why, failureAt = at, starting = false))
    }

    /**
     * Root's `finish kernel` put the built kernel in (OneiosJob, once it succeeded): Activate goes. Until 2026-11-25 Activate
     * cleared it when tapped, before root ran: a refused activation, or one that did not start because another job of
     * the app ran (OneiosJob.job returns then), forgot the built kernel and the page showed Update the kernel again.
     */
    fun kernelActivated(kcSha256: String) {
        if (!state.busy && state.builtKc == kcSha256) update(state.copy(builtKc = null))
    }

    /** Pause on the screen: the tool holds the running request where it is. */
    fun pauseByUser() {
        if (!state.busy || !state.canPause) return
        update(state.copy(pausedByUser = true))
        pause?.userPause()
    }

    /** Resume on the screen (a lost network may still hold it: the tool then waits for it). */
    fun resumeByUser() {
        if (!state.busy) return
        update(state.copy(pausedByUser = false))
        pause?.userResume()
    }

    /**
     * Stop: the tool's cancel for the request; the session itself when the tool does not answer in time. During
     * Make iOS image's runtime download (no tool runs then) the download's own Stop.
     */
    fun cancel() {
        if (!state.busy) return
        stop = true
        update(state.copy(stopping = true))
        if (state.makePhase == OneiosMakeImage.Phase.RUNTIME) OneiosJob.cancel()
        val s = session ?: return
        requestId?.let { s.cancel(it) }
        Thread({
            Thread.sleep(CANCEL_WAIT_MS)
            if (session === s) s.close()
        }, "oneios-tool-cancel").apply { isDaemon = true }.start()
    }

    /** [OneiosService] stopped (Android's time limit, the app going away): the flow ends with it. */
    fun serviceStopped() {
        val s = session ?: return
        stop = true
        Thread({ s.close() }, "oneios-tool-close").apply { isDaemon = true }.start()
    }

    /** One root verb of oneios_root.sh; null when it worked, else why not. */
    private fun root(app: Context, verb: OneiosRoot.Verb, args: List<String>, limitMs: Long): String? = rootReply(app, verb, args, limitMs).first

    /** [root], and the verb's `@@RESULT` lines (`status`'s). [data]: the verb's stdin (`kbinput`). */
    private fun rootReply(app: Context, verb: OneiosRoot.Verb, args: List<String>, limitMs: Long, data: ByteArray? = null): Pair<String?, List<String>> = try {
        val a = OneiosRootRunner.run(
            app = app, verb = verb, args = args, limitMs = limitMs,
            stdin = data?.let { bytes -> RootShell.Feed { it.write(bytes) } },
        )
        (if (a.ok) null else a.problem) to a.reply.results.toList()
    } catch (e: Exception) {
        OneiosFailure.cause(e) to emptyList()
    }

    private const val CANCEL_WAIT_MS = 15_000L
}

/**
 * Update the kernel's tool requests with no kernelcache on the phone yet (`fetch`, `im4p`, `prelink` for [xnuPath],
 * the staged runtime's kernel), for [OneiosToolJob.Flow.KERNEL]'s list. The run itself is [OneiosKernelUpdate]'s.
 */
private fun kernelRequests(xnuPath: String, stage: String): List<OneiosToolJob.Request> =
    OneiosKernelUpdate.toolRequests(stage, xnuPath, cached = false)
        .map { (cmd, keys) -> OneiosToolJob.Request(cmd, keys) }
