package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosNativeUpdate
import com.fahadali.oneos.core.root.OneiosSteps

/**
 * Updates by themselves (the owner, 2026-11-25 & 2026-11-28: "auto update the kernel and runtime when an update is
 * there, so users don't get confused"; docs/oneios.md, "UI (2026-11-25)"). While iOS 27's page is open and nothing
 * else runs, the page calls [tick]; [OneiosSteps.auto] decides, in this order: put in a kernel Update the kernel built
 * (root's finish kernel); stage a newer release's runtime (Get the runtime's own download); build the kernel when the
 * image's is not the staged runtime's (Update the kernel's own flow); look for a newer release via [UpdateCheck] (at
 * most once an hour, shared with the app APK check). Each start is the same job a tap starts, shown on its step with
 * its progress and Cancel. A new install that picked iOS 27.3 gets that update first, once ([OneiosNativeUpdate]). Each is tried once per app run: a failure stays on its step with its reason, and the user's
 * tap tries again. Nothing starts during an iOS session.
 */
object OneiosAuto {
    private val tried = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The newest release's runtime version from the last look (kept across runs); null before the first answer. */
    fun latest(ctx: Context): String? = UpdateCheck.latestRuntime(ctx)

    /** On the main thread, from the page's render: starts at most one thing. */
    fun tick(ctx: Context) {
        val app = ctx.applicationContext
        val idle = OneiosJob.canStart() && OneiosToolJob.canStart()
        // Nothing starts while anything runs: no work at all then (the page calls this with each progress line).
        if (!idle) return
        // OneiOS #549: a GPU iOS cannot run on gets no automatic downloads or kernel builds.
        if (OneiosGpu.unsupportedCached() != null) return
        val input = com.fahadali.oneos.ui.OneiosStepRow.input(ctx)
        if (input.job.last == OneiosFlow.Job.SWITCH || input.job.last == OneiosFlow.Job.UPDATE_IKERNEL) return
        // Leave a failed operation and its diagnostics in place. In particular, do not retry
        // manual activation, a failed download or a failed kernel build via the automatic path.
        if (input.job.failure != null) {
            // Even after Check again clears the error, a refused activation stays a manual choice.
            if (input.job.last == OneiosFlow.Job.FINISH_KERNEL && input.tool.builtKc != null) {
                tried += OneiosSteps.autoKey(OneiosSteps.Auto.ACTIVATE, input, null)
            }
            return
        }
        if (OneiosNativeUpdate.startLatest(OneiosIkernelPrefs.pendingLatest(app), input.status) && !OneiosConfJob.state.busy) {
            // Once: after a failure the page's Update to iOS 27.3 row is the retry.
            OneiosIkernelPrefs.setPendingLatest(app, false)
            OneiosJob.updateIkernel(app)
            return
        }
        val latest = latest(app)
        val what = OneiosSteps.auto(OneiosSteps.AutoInput(input, idle, latest, checkDue = true, tried.toSet()))
        if (what == OneiosSteps.Auto.UPDATE_KERNEL && input.tool.last == OneiosSteps.ToolFlow.KERNEL && input.tool.failure != null) return
        if (what == OneiosSteps.Auto.NONE) return
        if (what == OneiosSteps.Auto.CHECK_RUNTIME) {
            // UpdateCheck itself enforces the 1-hour rate limit and 10-minute retry backoff.
            UpdateCheck.run(app)
            return
        }
        tried += OneiosSteps.autoKey(what, input, latest)
        when (what) {
            OneiosSteps.Auto.ACTIVATE -> input.tool.builtKc?.let { OneiosJob.activateKernel(app, it) }
            OneiosSteps.Auto.UPDATE_RUNTIME -> OneiosJob.downloadRuntime(app, null)
            OneiosSteps.Auto.UPDATE_KERNEL -> OneiosToolJob.run(app, OneiosToolJob.Flow.KERNEL)
            OneiosSteps.Auto.CHECK_RUNTIME, OneiosSteps.Auto.NONE -> Unit
        }
    }
}
