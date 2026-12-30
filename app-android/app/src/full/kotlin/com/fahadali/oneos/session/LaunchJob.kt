package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.Finding
import com.fahadali.oneos.core.model.GatePhase
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.HotfixStart
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.Plain
import com.fahadali.oneos.core.model.PlainMessage
import com.fahadali.oneos.core.model.ScreenLockRule
import com.fahadali.oneos.core.model.SwitchGates
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.core.root.RootScript
import java.security.MessageDigest
import java.security.SecureRandom

/** The SHA-256 of a picked file, read through the picker's grant (no root, no storage permission). */
internal object ImageHash {
    /** [cancelled] is polled between reads; [progress] gets the bytes read so far (every 32 MB). Returns (sha256, bytes). */
    fun of(app: Context, uri: Uri, cancelled: () -> Boolean, progress: (Long) -> Unit): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        val input = app.contentResolver.openInputStream(uri) ?: throw java.io.IOException(AppText.get(R.string.job_prepare_cannot_open))
        input.use {
            val buf = ByteArray(1 shl 20)
            var last = 0L
            while (true) {
                if (cancelled()) throw InterruptedException("stopped")
                val k = it.read(buf)
                if (k < 0) break
                md.update(buf, 0, k)
                n += k
                if (n - last > 32L * 1024 * 1024) {
                    last = n
                    progress(n)
                }
            }
        }
        progress(n)
        return Hashes.hex(md.digest()) to n
    }
}

/** Check file: the SHA-256 and size of the picked .gz (no root; the app reads it through the picker's grant). */
object ImageCheckJob : BackgroundJob<ImageCheckJob.State>(State(), "oneos-image") {
    data class State(
        val busy: Boolean = false,
        val uri: Uri? = null,
        val read: Long = 0,
        val total: Long? = null,
        val message: String? = null,
    )

    @Volatile private var cancelled = false

    fun start(ctx: Context, uri: Uri, total: Long?) {
        if (state.busy) return
        val app = ctx.applicationContext
        cancelled = false
        update(State(busy = true, uri = uri, total = total))
        executor.execute {
            var n = 0L
            val r = runCatching { ImageHash.of(app, uri, { cancelled }) { read -> n = read; update(state.copy(read = read)) } }
            r.fold(
                onSuccess = { (sha, bytes) ->
                    SessionPrefs.setChecked(app, uri, sha, bytes)
                    update(State(uri = uri, read = bytes, total = total, message = AppText.get(R.string.job_image_checked, Units.bytes(bytes))))
                },
                onFailure = { e -> update(State(uri = uri, read = n, total = total, message = if (cancelled) AppText.get(R.string.job_stopped) else AppText.get(R.string.job_image_read_failed, e.message))) },
            )
        }
    }

    fun cancel() {
        cancelled = true
    }
}

/**
 * Switch and Dry run: the screen lock read again right before root is asked
 * (gate G16, no override), its own check when the last one is not fresh (or
 * else the stage read again), every Switch gate and every tick (the ones the
 * user ticked now and the ones remembered for this phone and system, owner
 * 2026-10-24); then the launch record is saved and root's `launch`
 * re-checks everything itself, writes this launch's Google services choice
 * into session.env (`ONEOS_GUEST_HIDE_GMS`, only for an image whose Google
 * services may be hidden, [com.fahadali.oneos.core.model.ImageRef.gmsHideable])
 * and Cool down when hot (`ONEOS_HEAT_CAP`, Advanced, [SessionPrefs.heatCap]),
 * leaves the app's cgroup and starts the session detached in init's mount
 * namespace. The app is expected to be killed a few seconds later, when One
 * UI's framework stops. A refusal keeps its finding (or root's reason) so
 * Home shows it in plain words ([State.plain]).
 */
object LaunchJob : BackgroundJob<LaunchJob.State>(State(), "oneos-launch") {
    enum class Phase { IDLE, RUNNING, LAUNCHED, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val dryRun: Boolean = false,
        val detail: String? = null,
        val message: String? = null,
        /** The system being started, once the gates named it. */
        val image: ImageRef? = null,
        /** Why it did not start, in plain words (a gate's, root's refusal, or a tick missing). */
        val plain: PlainMessage? = null,
        /** The gate that refused, for Details. */
        val finding: Finding? = null,
        val cancellable: Boolean = false,
        /** The boot screen's line about the brought apps ([BringAppsJob.beforeLaunch]); stays until One UI closes. */
        val apps: String? = null,
        /** A short note for this start that stays on the boot screen (12-20: the OneOS fix could not be added). */
        val note: String? = null,
    ) {
        val busy: Boolean get() = phase == Phase.RUNNING
    }

    @Volatile private var attempt: com.fahadali.oneos.core.model.LaunchCommitGuard? = null
    /** The root script's step line once the detached switch runs (oneos_root.sh, do_launch). */
    private const val SWITCH_STARTED = "switch started"
    private class Cancelled : Exception()

    /** The start is adding a OneOS fix through PrepareJob (12-20, [HotfixStart]); Cancel stops that too, before `begin` only. */
    @Volatile private var fixStaging = false

    fun cancel(): Boolean {
        if (!state.busy || !state.cancellable) return false
        if (fixStaging && !PrepareJob.cancelBeforeBegin()) return false
        return attempt?.cancel() == true
    }

    private class Refused(message: String, val plain: PlainMessage?, val finding: Finding? = null, val image: ImageRef? = null) : Exception(message)

    /**
     * [hideGms]: hide Google services for this launch only (off by default). [edmStub]: answer Knox's
     * edmnativehelper so a camera open is not 5 s late (Advanced, off by default). [secIms]: this phone's Samsung IMS app in the
     * guest for VoLTE (Advanced; off by default). [ticked]: the ticks given now; the remembered ones count too.
     */
    fun start(ctx: Context, dryRun: Boolean, ticked: Set<String>, hideGms: Boolean, secIms: Boolean = false, edmStub: Boolean = false) {
        if (state.busy || StageCheck.state.busy || PrepareJob.state.busy || LogJob.state.busy) return
        val app = ctx.applicationContext
        val guard = com.fahadali.oneos.core.model.LaunchCommitGuard()
        attempt = guard
        update(State(Phase.RUNNING, dryRun, AppText.get(R.string.job_launch_checking_lock), cancellable = true))
        executor.execute {
            val r = runCatching { run(app, dryRun, ticked, hideGms, secIms, edmStub, guard) }
            r.exceptionOrNull()?.let { e ->
                if (e is Cancelled) {
                    update(State(image = state.image, message = AppText.get(R.string.job_launch_cancelled)))
                    return@let
                }
                val refused = e as? Refused
                update(
                    state.copy(
                        phase = Phase.FAILED, cancellable = false, detail = null, apps = null, message = e.message ?: e.javaClass.simpleName,
                        plain = refused?.plain, finding = refused?.finding, image = refused?.image ?: state.image,
                    ),
                )
            }
        }
    }

    /** Back to idle after Home showed a refusal (Dismiss). */
    fun clear() {
        if (!state.busy) update(State())
    }

    private fun lockRefusal(lock: Boolean?, allowed: Boolean): Refused {
        val f = ScreenLockRule.switchGate(lock, allowed)
        return Refused(
            if (lock == true) AppText.get(R.string.job_launch_lock_set) else AppText.get(R.string.job_launch_lock_unknown),
            Plain.of(f, null, null), f,
        )
    }

    private fun run(app: Context, dryRun: Boolean, ticked: Set<String>, hideGms: Boolean, secIms: Boolean, edmStub: Boolean, guard: com.fahadali.oneos.core.model.LaunchCommitGuard) {
        if (guard.isCancelled()) throw Cancelled()
        val lock = FactProbe.screenLockSet(app)
        // 0.4.32: a lock set may be the owner's choice (Advanced). Not being able to
        // read the lock state never is, so null still stops here.
        val allowLock = SessionPrefs.allowScreenLock(app)
        if (lock == null || (lock && !allowLock)) throw lockRefusal(lock, allowLock)
        // The last check when it is fresh and complete (installd read); else this job's own, published for Home.
        val last = StageCheck.state.result?.takeIf { it.ageMs <= StageCheck.FRESH_MS && it.installd != null }
        var fresh = if (last == null) {
            update(state.copy(detail = AppText.get(R.string.job_launch_checking_phone)))
            try {
                StageCheck.runBlocking(app, StageCheck.Mode.FULL) { update(state.copy(detail = it)) }
            } catch (e: StageCheck.RootRefused) {
                val f = SwitchGates.rootFinding(e.su)
                throw Refused(e.message ?: AppText.get(R.string.job_launch_root_refused), Plain.of(f, null, null), f)
            }
        } else {
            update(state.copy(detail = AppText.get(R.string.job_prepare_reading_stage_again)))
            val status = StageCheck.readStatus(app)
            val facts = StageCheck.facts(app, last.su, status)
            last.copy(facts = facts, status = status, oldSwitcher = RootProbe(app).oldSwitcherInstalled(), at = SystemClock.elapsedRealtime())
        }
        if (guard.isCancelled()) throw Cancelled()
        StageCheck.publish(fresh)
        // 12-20: the last session's return is judged before the gates (it was after them): a fix that session's failure
        // turns off is then no longer the one the gates expect, so this start puts the files back instead of starting
        // the failed fix once more. It also imports the live-fix state before root's launch clears $STAGE/live
        // (docs/guest-live-spec.md 3.5). A few small files, bounded; it never stops the launch.
        if (!guard.isCancelled()) HotfixNotice.beforeLaunch(app)
        if (guard.isCancelled()) throw Cancelled()
        var facts = fresh.facts
        var report = StageCheck.gates(app, fresh, GatePhase.SWITCH, screenLock = FactProbe.screenLockSet(app), facts = facts)
        update(state.copy(image = report.image))
        fun refuse(g: com.fahadali.oneos.core.model.Gate, r: com.fahadali.oneos.core.model.GateReport, f: com.fahadali.oneos.core.model.DeviceFacts): Refused =
            Refused(com.fahadali.oneos.ModelText.finding(g.finding).let { t -> "${t.title}. ${t.detail}" }, Plain.of(g.finding, r, f), g.finding, r.image)
        HotfixStart.otherBlock(report)?.let { throw refuse(it, report, facts) }
        val path = HotfixStart.path(report)
        if (HotfixStart.stages(path)) {
            // Warnings not ticked yet stop here, before minutes of setup, as they would after it.
            val p0 = report.profile
            val i0 = report.image
            if (p0 != null && i0 != null) {
                val all0 = ticked + SessionPrefs.acks(app, p0.id, i0.id)
                report.toTick.firstOrNull { it.tickKey !in all0 }?.let {
                    throw Refused(AppText.get(R.string.job_launch_tick_warnings), Plain.of(it.finding, report, facts), it.finding, i0)
                }
            }
            val skipSerial = report.profile?.let { HotfixStore.current(app, it.id)?.serial }
            if (skipSerial != null && HotfixStart.skipFixStep(path, PrepareJob.fixDownloadFailedAt(skipSerial), SystemClock.elapsedRealtime())) {
                // Its files could not be downloaded a few minutes ago: no second wait, the stage that worked before starts.
                android.util.Log.w("OneOS", "fix $skipSerial not downloaded a few minutes ago, the start keeps the stage")
                update(state.copy(note = AppText.get(R.string.hotfix_start_not_downloaded)))
            } else {
                fresh = addFix(app, path, guard, fresh)
            }
            StageCheck.publish(fresh)
            facts = fresh.facts
            report = StageCheck.gates(app, fresh, GatePhase.SWITCH, screenLock = FactProbe.screenLockSet(app), facts = facts)
            update(state.copy(image = report.image))
            // Strict now: any block refuses, the fix-ready one included (the step runs once per start, never in a loop).
            // A fix-ready WARN is the stage that worked before, kept because the fix could not be added (offline).
            report.gates.firstOrNull { it.level == Level.BLOCK }?.let { throw refuse(it, report, facts) }
        }
        val profile = report.profile ?: throw IllegalStateException(AppText.get(R.string.job_launch_no_profile))
        val image = report.image ?: throw IllegalStateException(AppText.get(R.string.job_launch_no_image))
        // 12-20: a snapshot that no longer reads (another app version's channel manifest) never stops the boot here:
        // the stage is what root checks, and the gates above already judge a stage that differs from the effective
        // lists (a block, or a WARN when only a newer OneOS fix arrived over a stage that still starts). Only logged.
        runCatching { PatchChannels.setFor(profile.id, image.id)?.let { PatchChannels.snapshot(app, it, profile.id) } }
            .onFailure { android.util.Log.w("OneOS", "patch channel snapshot not read at launch: ${it.message}") }
        val remembered = SessionPrefs.acks(app, profile.id, image.id)
        val all = ticked + remembered
        report.toTick.firstOrNull { it.tickKey !in all }?.let {
            throw Refused(AppText.get(R.string.job_launch_tick_warnings), Plain.of(it.finding, report, facts), it.finding, image)
        }
        if (!report.allows(all)) throw IllegalStateException(AppText.get(R.string.job_launch_tick_warnings))
        // Asked once per phone and system: what was ticked now is remembered (the key holds the text).
        SessionPrefs.addAcks(app, profile.id, image.id, report.toTick.mapNotNull { it.tickKey }.filter { it in ticked })
        // 0.5.57: the system's "Google apps" feature flag turned off hides them at every start, not only this one.
        val hideGoogle = hideGms || GuestFeatures.optionsForLaunch(app, profile, image.id).hideGoogleApps
        if (hideGms && !image.gmsHideable) {
            throw IllegalStateException(
                if (image.googleServices) AppText.get(R.string.job_launch_gms_not_hideable, image.shortName)
                else AppText.get(R.string.job_launch_no_gms, image.shortName),
            )
        }
        // Bring apps (0.4.75 build 104, owner: "the loading / shifting to OneOS guest should say bringing
        // over your apps too before shutting down"): what is ticked for this system, and the copies it has
        // not installed yet that are newer on One UI, are copied into the stage now. A real boot only (a
        // test run starts no apps). It never stops the boot, and Cancel is off while it copies. Build 108:
        // the screen keeps a line of its own about them (how many come along, how many are there already),
        // also when nothing is left to copy.
        if (!dryRun && !guard.isCancelled()) {
            val marker = fresh.status.marker?.takeIf { fresh.status.ours && it.imageId == image.id }
            BringAppsJob.beforeLaunch(
                app, marker, Images.systemName(image), guard::isCancelled,
                onApps = { update(state.copy(apps = it)) },
            ) { update(state.copy(detail = it, cancellable = false)) }
            // The apps One UI offers, for the guest's own Bring apps screen. A failure is only logged: the launch goes on.
            if (!guard.isCancelled()) BringAppsJob.sendCatalog(app)
        }
        // Debloater (0.5.32): root's list of apps to hide becomes this system's Debloat screen's, for test runs too
        // (their setup hides the same folders). A refusal is only logged: the start goes on.
        if (!guard.isCancelled()) {
            update(state.copy(detail = AppText.get(R.string.job_launch_writing_hide)))
            Debloater.beforeLaunch(app, image.id)
        }
        if (!guard.commit()) throw Cancelled()
        update(state.copy(cancellable = false))
        val sid = ByteArray(8).also { SecureRandom().nextBytes(it) }.let(Hashes::hex)
        // This launch's fix state for the host CLI (argument 14, $STAGE/session/hotfix.env): a fix offered inside the
        // running system is judged by the same rules as the next setup's.
        val hotfixToken = HotfixStore.launchToken(app)
        SessionPrefs.saveLaunch(
            app,
            SessionPrefs.Launch(
                sid, dryRun, profile.id, image.id, System.currentTimeMillis(), SystemClock.elapsedRealtime(), logsCollected = false,
                hotfixSerial = HotfixStore.activeSerial(app),
                liveFixes = HotfixStore.liveFixesOn(app),
            ),
        )
        if (!dryRun) com.fahadali.oneos.report.UsageCheckIn.switchStarted(app)
        update(state.copy(detail = AppText.get(R.string.job_launch_root_switch)))
        val features = GuestFeatures.optionsForLaunch(app, profile, image.id)
        val reply = RootVerbs.run(
            app, RootScript.Verb.LAUNCH,
            listOf(
                if (dryRun) "dry" else "session", BuildConfig.VERSION_CODE.toString(), sid, if (hideGoogle) "1" else "0",
                if (SessionPrefs.heatCap(app)) "1" else "0", if (secIms) "1" else "0", if (edmStub) "1" else "0",
                if (SessionPrefs.verboseBoot(app)) "1" else "0", if (SessionPrefs.fullLogs(app)) "1" else "0",
                if (SessionPrefs.shareFiles(app)) "1" else "0",
                if (features.mediaChip) "1" else "0",
                if (features.nowPlaying) "1" else "0",
                features.cscMask.toString(),
                hotfixToken,
            ),
            silenceMs = 5 * 60_000L,
        )
        if (!reply.ok) {
            // Nothing started: no last session to show. A refusal by the started switch's own check
            // (root's "switch started" step came first) is a session with a log: Last session keeps it.
            if (SWITCH_STARTED !in reply.reply.steps) SessionPrefs.forgetLaunch(app)
            val problem = reply.problem ?: AppText.get(R.string.job_launch_no_reason)
            throw Refused(AppText.get(R.string.job_launch_root_refused_switch, problem), Plain.switchRefused(problem, image, profile), null, image)
        }
        val system = Images.systemName(image)
        update(
            State(
                Phase.LAUNCHED, dryRun, image = image, apps = state.apps, note = state.note,
                message = if (dryRun) {
                    AppText.get(R.string.job_launch_test_started, system)
                } else {
                    AppText.get(R.string.job_launch_switching, system)
                },
            ),
        )
    }

    /**
     * The fix step of a start (12-20, owner: a new OneOS fix is used by the next start without an Update tap): the
     * setup's own update of the stage ([PrepareJob.runForStart], the same as Update: a fresh root check, the PREPARE
     * gates, hash-checked downloads, the guards, root's sha256 on every file, keep-raw, files.sha256, the stage read
     * back), then the stage read again for the strict gates. [HotfixStart.launchAfterStage] says whether the start
     * goes on when it did not finish: only an optional fix that stopped before anything was written. Returns the
     * check to judge.
     */
    private fun addFix(app: Context, path: HotfixStart.Path, guard: com.fahadali.oneos.core.model.LaunchCommitGuard, before: StageCheck.Result): StageCheck.Result {
        if (guard.isCancelled()) throw Cancelled()
        fixStaging = true
        update(state.copy(detail = AppText.get(R.string.hotfix_start_adding_first)))
        val unsubscribe = PrepareJob.observe { s ->
            if (!s.busy || !state.busy) return@observe
            val label = s.step?.label
            update(
                state.copy(
                    detail = if (label != null) AppText.get(R.string.hotfix_start_adding, label) else AppText.get(R.string.hotfix_start_adding_first),
                    cancellable = !s.stageTouched,
                ),
            )
        }
        val s = try {
            PrepareJob.runForStart(
                app,
                PrepareJob.Plan(RootScript.BeginMode.KEEP, SessionPrefs.Source.ON_PHONE, keepStageIfFixMissing = path == HotfixStart.Path.STAGE_THEN_LAUNCH),
            )
        } finally {
            unsubscribe()
            fixStaging = false
        }
        if (guard.isCancelled()) {
            PrepareJob.clearAfterStart()
            throw Cancelled()
        }
        val done = s?.phase == PrepareJob.Phase.DONE
        val stopped = s?.phase == PrepareJob.Phase.STOPPED
        val touched = s?.stageTouched == true
        if (!HotfixStart.launchAfterStage(path, done, stopped, touched)) {
            // The setup's own failure (its plain message, usually "Retry update"); PrepareJob keeps it for Home.
            throw Refused(
                s?.message ?: AppText.get(R.string.job_launch_no_reason),
                s?.plain, s?.finding, s?.image ?: state.image,
            )
        }
        // Not added (offline, its check failed, another job ran): said on the boot screen, which the confirm told it would be.
        val note = if (done) {
            null
        } else {
            android.util.Log.w("OneOS", "fix not staged, the start keeps the stage: ${s?.message ?: "setup busy"}")
            val notDownloaded = AppText.get(R.string.hotfix_start_not_downloaded)
            if (s?.message == notDownloaded) notDownloaded else AppText.get(R.string.hotfix_start_not_added)
        }
        PrepareJob.clearAfterStart()
        update(state.copy(detail = AppText.get(R.string.job_prepare_reading_stage_again), cancellable = true, note = note))
        if (guard.isCancelled()) throw Cancelled()
        val status = StageCheck.readStatus(app)
        val facts = StageCheck.facts(app, before.su, status)
        return before.copy(facts = facts, status = status, oldSwitcher = RootProbe(app).oldSwitcherInstalled(), at = SystemClock.elapsedRealtime())
    }
}
