package com.fahadali.oneos.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosCrashDetect
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosTool.LogSelection
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.core.model.OneiosUpgrade
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosLogsJob
import com.fahadali.oneos.session.OneiosRootRunner
import com.fahadali.oneos.session.OneiosToolJob
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Detects when an iOS boot/session crashed and fell back to Android.
 *
 * - When automatic failure reporting is enabled ([OneiosUpgradeReports.enabled]), collects the
 *   redacted session log bundle plus active non-identity `xnuhost.conf` arguments and uploads it
 *   privately in the background (falling back to the durable [OneiosUpgradeReports] queue if offline
 *   or if the runtime is busy/older), then saves it via [OneiosReporting.rememberSubmitted].
 * - When automatic failure reporting is off, exposes [pendingCrash] so [OneiosActivity] displays a
 *   1-tap banner/prompt offering **Send report**, **Always auto-report & send**, and **Dismiss**.
 * - Deduplicates every crash by its session key in `SharedPreferences` so the same crash is never
 *   reported or prompted twice.
 */
internal object OneiosCrashReports {
    private const val HANDLED_KEYS = "handledCrashKeys"
    private val checking = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var pendingCrash: OneiosCrashDetect.DetectedCrash? = null
        private set

    fun observe(onChange: () -> Unit): () -> Unit {
        listeners += onChange
        onChange()
        return { listeners -= onChange }
    }

    private fun notifyListeners() {
        main.post { listeners.forEach { it() } }
    }

    private fun isHandled(app: Context, key: String): Boolean {
        val raw = OneiosReporting.prefs(app).getString(HANDLED_KEYS, null)
        return key in OneiosCrashDetect.parseHandledKeys(raw)
    }

    @Synchronized
    fun markHandled(ctx: Context, key: String) {
        val app = ctx.applicationContext
        val p = OneiosReporting.prefs(app)
        val current = OneiosCrashDetect.parseHandledKeys(p.getString(HANDLED_KEYS, null))
        val updated = OneiosCrashDetect.rememberHandledKey(current, key)
        p.edit().putString(HANDLED_KEYS, updated.joinToString("\n")).apply()
        if (pendingCrash?.sessionKey == key) {
            pendingCrash = null
            notifyListeners()
        }
    }

    fun dismiss(ctx: Context, crash: OneiosCrashDetect.DetectedCrash) {
        markHandled(ctx, crash.sessionKey)
    }

    /** Called after a read-only status check confirms the phone is back in One UI with no session open. */
    fun checkAfterReturn(ctx: Context, status: OneiosStatus?) {
        val app = ctx.applicationContext
        if (status == null || !status.staged || status.sessionOpen || status.sessionReturning) return
        // OneiOS #549: no crash report for a GPU iOS cannot run on.
        if (com.fahadali.oneos.session.OneiosGpu.unsupported(app) != null) return
        if (!OneiosReporting.trackerAvailable) return
        if (!checking.compareAndSet(false, true)) return
        Thread({
            try {
                val answer = OneiosRootRunner.runWithStageRefresh(
                    app = app,
                    verb = OneiosRoot.Verb.LOGS,
                    args = emptyList(),
                    limitMs = 20_000L,
                    maxLines = 4000,
                    maxLine = 1000,
                ) ?: return@Thread
                if (!answer.ok) return@Thread
                val listing = OneiosLogs.parseList(answer.reply.results, answer.lines)
                val crash = OneiosCrashDetect.detect(
                    lastReturn = status.lastReturn,
                    lastReturnDetail = status.lastReturnDetail,
                    listing = listing,
                    nowEpochSec = System.currentTimeMillis() / 1000L,
                    engine = status.engine,
                    secret = BuildConfig.ONEIOS_TRACKER_KEY,
                )
                if (crash == null) {
                    if (pendingCrash != null) {
                        pendingCrash = null
                        notifyListeners()
                    }
                    return@Thread
                }
                if (isHandled(app, crash.sessionKey)) return@Thread
                if (OneiosUpgradeReports.enabled(app)) {
                    markHandled(app, crash.sessionKey)
                    sendCrashInBackground(app, status, crash)
                } else if (pendingCrash?.sessionKey != crash.sessionKey) {
                    pendingCrash = crash
                    notifyListeners()
                }
            } catch (_: Exception) {
                // Best-effort passive check: never disrupt status display on OneiosActivity.
            } finally {
                checking.set(false)
            }
        }, "oneos-crash-check").start()
    }

    private fun sendCrashInBackground(app: Context, status: OneiosStatus, crash: OneiosCrashDetect.DetectedCrash) {
        val confShow = OneiosConfJob.readShowSync(app)
        val confSettings = OneiosReportDraft.sanitizedConfSettings(confShow)
        val versions = OneiosLogsActivity.versions(app)
        val autoSettings = OneiosReportDraft.autoProfileSettings(
            hostInfo = status.hostInfo,
            automatic = com.fahadali.oneos.session.OneiosJob.automaticProfile,
            soc = android.os.Build.SOC_MODEL.orEmpty(),
            board = android.os.Build.BOARD.orEmpty(),
            androidHardware = android.os.Build.HARDWARE.orEmpty(),
        )
        val mergedSettings = OneiosReportDraft.mergeSettings(autoSettings, confSettings)
        val broken = crash.reportBrokenText()
        val draftMarkdown = OneiosReportDraft.markdown(versions, mergedSettings, "", broken, "")
        var bundle: OneiosLogsJob.RedactedBundle? = null
        val sentResult = try {
            val challenge = OneiosReporting.fetchTrackerChallenge().getOrThrow()
            val attestation = if (!OneiosToolJob.state.busy) {
                runCatching {
                    OneiosLogsJob.collectRedactedBundle(app, draftMarkdown, challenge, LogSelection.Latest).getOrThrow()
                }.getOrNull()?.also { bundle = it }?.attestationJson
            } else null
            val finalAttestation = attestation
                ?: OneiosLogsJob.attestTextReport(challenge, includeMetrics = false).attestationJson
            check(!finalAttestation.isNullOrBlank()) { "Could not attest crash report." }
            val sessionVersions = bundle?.let { runCatching { OneiosReportDraft.sessionVersions(it.file) }.getOrNull() }.orEmpty()
            val profileInfo = OneiosReportDraft.privateProfileInfo(
                hostInfo = status.hostInfo,
                automatic = com.fahadali.oneos.session.OneiosJob.automaticProfile,
                facts = OneiosReportDraft.HardwareFacts(
                    manufacturer = android.os.Build.MANUFACTURER.orEmpty(),
                    brand = android.os.Build.BRAND.orEmpty(),
                    model = android.os.Build.MODEL.orEmpty(),
                    device = android.os.Build.DEVICE.orEmpty(),
                    board = android.os.Build.BOARD.orEmpty(),
                    hardware = android.os.Build.HARDWARE.orEmpty(),
                    soc = android.os.Build.SOC_MODEL.orEmpty(),
                    socManufacturer = android.os.Build.SOC_MANUFACTURER.orEmpty(),
                    abis64 = android.os.Build.SUPPORTED_64_BIT_ABIS?.toList().orEmpty(),
                ),
            )
            val sessionInfo = OneiosReportDraft.privateSessionInfo(
                versions = versions,
                staged = status.staged,
                lastReturn = status.lastReturn,
                activeSwitches = confSettings,
            )
            val payload = OneiosTrackerReport.payloadFrom(
                versions = versions,
                settings = OneiosReportDraft.mergeSettings(autoSettings, sessionVersions + confSettings),
                works = "",
                broken = broken,
                changed = "",
                redactions = bundle?.redactions.orEmpty(),
                attestationJson = finalAttestation,
                profileInfo = profileInfo,
                sessionInfo = sessionInfo,
            )
            val file = bundle?.file
            if (file != null) {
                OneiosReporting.upload(file.length(), OneiosTrackerReport.rawMetadataHeader(payload)) { out ->
                    file.inputStream().use { it.copyTo(out, 64 * 1024) }
                }
            } else {
                val body = OneiosTrackerReport.jsonBody(payload)
                OneiosReporting.upload(body.size.toLong(), null) { it.write(body) }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            bundle?.file?.delete()
        }

        sentResult.onSuccess { sent ->
            OneiosReporting.rememberSubmitted(app, sent)
            main.post {
                Toast.makeText(
                    app,
                    app.getString(R.string.oneios_reporting_crash_auto_sent, sent.reportId),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }.onFailure {
            // Offline, rate-limited, or tool busy: queue into the durable sanitized failure outbox.
            OneiosUpgradeReports.reportFailure(
                ctx = app,
                kind = OneiosUpgrade.Kind.CRASH,
                operation = "iOS session crash",
                phase = crash.kind.name.lowercase(),
                reason = crash.headline,
                logTail = crash.redactedTail,
                status = status,
                engine = status.engine.word,
                settings = confSettings,
            )
        }
    }

    /** Triggered from the 1-tap crash banner/prompt on [OneiosActivity]. */
    fun sendFromUi(a: EdgeToEdgeActivity, crash: OneiosCrashDetect.DetectedCrash, enableAuto: Boolean) {
        if (enableAuto) OneiosUpgradeReports.setEnabled(a, true)
        markHandled(a, crash.sessionKey)
        OneiosReporting.sendCrashReport(a, crash)
    }
}
