package com.fahadali.oneos.session

import android.content.Context
import android.net.Uri
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import android.os.SystemClock
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.TransferMeter
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosUpgrade
import com.fahadali.oneos.core.model.OneiosUpgrade.Stage
import com.fahadali.oneos.ui.OneiosCrashReports
import com.fahadali.oneos.ui.OneiosUpgradeReports
import com.fahadali.oneos.core.model.OneiosFile
import com.fahadali.oneos.core.model.OneiosGpuSupport
import com.fahadali.oneos.core.model.OneiosImageChoice
import com.fahadali.oneos.core.model.OneiosKind
import com.fahadali.oneos.core.model.OneiosKb
import com.fahadali.oneos.core.model.OneiosManifest
import com.fahadali.oneos.core.model.OneiosManifests
import com.fahadali.oneos.core.model.OneiosPackage
import com.fahadali.oneos.core.model.OneiosPatches
import com.fahadali.oneos.core.model.OneiosAppReleases
import com.fahadali.oneos.core.model.OneiosRelease
import com.fahadali.oneos.core.model.OneiosReleases
import com.fahadali.oneos.core.model.OneiosStaged
import com.fahadali.oneos.core.model.OneiosSwitchTrace
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.model.PhoneProfile
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.TarReader
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.OneiosCorefp
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosImport
import com.fahadali.oneos.core.root.OneiosKernelUpdate
import com.fahadali.oneos.core.root.OneiosMakeImage
import com.fahadali.oneos.core.root.OneiosNativeKit
import com.fahadali.oneos.core.root.OneiosNativeUpdate
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosUsage
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.core.root.RootReply
import com.fahadali.oneos.core.root.RootShell
import com.github.luben.zstd.ZstdInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Everything the app does for the iOS 27 (OneiOS) system (docs/oneios.md):
 * read what is staged, download the runtime package from OneiOS's releases,
 * import a runtime package or the iOS image set from a file the user picked,
 * switch, and remove. Each change is a verb of `oneios_root.sh` through
 * [OneiosRoot]'s launcher. Only the native updater downloads firmware directly from Apple.
 *
 * A package goes to root over the road an Android system's image takes
 * ([RootShell] into the root script's `receive`), by [OneiosImport]: one pass
 * over the file when its manifest comes first, every listed file hashed by the
 * app on the way and by root once it has landed. Nothing replaces what is
 * staged until `finish`. While it runs [OneiosService] keeps the app alive and
 * the screen hears of the bytes four times a second ([TransferMeter], as setup does).
 *
 * The screens read the state through [State.flow] ([OneiosFlow]): which step is done, what to do
 * now, and a refusal in plain words. For that the state also keeps which job ran ([State.job],
 * [State.last]), its failure as root or the app said it ([State.failure]), and what the app checked
 * when it staged each package ([State.runtimeRecord], [State.imageRecord]). None of it changes a
 * root command: the verbs, their order and their arguments are the ones before the redesign.
 */
object OneiosJob : BackgroundJob<OneiosJob.State>(State(), "oneos-oneios") {
    enum class Phase { IDLE, CHECKING, DOWNLOADING, STAGING, SWITCHING, REMOVING }

    data class State(
        val phase: Phase = Phase.IDLE,
        /** What root last reported; null until the first check. */
        val status: OneiosStatus? = null,
        /** This phone takes the system ([OneiosSystem.offeredOn]); null until read. */
        val offered: Boolean? = null,
        /** The step in words while busy; afterwards the result or the reason it failed. */
        val message: String? = null,
        /** When [message] began ([SystemClock.elapsedRealtime]): the screens count the seconds of a step that runs. */
        val since: Long = 0,
        val failed: Boolean = false,
        val done: Long = 0,
        val total: Long = 0,
        /** The file being sent, "File 3 of 21: os.img (10.6 GB)"; null when the step has none. */
        val file: String? = null,
        /** Bytes a second, a moving average; 0 = not measured yet. */
        val bytesPerSecond: Long = 0,
        /** Seconds left; null = still estimating. */
        val etaSeconds: Int? = null,
        /**
         * A check that waits for another of the app's jobs, in words ("the hardware checks"): it starts by itself when
         * that one ends ([refresh]). Null when none waits.
         */
        val waitingFor: String? = null,
        /** The job that runs now; null when idle. */
        val job: OneiosFlow.Job? = null,
        /** The job that ran last, and why it failed as root or the app said it (null: it worked). */
        val last: OneiosFlow.Job? = null,
        val failure: String? = null,
        /** Progress step at the point of failure, before the follow-up status read. */
        val failureAt: String? = null,
        val switchAttempt: OneiosSwitchTrace.Attempt? = null,
        /** The runtime was staged, but a separate, optional patch operation did not complete. */
        val addonIssue: String? = null,
        /** What the app checked when it staged the runtime and the image set (size, files). */
        val runtimeRecord: OneiosStaged? = null,
        val imageRecord: OneiosStaged? = null,
        /**
         * What the staged set and its runtime carry of the FairPlay, Apple ID shim and SAPD pieces (root's
         * `patches`, read only); null until the patches screen read it.
         */
        val patches: OneiosPatches.Report? = null,
    ) {
        val busy: Boolean get() = phase != Phase.IDLE

        /** A long copy runs (a download, an import): the screen stays on and [OneiosService] holds the app. */
        val copying: Boolean get() = phase == Phase.DOWNLOADING || phase == Phase.STAGING

        /** The steps, the check of each package, what to do now ([OneiosFlow]). */
        val flow: OneiosFlow.View
            get() = OneiosFlow.of(OneiosFlow.Input(status, offered, job, last, failure, runtimeRecord, imageRecord, OneiosJob.untestedPhone))

        /** "3.2 GB of 17.9 GB (18%) · 412 MB/s · about 2 min left", or null without a byte count. */
        val progressLine: String?
            get() = if (!busy || total <= 0) null else listOfNotNull(
                "${Units.bytes(done)} of ${Units.bytes(total)} (${(done * 100 / total).coerceIn(0, 100)}%)",
                TransferMeter.speed(bytesPerSecond),
                etaSeconds?.let(TransferMeter::left),
            ).joinToString(" · ")
    }

    private class Failed(message: String) : IOException(message)

    /** The jobs that still run on a GPU [OneiosGpu] refuses: they read, return to One UI or remove, never stage. */
    private val GPU_UNSUPPORTED_ALLOWED = setOf(
        OneiosFlow.Job.CHECK, OneiosFlow.Job.PATCHES, OneiosFlow.Job.RETURN, OneiosFlow.Job.REMOVE,
        OneiosFlow.Job.REMOVE_OLD_IOS, OneiosFlow.Job.CLEAN_STORAGE, OneiosFlow.Job.RESTORE_KERNEL, OneiosFlow.Job.GUNYAH_RESET,
    )

    /** This phone's GPU refusal (OneiOS #549) as the last [offered] read it; null when not refused or not read yet. */
    val gpuUnsupported: OneiosGpuSupport.Result.Unsupported? get() = OneiosGpu.unsupportedCached()

    private class PatchReadFailed(cause: Exception) : IOException("The files were installed, but reading the patch list failed.", cause)

    @Volatile private var cancelled = false
    private val nativeUpdate = OneiosNativeUpdate()
    // Only the serial job worker writes this. Cleared before publishing IDLE.
    private var upgrade: OneiosUpgradeReports.Trace? = null

    /** Consume once in a foreground activity, even if the job finished in the background. */
    fun takeNativeBootPrompt(): Boolean {
        val s = state
        return !s.busy && !s.failed && nativeUpdate.takePrompt(s.status, s.flow.ready)
    }

    /** The root commands that run now: one, or two while root still checks a large file and the next is sent. */
    private val shells = java.util.concurrent.ConcurrentHashMap.newKeySet<RootShell>()

    @Volatile private var connection: HttpURLConnection? = null

    /**
     * The other job of the app that runs now, in words; null when none does.
     *
     * Read-only Android jobs ([StageCheck], [LogJob], [OldStagesJob.Phase.LISTING]) and read-only iOS storage
     * measurement ([OneiosStorageJob] when `!saving`) never block iOS storage cleanup or setup actions (#492).
     * Mutating jobs still wait so two root jobs never write or switch at the same time.
     */
    private fun blocker(readOnly: Boolean = false): String? = when {
        PrepareJob.state.busy -> "An Android system's setup"
        LaunchJob.state.busy -> "An Android system's switch"
        OldStagesJob.state.phase == OldStagesJob.Phase.DELETING || OldStagesJob.state.phase == OldStagesJob.Phase.RESTORING ->
            "Cleaning up old Android stages"
        RemoveJob.state.busy -> "Removing an Android system"
        OneiosChecksJob.state.busy -> "Hardware checks"
        OneiosToolJob.state.busy -> OneiosToolJob.state.let { t ->
            val what = t.kernelPhase?.words ?: t.makePhase?.words ?: t.stepDetail
            if (what != null) "oneios-tool ($what)" else "An oneios-tool flow"
        }
        OneiosConfJob.state.writing -> "Saving xnuhost.conf (Switches)"
        !readOnly && OneiosStorageJob.state.busy && OneiosStorageJob.state.saving -> "Updating iOS storage limit"
        else -> null
    }

    /** Exact name of the task currently blocking a new iOS job (including this job's own active step), or null. */
    internal fun activeBlocker(readOnly: Boolean = false): String? = when {
        state.busy -> state.message?.takeIf { it.isNotBlank() } ?: "iOS ${state.phase.name.lowercase()}"
        else -> blocker(readOnly)
    }

    private fun othersBusy(readOnly: Boolean = false) = blocker(readOnly) != null

    fun canStart(readOnly: Boolean = false): Boolean = !state.busy && !othersBusy(readOnly)

    /** The screens hear the state again (OneiosAuto: a newer release was found, which is no state of this job). */
    fun nudge() = update(state)

    fun cancel() {
        cancelled = true
        shells.forEach { it.cancel() }
        runCatching { connection?.disconnect() }
    }

    // --- Root ---------------------------------------------------------------------

    private fun root(
        app: Context,
        verb: OneiosRoot.Verb,
        args: List<String> = emptyList(),
        data: RootShell.Feed? = null,
        silenceMs: Long = 120_000,
        totalMs: Long = 6 * 60 * 60_000L,
        onLine: ((RootReply) -> Unit)? = null,
        /** The limit until root prints its first line (su waits for the root manager's grant); null: [silenceMs]. */
        firstLineMs: Long? = null,
    ): OneiosRootRunner.Answer {
        var current: RootShell? = null
        return try {
            OneiosRootRunner.run(
                app = app,
                verb = verb,
                args = args,
                limitMs = silenceMs,
                totalMs = totalMs,
                firstLineMs = firstLineMs,
                stdin = data,
                onLine = onLine?.let { cb -> { _, reply, _ -> cb(reply) } },
                trackShell = { sh ->
                    if (sh != null) {
                        current = sh
                        shells += sh
                        if (cancelled) sh.cancel()
                    } else {
                        current?.let { shells -= it }
                    }
                },
            )
        } catch (e: IOException) {
            throw Failed(OneiosFailure.cause(e))
        }
    }

    private fun must(r: OneiosRootRunner.Answer): OneiosRootRunner.Answer {
        if (cancelled) throw Failed("stopped")
        if (!r.ok) throw Failed(r.problem)
        return r
    }

    /**
     * Root's `status`. With [partial], what it has said of the stage is passed on as soon as only its preflight is
     * left ([OneiosStatus.partial]), once: the screens show the stage while the last check still runs.
     */
    private fun readStatus(app: Context, partial: ((OneiosStatus) -> Unit)? = null): OneiosStatus {
        // A check says each step as it comes (the screens count its seconds): root's grant, the stage, each preflight step.
        val shown = partial != null
        if (shown) say("Asking root for access…")
        var first = true
        var sent = false
        var lastStep: String? = null
        val hook: (RootReply) -> Unit = { r ->
            if (shown && first) {
                first = false
                say("Root answered. Reading staged iOS state…")
            }
            if (partial != null && !sent) OneiosStatus.partial(r.results)?.let {
                sent = true
                partial(it)
                say("Running quick preflight check…")
            }
            if (shown) {
                val step = r.steps.lastOrNull()
                if (step != null && step != lastStep) {
                    lastStep = step
                    say(step)
                }
            }
        }
        // Root prints its first line at once; nothing within ROOT_FIRST_LINE_MS is su waiting for a grant that does
        // not come (before 2026-11-22 the page said "Checking…" for the whole 3 minutes of the silence limit).
        val args = if (automaticProfile) listOf(OneiosSystem.AUTOMATIC_ENGINE) else emptyList()
        val r = root(app, OneiosRoot.Verb.STATUS, args, silenceMs = 120_000, onLine = hook, firstLineMs = ROOT_FIRST_LINE_MS)
        if (!r.ok && !r.answered && !cancelled) throw Failed(if (r.end.killed) ROOT_SILENT else "$ROOT_REFUSED (${r.problem})")
        val st = OneiosStatus.parse(must(r).reply.results)
        statusAt = SystemClock.elapsedRealtime()
        return st
    }

    /** The step in words now, its seconds counted from here. */
    private fun say(message: String) = update(state.copy(message = message, since = SystemClock.elapsedRealtime()))

    private const val ROOT_FIRST_LINE_MS = 20_000L
    internal const val ROOT_SILENT = "Root did not answer within 20 s. Open your root manager (KernelSU, Magisk or APatch), " +
        "allow root for OneOS, then Check again. OneOS signed with a new key counts as a new app there."
    internal const val ROOT_REFUSED = "Root was refused. Allow root for OneOS in your root manager (KernelSU, Magisk or APatch), then Check again"

    /** When root last answered a whole `status` ([SystemClock.elapsedRealtime]); 0 = never in this process. */
    @Volatile private var statusAt = 0L

    /**
     * Whether the Switch sheet offers the Android takeover's toggle here ([OneiosSystem.takeoverOfferedOn]): read with
     * [offered], from the same profile; null until then.
     */
    @Volatile var takeoverOffered: Boolean? = null
        private set

    /**
     * Whether the Android takeover was tested on this phone ([OneiosSystem.takeoverTestedOn]): false adds the
     * [OneiosSystem.TAKEOVER_UNTESTED_ACK] tick to the Switch sheet before a takeover (iKernel, or the toggle on).
     * Read with [offered]; null until then.
     */
    @Volatile var takeoverTested: Boolean? = null
        private set

    /**
     * Whether this phone is the one iOS is mainly tested on ([OneiosSystem.testedOn]): false on an offered phone
     * that is not (the Galaxy A56), so the Switch sheet shows the not-this-phone tick that [OneiosSystem.gate] asks
     * for, with [notThisPhoneNote]. Read with [offered]; null until then.
     */
    @Volatile var tested: Boolean? = null
        private set

    /** What is known of this phone for the not-this-phone tick (`devices.json` / [OneiosSystem.notThisPhoneNote]); read with [offered]. */
    @Volatile var notThisPhoneNote: String? = null
        private set

    /** This phone's profile as [offered] read it ([OneiosImageChoice.choicesOf]); null until then. */
    @Volatile private var choiceProfile: PhoneProfile? = null

    /** The iOS page's phone row on an offered phone that is not the tested one ([OneiosFlow.Input.phone]); read with [offered]. */
    @Volatile private var untestedPhone: String? = null

    @Volatile var automaticProfile: Boolean = false
        private set

    /** This phone's profile, as the gate resolves it (off the main thread: [FactProbe]); null when none matches. */
    internal fun phoneProfile(app: Context): PhoneProfile? =
        runCatching { Profiles.resolve(FactProbe(app).collect(RootProbe(app).signals())).profile }.getOrNull()

    /**
     * The image Make iOS image makes on this phone by default (the recommended one): iOS 16.5 (20F66) on the Galaxy
     * A55 and A56, iOS 27.2.1 (24B156) everywhere else. The last [offered] read's when there is one; else from Android's own
     * model, device and chip ids (cheap, for the confirm dialog on the main thread). Make iOS image's run resolves it
     * again ([phoneProfile]).
     */
    fun imageChoice(): OneiosImageChoice = imageChoices().first()

    /** Current phone profile on the main thread (last [offered] read, falling back to Android Build fields). */
    fun resolvedProfile(): PhoneProfile? =
        choiceProfile ?: Profiles.resolve(android.os.Build.MODEL.orEmpty(), android.os.Build.DEVICE.orEmpty(), android.os.Build.SOC_MODEL.orEmpty()).profile

    /**
     * Every image Make iOS image offers on this phone, the recommended one first ([OneiosImageChoice.choicesOf]): iOS
     * 27.3 (24C69), recommended, then 27.2.1 (24B156) and 27.0.1 (24A446), on every phone but the A55 and A56; iOS 16.5 there.
     */
    fun imageChoices(): List<OneiosImageChoice> = OneiosImageChoice.choicesOf(resolvedProfile())

    private fun offered(app: Context): Boolean =
        runCatching {
            val facts = FactProbe(app).collect(RootProbe(app).signals())
            val profile = Profiles.resolve(facts).profile
            val devices = OneiosDevices.current(app).devices
            val hostRow = OneiosSystem.hostDeviceFor(devices, facts.model, facts.socProps.model, facts.device)
            val offer = OneiosSystem.offer(facts, devices)
            // The GPU verdict (OneiOS #549), read here off the main thread so the page shows it from the cache.
            OneiosGpu.support(app)
            automaticProfile = offer == OneiosSystem.Offer.AUTOMATIC
            takeoverOffered = OneiosSystem.takeoverOfferedOn(profile, hostRow)
            takeoverTested = !automaticProfile && OneiosSystem.takeoverTestedOn(profile, hostRow)
            tested = !automaticProfile && OneiosSystem.testedOn(profile, hostRow)
            notThisPhoneNote = if (automaticProfile) app.getString(R.string.oneios_auto_note)
                else OneiosSystem.notThisPhoneNote(profile, hostRow)
            val image = OneiosImageChoice.of(profile)
            choiceProfile = profile
            untestedPhone = when {
                automaticProfile -> "${facts.model} · automatic profile, untested · iKernel + Metal"
                offer == OneiosSystem.Offer.LISTED && tested == false -> "${profile?.label ?: facts.model}, iOS ${image.version}, untested there"
                else -> null
            }
            offer != OneiosSystem.Offer.UNAVAILABLE
        }.getOrDefault(false)

    // --- What the app checked at staging (shown beside root's status) ----------------

    private const val PREFS = "oneios"
    private const val KEY_KERNEL_CHECK = "kernel_check"

    /** The last kernel check's answer, for the iOS page's kernel row; null = never checked. */
    fun kernelCheckLine(ctx: Context): String? =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_KERNEL_CHECK, null)

    private fun record(app: Context, kind: OneiosKind): OneiosStaged? =
        OneiosStaged.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(kind.word, null))

    /** The staged runtime's kernel path (`runtime.json`'s `kernel.path`); null when nothing recorded. */
    fun stagedKernelPath(ctx: Context): String? =
        OneiosStaged.decode(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(OneiosKind.RUNTIME.word, null))?.kernelPath

    /**
     * The staged runtime's kernel for a set of [kernelBuild]'s kexts, with its build id: for 24A446 exactly as before
     * (`kernel.path` as recorded, else `kernel/xnu.macho`, and root's own `kernel runtime` build id); for another build
     * (iOS 27.2.1's 24B156) the `kernels[]` entry the app recorded when it staged that runtime, only while root's
     * status names the same runtime (its version and its 24A446 kernel). Null when the runtime carries none: a
     * runtime before `kernels`, or one staged by a PC ("get the latest OneiOS runtime").
     */
    fun stagedKernel(ctx: Context, st: OneiosStatus, kernelBuild: String): OneiosStaged.Kernel? {
        val runtimeKernel = st.runtimeKernel ?: return null
        val rec = OneiosStaged.decode(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(OneiosKind.RUNTIME.word, null))
        if (rec != null && rec.matches(st.runtime?.version) && rec.kernelBuildId == runtimeKernel.buildId) {
            rec.kernelFor(kernelBuild)?.let { return it }
        }
        st.runtimeKernels[kernelBuild]?.let { return it }
        if (kernelBuild in runtimeKernel.buildId || (kernelBuild == OneiosImageChoice.IOS_27.build && rec?.kernels.isNullOrEmpty())) {
            return OneiosStaged.Kernel(kernelBuild, rec?.kernelPath ?: "kernel/xnu.macho", runtimeKernel.buildId)
        }
        return null
    }

    private fun remember(app: Context, m: OneiosManifest) =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(m.kind.word, OneiosStaged.of(m, System.currentTimeMillis()).encode()).apply()

    private fun forget(app: Context) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        // The runtime is gone: its lib/devices.json copy is not a source any more (OneiosDevices' order falls through).
        OneiosDevices.clearStagedRuntime(app)
    }

    /**
     * Runs [work] as the one job; afterwards reads the status again and shows [work]'s result line or
     * its failure. A check ([OneiosFlow.Job.CHECK]) whose `status` itself fails keeps that failure, so
     * the screen can say why (before, it stayed on "Checking…").
     */
    private fun job(ctx: Context, phase: Phase, kind: OneiosFlow.Job, first: String, onOk: (() -> Unit)? = null, work: (Context) -> String?) {
        val readOnly = kind == OneiosFlow.Job.CHECK || kind == OneiosFlow.Job.PATCHES
        // Replacing the APK stops this process. Don't start a migration while
        // Android is awaiting consent to replace it; never block the way back.
        val upgrading = OneiosUpgradeReports.kind(kind)
        if (OneiosUpgradeReports.blocksDuringAppUpdate(kind) && AppUpdater.replacingApp && !state.busy) {
            val why = "Finish or cancel the OneOS app update before updating iOS."
            update(state.copy(last = kind, failed = true, message = why, failure = why, failureAt = null))
            return
        }
        // OneiOS #549: on a GPU iOS cannot run on, nothing is downloaded, staged or switched (before any trace, so
        // no failure report is queued either). Reading, the way back and removal stay.
        if (kind !in GPU_UNSUPPORTED_ALLOWED && !state.busy) OneiosGpu.unsupported(ctx)?.let { u ->
            update(state.copy(last = kind, failed = true, message = u.message, failure = u.message, failureAt = null))
            return
        }
        if (!canStart(readOnly)) {
            if (!state.busy) {
                val why = "${blocker(readOnly) ?: "Another task"} is still running. Wait for it to finish and try again."
                update(state.copy(last = kind, failed = true, message = why, failure = why, failureAt = null))
            }
            return
        }
        val app = ctx.applicationContext
        cancelled = false
        meter.reset()
        update(state.copy(phase = phase, job = kind, last = null, failure = null, failureAt = null, switchAttempt = null, message = first, since = SystemClock.elapsedRealtime(), waitingFor = null, failed = false, done = 0, total = 0, file = null, bytesPerSecond = 0, etaSeconds = null))
        // Before the work, from the screen the user tapped: Android only lets a visible app start it.
        if (state.copying) OneiosService.start(app)
        val before = state.status
        executor.execute {
            upgrade = upgrading?.let {
                val target = if (kind == OneiosFlow.Job.UPDATE_IKERNEL) OneiosNativeUpdate.TARGET_BUILD else null
                OneiosUpgradeReports.Trace(
                    app = app,
                    kind = it,
                    before = before,
                    target = target,
                    operation = OneiosUpgradeReports.operationLabel(kind),
                    engine = before?.engine?.word,
                )
            }
            val result = runCatching { work(app) }
            val stopped = cancelled
            val lastStep = state.message
            val offered = if (kind == OneiosFlow.Job.CHECK || kind == OneiosFlow.Job.DOWNLOAD_RUNTIME) offered(app)
                else state.offered ?: offered(app)
            // A check shows the stage as soon as root has said it, and the last check as it runs (OneiosStatus.partial).
            val partial: ((OneiosStatus) -> Unit)? = if (kind == OneiosFlow.Job.CHECK) { st -> update(state.copy(status = st, offered = offered)) } else null
            val read = runCatching {
                cancelled = false
                if (kind == OneiosFlow.Job.SWITCH && result.isSuccess) {
                    // A detached switch repeats preflight, then prepares V54. Even status --check
                    // takes the same exclusive directory lock. Don't race that preparation.
                    statusAt = 0L
                    before?.copy(ready = false, checking = true)
                } else readStatus(app, partial).also { refreshed ->
                    if (kind == OneiosFlow.Job.UPDATE_IKERNEL && result.isSuccess && !refreshed.nativeUpdated) {
                        throw Failed("Could not confirm iOS 27.3 as the active installation. Check again before switching.")
                    }
                }
            }
            // (Not a partial answer: a status that failed keeps the one from before the job.)
            val status = read.getOrNull() ?: before
            nativeUpdate.completed(kind, result.isSuccess, read.getOrNull())
            // A successful change followed by a failed read needs Check again, not another write.
            // During a switch or return, One UI can stop before the follow-up status answers.
            val statusFailure = result.isSuccess && read.isFailure && kind != OneiosFlow.Job.SWITCH && kind != OneiosFlow.Job.RETURN
            val why = (result.exceptionOrNull() ?: read.exceptionOrNull()?.takeIf { statusFailure })?.let(OneiosFailure::cause)
            // Persist the original operation even if the follow-up check changes
            // the visible retry action. A user cancellation is not a failure.
            runCatching {
                if (statusFailure) upgrade?.step(Stage.POSTCHECK)
                upgrade?.end(why, read.getOrNull(), stopped, phaseLabel = lastStep)
                if (kind == OneiosFlow.Job.CHECK && why == null) OneiosUpgradeReports.checked(app, status)
            }
            upgrade = null
            val failedStep = when {
                !statusFailure -> lastStep
                kind == OneiosFlow.Job.CHECK -> state.message
                else -> "The operation finished. Reading the updated status failed."
            }
            update(
                State(
                    Phase.IDLE, status, offered, why ?: result.getOrNull(), failed = why != null,
                    last = when {
                        statusFailure -> OneiosFlow.Job.CHECK
                        result.exceptionOrNull() is PatchReadFailed -> OneiosFlow.Job.PATCHES
                        else -> kind
                    }, failure = why,
                    failureAt = failedStep?.takeIf { why != null },
                    switchAttempt = state.switchAttempt,
                    since = if (kind == OneiosFlow.Job.SWITCH) state.since else 0L,
                    addonIssue = state.addonIssue.takeUnless { result.isSuccess && kind in setOf(OneiosFlow.Job.PATCHES, OneiosFlow.Job.REMOVE, OneiosFlow.Job.IMPORT_IMAGE) },
                    runtimeRecord = record(app, OneiosKind.RUNTIME), imageRecord = record(app, OneiosKind.IMAGE),
                    patches = patchesRead,
                ),
            )
            if (result.isSuccess) onOk?.invoke()
            // Opt-in performance telemetry of the last session: only after a check that found no session open (it
            // returns at once when the user did not opt in; the send runs on its own thread, at most every 30 min).
            if (why == null && kind == OneiosFlow.Job.CHECK) {
                com.fahadali.oneos.ui.OneiosTelemetry.maybeSend(app, status)
                OneiosCrashReports.checkAfterReturn(app, status)
            }
        }
    }

    // --- What the screen calls --------------------------------------------------------

    /** Read only: what is staged and whether a switch would start. */
    fun refresh(ctx: Context) {
        // The committed devices.json (OneiosDevices): at most once a day, off the main thread, silent offline.
        OneiosDevices.maybeFetch(ctx)
        refresh(ctx.applicationContext, 0)
    }

    /**
     * The check, or, while another job of the app runs ([blocker]), a wait for it that the screens show
     * ([State.waitingFor], with its seconds): every 2 s it looks again and starts the check once that job has ended,
     * for at most 10 minutes, then says so. Before 2026-11-22 a check that found another job running did nothing, and
     * iOS 27's page kept its button spinning with no status and no reason until something else read the status.
     */
    private fun refresh(app: Context, tries: Int) {
        if (state.busy) return
        val other = blocker(readOnly = true)
        if (other == null) {
            main.removeCallbacksAndMessages(WAIT)
            job(app, Phase.CHECKING, OneiosFlow.Job.CHECK, "Checking what is on this phone…") { null }
            return
        }
        if (tries >= 300) {
            update(state.copy(waitingFor = null, last = OneiosFlow.Job.CHECK, failed = true,
                failure = "$other is still running after 10 minutes: Check again when it has ended"))
            return
        }
        if (state.waitingFor != other) update(state.copy(waitingFor = other, since = if (state.waitingFor == null) SystemClock.elapsedRealtime() else state.since))
        main.removeCallbacksAndMessages(WAIT)
        main.postAtTime({ refresh(app, tries + 1) }, WAIT, SystemClock.uptimeMillis() + 2_000)
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val WAIT = Any()

    /**
     * [refresh], unless root answered a whole status less than [maxAgeMs] ago and the screen shows it: a screen that
     * comes back (from the picker, Make iOS image, the logs) does not ask root again for what it just said.
     * A detached switch invalidates the cache. Check again always asks.
     */
    fun refreshIfStale(ctx: Context, maxAgeMs: Long = 30_000) {
        val s = state
        // Coming back from Switch, Patches or the picker must not replace the failed operation
        // with an unrelated successful status read. Check again remains explicit.
        if (s.failed && s.last != OneiosFlow.Job.CHECK && s.status?.sessionOpen != true) return
        if (s.status != null && !s.failed && !s.status.sessionOpen && statusAt != 0L && SystemClock.elapsedRealtime() - statusAt < maxAgeMs) return
        refresh(ctx)
    }

    /** The runtime package of OneiOS's latest release, or of [tag]. */
    fun downloadRuntime(ctx: Context, tag: String?) = job(ctx, Phase.DOWNLOADING, OneiosFlow.Job.DOWNLOAD_RUNTIME, "Looking for the OneiOS runtime…") { app ->
        val (_, line) = stageRelease(app, tag, unless = null)
        if (line == null) return@job null
        val healed = healAddonsAfterUpdate(app)
        if (healed == null) line else "$line; $healed"
    }

    /**
     * Make iOS image's runtime step ([OneiosMakeImage.Io.latestRuntime]): the latest release's runtime downloaded and
     * staged as [downloadRuntime] does, unless its version is [unless] (the staged one: then nothing is downloaded).
     * Runs on the caller's thread, [OneiosToolJob]'s flow, while no other job can start; meanwhile this job's state
     * is a download like [downloadRuntime]'s (Set up iOS 27 and the flow's screen show its bytes, Stop cancels it), and
     * afterwards it holds root's new status, as after any job.
     */
    internal fun stageLatestForMakeImage(app: Context, unless: String?): OneiosMakeImage.Runtime {
        if (state.busy) return OneiosMakeImage.Runtime.Failed("another iOS job runs")
        OneiosGpu.unsupported(app)?.let { return OneiosMakeImage.Runtime.Failed(it.message) }
        cancelled = false
        meter.reset()
        update(state.copy(phase = Phase.DOWNLOADING, job = OneiosFlow.Job.DOWNLOAD_RUNTIME, last = null, failure = null, failureAt = null, message = "Looking for the OneiOS runtime…",
            failed = false, done = 0, total = 0, file = null, bytesPerSecond = 0, etaSeconds = null))
        val result = runCatching { stageRelease(app, null, unless) }
        val why = result.exceptionOrNull()?.let(OneiosFailure::cause)
        val offered = offered(app)
        val status = runCatching { cancelled = false; readStatus(app) }.getOrNull() ?: state.status
        val (release, line) = result.getOrNull() ?: (null to null)
        update(
            State(
                Phase.IDLE, status, offered, why ?: line ?: "OneiOS runtime ${release?.version} is the newest; it is staged already.", failed = why != null,
                last = OneiosFlow.Job.DOWNLOAD_RUNTIME, failure = why, failureAt = state.message?.takeIf { why != null },
                runtimeRecord = record(app, OneiosKind.RUNTIME), imageRecord = record(app, OneiosKind.IMAGE),
            ),
        )
        return when {
            why != null || release == null -> OneiosMakeImage.Runtime.Failed(why ?: "no runtime in the release")
            line == null -> OneiosMakeImage.Runtime.Same(release.version)
            else -> OneiosMakeImage.Runtime.Staged(release.version)
        }
    }

    /** Root's status that another flow read (Make iOS image's last one): the iOS screens show it, when no job runs. */
    internal fun statusRead(app: Context, result: Result<OneiosStatus>) {
        val st = result.getOrElse {
            val problem = OneiosFailure.cause(it)
            statusAt = 0
            if (!state.busy) update(state.copy(last = OneiosFlow.Job.CHECK, failure = problem, failed = true,
                message = problem, failureAt = "Reading status after staging the iOS image"))
            return
        }
        statusAt = SystemClock.elapsedRealtime()
        if (!state.busy) update(state.copy(status = st, failed = false, failure = null, failureAt = null, message = null,
            runtimeRecord = record(app, OneiosKind.RUNTIME), imageRecord = record(app, OneiosKind.IMAGE)))
    }

    /** Match the update banner's runtime selection; a specifically requested release never falls back. */
    private fun runtimeRelease(tag: String?): OneiosRelease {
        val api = http(
            if (tag == null) OneiosAppReleases.RECENT_API else OneiosReleases.apiUrl(tag),
            accept = "application/vnd.github+json",
        )
        if (api.first == 404) throw Failed(OneiosReleases.noRelease(tag))
        if (api.first != 200) throw Failed("GitHub answered ${api.first} for the release")
        val body = api.second.toString(Charsets.UTF_8)
        if (tag == null) {
            return OneiosAppReleases.recent(body)
                .getOrElse { throw Failed(it.message ?: "could not read the releases") }
                .runtime ?: throw Failed("No recent OneiOS release has a runtime package.")
        }
        return OneiosReleases.parse(body).getOrElse { throw Failed(it.message ?: "no runtime in the release") }
    }

    /**
     * The runtime package of OneiOS's latest release (or of [tag]) downloaded and staged: the release, and the line
     * for the screen; that line is null when the release's version is [unless] (nothing was downloaded).
     */
    private fun stageRelease(app: Context, tag: String?, unless: String?, onlyNewer: Boolean = false): Pair<OneiosRelease, String?> {
        val t = tag?.trim()?.takeIf { it.isNotEmpty() }
        if (t != null && !OneiosReleases.validTag(t)) throw Failed("The entered text is not a release tag")
        val release = runtimeRelease(t)
        if (unless != null && (release.version == unless || (onlyNewer && OneiosAppReleases.compareVersions(release.version, unless) <= 0))) {
            return release to null
        }
        upgrade?.step(Stage.DOWNLOAD, release.version.takeIf { upgrade?.kind == OneiosUpgrade.Kind.RUNTIME })
        val shaAnswer = http(release.sha256Url)
        if (shaAnswer.first != 200) throw Failed("${release.assetName}.sha256 could not be downloaded (${shaAnswer.first})")
        val sha = OneiosReleases.parseSha256(shaAnswer.second.toString(Charsets.UTF_8), release.assetName)
            ?: throw Failed("${release.assetName}.sha256 does not hold its SHA-256")
        val dir = File(app.cacheDir, "oneios").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, release.assetName)
        return try {
            download(release.assetUrl, file, release.assetBytes, sha)
            upgrade?.step(Stage.VERIFY)
            meter.reset()
            val m = stage(app, OneiosKind.RUNTIME) { file.inputStream() }
            remember(app, m)
            release to (runtimeLine(m) + " (release ${release.tag})")
        } finally {
            file.delete()
        }
    }

    /** "I have the file": a runtime package or the iOS image set, through the picker's read grant. */
    fun importFile(ctx: Context, kind: OneiosKind, uri: Uri) = job(
        ctx, Phase.STAGING, if (kind == OneiosKind.RUNTIME) OneiosFlow.Job.IMPORT_RUNTIME else OneiosFlow.Job.IMPORT_IMAGE, "Reading the file…",
    ) { app ->
        val m = stage(app, kind) {
            app.contentResolver.openInputStream(uri) ?: throw Failed("the picked file cannot be opened")
        }
        remember(app, m)
        when (kind) {
            OneiosKind.RUNTIME -> {
                val line = runtimeLine(m)
                val healed = healAddonsAfterUpdate(app)
                if (healed == null) line else "$line; $healed"
            }
            OneiosKind.IMAGE -> "iOS ${m.version}${m.build?.let { " ($it)" }.orEmpty()} image set is staged: ${m.files.size} files, ${Units.bytes(m.bytes)}."
        }
    }

    /**
     * The switch. [ticked] is the experimental tick and [notThisPhoneTicked] the not-this-phone
     * warning's (OneiosSwitchConfirm's boxes); the gate and root's own preflight both have to pass,
     * and a refusal changes nothing. When it works One UI's framework stops, and this app with it.
     */
    // --- Kernel updates (docs/oneios.md, "Kernel updates") ------------------------------

    /**
     * The staged runtime's prelink pairing inputs for [kernelBuild] (`runtime/lib/kb/<BUILD>/kb.json`, reported by
     * root's `status` `rtkb` lines). A runtime older than `lib/kb/` says so ([noKbFor]).
     */
    internal fun kbInputs(st: OneiosStatus?, kernelBuild: String = OneiosImageChoice.IOS_27.build): OneiosKb =
        st?.runtimeKbs?.get(kernelBuild) ?: throw NoKb(noKbFor(kernelBuild))

    /** The staged runtime carries no pairing files for a build ([kbInputs]): update the OneiOS runtime first. */
    internal class NoKb(message: String) : IOException(message)

    /** The words for a runtime without `lib/kb/<BUILD>/`. */
    internal fun noKbFor(kernelBuild: String): String {
        val name = OneiosImageChoice.ofBuild(kernelBuild)?.title ?: kernelBuild
        return "the staged OneiOS runtime carries no pairing files for $name (lib/kb/$kernelBuild): get the latest OneiOS runtime first"
    }

    /**
     * The newest release's runtime kernel against the staged one. Read only:
     * downloads the new runtime package to the cache, reads its runtime.json
     * (no staging), compares its kernel for the staged set's build (`kernel`,
     * or its `kernels[]` entry for iOS 27.2.1) with the staged one.
     */
    fun checkKernel(ctx: Context) = job(ctx, Phase.CHECKING, OneiosFlow.Job.CHECK, "Looking for a newer OneiOS kernel…") { app ->
        val line = checkKernelNow(app)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_KERNEL_CHECK, line).apply()
        line
    }

    private fun checkKernelNow(app: Context): String {
        val release = runtimeRelease(null)
        val shaAnswer = http(release.sha256Url)
        if (shaAnswer.first != 200) throw Failed("${release.assetName}.sha256 could not be downloaded (${shaAnswer.first})")
        val sha = OneiosReleases.parseSha256(shaAnswer.second.toString(Charsets.UTF_8), release.assetName)
            ?: throw Failed("${release.assetName}.sha256 does not hold its SHA-256")
        val dir = File(app.cacheDir, "oneios-kernel").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, release.assetName)
        return try {
            download(release.assetUrl, file, release.assetBytes, sha)
            val manifest = tar(file.inputStream()).use { z ->
                val reader = TarReader(z)
                val found = OneiosPackage.manifestFirst(reader, OneiosKind.RUNTIME)
                    ?: throw Failed("${release.assetName} holds no runtime.json")
                OneiosManifests.parse(OneiosKind.RUNTIME, found.text).getOrElse { throw Failed(it.message ?: "runtime.json is not valid") }
            }
            val staged = readStatus(app)
            // The staged set's kernel build: 24A446 as before (and with no set), 24B156 for an iOS 27.2.1 set.
            val build = OneiosImageChoice.kernelBuildOf(staged.image?.build ?: OneiosImageChoice.IOS_27.build)
            val latest = manifest.kernelFor(build)
            val have = stagedKernel(app, staged, build)?.buildId
            if (latest == null && build != OneiosImageChoice.IOS_27.build) {
                "The release's runtime carries no kernel for ${OneiosImageChoice.ofBuild(build)?.title ?: build} (release ${release.tag})."
            } else {
                OneiosManifests.kernelUpdate(have, latest)
                    ?: "The staged kernel ${have ?: "is unknown"} is current (release ${release.tag})."
            }
        } finally {
            file.delete()
        }
    }

    /**
     * Optional, with no download: Apple's decoded kernelcache from a file a PC wrote (OneiOS's image build leaves
     * `kernelcache.macho`), checked against the profile's pin of the staged set's build (the last status read), into
     * the stage's `kb/` (or `kb-24B156/`). Update the kernel fetches it from Apple itself, so this is only for a phone
     * without a network.
     */
    fun importKernelcache(ctx: Context, uri: Uri) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.STAGE_KB, "Reading the kernelcache…") { app ->
            val st = readStatus(app)
            val build = OneiosImageChoice.kernelBuildOf(st.image?.build ?: OneiosImageChoice.IOS_27.build)
            val kb = kbInputs(st, build)
            importKernelcache(app, kb, uri)
            "Apple's kernelcache is staged: it pairs only with the ${kb.build} prelink inputs."
        }

    private fun importKernelcache(app: Context, kb: OneiosKb, uri: Uri): String {
        val dir = File(app.cacheDir, "oneios-kernel").apply { mkdirs() }
        val file = File(dir, "kernelcache.macho")
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(1 shl 20)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        total += n
                        bytes(total, total, force = false)
                    }
                    val sha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!sha.equals(kb.kernelcacheSha256, ignoreCase = true)) {
                        throw Failed("this kernelcache is not the ${kb.build} one the profile pins (SHA-256 differs): " +
                            "import the kernelcache.macho your PC wrote when it built the image set.")
                    }
                    step("Staging kernelcache.macho…")
                    must(root(app, OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", total.toString(), sha) + kbDirArg(kb.build),
                        RootShell.Feed { o -> file.inputStream().use { it.copyTo(o) } }))
                    return sha
                }
            } ?: throw Failed("the picked file cannot be opened")
        } finally {
            file.delete()
        }
    }

    /**
     * Activates the kernel the phone built (`tool work`, prelink): [kcSha256]
     * is the collection's SHA-256 as the tool reported it. Checks first (the
     * image set's build, the staged kernelcache of that build, the staged
     * runtime's kernel for it), then the old set aside, the new files in with
     * fresh hashes, lists, manifest and configs, and a receipt where the session
     * logs live. Refuses during a session; the kept set is the fallback
     * (`restoreKernel`). For an iOS 27.2.1 set root's `finish kernel` also gets
     * `kb-24B156` and the runtime's 24B156 xnu path, and checks the set is 24B156.
     */
    fun activateKernel(ctx: Context, kcSha256: String) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.FINISH_KERNEL, "Activating the phone-built kernel…", onOk = { OneiosToolJob.kernelActivated(kcSha256) }) { app ->
            val st = readStatus(app)
            val build = OneiosImageChoice.kernelBuildOf(st.image?.build ?: OneiosImageChoice.IOS_27.build)
            val kb = kbInputs(st, build)
            val kernel = stagedKernel(app, st, build)
            OneiosManifests.kernelProblem(st.image?.build, kb, st.kbOf(build).kernelcacheSha256, kernel != null)?.let { throw Failed(it) }
            val bid = kernel?.buildId ?: throw Failed("the staged runtime carries no kernel")
            val more = if (build == OneiosImageChoice.IOS_27.build && kernel.path == "kernel/xnu.macho") emptyList() else listOf(OneiosImageChoice.kbDirOf(build), kernel.path)
            upgrade?.step(Stage.ACTIVATE)
            val done = must(root(app, OneiosRoot.Verb.FINISH, listOf("kernel", kcSha256.lowercase(java.util.Locale.ROOT), bid) + more))
            // An iOS 16.5 set: what root did with the A56's GPU addon too (its a56-gpu line).
            OneiosKernelUpdate.activatedText(bid, done.reply.results)
        }

    /** Root's last word for another build's pairing files (`kb-24B156`); none for 24A446's `kb/`, as before. */
    private fun kbDirArg(kernelBuild: String): List<String> =
        if (kernelBuild == OneiosImageChoice.IOS_27.build) emptyList() else listOf(OneiosImageChoice.kbDirOf(kernelBuild))

    /** Upgrade in One UI. Only the user can approve the subsequent switch. */
    fun updateIkernel(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.UPDATE_IKERNEL, "Checking the current iOS installation…") { app ->
            val result = nativeUpdate.install(
                initial = readStatus(app).also { upgrade?.installed(it) },
                updateRuntime = { installed ->
                    upgrade?.step(Stage.RUNTIME)
                    say("Checking for a newer OneiOS runtime…")
                    val (_, line) = stageRelease(app, null, unless = installed, onlyNewer = true)
                    if (line != null) {
                        healAddonsAfterUpdate(app)
                        update(state.copy(done = 0, total = 0, file = null))
                    }
                    say("Checking the updated runtime…")
                    readStatus(app).also { upgrade?.installed(it) }
                },
                updateNative = {
                    upgrade?.step(Stage.CHECK)
                    must(
                        root(
                            app, OneiosRoot.Verb.UPDATE_IKERNEL,
                            silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                            onLine = { reply ->
                                reply.steps.lastOrNull()?.takeIf { it != state.message }?.let { label ->
                                    upgrade?.step(OneiosUpgrade.nativeStep(label))
                                    say(label)
                                }
                            },
                        ),
                    ).reply.results
                },
            )
            upgrade?.step(Stage.POSTCHECK)
            say("Checking iOS 27.3 before switching…")
            result
        }

    /** Deletes the iOS copy the 27.3 update replaced. Root checks iOS 27.3 first and refuses during a session. */
    fun removeOldIos(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.REMOVE_OLD_IOS, "Checking iOS 27.3…") { app ->
            val done = must(
                root(
                    app, OneiosRoot.Verb.REMOVE_OLD_IOS,
                    silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply -> reply.steps.lastOrNull()?.takeIf { it != state.message }?.let(::say) },
                ),
            )
            val bytes = OneiosNativeUpdate.freed(done.reply.results) ?: throw Failed("Root did not confirm that the old iOS copy is gone.")
            if (bytes == 0L) "There was no old iOS copy." else "Old iOS copy deleted: ${Units.bytes(bytes)} freed."
        }

    /** Local repair, not a switch: leave the phone in One UI and refresh preflight afterwards. */
    fun repairIkernel(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.REPAIR_IKERNEL, "Checking the staged runtime and image…") { app ->
            upgrade?.step(Stage.PREPARE, label = "Checking the staged runtime and image…")
            must(
                root(
                    app, OneiosRoot.Verb.REPAIR_IKERNEL,
                    // Local image hashing and unpacking can take minutes without an output line.
                    silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply ->
                        reply.steps.lastOrNull()?.takeIf { it != state.message }?.let { label ->
                            upgrade?.noteLine(label)
                            say(label)
                        }
                    },
                ),
            )
            "iKernel files verified."
        }

    /** Prepare the separate experimental macOS root (`$STAGE/ikernel-macos-root`) in One UI. Never touches iOS. */
    fun prepareMacos(ctx: Context, ipsw: String? = null) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.PREPARE_MACOS, ctx.getString(R.string.oneios_macos_prepare_check)) { app ->
            upgrade?.step(Stage.PREPARE, label = ctx.getString(R.string.oneios_macos_prepare_check))
            val arg = ipsw?.trim()?.takeIf { it.isNotEmpty() }
            val args = listOfNotNull(arg)
            val problems = OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, args)
            if (problems.isNotEmpty()) throw Failed(problems.first())
            must(
                root(
                    app, OneiosRoot.Verb.PREPARE_MACOS, args,
                    silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply ->
                        reply.steps.lastOrNull()?.takeIf { it != state.message }?.let { label ->
                            upgrade?.noteLine(label)
                            say(label)
                        }
                    },
                ),
            )
            app.getString(R.string.oneios_macos_prepare_done)
        }

    /** Download and stage the Gunyah guest in One UI. Switching remains a separate user action. */
    fun prepareGunyah(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.GUNYAH_PREPARE, ctx.getString(R.string.oneios_gunyah_prepare_check)) { app ->
            upgrade?.step(Stage.PREPARE, label = ctx.getString(R.string.oneios_gunyah_prepare_check))
            must(
                root(
                    app, OneiosRoot.Verb.GUNYAH_PREPARE,
                    silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply ->
                        reply.steps.lastOrNull()?.takeIf { it != state.message }?.let { label ->
                            upgrade?.noteLine(label)
                            say(label)
                        }
                    },
                ),
            )
            app.getString(R.string.oneios_gunyah_prepare_done)
        }

    /** Deletes the Gunyah guest and what a failed setup left, so setup starts over. */
    fun resetGunyah(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.GUNYAH_RESET, ctx.getString(R.string.oneios_gunyah_reset_running)) { app ->
            upgrade?.step(Stage.PREPARE, label = ctx.getString(R.string.oneios_gunyah_reset_running))
            must(
                root(
                    app, OneiosRoot.Verb.GUNYAH_RESET,
                    silenceMs = 5 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply ->
                        reply.steps.lastOrNull()?.takeIf { it != state.message }?.let { label ->
                            upgrade?.noteLine(label)
                            say(label)
                        }
                    },
                ),
            )
            app.getString(R.string.oneios_gunyah_reset_done)
        }

    /**
     * The storage page's picked old files ([OneiosUsage]). The old iOS copy and the Gunyah guest go through their own
     * verbs, which check iOS 27.3 and end a setup that still runs. Root refuses all of them during a session.
     */
    fun cleanStorage(ctx: Context, parts: List<OneiosUsage.Part>) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.CLEAN_STORAGE, ctx.getString(R.string.oneios_usage_running)) { app ->
            fun run(verb: OneiosRoot.Verb, args: List<String> = emptyList()) = must(
                root(
                    app, verb, args, silenceMs = 30 * 60_000L, firstLineMs = ROOT_FIRST_LINE_MS,
                    onLine = { reply -> reply.steps.lastOrNull()?.takeIf { it != state.message }?.let(::say) },
                ),
            )
            fun free() = app.filesDir.usableSpace
            val before = free()
            // Remove the replaced native copy first while ikernel-root is still present for old-v54 verification.
            if (OneiosUsage.Part.OLD_IOS in parts) run(OneiosRoot.Verb.REMOVE_OLD_IOS)
            val plain = parts.filter { it in OneiosUsage.PLAIN }.map { it.id }
            if (plain.isNotEmpty()) run(OneiosRoot.Verb.STORAGE, listOf("clean") + plain)
            if (OneiosUsage.Part.GUNYAH in parts) run(OneiosRoot.Verb.GUNYAH_RESET)
            app.getString(R.string.oneios_usage_done, Units.bytes((free() - before).coerceAtLeast(0)))
        }

    /** Back to the kept kernel set after a kernel update, with its own receipt. */
    fun restoreKernel(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.RESTORE_KERNEL, "Restoring the kept kernel set…") { app ->
            must(root(app, OneiosRoot.Verb.RESTORE, listOf("kernel")))
            "The kept kernel set is the image's again."
        }

    /**
     * The FairPlay kit onto the staged image set (docs/corefp.md, [OneiosCorefp]): the installed Apple Music
     * package's `libCoreFP.so` set as `overlay/userland/corefp/...`, through root's `corefp-place` and the staged
     * runtime's `oneios-tool image corefp-place`. No PC, no network. The package is the app's own read of the
     * phone's PackageManager; root gets its base APK.
     */
    fun placeCorefp(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.COREFP_PLACE, "Putting Apple Music's FairPlay kit into the image…") { app ->
            placeCorefpRun(app)
        }

    /**
     * Fetch Apple Music's APK from APKPure into the stage (root's `corefetch`, `oneios-tool corefp fetch`),
     * extract only `libCoreFP.so` into `overlay/userland/corefp/` of the staged image set (root's
     * `corefp-place`), and remove the fetched APK (never installed). Always called after explicit one-tap
     * user consent; never run silently during auto-heal.
     */
    fun fetchAndPlaceCorefp(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.COREFP_FETCH, "Fetching Apple Music's APK and extracting the FairPlay kit…") { app ->
            fetchAndPlaceCorefpRun(app)
        }

    private fun placeCorefpRun(app: Context): String {
        val installed = OneiosCorefp.installed(app.packageManager)
        OneiosCorefp.problem(installed)?.let { throw Failed(it) }
        return placeCorefpFrom(app, installed!!.apks)
    }

    private fun fetchAndPlaceCorefpRun(app: Context): String {
        val fetched = try {
            val r = placement(root(app, OneiosRoot.Verb.COREFETCH, listOf(OneiosRoot.COREFP_FETCH_DIR)))
            r.reply.results.lastOrNull { it.startsWith("corefetch fetched ") }
                ?: throw Failed("The Apple Music fetch did not confirm a download.")
        } catch (e: Failed) {
            if (e.message?.startsWith("corefetch none") == true || e.message?.contains("is not empty") != true) throw e
            // Left over from an earlier interrupted run: place from the fetched folder directly (which removes it).
            null
        }
        val placed = placeCorefpFrom(app, listOf(OneiosRoot.COREFP_FETCH_DIR))
        return listOfNotNull(fetched, placed).joinToString("; ")
    }

    private fun placeCorefpFrom(app: Context, targets: List<String>): String {
        val done = placement(root(app, OneiosRoot.Verb.COREFP_PLACE, targets))
        readAfterPlacement(app)
        return when {
            done.reply.results.any { it.startsWith("corefp placed ") } ->
                "The FairPlay kit is in the image set: " + done.reply.results.first { it.startsWith("corefp placed ") }
            else -> "The FairPlay kit was placed: the set passes its checks."
        }
    }

    // --- The FairPlay, Apple ID shim and SAPD pieces (docs/oneios.md, "Patches") -------------------

    /** What root's `patches` last answered; the job's own result, kept for the state the screens read. */
    @Volatile private var patchesRead: OneiosPatches.Report? = null

    private fun placement(answer: OneiosRootRunner.Answer): OneiosRootRunner.Answer = must(answer).also {
        OneiosPatches.notPlaced(it.reply.results)?.let { reason -> throw Failed(reason) }
    }

    private fun readAfterPlacement(app: Context) {
        patchesRead = null // A stale Missing row would offer to run the successful write again.
        try {
            patchesRead = readPatches(app)
        } catch (e: Exception) {
            throw PatchReadFailed(e)
        }
    }

    /** Root's `patches` (read only): what the staged set and its runtime carry, and what is missing. */
    private fun readPatches(app: Context): OneiosPatches.Report {
        val r = must(root(app, OneiosRoot.Verb.PATCHES))
        return OneiosPatches.parse(r.reply.results) ?: throw Failed("root's patch list could not be read")
    }

    /**
     * Read only: the FairPlay, Apple ID shim and SAPD pieces of the staged set (the patches screen's list).
     * Root runs the staged runtime's `oneios-tool image patches` and writes nothing.
     */
    fun patches(ctx: Context) =
        job(ctx, Phase.CHECKING, OneiosFlow.Job.PATCHES, "Reading what the staged set carries…") { app ->
            val report = readPatches(app)
            patchesRead = report
            report.line
        }

    /**
     * The staged runtime's add-on into the image set (root's `addon-merge`): `kernel.kc.gpuaddon`,
     * `overlay/userland/owner-trust.json` and the set's `manifest.json`, with image.sha256 and image.ids rewritten.
     * A refusal leaves the set exactly as it was; the list is read again afterwards. When the set's sidecar holds
     * stale members a runtime update replaced ([--replace]), the first attempt names them and the merge is tried
     * once more with `--replace`, so a stale sidecar never blocks the update's features.
     */
    fun mergeAddon(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.ADDON_MERGE, "Merging the runtime's add-on into the image…") { app ->
            mergeAddonRun(app, replace = false)
        }

    /**
     * One merge, retrying once with `replace` when the sidecar's stale members conflict with the runtime's.
     * Shared by the tap and the after-update check, so both heal a stale sidecar the same way.
     */
    private fun mergeAddonRun(app: Context, replace: Boolean): String {
        val done = try {
            placement(root(app, OneiosRoot.Verb.ADDON_MERGE, if (replace) listOf("replace") else emptyList()))
        } catch (e: Failed) {
            if (!replace && e.message?.startsWith("addon none") != true && e.message?.contains("neither was chosen") == true) {
                val retried = placement(root(app, OneiosRoot.Verb.ADDON_MERGE, listOf("replace")))
                val line =
                    retried.reply.results.lastOrNull { it.startsWith("addon ") } ?: "The add-on was placed."
                readAfterPlacement(app)
                return "$line (the set's stale plug-ins were refreshed from the runtime)"
            }
            throw e
        }
        val line = done.reply.results.lastOrNull { it.startsWith("addon ") } ?: "The add-on was placed."
        readAfterPlacement(app)
        return line
    }

    /**
     * After a runtime was staged: put in every FairPlay, Apple ID shim and SAPD piece the patches list misses,
     * so the update's features work out of the box. The add-on first (retrying once with `--replace` on a stale
     * sidecar), then Apple Music's FairPlay kit when it is installed, then the SAPD kit (fetched and placed).
     * Nothing missing returns null. Never throws: a refusal is reported in the returned lines, leaving the
     * staging result intact.
     */
    private fun healAddonsAfterUpdate(app: Context): String? {
        update(state.copy(addonIssue = null))
        val notes = mutableListOf<String>()
        fun issue(text: String): String {
            update(state.copy(addonIssue = listOfNotNull(state.addonIssue, text).joinToString("\n")))
            return text
        }
        fun nativeKit(): String? = runCatching {
            OneiosNativeKit.ensure(readStatus(app)) { verb, args ->
                val lines = must(root(app, verb, args)).reply.results
                if (verb == OneiosRoot.Verb.PATCHES) patchesRead = OneiosPatches.parse(lines)
                lines
            }
        }.getOrElse { issue("Native services: ${OneiosFailure.cause(it)}") }
        // Make iOS image and app reinstalls do not create a picker receipt. Limit
        // recovery on those installs to the native kit. Root still verifies the set.
        if (record(app, OneiosKind.IMAGE) == null) return nativeKit()
        var report = runCatching { readPatches(app) }.getOrElse {
            return issue("Add-on check: ${OneiosFailure.cause(it)}")
        }
        if (OneiosPatches.Action.ADDON_MERGE in report.actions()) {
            runCatching { mergeAddonRun(app, replace = false) }.onSuccess { notes += it }.onFailure {
                notes += issue("Add-on merge: ${OneiosFailure.cause(it)}")
                // A runtime without a matching hosted add-on can still stage native services.
                if (!cancelled && it !is PatchReadFailed) nativeKit()?.let(notes::add)
                return notes.joinToString("; ")
            }
            report = patchesRead ?: report
        }
        if (OneiosPatches.Action.COREFP in report.actions()) {
            val installed = OneiosCorefp.installed(app.packageManager)
            if (OneiosCorefp.problem(installed) == null) {
                runCatching { placeCorefpRun(app) }.onSuccess { notes += it }.onFailure {
                    notes += issue("FairPlay kit: ${OneiosFailure.cause(it)}")
                    if (it is PatchReadFailed) return notes.joinToString("; ")
                }
                report = patchesRead ?: report
            } else {
                // Never download from a third-party mirror without explicit user consent.
                notes += issue("FairPlay kit: ${OneiosCorefp.problem(installed)}")
            }
        }
        if (OneiosPatches.Action.SAPD in report.actions() && report.item("conf")?.state == OneiosPatches.State.APPLIED) {
            runCatching { placeSapdRun(app) }.onSuccess { notes += it }.onFailure {
                notes += issue("SAPD kit: ${OneiosFailure.cause(it)}")
            }
        }
        // On native iKernel installs, also refresh a stale staged sapd-kit (e.g. missing oneios-anisetted).
        if (!cancelled) nativeKit()?.let(notes::add)
        return notes.ifEmpty { null }?.joinToString("; ")
    }

    /**
     * The SAPD kit into a folder of the stage (root's `sapd-kit`, the staged runtime's `oneios-tool sapd
     * kit-fetch`), without placing it: every file line is checked by root against what the tool wrote.
     */
    fun fetchSapdKit(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.SAPD_KIT, "Fetching the SAPD kit…") { app ->
            val kit = placement(root(app, OneiosRoot.Verb.SAPD_KIT, listOf(OneiosRoot.SAPD_KIT_DIR, "replace")))
            kit.reply.results.lastOrNull { it.startsWith("kit ") } ?: "The SAPD kit was fetched."
        }

    /**
     * The SAPD kit fetched into the stage (root's `sapd-kit`) and placed in the image set (root's `sapd-place`):
     * the same three files as [mergeAddon]. A kit the tool has nothing for (`none`) is reported and nothing is
     * placed. A refusal leaves the set exactly as it was; the list is read again afterwards.
     */
    fun placeSapd(ctx: Context) =
        job(ctx, Phase.STAGING, OneiosFlow.Job.SAPD_PLACE, "Fetching the SAPD kit and putting it into the image…") { app ->
            placeSapdRun(app)
        }

    private fun placeSapdRun(app: Context): String {
        val kit = placement(root(app, OneiosRoot.Verb.SAPD_KIT, listOf(OneiosRoot.SAPD_KIT_DIR, "replace")))
        val fetched = kit.reply.results.lastOrNull { it.startsWith("kit placed ") }
            ?: throw Failed("The SAPD kit download did not confirm any files.")
        val done = placement(root(app, OneiosRoot.Verb.SAPD_PLACE, listOf(OneiosRoot.SAPD_KIT_DIR)))
        val placed = done.reply.results.lastOrNull { it.startsWith("sapd ") } ?: "The SAPD kit was placed."
        readAfterPlacement(app)
        return listOfNotNull(fetched, placed).joinToString("; ")
    }

    /**
     * [takeover]: the Android takeover's toggle (docs/oneios.md, "Android takeover"), off by default; only on a phone
     * whose profile offers it ([OneiosSystem.takeoverOfferedOn]). When [engine] is [OneiosEngine.IKERNEL], takeover
     * mode is forced automatically and root's `switch` receives `takeover ikernel`.
     */
    fun switch(
        ctx: Context,
        ticked: Boolean,
        notThisPhoneTicked: Boolean = false,
        takeover: Boolean = false,
        engine: OneiosEngine = OneiosEngine.XNU,
    ) {
        if (!canStart()) {
            val why = blocker() ?: "Another iOS job"
            update(state.copy(last = OneiosFlow.Job.SWITCH, failed = true, failureAt = null, failure = "$why is still running. Wait for it to finish, then switch again."))
            return
        }
        // Gunyah's own session stops One UI: never the Android takeover of xnuhost.
        val effectiveTakeover = (takeover && engine != OneiosEngine.GUNYAH) || engine == OneiosEngine.IKERNEL
        job(ctx, Phase.SWITCHING, OneiosFlow.Job.SWITCH, "Checking phone profile and switch gates…") { app ->
            val facts = FactProbe(app).collect(RootProbe(app).signals())
            val profile = Profiles.resolve(facts).profile
            val devices = OneiosDevices.current(app).devices
            val hostRow = OneiosSystem.hostDeviceFor(devices, facts.model, facts.socProps.model, facts.device)
            val offer = OneiosSystem.offer(facts, devices)
            val automatic = offer == OneiosSystem.Offer.AUTOMATIC
            if (offer == OneiosSystem.Offer.UNAVAILABLE || automatic != automaticProfile) {
                throw Failed("Device profile changed or unavailable. Recheck this phone before switching.")
            }
            // OneiOS #549: before anything is staged or One UI stops (job() refused it already; this reads it fresh).
            (OneiosGpuSupport.unsupported(facts) ?: OneiosGpu.unsupported(app))?.let { throw Failed(it.message) }
            if (automatic && (engine != OneiosEngine.IKERNEL || state.status?.ikernelReady != true)) {
                throw Failed("Automatic profiles need a current runtime with iKernel and hardware Metal. Update the runtime and try again.")
            }
            val gate = OneiosSystem.gate(profile, ticked, notThisPhoneTicked, hostRow)
            if (gate.level != Level.OK) throw Failed(if (gate.level == Level.BLOCK) gate.detail else "Tick the box first: ${gate.title}.")
            if (engine == OneiosEngine.XNU && takeover && !OneiosSystem.takeoverOfferedOn(profile, hostRow)) {
                throw Failed("${OneiosSystem.TAKEOVER_TITLE} is not offered on this phone.")
            }
            if (engine == OneiosEngine.IKERNEL && state.status?.ikernelReady == false) {
                throw Failed("iKernel needs a runtime with bin/ikernel and bin/ikernel-gpuhost")
            }
            if (profile?.id == Profiles.ID_A55) {
                OneiosSystem.a55ImageProblem(profile, readStatus(app).image?.build)?.let { throw Failed(it) }
            }
            if (profile?.id == Profiles.ID_A35 || hostRow?.name == "galaxy-a35") {
                OneiosSystem.a35ImageProblem(profile, hostRow, readStatus(app).image?.build)?.let { throw Failed(it) }
            }
            // This build's session scripts and boot screen, before every switch: an app update reaches the stage
            // without a new import. A refusal here (no stage yet, an open session) is not the answer: root's
            // preflight below gives that, and a stage that keeps its earlier scripts switches as it did before.
            val files = sessionFiles(app)
            for ((idx, s) in files.withIndex()) {
                if (cancelled) throw Failed("stopped")
                say("Staging session script ${idx + 1} of ${files.size}: ${s.name}…")
                val staged = root(app, OneiosRoot.Verb.SCRIPT, listOf(s.name, s.bytes.size.toString(), s.sha256), RootShell.Feed { it.write(s.bytes) })
                if (!staged.ok) break
            }
            say("Running pre-switch checks…")
            upgrade?.step(Stage.PREFLIGHT, label = "Running pre-switch checks…")
            var lastStep: String? = null
            val dispatched = must(
                root(
                    app,
                    OneiosRoot.Verb.SWITCH,
                    OneiosSystem.switchArgs(BuildConfig.VERSION_CODE, effectiveTakeover, engine, automatic),
                    silenceMs = 180_000,
                    onLine = { r ->
                        val step = r.steps.lastOrNull()
                        if (step != null && step != lastStep) {
                            lastStep = step
                            upgrade?.noteLine(step)
                            say(step)
                        }
                    },
                ),
            )
            // @@OK acknowledges only the launcher. Follow its own attempt even while status is being read.
            update(state.copy(switchAttempt = OneiosSwitchTrace.attempt(dispatched.reply.results), since = SystemClock.elapsedRealtime()))
            // The staged set's own iOS: "iOS 16.5" on the A56 (issue 73), "iOS 27.0.1" or "iOS 27.2.1" (the last status
            // read); the phone's recommended choice when none was read.
            val name = OneiosSystem.shortName(state.status?.bootVersion ?: OneiosImageChoice.of(profile).version)
            when {
                engine == OneiosEngine.IKERNEL && state.status?.guestOs == OneiosStatus.GUEST_OS_MACOS ->
                    "Switching to macOS (experimental · iKernel)…"
                engine == OneiosEngine.IKERNEL -> "Switching to $name (iKernel Native)…"
                engine == OneiosEngine.GUNYAH -> "Switching to iOS 27 (Gunyah)…"
                effectiveTakeover -> "Switching to $name (Android takeover)…"
                else -> "Switching to $name…"
            }
        }
    }

    /** Back to One UI, for a session that is still open while this app runs (one that never stopped One UI, or is stuck). */
    fun backToOneUi(ctx: Context) = job(ctx, Phase.SWITCHING, OneiosFlow.Job.RETURN, "Returning to One UI…") { app ->
        val r = must(root(app, OneiosRoot.Verb.RETURN))
        if (r.reply.ok == "return nothing") "No iOS session is open." else "Returning to One UI. If it cannot be done in place, the phone restarts."
    }

    fun remove(ctx: Context) = job(ctx, Phase.REMOVING, OneiosFlow.Job.REMOVE, "Removing the iOS files…") { app ->
        must(root(app, OneiosRoot.Verb.REMOVE, silenceMs = 10 * 60_000L))
        forget(app)
        File(app.cacheDir, "oneios").deleteRecursively()
        "The iOS runtime, image set and data were removed from this phone."
    }

    private fun runtimeLine(m: OneiosManifest): String =
        if (m.placeholder) "OneiOS runtime ${m.version} is staged. It carries a placeholder instead of xnuhost, so it cannot start iOS yet."
        else "OneiOS runtime ${m.version} is staged."

    // --- Staging ----------------------------------------------------------------------

    private fun tar(raw: InputStream): InputStream =
        // The window both packages are packed with is at most 2^27 (OneiOS's oneos/interface.md).
        ZstdInputStream(BufferedInputStream(raw, 1 shl 20)).setContinuous(false).setLongMax(27)

    /** The bytes of a long copy, as setup counts them: the screen hears of them every 250 ms. */
    private val meter = TransferMeter(SystemClock::elapsedRealtime, updateMs = 250, estimateMs = 5000)

    /** A new step: shown at once. */
    private fun step(what: String, file: String? = null) {
        val s = state
        if (s.message == what && s.file == file) return
        update(s.copy(message = what, file = file))
    }

    /**
     * [done] of [total] bytes, called for every buffer. 0.4.76 sent the screen a
     * state for every MiB, a few hundred a second, and the screen built all its
     * rows again for each one: that was the lag during an import.
     */
    private fun bytes(done: Long, total: Long, force: Boolean = false) {
        val m = meter.tick(done, total, force) ?: return
        update(state.copy(done = m.done, total = m.total, bytesPerSecond = m.bytesPerSecond, etaSeconds = m.etaSeconds))
    }

    /**
     * OneOS's boot screen files this build pins (`boot_status.sh`, `OneOSBootStatus.dex`, `oneos_boot_icon.png`):
     * they are small, and always this app's. Root stages them with every import and before every switch (the switch
     * and return scripts ship inside the OneiOS runtime package under `scripts/`).
     */
    private fun sessionFiles(app: Context): List<OneiosImport.Script> {
        val boot = BuildConfig.ONEIOS_BOOT_SCREEN_SHA256.split(',').map { it.substringBefore('=') to it.substringAfter('=') }
        if (boot.map { it.first } != OneiosRoot.BOOT_SCREEN_FILES) throw Failed("the boot screen files in the app are not the pinned ones")
        return boot.map { (name, pin) ->
            val b = app.assets.open("oneios/$name").use { it.readBytes() }
            if (Hashes.sha256(b) != pin) throw Failed("$name in the app is not the pinned one")
            OneiosImport.Script(name, b, pin)
        }
    }

    private fun stage(app: Context, kind: OneiosKind, open: () -> InputStream): OneiosManifest {
        val scripts = sessionFiles(app)
        val root = object : OneiosImport.Root {
            override fun run(verb: OneiosRoot.Verb, args: List<String>, feed: RootShell.Feed?, silenceMs: Long): String? {
                if (verb == OneiosRoot.Verb.FINISH) upgrade?.step(Stage.ACTIVATE)
                val r = root(app, verb, args, feed, silenceMs)
                return if (r.ok) null else r.problem
            }

            override fun abandon() = shells.forEach { it.cancel() }
        }
        val listener = object : OneiosImport.Listener {
            override fun step(text: String) = step(text, null)

            override fun file(index: Int, count: Int, file: OneiosFile) =
                step("Staging the ${kind.label}", OneiosImport.fileLine(index, count, file))

            override fun bytes(done: Long, total: Long) = bytes(done, total, force = done >= total)

            override fun stopped(): Boolean = cancelled
        }
        try {
            val m = OneiosImport(kind, root, listener).run({ tar(open()) }, scripts) { manifest ->
                if (kind == OneiosKind.RUNTIME && manifest.sessionAbi != OneiosSystem.SESSION_ABI) {
                    throw Failed("This runtime speaks session ABI ${manifest.sessionAbi}; this version of OneOS speaks ${OneiosSystem.SESSION_ABI}.")
                }
                manifest.minOneosFork?.let { need ->
                    if (!OneiosManifests.versionAtLeast(BuildConfig.VERSION_NAME, need)) {
                        throw Failed("This runtime needs OneOS $need or newer; this is ${BuildConfig.VERSION_NAME}.")
                    }
                }
                val target = if (kind == OneiosKind.RUNTIME) manifest.version else manifest.build
                upgrade?.step(Stage.STAGE, target.takeUnless { upgrade?.kind == OneiosUpgrade.Kind.NATIVE })
                bytes(0, manifest.bytes, force = true)
            }.manifest
            // The staged runtime's own device manifest (OneiosDevices' source 3): read again from the package, cheaply.
            if (kind == OneiosKind.RUNTIME) captureDevicesJson(app, open)
            return m
        } catch (e: OneiosImport.Failed) {
            throw Failed(e.message ?: "the import failed")
        }
    }

    /**
     * The staged runtime's `lib/devices.json` (OneiosDevices' source 3 of the device-list order), read again from the
     * package just staged: the tar is opened once more and only this member is read. A package without it (an older
     * runtime) leaves the previous copy, and a read that cannot be repeated (a one-shot stream) only loses the copy.
     */
    private fun captureDevicesJson(app: Context, open: () -> InputStream) {
        runCatching {
            tar(open()).use { z ->
                OneiosPackage.memberText(TarReader(z), "lib/devices.json")?.let { OneiosDevices.noteStagedRuntime(app, it) }
            }
        }
    }

    // --- Downloads (the runtime only, only from OneiOS's releases) ---------------------

    private fun open(url: String, accept: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "OneOS/${BuildConfig.VERSION_NAME}")
        if (accept != null) c.setRequestProperty("Accept", accept)
        connection = c
        return c
    }

    /** A small answer (the release JSON, the .sha256 file): its status and at most 1 MiB of it. */
    private fun http(url: String, accept: String? = null): Pair<Int, ByteArray> {
        val c = open(url, accept)
        try {
            val code = try {
                c.responseCode
            } catch (e: IOException) {
                throw Failed("No connection to GitHub (${e.message}).")
            }
            if (code != 200) return code to ByteArray(0)
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(1 shl 14)
                while (out.size() <= 1 shl 20) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            if (out.size() > 1 shl 20) throw Failed("the answer from GitHub is too long")
            return code to out.toByteArray()
        } finally {
            c.disconnect()
            connection = null
        }
    }

    private fun download(url: String, file: File, bytes: Long, sha256: String) {
        val c = open(url, "application/octet-stream")
        try {
            val code = try {
                c.responseCode
            } catch (e: IOException) {
                throw Failed("No connection to GitHub (${e.message}).")
            }
            if (code != 200) throw Failed("${file.name} could not be downloaded ($code)")
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            step("Downloading ${file.name} (${Units.bytes(bytes)})")
            meter.reset()
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (cancelled) throw Failed("stopped")
                        val k = input.read(buf)
                        if (k < 0) break
                        n += k
                        if (n > bytes) throw Failed("${file.name} is larger than its release says")
                        md.update(buf, 0, k)
                        out.write(buf, 0, k)
                        bytes(n, bytes)
                    }
                }
            }
            if (n != bytes || Hashes.hex(md.digest()) != sha256) {
                throw Failed("${file.name} did not arrive intact (size or SHA-256 differs). Try again.")
            }
        } catch (e: Failed) {
            throw e
        } catch (e: IOException) {
            throw Failed("The download stopped (${e.message}). Try again.")
        } finally {
            c.disconnect()
            connection = null
        }
    }
}
