package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosEngine

/**
 * The checklist of macOS 27's page, OneMacOS (docs/oneios.md, "OneMacOS"). It uses the iOS 27 page's look and the
 * same jobs, but its own steps: Get the runtime (the one runtime both systems use), Use iKernel (macOS runs only on
 * iKernel, in Android takeover), Set up macOS (this phone downloads macOS from Apple and builds its own root, with
 * root's `prepare-macos`), and Use macOS for the next switch (`ikernel-os=macos` in `config/xnuhost.conf`). The switch
 * is the page's button, as on the iOS 27 page. Read from root's status and the app's jobs only: nothing here asks
 * root anything.
 */
object OnemacosSteps {
    const val NAME = "macOS 27 (OneMacOS)"
    const val SHORT_NAME = "macOS 27"
    const val MAC_BUILD = "macOS 27.2.1 (26B131)"

    /** Free space on `/data` that `prepare-macos` needs for a new macOS root (OneiOS `MAC_MIN_FREE_GB`). */
    const val MIN_FREE_GB = 65

    enum class Id(val title: String, val about: String) {
        RUNTIME("Get the runtime", "Downloads OneiOS's runtime. macOS and iOS 27 use the same runtime."),
        IKERNEL("Use iKernel", "macOS runs only on the iKernel engine, in Android takeover."),
        MACOS(
            "Set up macOS",
            "This phone downloads $MAC_BUILD from Apple and builds its own macOS root. It needs $MIN_FREE_GB GB free. " +
                "iOS 27 stays as it is.",
        ),
        SELECT("Use macOS for the next switch", "Sets the next switch to start macOS. The iOS 27 page can set it back."),
    }

    data class Step(
        val id: Id,
        val state: OneiosSteps.State,
        val line: String?,
        val progress: OneiosSteps.Progress? = null,
        val reason: String? = null,
    )

    data class View(val steps: List<Step>, val next: Id?) {
        fun step(id: Id): Step = steps.first { it.id == id }
        val running: Step? get() = steps.firstOrNull { it.state == OneiosSteps.State.RUNNING }
        val todo: Int get() = steps.count { it.state == OneiosSteps.State.TODO || it.state == OneiosSteps.State.FAILED }

        /** Every step is done: the page's button is the switch. */
        val done: Boolean get() = steps.all { it.state == OneiosSteps.State.DONE }
    }

    data class Input(
        val status: OneiosStatus?,
        /** The engine the next switch uses (the app's choice over `engine=`). */
        val engine: OneiosEngine?,
        val running: OneiosFlow.Job? = null,
        val last: OneiosFlow.Job? = null,
        val failure: String? = null,
        /** The running job's words (root's last step), for the running step's phase. */
        val message: String? = null,
        /** The running job's bytes (a runtime download), for the running step's bar. */
        val done: Long = 0,
        val total: Long = 0,
        /** "3.2 GB of 11.4 GB (28%) · 40 MB/s", for the running step's amount. */
        val amount: String? = null,
        /** The runtime's line of the iOS flow ("0.1.120 · checked"). */
        val runtimeLine: String? = null,
        /** `config/xnuhost.conf` is being written. */
        val confWriting: Boolean = false,
    )

    private val RUNTIME_JOBS = setOf(OneiosFlow.Job.DOWNLOAD_RUNTIME, OneiosFlow.Job.IMPORT_RUNTIME)

    fun of(i: Input): View {
        val st = i.status
        val runtime = when {
            i.running in RUNTIME_JOBS -> Step(Id.RUNTIME, OneiosSteps.State.RUNNING, null, running(i))
            st?.runtime != null -> Step(Id.RUNTIME, OneiosSteps.State.DONE, i.runtimeLine ?: st.runtime.version)
            i.last in RUNTIME_JOBS && i.failure != null ->
                Step(Id.RUNTIME, OneiosSteps.State.FAILED, Id.RUNTIME.about, reason = i.failure)
            else -> Step(Id.RUNTIME, OneiosSteps.State.TODO, Id.RUNTIME.about)
        }
        val ikernel = when {
            runtime.state != OneiosSteps.State.DONE -> waiting(Id.IKERNEL, Id.RUNTIME)
            st?.ikernelReady != true ->
                Step(Id.IKERNEL, OneiosSteps.State.TODO, "This runtime has no iKernel. Get a newer runtime.")
            i.engine == OneiosEngine.IKERNEL -> Step(Id.IKERNEL, OneiosSteps.State.DONE, "iKernel, Android takeover")
            i.confWriting -> Step(Id.IKERNEL, OneiosSteps.State.RUNNING, null, OneiosSteps.Progress(null, "Selecting iKernel", null))
            else -> Step(Id.IKERNEL, OneiosSteps.State.TODO, Id.IKERNEL.about)
        }
        val macos = when {
            i.running == OneiosFlow.Job.PREPARE_MACOS -> Step(Id.MACOS, OneiosSteps.State.RUNNING, null, running(i))
            ikernel.state != OneiosSteps.State.DONE -> waiting(Id.MACOS, Id.IKERNEL)
            st?.macosRootReady == true -> Step(Id.MACOS, OneiosSteps.State.DONE, "$MAC_BUILD is set up on this phone")
            i.last == OneiosFlow.Job.PREPARE_MACOS && i.failure != null ->
                Step(Id.MACOS, OneiosSteps.State.FAILED, Id.MACOS.about, reason = i.failure)
            else -> Step(Id.MACOS, OneiosSteps.State.TODO, Id.MACOS.about)
        }
        val select = when {
            macos.state != OneiosSteps.State.DONE -> waiting(Id.SELECT, Id.MACOS)
            st?.guestOs == OneiosStatus.GUEST_OS_MACOS -> Step(Id.SELECT, OneiosSteps.State.DONE, "The next switch starts macOS")
            i.confWriting -> Step(Id.SELECT, OneiosSteps.State.RUNNING, null, OneiosSteps.Progress(null, "Writing xnuhost.conf", null))
            else -> Step(Id.SELECT, OneiosSteps.State.TODO, Id.SELECT.about)
        }
        val steps = listOf(runtime, ikernel, macos, select)
        val next = steps.firstOrNull { it.state == OneiosSteps.State.TODO || it.state == OneiosSteps.State.FAILED }?.id
        return View(steps, next.takeIf { steps.none { it.state == OneiosSteps.State.RUNNING } })
    }

    private fun waiting(id: Id, after: Id) = Step(id, OneiosSteps.State.WAITING, "Comes after ${after.title}")

    private fun running(i: Input) = OneiosSteps.Progress(
        i.total.takeIf { it > 0 }?.let { (i.done.toFloat() / it).coerceIn(0f, 1f) },
        i.message ?: "Working",
        i.amount,
    )
}
