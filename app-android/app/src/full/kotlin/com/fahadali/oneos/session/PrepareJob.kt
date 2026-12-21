package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.Finding
import com.fahadali.oneos.core.model.GatePhase
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.HotfixCards
import com.fahadali.oneos.core.model.HotfixStart
import com.fahadali.oneos.core.model.ImageIdentifier
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.InstalldTableFormat
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.PackageSets
import com.fahadali.oneos.core.model.Plain
import com.fahadali.oneos.core.model.PlainMessage
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.SessionEnv
import com.fahadali.oneos.core.model.SpaceRule
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.core.root.RootScript
import com.fahadali.oneos.core.root.RootShell
import com.fahadali.oneos.core.root.SetupPlan
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Prepare, "Set up" on the new screens (build 2, AA1/AA11/AA12): checks
 * again, publishes that check (so Switch and Home show it, not an older one),
 * picks what to do with the stage when the caller did not ([SetupPlan]: keep
 * the same system's apps and data, set another one aside, reuse the system
 * already installed when root vouches for it), hashes the picked .gz itself
 * when Check file has not (R.string.job_prepare_step_hash; the identity gate still
 * refuses anything but the verified image), then the root script's verbs in
 * order: begin (stage adopted, moved aside or new), the image (the picked
 * .gz unpacked on the fly into `receive system.raw`, or `keep-raw` for the
 * image already on this phone), every session script and file of the
 * image's set on this phone, the installd table, session.env, finish (files
 * list, attic, marker), and a fresh read of the stage, published too. The
 * image is the one the gates identified (a phone may take more than one,
 * 0.3.3) and decides the set; begin and finish name both, and root refuses a
 * set that is not that image's. Root checks each file's size and SHA-256
 * itself; the app hashes every byte it sends as well. Stopping at any point
 * leaves a stage without a marker, which Switch refuses.
 */
object PrepareJob : BackgroundJob<PrepareJob.State>(State(), "oneos-prepare") {
    enum class Phase { IDLE, RUNNING, DONE, FAILED, STOPPED }

    /** The three steps the Setting up screen shows (the in-app download is the first of the first, 0.5.57). */
    enum class UserStep { CHECK_DOWNLOAD, INSTALL, FINISH }

    enum class Step(@androidx.annotation.StringRes val labelRes: Int, val userStep: UserStep) {
        CHECK(R.string.job_prepare_step_check, UserStep.CHECK_DOWNLOAD),
        FETCH(R.string.job_prepare_step_fetch, UserStep.CHECK_DOWNLOAD),
        HASH(R.string.job_prepare_step_hash, UserStep.CHECK_DOWNLOAD),
        DOWNLOAD(R.string.job_prepare_step_download, UserStep.CHECK_DOWNLOAD),
        BEGIN(R.string.job_prepare_step_begin, UserStep.INSTALL),
        IMAGE(R.string.job_prepare_step_image, UserStep.INSTALL),
        FILES(R.string.job_prepare_step_files, UserStep.FINISH),
        TABLE(R.string.job_prepare_step_table, UserStep.FINISH),
        ENV(R.string.job_prepare_step_env, UserStep.FINISH),
        FINISH(R.string.job_prepare_step_finish, UserStep.FINISH),
        VERIFY(R.string.job_prepare_step_verify, UserStep.FINISH),
        ;

        val label: String get() = AppText.get(labelRes)
    }

    /**
     * What to do with the stage and where the image comes from. Null fields
     * are decided by [SetupPlan] from the stage and the image (Home, the new
     * screens); the old Prepare screen still passes both.
     */
    data class Plan(
        val mode: RootScript.BeginMode? = null,
        val source: SessionPrefs.Source? = null,
        /**
         * 12-20, the fix step of a start (LaunchJob, [com.fahadali.oneos.core.model.HotfixStart]) for an optional fix:
         * when the fix's own files cannot be downloaded, stop before anything is written instead of staging the
         * built-in files, so an offline start keeps the files that worked before (a still-trusted older fix included).
         */
        val keepStageIfFixMissing: Boolean = false,
    ) {
        companion object {
            val AUTO = Plan()
        }
    }

    data class State(
        val phase: Phase = Phase.IDLE,
        val step: Step? = null,
        val done: Set<Step> = emptySet(),
        val detail: String? = null,
        val message: String? = null,
        val infos: List<String> = emptyList(),
        /** The system being set up, once known. */
        val image: ImageRef? = null,
        /** What the job decided ([SetupPlan]), once known. */
        val plan: SetupPlan? = null,
        /** The source selected after resolving the plan; presentation only. */
        val source: SessionPrefs.Source? = null,
        /** Bytes hashed, unpacked and sent so far, of [bytesTotal] (0 = not known yet). */
        val bytesDone: Long = 0,
        val bytesTotal: Long = 0,
        /** Seconds left (moving average of the byte rate); null = still estimating (the first 30 s). */
        val etaSeconds: Int? = null,
        /** The current step's own progress (0.4.41): bytes of this step done, of [stepTotal] (0 = not measured). */
        val stepDone: Long = 0,
        val stepTotal: Long = 0,
        /** True when this run downloads the system image itself (the R.string.job_prepare_step_fetch row shows). */
        val fetching: Boolean = false,
        /** The gate that refused before anything was written, for Details. */
        val finding: Finding? = null,
        /** Why it failed or stopped, in plain words. */
        val plain: PlainMessage? = null,
        /**
         * The fix step of a start ([runForStart]): LaunchJob owns this run. The setup screens and the notification send
         * the user to the start's own screen, and Stop goes through LaunchJob.cancel (before `begin` only).
         */
        val forStart: Boolean = false,
    ) {
        val busy: Boolean get() = phase == Phase.RUNNING
        /** Root's `begin` ran (or runs): the stage is no longer the one this setup found. */
        val stageTouched: Boolean get() = Step.BEGIN in done || (step != null && step.ordinal >= Step.BEGIN.ordinal)
        val userStep: UserStep? get() = step?.userStep
        val percent: Int? get() = if (bytesTotal > 0) (bytesDone * 100 / bytesTotal).toInt().coerceIn(0, 100) else null
        /** The current step's own share done, 0..1, or null when the step does not measure bytes. */
        val stepFraction: Float? get() = if (stepTotal > 0) (stepDone.toDouble() / stepTotal).toFloat().coerceIn(0f, 1f) else null
    }

    @Volatile private var cancelled = false

    /** The image download's live connections: a cancel closes them so a blocked read ends at once. */
    private val fetchConnections: MutableSet<java.net.HttpURLConnection> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun start(ctx: Context, plan: Plan = Plan.AUTO) {
        if (state.busy || StageCheck.state.busy || LaunchJob.state.busy || LogJob.state.busy) return
        val app = ctx.applicationContext
        cancelled = false
        Rate.reset()
        // The R.string.job_prepare_step_fetch row shows from the first moment of a run that downloads the image.
        val fetching = SessionPrefs.source(app) == SessionPrefs.Source.DOWNLOAD && SessionPrefs.picked(app)?.let { ImageFetcher.isDownloaded(app, it.uri) } == true
        update(State(Phase.RUNNING, Step.CHECK, detail = AppText.get(R.string.job_prepare_checking_root), fetching = fetching))
        lastBytesUpdateMs = 0L
        PrepareService.start(app)
        executor.execute { execute(app, plan) }
    }

    /**
     * LaunchJob's fix step (12-20, [com.fahadali.oneos.core.model.HotfixStart]): the same setup as [start], every check
     * and verification included, on the caller's thread while LaunchJob holds the start (it is busy, so no check or
     * other setup can begin meanwhile). Returns how it ended, or null when it could not begin (another job runs).
     */
    internal fun runForStart(ctx: Context, plan: Plan): State? {
        val app = ctx.applicationContext
        synchronized(beginLock) {
            if (state.busy || StageCheck.state.busy || LogJob.state.busy) return null
            cancelled = false
            Rate.reset()
            update(State(Phase.RUNNING, Step.CHECK, detail = AppText.get(R.string.job_prepare_checking_root), forStart = true))
        }
        lastBytesUpdateMs = 0L
        // Still a foreground service: once root's `begin` ran, the process must live until the stage is whole again.
        // Its notification opens the start's screen for this run (PrepareService).
        PrepareService.start(app)
        execute(app, plan)
        return state
    }

    /**
     * When a start's optional fix could not be downloaded (elapsed realtime by serial): the next starts within
     * [HotfixStart.FIX_DOWNLOAD_RETRY_MS] start without waiting for it again (LaunchJob). In memory only.
     */
    private val fixDownloadFailedAt = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    internal fun fixDownloadFailedAt(serial: Long): Long? = fixDownloadFailedAt[serial]

    /** After a start's fix step: back to idle, so Home and the pages do not show that setup's end as their own. */
    internal fun clearAfterStart() {
        if (!state.busy) update(State())
    }

    /**
     * LaunchJob's Cancel during its fix step: only while nothing is written. Taken under [beginLock], as [step] enters
     * BEGIN, so a cancel either stops the setup before `begin` or is refused once it began. True when cancelled.
     */
    internal fun cancelBeforeBegin(): Boolean = synchronized(beginLock) {
        if (!state.busy || state.stageTouched) return false
        cancel()
        true
    }

    private val beginLock = Any()

    private fun execute(app: Context, plan: Plan) {
        try {
            run(app, plan)
        } catch (e: Stop) {
            val stopped = cancelled
            update(
                state.copy(
                    phase = if (stopped) Phase.STOPPED else Phase.FAILED, message = e.message, finding = e.finding,
                    plain = e.plain ?: Plain.setupFailed(e.message.orEmpty(), stopped, state.image),
                ),
            )
            // A quiet stop, or any stop before `begin` of a start's optional fix, is that start's own fallback (it starts
            // with the files set up before), not a failed setup for Send report to explain.
            if (!stopped && !e.quiet && !startFallback(plan)) recordFailure(app, plan, e)
            republishStage(app)
        } catch (e: Throwable) {
            val msg = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(500)
            update(state.copy(phase = Phase.FAILED, message = msg, plain = Plain.setupFailed(msg, cancelled, state.image)))
            if (!startFallback(plan)) recordFailure(app, plan, e)
            republishStage(app)
        }
    }

    /** A start's optional fix stopped before anything was written: the start goes on as before (LaunchJob). */
    private fun startFallback(plan: Plan): Boolean = plan.keepStageIfFixMissing && !state.stageTouched

    /** Why setup stopped, kept in the app's files for the screen and the next report (0.5.56). */
    private fun recordFailure(app: Context, plan: Plan, e: Throwable) {
        val s = state
        com.fahadali.oneos.probe.SetupFailureLog.write(app, listOf(
            "step" to s.step?.name,
            "message" to s.message,
            "shown" to s.plain?.line,
            "finding" to s.finding?.let { "${it.id}: ${it.title}. ${it.detail}" },
            "image" to s.image?.id,
            "plan" to "mode=${plan.mode} source=${plan.source} auto=${s.plan?.mode} src=${s.source}",
            "done" to s.done.joinToString(" ") { it.name },
            "exception" to e.javaClass.name,
            "at" to e.stackTrace.take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" },
        ))
    }

    /**
     * After a failed or stopped setup, Home must not keep showing the check
     * published before it (e.g. "ready" with Switch): read the stage again.
     */
    private fun republishStage(app: Context) {
        val prev = StageCheck.state.result ?: return
        runCatching { StageCheck.readStatus(app) }.onSuccess {
            StageCheck.publish(prev.copy(status = it, at = SystemClock.elapsedRealtime()))
        }
    }

    fun cancel() {
        cancelled = true
        StageCheck.cancel()
        RootVerbs.cancel()
        fetchConnections.forEach { runCatching { it.disconnect() } }
    }

    private class Stop(message: String, val finding: Finding? = null, val plain: PlainMessage? = null, val quiet: Boolean = false) : Exception(message)

    /** The stop for an update that would use a system the phone no longer holds. */
    internal fun onPhoneGone(system: String) =
        AppText.get(R.string.job_prepare_on_phone_gone, system)

    private val STOPPED get() = AppText.get(R.string.job_prepare_stopped)

    private fun step(s: Step, detail: String? = null) = synchronized(beginLock) {
        if (cancelled) throw Stop(STOPPED)
        update(state.copy(step = s, done = state.done + (state.step?.takeIf { it != s }?.let { setOf(it) } ?: emptySet()), detail = detail,
            stepDone = 0, stepTotal = 0))
    }

    private fun detail(d: String) = update(state.copy(detail = d))

    /** Bytes per second, a moving average; the ETA shows after [ESTIMATE_MS] of byte flow. */
    private object Rate {
        private const val ESTIMATE_MS = 30_000L
        private var startMs = 0L
        private var lastMs = 0L
        private var lastBytes = 0L
        private var bps = 0.0

        fun reset() {
            startMs = 0
            lastMs = 0
            lastBytes = 0
            bps = 0.0
        }

        fun eta(done: Long, total: Long): Int? {
            val now = SystemClock.elapsedRealtime()
            if (startMs == 0L) {
                startMs = now
                lastMs = now
                lastBytes = done
                return null
            }
            val dt = now - lastMs
            if (dt >= 1000) {
                val sample = (done - lastBytes) * 1000.0 / dt
                bps = if (bps == 0.0) sample else bps * 0.8 + sample * 0.2
                lastMs = now
                lastBytes = done
            }
            if (now - startMs < ESTIMATE_MS || bps <= 0.0) return null
            return ((total - done).coerceAtLeast(0) / bps).toInt()
        }
    }

    /** When the screen last got a byte count: at most [UPDATE_MS] apart (0.4.41). */
    @Volatile private var lastBytesUpdateMs = 0L
    private const val UPDATE_MS = 250L

    /**
     * [base] bytes of the steps before this one plus [n] of this one. The screen hears of it at
     * most every [UPDATE_MS], or when [force]: one update per network chunk kept a CPU core busy
     * redrawing the setup screen and slowed the 0.4.41 download to a sixth of the phone's speed.
     */
    private fun bytes(base: Long, n: Long, stepDone: Long = state.stepDone, force: Boolean = false, detail: (() -> String)? = null) {
        val done = base + n
        val eta = Rate.eta(done, state.bytesTotal)
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastBytesUpdateMs < UPDATE_MS) return
        lastBytesUpdateMs = now
        update(state.copy(bytesDone = done, etaSeconds = eta, stepDone = stepDone, detail = detail?.invoke() ?: state.detail))
    }

    private fun verb(
        app: Context,
        s: Step,
        verb: RootScript.Verb,
        args: List<String>,
        feed: RootShell.Feed? = null,
        silenceMs: Long = 120_000,
        totalMs: Long = 30 * 60_000L,
    ): RootVerbs.Reply {
        val r = RootVerbs.run(app, verb, args, feed, silenceMs, totalMs) { detail(stepText(it)) }
        if (cancelled) throw Stop(STOPPED)
        if (!r.ok) throw Stop(AppText.get(R.string.job_prepare_step_problem, s.label, r.problem))
        if (r.reply.infos.isNotEmpty() || r.reply.results.isNotEmpty()) update(state.copy(infos = state.infos + r.reply.infos + r.reply.results))
        return r
    }

    private fun stepText(s: String): String = when {
        s.startsWith("verify system.raw") -> AppText.get(R.string.job_prepare_verifying_install)
        s.startsWith("verify ") -> AppText.get(R.string.job_prepare_root_checking, s.removePrefix("verify "))
        s.startsWith("receive ") -> AppText.get(R.string.job_prepare_writing, s.removePrefix("receive ").substringBefore(' '))
        s.startsWith("aside ") -> AppText.get(R.string.job_prepare_moving_aside)
        s.startsWith("rename ${RootScript.LEGACY_STAGE} ") -> AppText.get(R.string.job_prepare_renaming)
        s == "attic" -> AppText.get(R.string.job_prepare_attic)
        else -> s
    }

    private fun run(app: Context, plan: Plan) {
        // 1. Everything again, right before the first write; Switch and Home show this check from now on.
        step(Step.CHECK)
        val check = StageCheck.runBlocking(app, StageCheck.Mode.FULL) { detail(it) }
        StageCheck.publish(check)
        val profile = Profiles.resolve(check.facts).profile ?: throw Stop(AppText.get(R.string.job_prepare_no_profile))
        val st = check.status
        var picked = SessionPrefs.picked(app)

        // A reuse update targets the installed image, even if an older download
        // selection names a different OS. Fresh prepare gates below decide it again.
        val stagedCandidate = st.staged(profile)?.first
            ?: st.marker?.takeIf { st.ours && it.profileId == profile.id }?.let { m -> Images.byId(m.imageId)?.takeIf { profile.choice(it.id) != null } }
            ?: st.pendingUpdate?.takeIf { st.partial && it.profileId == profile.id }
                ?.let { m -> Images.byId(m.imageId)?.takeIf { profile.choice(it.id) != null } }
            // An interrupted setup has no marker, but root can identify its raw image.
            ?: profile.images().firstOrNull { st.partial && st.rawVerifiedSha256 == it.rawSha256 }
        val candidate = if (plan.source == SessionPrefs.Source.ON_PHONE) stagedCandidate else
            picked?.let { ImageIdentifier.identify(it.check, profile).image?.takeIf { i -> profile.choice(i.id) != null } } ?: stagedCandidate
        update(state.copy(image = candidate))
        val auto = candidate?.let { SetupPlan.decide(st, it, profile, BuildConfig.VERSION_CODE, hasDownload = picked != null) }
        update(state.copy(plan = auto))
        val mode = plan.mode ?: auto?.mode ?: st.beginModes(null).firstOrNull() ?: throw Stop(AppText.get(R.string.job_prepare_stage_not_folder))
        // "Update now" and Retry ask for the system already on the phone, from a check taken before. If
        // the stage holds no system.raw of the image's size now (keep-raw moved one that did not match
        // to the attic), keep-raw would only refuse again on every retry (S22 Ultra findings, 0.4.69/0.4.70:
        // "stops at Check the system already on this phone"): the picked download of that system, else a
        // stop that says to pick it.
        val planSource = if (plan.source == SessionPrefs.Source.ON_PHONE && candidate != null && st.rawSize != candidate.rawBytes) {
            if (picked?.let { ImageIdentifier.identify(it.check, profile).image?.id == candidate.id } == true) SessionPrefs.Source.GZ
            else throw Stop(onPhoneGone(candidate.name))
        } else plan.source
        val source = planSource ?: when (auto?.source) {
            SetupPlan.Source.ON_PHONE -> SessionPrefs.Source.ON_PHONE
            else -> SessionPrefs.Source.GZ
        }
        if (mode !in st.beginModes(null)) throw Stop(AppText.get(R.string.job_prepare_stage_changed))
        update(state.copy(source = source))
        val onPhone = source == SessionPrefs.Source.ON_PHONE
        if (onPhone && mode != RootScript.BeginMode.KEEP) throw Stop(AppText.get(R.string.job_prepare_image_on_phone_keep))

        // 0.5.57: "Download in OneOS" registered the file-to-be as the picked image; the first step downloads it.
        val wantsFetch = !onPhone && SessionPrefs.source(app) == SessionPrefs.Source.DOWNLOAD && picked != null &&
            candidate != null && ImageFetcher.isDownloaded(app, picked.uri)
        update(state.copy(fetching = wantsFetch))

        // Sizes for the progress: the download, the hash (when needed), the image, the files.
        val hashNeeded = !onPhone && !wantsFetch && picked != null && picked.sha256 == null
        val gzBytes = candidate?.gzBytes ?: picked?.bytes ?: 0L
        val set0 = candidate?.let { i -> profile.choice(i.id)?.packageSetId?.let { PackageSets.byId(it) } }
        val fetchBytes = if (wantsFetch) gzBytes else 0L
        update(state.copy(bytesTotal = fetchBytes + (if (hashNeeded) gzBytes else 0L) + (if (onPhone) 0L else gzBytes) + (set0?.approxBytes ?: 0L)))

        // 1b. R.string.job_prepare_step_fetch (0.5.57): the .img.gz fetched here, verified, then registered as a picked file with
        // its hash known, so the steps after it are the same as for a file the user picked (R.string.job_prepare_step_hash
        // finds nothing left to hash). Room first: what is still to download, plus what staging the image takes.
        var base = 0L
        if (wantsFetch) {
            val img = candidate ?: throw Stop(AppText.get(R.string.job_prepare_pick_system))
            val left = (img.gzBytes - ImageFetcher.haveBytes(app, img)).coerceAtLeast(0)
            val need = left + SpaceRule.toStage(img, set0, keepsData = mode == RootScript.BeginMode.KEEP)
            val free = ImageFetcher.free(app)
            if (free < need) {
                throw Stop(AppText.get(R.string.job_prepare_no_space_download, Units.bytes(need), img.name, Units.bytes(free)))
            }
            step(Step.FETCH, AppText.get(R.string.job_prepare_starting_download))
            update(state.copy(stepTotal = img.gzBytes))
            try {
                ImageFetcher.fetch(app, img, { cancelled }, fetchConnections) { p ->
                    when (p.phase) {
                        ImageFetcher.Phase.VERIFYING -> bytes(0, img.gzBytes, stepDone = p.done) { p.line() }
                        else -> bytes(0, p.done, stepDone = p.done) { p.line() }
                    }
                }
            } catch (e: ImageFetcher.Failed) {
                if (cancelled) throw Stop(STOPPED)
                throw Stop(e.message ?: AppText.get(R.string.job_prepare_download_failed))
            }
            if (cancelled) throw Stop(STOPPED)
            val uri = android.net.Uri.fromFile(ImageFetcher.file(app, img))
            SessionPrefs.setPicked(app, uri, img.gzName, img.gzBytes)
            SessionPrefs.setSource(app, SessionPrefs.Source.GZ)
            SessionPrefs.setChecked(app, uri, img.gzSha256, img.gzBytes)
            picked = SessionPrefs.picked(app)
            base = fetchBytes
            bytes(0, base, stepDone = img.gzBytes, force = true) { AppText.get(R.string.job_prepare_downloaded_checked) }
        }

        // 2. R.string.job_prepare_step_hash: the picked .gz hashed here when Check file did not, so the identity gate can pass.
        if (hashNeeded) {
            val p = picked ?: throw Stop(AppText.get(R.string.job_prepare_pick_image))
            step(Step.HASH, AppText.get(R.string.job_prepare_checking_download))
            update(state.copy(stepTotal = gzBytes))
            val (sha, n) = try {
                ImageHash.of(app, p.uri, { cancelled }) { read -> bytes(0, read, stepDone = read) }
            } catch (e: InterruptedException) {
                throw Stop(STOPPED)
            } catch (e: java.io.IOException) {
                throw Stop(AppText.get(R.string.job_prepare_read_failed, e.message))
            }
            SessionPrefs.setChecked(app, p.uri, sha, n)
            picked = SessionPrefs.picked(app)
            base = n
        }

        val reclaim = if (mode == RootScript.BeginMode.KEEP) st.rawSize ?: 0 else 0
        val report = StageCheck.gates(app, check, GatePhase.PREPARE, picked?.check, onPhone, reclaim)
        report.gates.firstOrNull { it.level == Level.BLOCK }?.let {
            throw Stop(com.fahadali.oneos.ModelText.finding(it.finding).let { f -> "${f.title}. ${f.detail}" }, it.finding, Plain.of(it.finding, report, check.facts))
        }
        // The image the gates identified decides the set (never another set with it).
        val image = report.image ?: throw Stop(AppText.get(R.string.job_prepare_no_image, profile.label))
        update(state.copy(image = image))
        // Guest data stays with the image that made it, and with its own system: never kept for
        // another one (root refuses too). The modes for the image itself, now that it is known.
        if (mode !in st.beginModes(image.id)) {
            val other = st.otherImageData(image.id)
            throw Stop(
                if (other != null) {
                    AppText.get(R.string.job_prepare_stage_data_other_image, Images.shortName(other), image.shortName)
                } else {
                    AppText.get(R.string.job_prepare_stage_data_other_system, image.shortName)
                },
            )
        }
        val set = report.set?.takeIf { it.imageId == image.id && profile.choice(image.id)?.packageSetId == it.id }
            ?: throw Stop(AppText.get(R.string.job_prepare_no_file_set, image.shortName, profile.label))
        val derivation = check.installd ?: throw Stop(AppText.get(R.string.job_prepare_no_installd))
        if (!PatchChannels.selected(app, profile.id, image.id).stable) {
            detail(AppText.get(R.string.job_prepare_checking_patches))
            PatchChannels.refresh(app, set, profile.id)
        }
        // OneOS fixes (12-20, docs/hotfix-spec.md): a short check for a newer signed fix right before the single
        // snapshot below; no answer, a refused manifest or no network keep the cached one (or the built-in files).
        if (!HotfixStore.isOptOut(app)) {
            detail(AppText.get(R.string.hotfix_checking))
            HotfixStore.refresh(app, budgetMs = 15_000L)
        }
        // The fix this setup stages, taken once: the files, the downloads and the record after finish all use it.
        var hotfix = HotfixStore.current(app, profile.id)
        var files = AppAssets.files(app, set, profile.id, hotfix)
        // The fix's own files first (review 12-20): when none of its hosts hands them out (offline, a host down),
        // this setup uses the built-in files instead of stopping, so a fix can never be what keeps a phone from
        // setting up. Nothing is turned off: the next setup tries the fix again.
        val fixFiles = files.filter { it.sources.isNotEmpty() }
        if (hotfix != null && fixFiles.isNotEmpty()) {
            // A start's optional fix gets one overall budget (review 12-20: offline or on hosts that dropped the files,
            // every source's retries held the start for minutes): past it the connections are closed, so a blocked
            // connect or read ends at once, and the start goes on with the stage as it is. The connections are the
            // job's own, so Cancel closes them too.
            val overBudget = java.util.concurrent.atomic.AtomicBoolean(false)
            val watchdog = if (plan.keepStageIfFixMissing) {
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "oneos-fix-budget").apply { isDaemon = true } }.also {
                    it.schedule({
                        overBudget.set(true)
                        fetchConnections.forEach { c -> runCatching { c.disconnect() } }
                    }, HotfixStart.FIX_DOWNLOAD_BUDGET_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } else {
                null
            }
            val failed = try {
                runCatching {
                    val need = AppAssets.toDownload(app, fixFiles)
                    if (need.isNotEmpty()) detail(AppText.get(R.string.hotfix_downloading))
                    for ((f, ids) in need) SetDownloader.fetch(app, f, ids, { cancelled || overBudget.get() }, fetchConnections) {}
                }.exceptionOrNull()
            } finally {
                watchdog?.shutdownNow()
            }
            if (cancelled) throw Stop(STOPPED)
            if (failed != null && plan.keepStageIfFixMissing) {
                // A start's optional fix (LaunchJob): nothing is written, and the start goes on with the stage as it is.
                android.util.Log.w("OneOS", "hotfix ${hotfix.serial} files not downloaded${if (overBudget.get()) " in time" else ""}, the start keeps the stage: ${failed.message}")
                fixDownloadFailedAt[hotfix.serial] = SystemClock.elapsedRealtime()
                throw Stop(AppText.get(R.string.hotfix_start_not_downloaded), quiet = true)
            }
            if (failed != null) {
                android.util.Log.w("OneOS", "hotfix ${hotfix.serial} files not downloaded, built-in files this setup: ${failed.message}")
                hotfix = null
                files = AppAssets.files(app, set, profile.id, null)
            }
        }
        val code = BuildConfig.VERSION_CODE.toString()
        val filesBytes = files.sumOf { it.bytes }
        update(state.copy(bytesTotal = base + (if (onPhone) 0L else image.gzBytes) + filesBytes))

        // 2b. (0.4.41) The set's files this app does not carry, downloaded by hash before the
        // stage is touched: a failed or stopped download leaves the phone as it was.
        val downloads = AppAssets.toDownload(app, files)
        if (downloads.isNotEmpty()) {
            step(Step.DOWNLOAD)
            val need = downloads.sumOf { it.first.bytes }
            update(state.copy(bytesTotal = state.bytesTotal + need, stepTotal = need))
            val free = SetDownloader.dir(app).usableSpace
            if (free < need + 256L * 1024 * 1024) {
                throw Stop(AppText.get(R.string.job_prepare_no_space_files, Units.bytes(need), Units.bytes(free)))
            }
            // (0.4.42) Three at a time: Drive took 16-80 s to start some files (one at a time, the
            // screen sat still that long); the others keep coming meanwhile.
            val partial = java.util.concurrent.atomic.AtomicLongArray(downloads.size)
            val finished = java.util.concurrent.atomic.AtomicInteger(0)
            val lastByteAt = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
            val abort = java.util.concurrent.atomic.AtomicBoolean(false)
            // The first failure that was not caused by the abort itself (0.4.42 review: a sibling's
            // "stopped" was reported instead of Drive's quota page or a damaged file).
            val firstFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val connections: MutableSet<java.net.HttpURLConnection> = java.util.concurrent.ConcurrentHashMap.newKeySet()
            // The server the latest file is coming from (0.5.57: "from Hugging Face" on the line, as for the system download).
            val server = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val started = SystemClock.elapsedRealtime()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(3, downloads.size)) { r -> Thread(r, "oneos-download") }
            val stepBase = base
            try {
                val futures = downloads.mapIndexed { i, (f, ids) ->
                    pool.submit {
                        try {
                            SetDownloader.fetch(app, f, ids, { cancelled || abort.get() }, connections, { server.set(it) }) { n ->
                                partial.set(i, n)
                                lastByteAt.set(SystemClock.elapsedRealtime())
                            }
                        } catch (e: Throwable) {
                            if (!abort.get() && !cancelled) firstFailure.compareAndSet(null, e)
                            abort.set(true)
                            throw e
                        }
                        partial.set(i, f.bytes)
                        finished.incrementAndGet()
                    }
                }
                while (futures.any { !it.isDone }) {
                    try { Thread.sleep(250) } catch (e: InterruptedException) { abort.set(true); throw Stop(STOPPED) }
                    if (cancelled) { abort.set(true); throw Stop(STOPPED) }
                    // A failed file ends the step at once (the others stop at their next read).
                    if (abort.get()) break
                    var got = 0L
                    for (i in 0 until partial.length()) got += partial.get(i)
                    val now = SystemClock.elapsedRealtime()
                    val idle = (now - lastByteAt.get()) / 1000
                    val secs = (now - started) / 1000.0
                    val rate = if (secs >= 2 && idle < 3) AppText.get(R.string.job_prepare_rate, Units.bytes((got / secs).toLong())) else ""
                    val from = server.get()
                    val waiting = if (idle >= 3) AppText.get(R.string.job_prepare_waiting_for, from ?: AppText.get(R.string.job_prepare_the_server), idle) else ""
                    val source = if (from != null && idle < 3) AppText.get(R.string.job_prepare_from, from) else ""
                    bytes(stepBase, got, stepDone = got, force = true) {
                        AppText.get(R.string.job_prepare_files_progress, finished.get(), downloads.size, Units.bytes(got), Units.bytes(need), rate, source, waiting)
                    }
                }
                firstFailure.get()?.let { throw Stop(AppText.get(R.string.job_prepare_downloading_failed, it.message ?: it)) }
                if (abort.get() || cancelled) throw Stop(STOPPED)
            } finally {
                // Stopped or failed: close the live connections so blocked reads end now, and wait for
                // the threads, so a setup started again never shares a .part with one of them.
                abort.set(true)
                pool.shutdownNow()
                connections.forEach { runCatching { it.disconnect() } }
                if (!pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)) {
                    android.util.Log.w("OneOS", "download threads still running after a stop")
                }
            }
            base += need
        }
        // A fix that changes the set must carry a guards.txt that pins its guard files (hotfix.py checks it before
        // signing; this is the phone's own check, before root writes anything). If not, the fix is turned off on
        // this phone and Try again stages the built-in files.
        if (hotfix != null) {
            val guards = AppAssets.hotfixGuardProblems(app, set, files, hotfix)
            if (guards.isNotEmpty()) {
                HotfixStore.markBad(app, hotfix.serial, HotfixCards.GUARDS_REASON + guards.first())
                throw Stop(AppText.get(R.string.hotfix_store_guards_failed, hotfix.serial))
            }
        }

        // 3. begin.
        step(Step.BEGIN, AppText.get(R.string.job_prepare_making_stage))
        verb(app, Step.BEGIN, RootScript.Verb.BEGIN, listOf(mode.word, profile.id, image.id, set.id, code))

        // 4. The image.
        if (onPhone) {
            step(Step.IMAGE, AppText.get(R.string.job_prepare_verifying_install))
            verb(app, Step.IMAGE, RootScript.Verb.KEEP_RAW, listOf(image.rawBytes.toString(), image.rawSha256), silenceMs = 15 * 60_000L)
        } else {
            val uri = picked?.uri ?: throw Stop(AppText.get(R.string.job_prepare_pick_image))
            step(Step.IMAGE, AppText.get(R.string.job_prepare_unpacking))
            update(state.copy(stepTotal = image.gzBytes))
            val imageBase = base
            val feed = ImageFeed(app, uri, image) { gz ->
                // In Double: gz * rawBytes passes Long's range after about 1.2 GB of
                // a large image's .gz, and the label showed wrong sizes and "?" (2026-10-25).
                bytes(imageBase, gz, stepDone = gz) {
                    AppText.get(R.string.job_prepare_image_progress, Units.bytes((gz.toDouble() / image.gzBytes * image.rawBytes).toLong()), Units.bytes(image.rawBytes))
                }
            }
            verb(
                app, Step.IMAGE, RootScript.Verb.RECEIVE, listOf(RootScript.RAW_NAME, image.rawBytes.toString(), image.rawSha256), feed,
                silenceMs = 15 * 60_000L, totalMs = 3 * 60 * 60_000L,
            )
            feed.problem()?.let { throw Stop(AppText.get(R.string.job_prepare_image_problem, it)) }
            base += image.gzBytes
        }

        // 5. Scripts and files, each hashed while it streams. (0.4.42) Root first keeps the ones the
        // stage already holds byte for byte (keep-files: one call with the whole list instead of a
        // root call and a full copy per file; finish hashes all of them again).
        step(Step.FILES, AppText.get(R.string.job_prepare_checking_stage_files))
        update(state.copy(stepTotal = filesBytes))
        val keptNames: Set<String> = if (mode == RootScript.BeginMode.KEEP) {
            val list = files.joinToString("") { "${it.sha256}  ${it.name}\n" }.toByteArray()
            val r = verb(app, Step.FILES, RootScript.Verb.KEEP_FILES, listOf(list.size.toString()), RootShell.Feed { it.write(list) })
            r.reply.results.filter { it.startsWith("kept ") }.map { it.removePrefix("kept ") }.toSet()
        } else {
            emptySet()
        }
        val toSend = files.filter { it.name !in keptNames }
        var sentFiles = files.filter { it.name in keptNames }.sumOf { it.bytes }
        base += sentFiles
        bytes(base, 0, stepDone = sentFiles, force = true) {
            if (toSend.isEmpty()) AppText.get(R.string.job_prepare_all_in_place, files.size) else AppText.get(R.string.job_prepare_some_in_place, keptNames.size, files.size)
        }
        for ((i, f) in toSend.withIndex()) {
            val fileBase = base
            val stepBase = sentFiles
            // "File 3 of 9 · 120 MB of 600 MB": files sent of those that changed, bytes of the whole set.
            fun line(n: Long) = AppText.get(R.string.job_prepare_file_progress, i + 1, toSend.size, Units.bytes(stepBase + n), Units.bytes(filesBytes))
            bytes(fileBase, 0, stepDone = stepBase, force = true) { line(0) }
            val md = MessageDigest.getInstance("SHA-256")
            var sent = 0L
            verb(app, Step.FILES, RootScript.Verb.RECEIVE, listOf(f.name, f.bytes.toString(), f.sha256), RootShell.Feed { out ->
                AppAssets.open(app, f).use { input ->
                    sent = copy(input, out, md) { n -> bytes(fileBase, n, stepDone = stepBase + n) { line(n) } }
                }
            })
            if (sent != f.bytes || Hashes.hex(md.digest()) != f.sha256) throw Stop(AppText.get(R.string.job_prepare_app_file_damaged, f.name))
            base += f.bytes
            sentFiles += f.bytes
            bytes(base, 0, stepDone = sentFiles, force = true) { line(f.bytes) }
        }

        // 6. installd table, 7. session.env.
        step(Step.TABLE)
        val table = InstalldTableFormat.write(
            check.facts.fingerprint, derivation.sourceJar ?: throw Stop(AppText.get(R.string.job_prepare_installd_no_jar)),
            derivation.sourceSha256 ?: throw Stop(AppText.get(R.string.job_prepare_installd_no_jar_hash)), derivation.methods,
        ).toByteArray()
        verb(app, Step.TABLE, RootScript.Verb.TABLE, listOf(table.size.toString()), RootShell.Feed { it.write(table) })
        step(Step.ENV)
        val env = SessionEnv.generate(profile).toByteArray()
        verb(app, Step.ENV, RootScript.Verb.ENV, listOf(env.size.toString()), RootShell.Feed { it.write(env) })

        // 8. finish: files.sha256, attic, marker.
        step(Step.FINISH)
        verb(app, Step.FINISH, RootScript.Verb.FINISH, listOf(profile.id, image.id, set.id, code), silenceMs = 5 * 60_000L)

        // 9. What Switch will see, published so Switch and Home do not show the check from before.
        step(Step.VERIFY, AppText.get(R.string.job_prepare_reading_stage_again))
        val after = StageCheck.readStatus(app)
        StageCheck.publish(check.copy(status = after, oldSwitcher = RootProbe(app).oldSwitcherInstalled(), at = SystemClock.elapsedRealtime()))
        val problems = after.verify(profile, image, set)
        if (problems.isNotEmpty()) throw Stop(AppText.get(R.string.job_prepare_stage_not_ok, problems.first()))
        // Bring apps (0.4.75): a kept stage kept its brought apps; its marker's date is new, so the list follows it.
        if (mode == RootScript.BeginMode.KEEP) BringAppsJob.carry(app, st.marker?.takeIf { st.ours }, after.marker)
        // The fix this setup staged (only the names whose staged file is the fix's: a channel may replace one), for
        // the auto-revert after a failed start and for "A OneOS fix is ready" when a newer one arrives.
        HotfixStore.recordActive(
            app, hotfix, AppAssets.hotfixChanges(app, set, hotfix).filter { (n, sha) -> files.any { it.name == n && it.sha256 == sha } },
        )
        // Downloads no list of this app names any more (a set before an update) go.
        runCatching { SetDownloader.prune(app, AppAssets.allSetHashes(app)) }
        // 0.5.57: the system is installed, so the .img.gz this app downloaded goes (a failed setup keeps it, so
        // Retry does not download again; a new setup downloads again).
        picked?.uri?.takeIf { ImageFetcher.isDownloaded(app, it) }?.let { uri ->
            runCatching { java.io.File(uri.path!!).delete() }
            SessionPrefs.clearPicked(app)
        }
        update(
            state.copy(
                phase = Phase.DONE, step = null, done = Step.entries.toSet(), detail = null, bytesDone = state.bytesTotal, etaSeconds = 0,
                message = AppText.get(R.string.job_prepare_done, image.shortName, profile.label, Images.systemName(image)),
            ),
        )
    }

    private fun copy(input: InputStream, out: OutputStream, md: MessageDigest, progress: (Long) -> Unit = {}): Long {
        val buf = ByteArray(1 shl 16)
        var n = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            md.update(buf, 0, r)
            out.write(buf, 0, r)
            n += r
            progress(n)
        }
        out.flush()
        return n
    }

    /**
     * The picked .gz, unpacked on the fly into root's stdin: SHA-256 and size
     * of the .gz and of the unpacked bytes, the ext4 magic at byte 1080, and
     * GZIPInputStream's own CRC and ISIZE check at the end. Anything wrong
     * stops the stream (RootShell then kills su, so root never keeps a short
     * image; its own size and hash checks refuse it anyway).
     */
    private class ImageFeed(
        private val app: Context,
        private val uri: Uri,
        private val image: ImageRef,
        private val progress: (Long) -> Unit,
    ) : RootShell.Feed {
        private val gzMd = MessageDigest.getInstance("SHA-256")
        private val rawMd = MessageDigest.getInstance("SHA-256")
        var gzBytes = 0L
        var rawBytes = 0L

        override fun write(out: OutputStream) {
            val src = app.contentResolver.openInputStream(uri) ?: throw IOException(AppText.get(R.string.job_prepare_cannot_open))
            src.use {
                var lastReport = 0L
                val counting = object : FilterInputStream(BufferedInputStream(src, 1 shl 20)) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n > 0) {
                            gzMd.update(b, off, n)
                            gzBytes += n
                            if (gzBytes - lastReport > 64L * 1024 * 1024) {
                                lastReport = gzBytes
                                progress(gzBytes)
                            }
                        }
                        return n
                    }

                    override fun read(): Int {
                        val b = ByteArray(1)
                        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
                    }
                }
                val gz = GZIPInputStream(counting, 1 shl 16)
                val buf = ByteArray(1 shl 18)
                val head = ByteArray(2)
                while (true) {
                    if (cancelled) throw IOException("stopped")
                    val n = gz.read(buf)
                    if (n < 0) break
                    // ext4 superblock magic 0xEF53, little endian at byte 1080.
                    for (k in 0 until n) {
                        val at = rawBytes + k
                        if (at == Images.EXT4_MAGIC_OFFSET) head[0] = buf[k]
                        if (at == Images.EXT4_MAGIC_OFFSET + 1) {
                            head[1] = buf[k]
                            val magic = (head[0].toInt() and 0xff) or ((head[1].toInt() and 0xff) shl 8)
                            if (magic != Images.EXT4_MAGIC) throw IOException(AppText.get(R.string.job_prepare_not_ext4))
                        }
                        if (at > Images.EXT4_MAGIC_OFFSET + 1) break
                    }
                    rawMd.update(buf, 0, n)
                    rawBytes += n
                    if (rawBytes > image.rawBytes) throw IOException(AppText.get(R.string.job_prepare_raw_too_big, image.rawBytes))
                    out.write(buf, 0, n)
                }
                // Whatever follows the gzip stream counts for the file's hash too.
                do {
                    val k = counting.read(buf, 0, buf.size)
                } while (k >= 0)
                out.flush()
                progress(gzBytes)
            }
        }

        fun problem(): String? = when {
            gzBytes != image.gzBytes -> AppText.get(R.string.job_prepare_gz_size, gzBytes, image.gzBytes)
            Hashes.hex(gzMd.digest()) != image.gzSha256 -> AppText.get(R.string.job_prepare_gz_hash)
            rawBytes != image.rawBytes -> AppText.get(R.string.job_prepare_raw_size, rawBytes, image.rawBytes)
            Hashes.hex(rawMd.digest()) != image.rawSha256 -> AppText.get(R.string.job_prepare_raw_hash)
            else -> null
        }
    }
}
