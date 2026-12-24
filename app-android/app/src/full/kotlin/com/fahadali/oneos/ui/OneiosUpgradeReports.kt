package com.fahadali.oneos.ui

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosUpgrade
import com.fahadali.oneos.core.model.OneiosUpgradeQueue
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosJob
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Automatic opt-in private failure reporting across OneiOS setup, Gunyah setup, Make iOS image,
 * runtime/kernel/image/add-on upgrades, iKernel repair, switch/boot failures, and fallback crash logs.
 *
 * Separate from session telemetry and manual log sharing. Default off until explicitly opted in.
 * Deduplicates repeated failures via [OneiosUpgradeQueue] and retries offline uploads for 24 hours.
 * Every submitted report calls [OneiosReporting.rememberSubmitted] so it appears immediately in
 * **Reports and issue progress** ([OneiosReportsActivity]).
 */
internal object OneiosUpgradeReports {
    private const val ENABLED = "shareUpgradeFailures"
    private const val QUEUE = "upgradeFailures"
    private const val LAST = "lastUpgradeFailure"
    private const val IN_PROGRESS = "nativeUpdateInProgress"
    private const val CAN_REPORT = "nativeUpdateShare"
    private val sending = AtomicBoolean(false)

    private fun prefs(ctx: Context) = OneiosReporting.prefs(ctx.applicationContext)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean(ENABLED, false)
    fun undecided(ctx: Context) = !prefs(ctx).contains(ENABLED)
    fun last(ctx: Context) = prefs(ctx).getString(LAST, null)

    @Synchronized
    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(ENABLED, enabled).apply {
            if (!enabled) remove(QUEUE).remove(CAN_REPORT)
        }.apply()
        if (enabled) retry(ctx.applicationContext)
    }

    /** True for operations that modify staged iOS/runtime files and must not race an APK replacement. */
    fun blocksDuringAppUpdate(job: OneiosFlow.Job): Boolean = when (job) {
        OneiosFlow.Job.UPDATE_IKERNEL,
        OneiosFlow.Job.DOWNLOAD_RUNTIME,
        OneiosFlow.Job.IMPORT_RUNTIME,
        OneiosFlow.Job.IMPORT_IMAGE,
        OneiosFlow.Job.FINISH_KERNEL,
        OneiosFlow.Job.STAGE_KB,
        OneiosFlow.Job.ADDON_MERGE,
        OneiosFlow.Job.GUNYAH_PREPARE,
        OneiosFlow.Job.REPAIR_IKERNEL,
        OneiosFlow.Job.PREPARE_MACOS -> true
        else -> false
    }

    fun kind(job: OneiosFlow.Job): OneiosUpgrade.Kind? = when (job) {
        OneiosFlow.Job.UPDATE_IKERNEL -> OneiosUpgrade.Kind.NATIVE
        OneiosFlow.Job.DOWNLOAD_RUNTIME, OneiosFlow.Job.IMPORT_RUNTIME -> OneiosUpgrade.Kind.RUNTIME
        OneiosFlow.Job.IMPORT_IMAGE -> OneiosUpgrade.Kind.IMAGE
        OneiosFlow.Job.FINISH_KERNEL, OneiosFlow.Job.STAGE_KB, OneiosFlow.Job.RESTORE_KERNEL -> OneiosUpgrade.Kind.KERNEL
        OneiosFlow.Job.ADDON_MERGE, OneiosFlow.Job.COREFP_PLACE, OneiosFlow.Job.COREFP_FETCH,
        OneiosFlow.Job.SAPD_KIT, OneiosFlow.Job.SAPD_PLACE -> OneiosUpgrade.Kind.ADDON
        OneiosFlow.Job.GUNYAH_PREPARE, OneiosFlow.Job.GUNYAH_RESET -> OneiosUpgrade.Kind.GUNYAH
        OneiosFlow.Job.REPAIR_IKERNEL, OneiosFlow.Job.PREPARE_MACOS -> OneiosUpgrade.Kind.IKERNEL
        OneiosFlow.Job.SWITCH -> OneiosUpgrade.Kind.SWITCH
        else -> null
    }

    fun operationLabel(job: OneiosFlow.Job): String = when (job) {
        OneiosFlow.Job.UPDATE_IKERNEL -> "iOS 27.3 native update"
        OneiosFlow.Job.DOWNLOAD_RUNTIME -> "Download OneiOS runtime"
        OneiosFlow.Job.IMPORT_RUNTIME -> "Import OneiOS runtime"
        OneiosFlow.Job.IMPORT_IMAGE -> "Import iOS image"
        OneiosFlow.Job.FINISH_KERNEL -> "Activate phone-built kernel"
        OneiosFlow.Job.STAGE_KB -> "Import Apple kernelcache"
        OneiosFlow.Job.RESTORE_KERNEL -> "Restore previous kernel"
        OneiosFlow.Job.ADDON_MERGE -> "Merge runtime add-on"
        OneiosFlow.Job.COREFP_PLACE -> "Place FairPlay kit"
        OneiosFlow.Job.COREFP_FETCH -> "Fetch and place FairPlay kit"
        OneiosFlow.Job.SAPD_KIT -> "Fetch SAPD kit"
        OneiosFlow.Job.SAPD_PLACE -> "Place SAPD kit"
        OneiosFlow.Job.GUNYAH_PREPARE -> "Gunyah setup"
        OneiosFlow.Job.GUNYAH_RESET -> "Gunyah reset"
        OneiosFlow.Job.REPAIR_IKERNEL -> "iKernel setup / repair"
        OneiosFlow.Job.PREPARE_MACOS -> "Prepare macOS root (experimental)"
        OneiosFlow.Job.SWITCH -> "Switch to iOS"
        else -> job.name.lowercase()
    }

    private fun OneiosStatus?.version(kind: OneiosUpgrade.Kind) = when (kind) {
        OneiosUpgrade.Kind.NATIVE -> this?.nativeBuild
        OneiosUpgrade.Kind.RUNTIME -> this?.runtime?.version
        OneiosUpgrade.Kind.IMAGE, OneiosUpgrade.Kind.GUNYAH, OneiosUpgrade.Kind.IKERNEL,
        OneiosUpgrade.Kind.SWITCH, OneiosUpgrade.Kind.CRASH -> this?.image?.build
        else -> null
    }

    private fun deviceSummary(): String = buildString {
        append(Build.MODEL.orEmpty().trim())
        val dev = Build.DEVICE.orEmpty().trim()
        if (dev.isNotEmpty() && dev != Build.MODEL.orEmpty().trim()) {
            if (isNotEmpty()) append(' ')
            append('(').append(dev).append(')')
        }
        val rel = Build.VERSION.RELEASE.orEmpty().trim()
        if (rel.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append("Android ").append(rel)
        }
    }

    /** Owned by one operation worker. A follow-up read failure is not proof of rollback. */
    class Trace(
        private val app: Context,
        val kind: OneiosUpgrade.Kind,
        before: OneiosStatus?,
        target: String? = null,
        private val operation: String? = null,
        private val engine: String? = before?.engine?.word,
    ) {
        private val allowed = enabled(app)
        private val log = OneiosUpgrade(
            kind,
            BuildConfig.VERSION_NAME,
            before?.runtime?.version,
            before.version(kind),
            target,
            SystemClock.elapsedRealtime(),
        )
        private var previous: OneiosUpgrade.Stage? = null
        private var lastLabel: String? = null
        private val recentLines = ArrayDeque<String>()

        fun installed(status: OneiosStatus) = log.installed(status.runtime?.version, status.version(kind))

        fun noteLine(line: String) {
            val clean = line.trim()
            if (clean.isEmpty()) return
            if (recentLines.lastOrNull() == clean) return
            if (recentLines.size >= 24) recentLines.removeFirst()
            recentLines.addLast(clean)
        }

        fun step(stage: OneiosUpgrade.Stage, target: String? = null, label: String? = null) {
            val now = SystemClock.elapsedRealtime()
            log.progress(stage, now, target)
            if (!label.isNullOrBlank()) {
                lastLabel = label
                noteLine(label)
            }
            // Write once per phase, not once per file or percentage point. Only the
            // migration can be reconciled against an independent, locked build check.
            if (kind == OneiosUpgrade.Kind.NATIVE && previous != stage && stage != OneiosUpgrade.Stage.RUNTIME) {
                val snapshot = log.checkpoint(now)
                if (snapshot != null) runCatching {
                    prefs(app).edit().putString(IN_PROGRESS, snapshot)
                        .putBoolean(CAN_REPORT, allowed && enabled(app)).commit()
                }
            }
            previous = stage
        }

        fun end(
            reason: String?,
            refreshed: OneiosStatus?,
            stopped: Boolean,
            phaseLabel: String? = null,
            logTail: List<String> = emptyList(),
        ) {
            val failure = reason?.takeUnless { stopped || it == "stopped" }?.let { err ->
                val activeConf: OneiosConf.Show? = OneiosConfJob.state.show
                val autoSettings = OneiosReportDraft.autoProfileSettings(
                    hostInfo = refreshed?.hostInfo ?: OneiosJob.state.status?.hostInfo,
                    automatic = OneiosJob.automaticProfile,
                    soc = Build.SOC_MODEL.orEmpty(),
                    board = Build.BOARD.orEmpty(),
                    androidHardware = Build.HARDWARE.orEmpty(),
                )
                val settings = OneiosReportDraft.mergeSettings(
                    autoSettings,
                    OneiosReportDraft.sanitizedConfSettings(activeConf),
                )
                val ctx = OneiosUpgrade.Context(
                    operation = operation ?: "${kind.name.lowercase()} operation",
                    engine = engine ?: refreshed?.engine?.word,
                    deviceModel = deviceSummary(),
                    phaseLabel = phaseLabel ?: lastLabel,
                    errorSummary = err,
                    settings = settings,
                    logTail = (recentLines.toList() + logTail).takeLast(24),
                )
                log.failure(err, SystemClock.elapsedRealtime(), refreshed.version(kind), ctx, BuildConfig.ONEIOS_TRACKER_KEY)
            }
            save(app, failure, allowed, kind == OneiosUpgrade.Kind.NATIVE)
        }
    }

    /** Records a standalone failure (e.g. detached switch trace failure or fallback crash report). */
    fun reportFailure(
        ctx: Context,
        kind: OneiosUpgrade.Kind,
        operation: String,
        phase: String?,
        reason: String,
        logTail: List<String> = emptyList(),
        status: OneiosStatus? = null,
        engine: String? = status?.engine?.word,
        settings: List<String> = OneiosReportDraft.sanitizedConfSettings(OneiosConfJob.state.show),
    ) {
        val app = ctx.applicationContext
        // OneiOS #549: no failure report for a GPU iOS cannot run on.
        if (com.fahadali.oneos.session.OneiosGpu.unsupported(app) != null) return
        val now = SystemClock.elapsedRealtime()
        val log = OneiosUpgrade(kind, BuildConfig.VERSION_NAME, status?.runtime?.version, status.version(kind), null, now)
        if (kind == OneiosUpgrade.Kind.SWITCH) log.progress(OneiosUpgrade.Stage.LAUNCH, now)
        val autoSettings = OneiosReportDraft.autoProfileSettings(
            hostInfo = status?.hostInfo ?: OneiosJob.state.status?.hostInfo,
            automatic = OneiosJob.automaticProfile,
            soc = Build.SOC_MODEL.orEmpty(),
            board = Build.BOARD.orEmpty(),
            androidHardware = Build.HARDWARE.orEmpty(),
        )
        val failure = log.failure(
            reason = reason,
            now = now,
            observed = status.version(kind),
            context = OneiosUpgrade.Context(
                operation = operation,
                engine = engine,
                deviceModel = deviceSummary(),
                phaseLabel = phase,
                errorSummary = reason,
                settings = OneiosReportDraft.mergeSettings(autoSettings, settings),
                logTail = logTail.takeLast(24),
            ),
            secret = BuildConfig.ONEIOS_TRACKER_KEY,
        )
        save(app, failure, enabled(app), native = false)
    }

    /** Flushes any queued offline failure reports when automatic reporting is enabled. */
    fun retryIfEnabled(ctx: Context) {
        retry(ctx.applicationContext)
    }

    /** Don't guess during a lock conflict, a lost root grant, an open session, or a successful replacement. */
    fun checked(app: Context, status: OneiosStatus?) {
        if (status != null && !status.sessionOpen && !status.checking) {
            val snapshot = prefs(app).getString(IN_PROGRESS, null)
            OneiosUpgrade.reconcile(snapshot, status.nativeBuild)?.let { recovery ->
                save(app, recovery.failure, prefs(app).getBoolean(CAN_REPORT, false), true)
            }
        }
        if (status?.sessionOpen == false) retry(app)
    }

    @Synchronized
    private fun save(app: Context, failure: OneiosUpgrade.Failure?, allowed: Boolean, native: Boolean) {
        if (failure == null && !native) return
        val p = prefs(app)
        val edit = p.edit()
        if (native) edit.remove(IN_PROGRESS).remove(CAN_REPORT)
        if (failure != null) {
            edit.putString(LAST, failure.log)
            if (allowed && enabled(app) && OneiosReporting.trackerAvailable) {
                val items = OneiosUpgradeQueue.decode(p.getString(QUEUE, null))
                val queued = OneiosUpgradeQueue.enqueue(items, failure, System.currentTimeMillis(), true)
                edit.putString(QUEUE, OneiosUpgradeQueue.encode(queued))
            }
        }
        if (edit.commit() && failure != null) retry(app)
    }

    private fun retry(app: Context) {
        if (!enabled(app) || !OneiosReporting.trackerAvailable || !prefs(app).contains(QUEUE) || !sending.compareAndSet(false, true)) return
        Thread({
            try {
                // Reserve the attempt before I/O, so a failed request or process death cannot spin.
                // Same bytes + nonce on a later attempt; the tracker deduplicates accepted requests.
                val item = take(app) ?: return@Thread
                fun allowed() = enabled(app) && OneiosUpgradeQueue.decode(prefs(app).getString(QUEUE, null)).any { it.incident == item.incident }
                if (!allowed()) return@Thread
                val challenge = OneiosReporting.fetchTrackerChallenge().getOrThrow()
                if (!challenge.upgradeFailure || !allowed()) return@Thread
                val bytes = Base64.getDecoder().decode(item.zip)
                val metadata = OneiosUpgrade.metadata(challenge, item.cause, bytes, item.incident, ::allowed)
                if (!allowed()) return@Thread
                val sent = OneiosReporting.upload(bytes.size.toLong(), metadata) { stream ->
                    check(allowed())
                    stream.write(bytes)
                }.getOrThrow()
                acknowledge(app, item)
                OneiosReporting.rememberSubmitted(app, sent)
            } catch (_: Exception) {
                // Never replace the operation error with a tracker failure. Retry at the next eligible check.
            } finally {
                sending.set(false)
            }
        }, "oneos-upgrade-report").start()
    }

    @Synchronized
    private fun take(app: Context): OneiosUpgradeQueue.Entry? {
        val p = prefs(app)
        val now = System.currentTimeMillis()
        val all = OneiosUpgradeQueue.decode(p.getString(QUEUE, null)).filter { now - it.created in 0 until 86_400_000L }
        val due = OneiosUpgradeQueue.due(all, now, enabled(app))
        val next = all.map { if (it == due) it.attempted(now) else it }
        if (!p.edit().putString(QUEUE, OneiosUpgradeQueue.encode(next)).commit()) return null
        return due
    }

    @Synchronized
    private fun acknowledge(app: Context, entry: OneiosUpgradeQueue.Entry) {
        val p = prefs(app)
        if (!enabled(app)) return
        val all = OneiosUpgradeQueue.decode(p.getString(QUEUE, null))
        p.edit().putString(QUEUE, OneiosUpgradeQueue.encode(all.map {
            if (it.incident == entry.incident) it.done() else it
        })).commit()
    }
}
