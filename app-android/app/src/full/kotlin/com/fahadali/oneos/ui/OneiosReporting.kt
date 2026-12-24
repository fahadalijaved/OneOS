package com.fahadali.oneos.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.Display
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SeslProgressBar
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosBugReport
import com.fahadali.oneos.core.model.OneiosCrashDetect
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosIssueThread
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosReportDraft.DeviceCheck
import com.fahadali.oneos.core.model.OneiosReportDraft.GpuResult
import com.fahadali.oneos.core.model.OneiosTool.LogSelection
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGpu
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosLogsJob
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Guided OneiOS issue reporting:
 * - Sends reports (with an optional on-device redacted log bundle from `oneios-tool serve log-bundle`
 *   and active non-identity `xnuhost.conf` arguments) to the iOSOnAnd tracker (`POST /api/reports`),
 *   returning a Report ID and linked GitHub issue.
 * - Keeps manual clipboard + GitHub issue draft and local private ZIP sharing available as fallbacks.
 * - Tracks submitted Report IDs (`GET /api/reports/{id}`) and public GitHub issues/comment threads
 *   (unauthenticated GETs to `https://api.github.com/repos/akshaynexus/OneiOS/...`, bounded <= 512 KiB).
 */
object OneiosReporting {
    private const val ZIP = "offerPrivateZip"
    private const val WATCHED = "watchedIssues"
    private const val REPORTS = "submittedReports"
    private const val REPORT_LINKS = "reportIssueLinks"

    private val historyListeners = CopyOnWriteArrayList<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    internal val trackerUrl: String
        get() = BuildConfig.ONEIOS_TRACKER_URL.trimEnd('/')

    internal val trackerAvailable: Boolean
        get() = trackerUrl.startsWith("https://") && BuildConfig.ONEIOS_TRACKER_KEY.isNotEmpty()

    internal fun prefs(ctx: Context) = ctx.getSharedPreferences("oneios_reporting", Context.MODE_PRIVATE)

    internal fun observeHistory(onChange: () -> Unit): () -> Unit {
        historyListeners += onChange
        return { historyListeners -= onChange }
    }

    private fun notifyHistoryChanged() {
        mainHandler.post { historyListeners.forEach { it() } }
    }

    // --- Saved report & watched-issue history -------------------------------------------------

    @Synchronized
    internal fun savedReportIds(ctx: Context): List<Int> =
        prefs(ctx).getString(REPORTS, "").orEmpty().split(",").mapNotNull(OneiosTrackerReport::reportId).distinct()

    @Synchronized
    internal fun watchedIssueNumbers(ctx: Context): List<Int> =
        prefs(ctx).getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber).distinct()

    @Synchronized
    internal fun savedReportLinks(ctx: Context): Map<Int, Int> =
        OneiosIssueThread.parseReportLinks(prefs(ctx).getString(REPORT_LINKS, null))

    @Synchronized
    internal fun rememberSubmitted(ctx: Context, sent: OneiosTrackerReport.Submitted) {
        val p = prefs(ctx)
        val reports = OneiosTrackerReport.rememberReport(savedReportIds(ctx), sent.reportId)
        val edit = p.edit().putString(REPORTS, reports.joinToString(","))
        sent.issueNumber?.let { n ->
            val watched = OneiosReportDraft.rememberIssue(watchedIssueNumbers(ctx), n)
            edit.putString(WATCHED, watched.joinToString(","))
            val links = savedReportLinks(ctx).toMutableMap()
            links[sent.reportId] = n
            edit.putString(REPORT_LINKS, OneiosIssueThread.formatReportLinks(links, reports))
        }
        edit.apply()
        notifyHistoryChanged()
    }

    @Synchronized
    internal fun rememberReportLink(ctx: Context, reportId: Int, issueNumber: Int) {
        if (reportId <= 0 || issueNumber <= 0) return
        val reports = savedReportIds(ctx)
        val links = savedReportLinks(ctx).toMutableMap()
        if (links[reportId] == issueNumber) return
        links[reportId] = issueNumber
        val watched = OneiosReportDraft.rememberIssue(watchedIssueNumbers(ctx), issueNumber)
        prefs(ctx).edit()
            .putString(REPORT_LINKS, OneiosIssueThread.formatReportLinks(links, reports))
            .putString(WATCHED, watched.joinToString(","))
            .apply()
    }

    @Synchronized
    internal fun rememberWatchedIssue(ctx: Context, issueNumber: Int) {
        if (issueNumber <= 0) return
        val updated = OneiosReportDraft.rememberIssue(watchedIssueNumbers(ctx), issueNumber)
        prefs(ctx).edit().putString(WATCHED, updated.joinToString(",")).apply()
        notifyHistoryChanged()
    }

    @Synchronized
    internal fun forgetTracked(ctx: Context, reportId: Int?, issueNumber: Int?) {
        val p = prefs(ctx)
        val edit = p.edit()
        val remainingReports = if (reportId != null && reportId > 0) {
            savedReportIds(ctx).filter { it != reportId }
        } else {
            savedReportIds(ctx)
        }
        if (reportId != null && reportId > 0) {
            edit.putString(REPORTS, remainingReports.joinToString(","))
        }
        val links = savedReportLinks(ctx).toMutableMap()
        val linkedIssue = reportId?.let { links.remove(it) } ?: issueNumber
        if (issueNumber != null && issueNumber > 0) {
            links.entries.removeAll { it.value == issueNumber }
        }
        edit.putString(REPORT_LINKS, OneiosIssueThread.formatReportLinks(links, remainingReports))
        val targetIssue = issueNumber ?: linkedIssue
        if (targetIssue != null && targetIssue > 0) {
            val remainingIssues = watchedIssueNumbers(ctx).filter { it != targetIssue }
            edit.putString(WATCHED, remainingIssues.joinToString(","))
        }
        edit.apply()
        notifyHistoryChanged()
    }

    // --- Entry points & prompts ---------------------------------------------------------------

    /** Only OneiosActivity calls this after its window gains focus. Sending history requires its own explicit button. */
    fun offerTelemetryConsent(a: EdgeToEdgeActivity): AlertDialog? {
        if (a.isFinishing || a.isDestroyed) return null
        val job = OneiosJob.state
        val sessionBusy = job.busy || job.status?.sessionOpen == true
        if (!OneiosTelemetry.shouldOfferConsent(a, trackerAvailable, sessionBusy)) return null
        return AlertDialog.Builder(a)
            .setTitle(R.string.oneios_telemetry_consent_title)
            .setMessage(
                listOf(
                    R.string.oneios_reporting_telemetry_explain,
                    R.string.oneios_telemetry_consent_history_explain,
                    R.string.oneios_telemetry_consent_settings,
                ).joinToString("\n\n") { a.getString(it) },
            )
            .setPositiveButton(R.string.oneios_telemetry_consent_share) { _, _ -> OneiosTelemetry.setEnabled(a, true) }
            .setNeutralButton(R.string.oneios_telemetry_consent_history) { _, _ ->
                OneiosTelemetry.setEnabled(a, true, includeHistory = true)
                startTelemetry(a, all = true, resumeHistory = true)
            }
            .setNegativeButton(R.string.oneios_telemetry_consent_off) { _, _ -> OneiosTelemetry.setEnabled(a, false) }
            .setOnCancelListener { OneiosTelemetry.setEnabled(a, false) }
            .show()
    }

    /** A one-time choice for automatic failure reporting, never inferred from session telemetry. */
    fun startNativeUpgrade(a: EdgeToEdgeActivity) {
        if (!trackerAvailable || !OneiosUpgradeReports.undecided(a)) return OneiosJob.updateIkernel(a)
        fun start(share: Boolean) {
            OneiosUpgradeReports.setEnabled(a, share)
            OneiosJob.updateIkernel(a)
        }
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_upgrade_ask)
            .setMessage(R.string.oneios_upgrade_explain)
            .setPositiveButton(R.string.oneios_upgrade_yes) { _, _ -> start(true) }
            .setNegativeButton(R.string.oneios_upgrade_no) { _, _ -> start(false) }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * OneiOS #549: on a GPU iOS cannot run on (Mali without what hardware Metal needs; [OneiosGpu]) no report, device
     * test, crash report or profile request is sent for it. Shows why instead, with the logs and the tracking issue,
     * and answers true; false (nothing shown) on every other phone.
     */
    internal fun refuseForGpu(a: EdgeToEdgeActivity): Boolean {
        val u = OneiosGpu.unsupported(a) ?: return false
        if (a.isFinishing || a.isDestroyed) return true
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_gpu_unsupported_title)
            .setMessage(OneiosGpu.message(a, u) + "\n\n" + a.getString(R.string.oneios_gpu_no_report, u.trackingIssue))
            .setPositiveButton(R.string.oneios_gpu_view_logs) { _, _ -> a.startActivity(OneiosLogsActivity.intent(a)) }
            .setNeutralButton(a.getString(R.string.oneios_gpu_open_issue, u.trackingIssue)) { _, _ ->
                openUrl(a, "https://github.com/${OneiosIssueThread.REPO}/issues/${u.trackingIssue}")
            }
            .setNegativeButton(R.string.setup_close, null)
            .show()
        return true
    }

    /** Opens the dedicated One UI Reports and issue progress screen. */
    fun menu(a: EdgeToEdgeActivity) {
        a.startActivity(OneiosReportsActivity.intent(a))
    }

    internal fun showLastFailedOperation(a: EdgeToEdgeActivity) {
        val text = OneiosUpgradeReports.last(a) ?: return
        val label = a.getString(R.string.oneios_upgrade_last)
        val builder = AlertDialog.Builder(a)
            .setTitle(label)
            .setMessage(text)
            .setPositiveButton(R.string.oneios_switch_copy_error) { _, _ ->
                OneiosErrors.copyContent(a, label, text, R.string.oneios_switch_error_copied)
            }
            .setNegativeButton(R.string.setup_close, null)
        if (trackerAvailable && OneiosGpu.unsupported(a) == null) {
            builder.setNeutralButton(R.string.oneios_reporting_report_error) { _, _ ->
                edit(a, OneiosReportDraft.Prefill(broken = OneiosTrackerReport.clip(text, OneiosTrackerReport.MAX_TEXT)))
            }
        }
        builder.show()
    }

    internal fun openSessionPicker(a: EdgeToEdgeActivity) {
        sessionPicker(a) { session -> sessionActions(a, session) }
    }

    internal fun openSendTelemetry(a: EdgeToEdgeActivity) {
        sendTelemetryNow(a)
    }

    internal fun openSendPrivateProfile(a: EdgeToEdgeActivity) {
        if (!trackerAvailable) return
        if (refuseForGpu(a)) return
        val status = OneiosJob.state.status
        if (status?.staged != true) {
            Toast.makeText(a, R.string.oneios_private_profile_not_staged, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_private_profile_title)
            .setMessage(R.string.oneios_private_profile_explain)
            .setPositiveButton(R.string.oneios_private_profile_send) { _, _ -> sendPrivateProfile(a) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun sendTelemetryNow(a: EdgeToEdgeActivity) {
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_send_telemetry)
            .setMessage(R.string.oneios_telemetry_scope_explain)
            .setPositiveButton(R.string.oneios_telemetry_scope_latest) { _, _ -> startTelemetry(a, all = false) }
            .setNeutralButton(R.string.oneios_telemetry_scope_all) { _, _ -> startTelemetry(a, all = true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startTelemetry(a: EdgeToEdgeActivity, all: Boolean, resumeHistory: Boolean = false) {
        Toast.makeText(a, R.string.oneios_reporting_uploading, Toast.LENGTH_SHORT).show()
        OneiosTelemetry.sendNow(a, all, resumeHistory) { words, failure ->
            if (a.isFinishing || a.isDestroyed) return@sendNow
            if (failure != null) OneiosErrors.show(a, failure, allowReport = false)
            else Toast.makeText(a, words, Toast.LENGTH_LONG).show()
        }
    }

    private fun explainView(a: EdgeToEdgeActivity, text: String): ScrollView {
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        return ScrollView(a).apply {
            addView(TextView(a).apply {
                setPadding(pad, pad / 2, pad, 0)
                this.text = text
            })
        }
    }

    internal fun settings(a: EdgeToEdgeActivity, onChanged: (() -> Unit)? = null) {
        val p = prefs(a)
        val choices = booleanArrayOf(p.getBoolean(ZIP, false), OneiosTelemetry.enabled(a), OneiosUpgradeReports.enabled(a))
        val failure = OneiosTelemetry.lastFailure(a)
        val explain = buildString {
            append(a.getString(R.string.oneios_reporting_opt_explain))
            append("\n\n").append(a.getString(R.string.oneios_reporting_telemetry_explain))
            append("\n\n").append(a.getString(R.string.oneios_upgrade_explain))
            OneiosTelemetry.lastResult(a)?.let { append("\n\n").append(a.getString(R.string.oneios_telemetry_last, it)) }
            failure?.let { append("\n").append(it.advice) }
            if (!trackerAvailable) append("\n\n").append(a.getString(R.string.oneios_reporting_no_tracker))
        }
        val builder = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_settings)
            .setMultiChoiceItems(
                arrayOf(
                    a.getString(R.string.oneios_reporting_opt_enable),
                    a.getString(R.string.oneios_reporting_opt_telemetry),
                    a.getString(R.string.oneios_upgrade_enable),
                ),
                choices,
            ) { _, which, checked -> choices[which] = checked }
            .setView(explainView(a, explain))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                p.edit().putBoolean(ZIP, choices[0]).apply()
                OneiosTelemetry.setEnabled(a, choices[1])
                OneiosUpgradeReports.setEnabled(a, choices[2])
                onChanged?.invoke()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (failure != null) builder.setNeutralButton(R.string.oneios_switch_copy_error, null)
        val dialog = builder.show()
        if (failure != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { OneiosErrors.copy(a, failure) }
    }

    internal fun addIssue(a: EdgeToEdgeActivity, onChosen: (Int) -> Unit) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(9))
            setHint(R.string.oneios_reporting_number)
        }
        val pad = (24 * a.resources.displayMetrics.density).toInt()
        val container = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 4, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_add_issue)
            .setView(container)
            .setMessage(R.string.oneios_reporting_number_explain)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = OneiosReportDraft.issueNumber(input.text.toString())
            if (n == null) {
                input.error = a.getString(R.string.oneios_reporting_number)
            } else {
                dialog.dismiss()
                onChosen(n)
            }
        }
    }

    // --- Guided report draft, preview & visual 3-step upload ----------------------------------

    private fun collectHardwareFacts(a: EdgeToEdgeActivity): OneiosReportDraft.HardwareFacts {
        val ramMib = runCatching {
            val am = a.getSystemService(ActivityManager::class.java) ?: return@runCatching null
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.totalMem / (1024L * 1024L)
        }.getOrNull()
        val features = runCatching { a.packageManager.systemAvailableFeatures }.getOrNull().orEmpty()
        val vkVersion = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version?.takeIf { it > 0 }?.let { v ->
                "${(v ushr 22) and 0x3ff}.${(v ushr 12) and 0x3ff}.${v and 0xfff}"
            }
        val vkLevel = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
            ?.version?.takeIf { it >= 0 }
        val defaultDpi = a.resources.displayMetrics.densityDpi
        val panel = a.display?.mode?.let { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate.toInt()}Hz" }
        val displays = runCatching {
            a.getSystemService(DisplayManager::class.java)?.displays?.mapNotNull { d ->
                val m = d.mode ?: return@mapNotNull null
                val dpiSuffix = if (d.displayId == Display.DEFAULT_DISPLAY && defaultDpi > 0) "/${defaultDpi}dpi" else ""
                "${m.physicalWidth}x${m.physicalHeight}@${m.refreshRate.toInt()}Hz$dpiSuffix"
            }.orEmpty()
        }.getOrDefault(emptyList())
        return OneiosReportDraft.HardwareFacts(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            board = Build.BOARD.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            soc = Build.SOC_MODEL.orEmpty(),
            socManufacturer = Build.SOC_MANUFACTURER.orEmpty(),
            abis64 = Build.SUPPORTED_64_BIT_ABIS?.toList().orEmpty(),
            ramMib = ramMib,
            vulkanVersion = vkVersion,
            vulkanLevel = vkLevel,
            panel = panel,
            displays = displays,
        )
    }

    private fun autoProfileSettings(
        a: EdgeToEdgeActivity,
        includeHardwareFacts: Boolean = false,
    ): List<String> = OneiosReportDraft.autoProfileSettings(
        hostInfo = OneiosJob.state.status?.hostInfo,
        automatic = OneiosJob.automaticProfile,
        facts = collectHardwareFacts(a),
        includeHardwareFacts = includeHardwareFacts,
    )

    /** The owner's observations are independent of profile selection, GPU probes and crash telemetry. */
    internal fun deviceTest(
        a: EdgeToEdgeActivity,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)? = null,
    ) {
        if (refuseForGpu(a)) return
        val status = OneiosJob.state.status
        if (status?.canSubmitDeviceTest != true) {
            if (status == null) OneiosJob.refreshIfStale(a)
            AlertDialog.Builder(a)
                .setTitle(R.string.oneios_device_test_title)
                .setMessage(R.string.oneios_device_test_not_ready)
                .setPositiveButton(R.string.oneios_reporting_write) { _, _ -> edit(a, onSubmitted = onSubmitted) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(TextView(a).apply { setText(R.string.oneios_device_test_explain) })
        }
        val checks = DeviceCheck.entries.associateWith { check ->
            CheckBox(a).apply {
                setText(when (check) {
                    DeviceCheck.BOOT -> R.string.oneios_device_test_boot
                    DeviceCheck.DISPLAY -> R.string.oneios_device_test_display
                    DeviceCheck.TOUCH -> R.string.oneios_device_test_touch
                    DeviceCheck.RETURN -> R.string.oneios_device_test_return
                })
                content.addView(this)
            }
        }
        content.addView(TextView(a).apply { setText(R.string.oneios_device_test_gpu) })
        val group = RadioGroup(a)
        val options = GpuResult.entries.associateWith { result ->
            RadioButton(a).apply {
                id = View.generateViewId()
                setText(when (result) {
                    GpuResult.UNKNOWN -> R.string.oneios_device_test_unknown
                    GpuResult.ACCELERATED -> R.string.oneios_device_test_accelerated
                    GpuResult.SOFTWARE -> R.string.oneios_device_test_software
                })
                group.addView(this)
            }
        }
        group.check(options.getValue(GpuResult.UNKNOWN).id)
        content.addView(group)
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_device_test_title)
            .setView(ScrollView(a).apply { addView(content) })
            .setPositiveButton(R.string.oneios_device_test_edit) { _, _ ->
                val draft = OneiosReportDraft.deviceTest(
                    soc = Build.SOC_MODEL.orEmpty(),
                    board = Build.BOARD.orEmpty(),
                    androidHardware = Build.HARDWARE.orEmpty(),
                    passed = checks.filterValues { it.isChecked }.keys,
                    gpu = options.entries.firstOrNull { it.value.isChecked }?.key ?: GpuResult.UNKNOWN,
                    automatic = OneiosJob.automaticProfile,
                    panel = a.display?.mode?.let { "${it.physicalWidth}x${it.physicalHeight} at ${it.refreshRate.toInt()} Hz" },
                    autoProfile = autoProfileSettings(a, includeHardwareFacts = true),
                )
                edit(a, draft, onSubmitted = onSubmitted)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        val next = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val accelRadio = options.getValue(GpuResult.ACCELERATED)
        val unknownRadio = options.getValue(GpuResult.UNKNOWN)
        fun updateChecks() {
            val bootChecked = checks.getValue(DeviceCheck.BOOT).isChecked
            accelRadio.isEnabled = bootChecked
            if (!bootChecked && accelRadio.isChecked) group.check(unknownRadio.id)
            next.isEnabled = checks.values.all { it.isChecked }
        }
        updateChecks()
        checks.values.forEach { box ->
            box.setOnCheckedChangeListener { _, _ -> updateChecks() }
        }
    }

    internal fun edit(
        a: EdgeToEdgeActivity,
        prefill: OneiosReportDraft.Prefill = OneiosReportDraft.Prefill(""),
        selection: LogSelection? = null,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)? = null,
    ) {
        if (refuseForGpu(a)) return
        if (OneiosJob.state.status == null) OneiosJob.refreshIfStale(a)
        if (OneiosJob.state.status?.staged == true) OneiosConfJob.load(a)
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        fun field(label: Int, value: String): EditText {
            content.addView(TextView(a).apply { setText(label) })
            return EditText(a).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                filters = arrayOf(InputFilter.LengthFilter(2000))
                minLines = 2
                maxLines = 5
                contentDescription = a.getString(label)
                setText(value)
                content.addView(this)
            }
        }
        val test = prefill.deviceTest
        content.addView(TextView(a).apply {
            setText(if (test) R.string.oneios_device_test_review else R.string.oneios_reporting_write_explain)
        })
        val broken = field(if (test) R.string.oneios_device_test_request else R.string.oneios_reporting_broken, prefill.broken)
        val works = field(if (test) R.string.oneios_device_test_results else R.string.oneios_reporting_works, prefill.works)
        val changed = field(if (test) R.string.oneios_device_test_notes else R.string.oneios_reporting_changed, prefill.changed)
        val dialog = AlertDialog.Builder(a).setTitle(if (test) R.string.oneios_device_test_title else R.string.oneios_reporting_write)
            .setView(ScrollView(a).apply { addView(content) })
            .setPositiveButton(R.string.oneios_reporting_preview, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Override the dismissing listener so a validation error never loses the draft.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val problem = broken.text.toString()
            when (OneiosReportDraft.problemStatus(problem)) {
                OneiosReportDraft.ProblemStatus.EMPTY -> {
                    broken.requestFocus()
                    broken.error = a.getString(if (test) R.string.oneios_device_test_request else R.string.oneios_reporting_empty_report)
                    return@setOnClickListener
                }
                OneiosReportDraft.ProblemStatus.KNOWN_APPLE_ISSUE -> {
                    AlertDialog.Builder(a)
                        .setTitle(R.string.oneios_reporting_known_apple_title)
                        .setMessage(R.string.oneios_reporting_known_apple_message)
                        .setPositiveButton(R.string.oneios_reporting_known_apple_edit, null)
                        .setOnDismissListener { broken.requestFocus() }
                        .show()
                    return@setOnClickListener
                }
                OneiosReportDraft.ProblemStatus.READY -> Unit
            }
            dialog.dismiss()
            preview(
                a = a,
                notes = prefill.copy(broken = problem, works = works.text.toString(), changed = changed.text.toString()),
                selection = selection,
                onSubmitted = onSubmitted,
            )
        }
    }

    /** One-tap crash submission from the Android return crash banner/prompt. */
    internal fun sendCrashReport(a: EdgeToEdgeActivity, crash: OneiosCrashDetect.DetectedCrash) {
        if (refuseForGpu(a)) return
        val versions = OneiosLogsActivity.versions(a)
        val notes = OneiosReportDraft.Prefill(broken = crash.reportBrokenText())
        val conf = OneiosConfJob.state.takeUnless { it.loading || it.problem != null }?.show
        val publicSettings = OneiosReportDraft.mergeSettings(autoProfileSettings(a), OneiosReportDraft.settings(conf))
        val draftMarkdown = OneiosReportDraft.markdown(versions, publicSettings, "", notes.broken, "")
        val staged = OneiosJob.state.status?.staged == true
        sendToTracker(
            a = a,
            notes = notes,
            versions = versions,
            publicSettings = publicSettings,
            draftMarkdown = draftMarkdown,
            selection = if (staged) LogSelection.Latest else null,
            onSubmitted = null,
        )
    }

    private fun preview(
        a: EdgeToEdgeActivity,
        notes: OneiosReportDraft.Prefill,
        selection: LogSelection? = null,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)? = null,
    ) {
        val current = OneiosLogsActivity.versions(a)
        val versions = if (notes.deviceTest) OneiosReportDraft.deviceTestVersions(current) else current
        val conf = OneiosConfJob.state.takeUnless { it.loading || it.problem != null }?.show
        val autoSettings = autoProfileSettings(a, includeHardwareFacts = notes.deviceTest)
        val switchSettings = if (selection?.hasArchived == true) emptyList() else OneiosReportDraft.settings(conf)
        val settings = OneiosReportDraft.mergeSettings(autoSettings, switchSettings)
        val text = notes.markdown(versions, settings)
        val staged = OneiosJob.state.status?.staged == true

        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_preview)
            .setMessage(
                a.getString(if (notes.deviceTest) R.string.oneios_device_test_preview else R.string.oneios_reporting_preview_explain) +
                    (if (trackerAvailable) "" else "\n\n" + a.getString(R.string.oneios_reporting_no_tracker)) +
                    "\n\n" + text,
            )
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> edit(a, notes, selection, onSubmitted) }

        if (trackerAvailable) {
            dialog.setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ ->
                confirmSendTracker(a, notes, versions, settings, text, staged, selection, onSubmitted)
            }
            dialog.setNeutralButton(R.string.oneios_reporting_open_issue) { _, _ ->
                copyAndOpenGithub(a, text, notes.deviceTest)
            }
        } else {
            dialog.setPositiveButton(R.string.oneios_reporting_open_issue) { _, _ ->
                copyAndOpenGithub(a, text, notes.deviceTest)
            }
            if (!notes.deviceTest && prefs(a).getBoolean(ZIP, false) && staged) {
                dialog.setNeutralButton(R.string.oneios_reporting_private_zip) { _, _ -> privateZip(a, notes, text, onSubmitted) }
            }
        }
        dialog.show()
    }

    private fun copyAndOpenGithub(a: EdgeToEdgeActivity, text: String, deviceTest: Boolean) {
        if (OneiosErrors.copyContent(a, "OneiOS issue draft", text, R.string.oneios_reporting_copied)) {
            // Keep all device details and editable text off the URL, including in browser history.
            val title = if (deviceTest) "?title=" + Uri.encode(OneiosReportDraft.DEVICE_REQUEST) else ""
            openUrl(a, "${OneiosIssueThread.ISSUE_BASE_URL}/new$title")
        }
    }

    private fun sessionPicker(a: EdgeToEdgeActivity, choose: (LogSelection) -> Unit) {
        val loading = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_session_picker)
            .setMessage(R.string.oneios_reporting_session_loading)
            .setNegativeButton(android.R.string.cancel, null).show()
        Thread({
            val result = OneiosLogsJob.retainedSessions()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                result.onSuccess { files ->
                    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
                    if (files.isEmpty()) {
                        Toast.makeText(a, R.string.oneios_reporting_session_none, Toast.LENGTH_LONG).show()
                    } else {
                        val names = files.map {
                            val whenSaved = formatter.format(Instant.ofEpochSecond(it.modified))
                            if (it.id == OneiosLogs.SESSION) a.getString(R.string.oneios_reporting_session_latest_at, whenSaved)
                            else a.getString(R.string.oneios_reporting_session_earlier_at, whenSaved)
                        }
                        val checked = BooleanArray(files.size)
                        val picker = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_choose_sessions)
                            .setMultiChoiceItems(names.toTypedArray(), checked) { dialog, index, selected ->
                                checked[index] = selected
                                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
                            }
                            .setPositiveButton(R.string.oneios_reporting_continue) { _, _ ->
                                val ids = files.filterIndexed { index, _ -> checked[index] }.map { it.id }
                                choose(when {
                                    ids.size > 1 -> LogSelection.Picked(ids)
                                    ids.single() == OneiosLogs.SESSION -> LogSelection.Latest
                                    else -> LogSelection.Earlier(ids.single())
                                })
                            }
                            .setNegativeButton(android.R.string.cancel, null).show()
                        picker.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    }
                }.onFailure {
                    OneiosErrors.show(
                        a, R.string.oneios_error_log_list, OneiosFailure.cause(it), R.string.oneios_error_log_hint,
                        OneiosErrors.Action(a.getString(R.string.oneios_error_retry)) { sessionPicker(a, choose) },
                        allowReport = false,
                    )
                }
            }
        }, "oneos-oneios-session-picker").start()
    }

    private fun sessionActions(a: EdgeToEdgeActivity, selection: LogSelection) {
        val actions = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_session_picker)
            .setMessage(R.string.oneios_reporting_session_share_explain)
            .setPositiveButton(R.string.oneios_reporting_session_share_zip) { _, _ -> shareRedactedSession(a, selection) }
            .setNegativeButton(android.R.string.cancel, null)
        if (trackerAvailable) {
            actions.setNeutralButton(R.string.oneios_reporting_send_tracker) { _, _ -> edit(a, selection = selection) }
        }
        actions.show()
    }

    private fun shareRedactedSession(a: EdgeToEdgeActivity, selection: LogSelection) {
        val progress = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_session_share_zip)
            .setMessage(R.string.oneios_reporting_sending_logs).setCancelable(false).show()
        val app = a.applicationContext
        Thread({
            val result = OneiosLogsJob.collectRedactedBundle(app, null, selection = selection)
            a.runOnUiThread {
                if (progress.isShowing) progress.dismiss()
                if (a.isFinishing || a.isDestroyed) {
                    result.getOrNull()?.file?.delete()
                    return@runOnUiThread
                }
                result.onSuccess { bundle ->
                    OneiosLogsActivity.share(a, OneiosLogsJob.Shared(
                        bundle.file, "application/zip", a.getString(R.string.oneios_reporting_session_share_zip), "",
                    ))
                }.onFailure { error ->
                    OneiosErrors.show(
                        a, R.string.oneios_error_export, OneiosFailure.cause(error), R.string.oneios_error_export_hint,
                        OneiosErrors.Action(a.getString(R.string.oneios_reporting_session_picker)) { sessionPicker(a) { sessionActions(a, it) } },
                        allowReport = false,
                    )
                }
            }
        }, "oneos-oneios-session-share").start()
    }

    private fun confirmSendTracker(
        a: EdgeToEdgeActivity,
        notes: OneiosReportDraft.Prefill,
        versions: OneiosBugReport.Versions,
        publicSettings: List<String>,
        draftMarkdown: String,
        staged: Boolean,
        selection: LogSelection?,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)?,
    ) {
        fun submit(scope: LogSelection?) {
            if (!OneiosReportDraft.hasProblem(notes.broken)) {
                OneiosErrors.show(
                    a, R.string.oneios_reporting_send_title, a.getString(R.string.oneios_error_empty_report),
                    R.string.oneios_reporting_empty_report,
                    OneiosErrors.Action(a.getString(R.string.oneios_reporting_write)) { edit(a, notes, scope, onSubmitted) },
                    allowReport = false,
                )
                return
            }
            val historical = scope?.hasArchived == true
            sendToTracker(
                a = a,
                notes = notes,
                versions = versions,
                publicSettings = if (historical) emptyList() else publicSettings,
                draftMarkdown = if (historical) notes.markdown(versions, emptyList())
                else draftMarkdown,
                selection = scope,
                onSubmitted = onSubmitted,
            )
        }

        if (selection != null) {
            AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setMessage(R.string.oneios_reporting_selected_confirm)
                .setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ -> submit(selection) }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, selection, onSubmitted) }
                .show()
        } else if (staged) {
            val options = if (notes.deviceTest) {
                intArrayOf(
                    R.string.oneios_reporting_scope_latest,
                    R.string.oneios_reporting_scope_all,
                    R.string.oneios_reporting_scope_pick,
                )
            } else {
                intArrayOf(
                    R.string.oneios_reporting_send_without_logs, R.string.oneios_reporting_scope_latest,
                    R.string.oneios_reporting_scope_all, R.string.oneios_reporting_scope_pick,
                )
            }
            val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setItems(options.map { a.getString(it) }.toTypedArray()) { _, which ->
                    when (options[which]) {
                        R.string.oneios_reporting_send_without_logs -> submit(null)
                        R.string.oneios_reporting_scope_latest -> confirmSendTracker(a, notes, versions, publicSettings, draftMarkdown, staged, LogSelection.Latest, onSubmitted)
                        R.string.oneios_reporting_scope_all -> AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_scope_all)
                            .setMessage(R.string.oneios_reporting_scope_all_explain)
                            .setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ -> submit(LogSelection.All) }
                            .setNegativeButton(android.R.string.cancel, null).show()
                        R.string.oneios_reporting_scope_pick -> sessionPicker(a) { confirmSendTracker(a, notes, versions, publicSettings, draftMarkdown, staged, it, onSubmitted) }
                    }
                }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, onSubmitted = onSubmitted) }
            if (!notes.deviceTest && prefs(a).getBoolean(ZIP, false)) {
                dialog.setNeutralButton(R.string.oneios_reporting_private_zip) { _, _ -> privateZip(a, notes, draftMarkdown, onSubmitted) }
            }
            dialog.show()
        } else if (notes.deviceTest) {
            AlertDialog.Builder(a).setTitle(R.string.oneios_device_test_title)
                .setMessage(R.string.oneios_device_test_logs_required)
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, onSubmitted = onSubmitted) }
                .show()
        } else {
            AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setMessage(R.string.oneios_reporting_send_explain)
                .setPositiveButton(R.string.oneios_reporting_send_without_logs) { _, _ -> submit(null) }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, onSubmitted = onSubmitted) }
                .show()
        }
    }

    /** Visual 3-step submission progress dialog controller. */
    private class ProgressUi(private val a: EdgeToEdgeActivity, hasLogs: Boolean) {
        private val view = LayoutInflater.from(a).inflate(R.layout.dialog_oneios_report_progress, null)
        private val step1 = view.findViewById<TextView>(R.id.oneios_report_step_1)
        private val step2 = view.findViewById<TextView>(R.id.oneios_report_step_2)
        private val step3 = view.findViewById<TextView>(R.id.oneios_report_step_3)
        private val bar = view.findViewById<SeslProgressBar>(R.id.oneios_report_progress_bar)
        private val detail = view.findViewById<TextView>(R.id.oneios_report_progress_detail)
        private val step1Label = a.getString(R.string.oneios_reporting_step_challenge)
        private val step2Label = a.getString(if (hasLogs) R.string.oneios_reporting_step_logs else R.string.oneios_reporting_step_verify)
        private val step3Label = a.getString(R.string.oneios_reporting_step_upload)

        val dialog: AlertDialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_send_title)
            .setView(view)
            .setCancelable(false)
            .show()

        init {
            setStep(1, a.getString(R.string.oneios_reporting_challenge_detail))
        }

        private fun styleStep(tv: TextView, label: String, index: Int, active: Int) {
            when {
                index < active -> {
                    tv.text = a.getString(R.string.oneios_reporting_step_done_prefix, label)
                    tv.setTextColor(a.getColor(R.color.oneios_check_pass))
                    tv.setTypeface(null, Typeface.NORMAL)
                }
                index == active -> {
                    tv.text = label
                    tv.setTextColor(a.getColor(R.color.preboot_primary))
                    tv.setTypeface(null, Typeface.BOLD)
                }
                else -> {
                    tv.text = label
                    tv.setTextColor(a.getColor(R.color.preboot_secondary))
                    tv.setTypeface(null, Typeface.NORMAL)
                }
            }
        }

        fun setStep(active: Int, detailText: String, indeterminate: Boolean = true) {
            if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return
            styleStep(step1, step1Label, 1, active)
            styleStep(step2, step2Label, 2, active)
            styleStep(step3, step3Label, 3, active)
            bar.isIndeterminate = indeterminate
            if (!indeterminate) bar.progress = 0
            detail.text = detailText
        }

        fun setUploadBytes(sent: Long, total: Long) {
            if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return
            val p = OneiosIssueThread.uploadProgress(sent, total)
            if (p.totalBytes > 0L && p.sentBytes < p.totalBytes) {
                bar.isIndeterminate = false
                bar.progress = ((p.sentBytes * 1000L) / p.totalBytes).toInt().coerceIn(0, 1000)
                detail.text = a.getString(
                    R.string.oneios_reporting_upload_bytes,
                    OneiosIssueThread.formatUploadSize(p.sentBytes),
                    OneiosIssueThread.formatUploadSize(p.totalBytes),
                    p.percent,
                )
            } else {
                bar.isIndeterminate = true
                detail.text = a.getString(R.string.oneios_reporting_upload_waiting)
            }
        }

        fun dismiss() {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    private fun sendToTracker(
        a: EdgeToEdgeActivity,
        notes: OneiosReportDraft.Prefill,
        versions: OneiosBugReport.Versions,
        publicSettings: List<String>,
        draftMarkdown: String,
        selection: LogSelection?,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)?,
    ) {
        if (refuseForGpu(a)) return
        val progress = ProgressUi(a, hasLogs = selection != null)
        val app = a.applicationContext
        val historical = selection?.hasArchived == true
        val autoSettings = autoProfileSettings(a, includeHardwareFacts = notes.deviceTest)
        val hardwareFacts = collectHardwareFacts(a)
        val statusSnapshot = OneiosJob.state.status
        val automaticSnapshot = OneiosJob.automaticProfile
        Thread({
            var bundle: OneiosLogsJob.RedactedBundle? = null
            var step = R.string.oneios_error_challenge
            val outcome = try {
                // Step 1: Contacting tracker challenge.
                val challenge = fetchTrackerChallenge().getOrThrow()

                // Step 2: Collect redacted logs or compute on-device PoW proof.
                a.runOnUiThread {
                    progress.setStep(
                        2,
                        a.getString(
                            if (selection != null) R.string.oneios_reporting_logs_detail
                            else R.string.oneios_reporting_verify_detail,
                        ),
                    )
                }
                // Device requests share only the reviewed settings. Bug reports also include sanitized config.
                val trackerSettings = when {
                    historical -> emptyList()
                    notes.deviceTest -> publicSettings
                    else -> OneiosReportDraft.sanitizedConfSettings(OneiosConfJob.readShowSync(app)).ifEmpty { publicSettings }
                }
                val attestationJson = if (selection != null) {
                    step = R.string.oneios_error_export
                    bundle = OneiosLogsJob.collectRedactedBundle(app, draftMarkdown, challenge, selection).getOrThrow()
                    check(bundle.metricsJson == null) { "Update OneiOS before sending a diagnostic-only report." }
                    bundle.attestationJson
                } else {
                    step = R.string.oneios_error_verify_report
                    val att = OneiosLogsJob.attestTextReport(challenge, includeMetrics = false)
                    check(att.metricsJson == null) { "Update OneiOS before sending a diagnostic-only report." }
                    att.attestationJson
                }
                step = R.string.oneios_error_verify_report
                check(!attestationJson.isNullOrBlank()) { "The report could not be verified on this phone." }

                val privateProfile = OneiosReportDraft.privateProfileInfo(
                    hostInfo = statusSnapshot?.hostInfo,
                    automatic = automaticSnapshot,
                    facts = hardwareFacts,
                )
                val privateSession = OneiosReportDraft.privateSessionInfo(
                    versions = versions,
                    staged = statusSnapshot?.staged == true,
                    lastReturn = statusSnapshot?.lastReturn,
                    activeSwitches = trackerSettings,
                    deviceChecks = notes.deviceChecks,
                    gpuResult = notes.gpuResult,
                )

                val payload = OneiosTrackerReport.payloadFrom(
                    versions = versions,
                    settings = OneiosReportDraft.mergeSettings(
                        autoSettings,
                        bundle?.let { OneiosReportDraft.sessionVersions(it.file) }.orEmpty() + trackerSettings,
                    ),
                    works = notes.works,
                    broken = notes.broken,
                    changed = notes.changed,
                    redactions = bundle?.redactions.orEmpty(),
                    attestationJson = attestationJson,
                    profileInfo = privateProfile,
                    sessionInfo = privateSession,
                )

                // Step 3: Upload report (with determinate progress bar for ZIP bundles).
                step = R.string.oneios_error_tracker_upload
                val zipFile = bundle?.file
                a.runOnUiThread {
                    if (zipFile != null) {
                        progress.setStep(
                            3,
                            a.getString(
                                R.string.oneios_reporting_upload_bytes,
                                OneiosIssueThread.formatUploadSize(0L),
                                OneiosIssueThread.formatUploadSize(zipFile.length()),
                                0,
                            ),
                            indeterminate = false,
                        )
                    } else {
                        progress.setStep(3, a.getString(R.string.oneios_reporting_upload_sending_text), indeterminate = true)
                    }
                }
                postTrackerReport(payload, zipFile) { sentBytes, totalBytes ->
                    a.runOnUiThread { progress.setUploadBytes(sentBytes, totalBytes) }
                }
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                bundle?.file?.delete()
            }
            a.runOnUiThread {
                progress.dismiss()
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { sent ->
                    rememberSubmitted(a, sent)
                    onSubmitted?.invoke(sent)
                    showSubmitted(a, sent)
                }.onFailure { err ->
                    val msg = OneiosFailure.cause(err)
                    // An older runtime refuses the logs it cannot redact as text; its raw message left no way forward.
                    val oldRuntime = step == R.string.oneios_error_export && OneiosTrackerReport.logsNeedRuntimeUpdate(msg)
                    val hasNotes = OneiosReportDraft.hasProblem(notes.broken)
                    val advice = when {
                        oldRuntime -> R.string.oneios_reporting_logs_need_update
                        step == R.string.oneios_error_export -> R.string.oneios_error_export_hint
                        step == R.string.oneios_error_verify_report -> R.string.oneios_error_verify_hint
                        else -> R.string.oneios_error_tracker_hint
                    }
                    val back = OneiosErrors.Action(a.getString(R.string.oneios_reporting_preview)) {
                        preview(a, notes, selection, onSubmitted)
                    }
                    val withoutLogs = if (oldRuntime && hasNotes && !notes.deviceTest) {
                        OneiosErrors.Action(a.getString(R.string.oneios_reporting_send_without_logs)) {
                            sendToTracker(a, notes, versions, publicSettings, draftMarkdown, null, onSubmitted)
                        }
                    } else null
                    OneiosErrors.show(
                        a,
                        OneiosFailure(a.getString(step), msg, a.getString(advice)),
                        back,
                        alternative = withoutLogs,
                        allowReport = false,
                    )
                }
            }
        }, "oneos-oneios-report-send").start()
    }

    private fun sendPrivateProfile(a: EdgeToEdgeActivity) {
        val progress = ProgressUi(a, hasLogs = true)
        val app = a.applicationContext
        val versions = OneiosLogsActivity.versions(a)
        val hardwareFacts = collectHardwareFacts(a)
        val statusSnapshot = OneiosJob.state.status
        val automaticSnapshot = OneiosJob.automaticProfile
        Thread({
            var bundle: OneiosLogsJob.RedactedBundle? = null
            var step = R.string.oneios_error_challenge
            val outcome = try {
                val challenge = fetchTrackerChallenge().getOrThrow()
                a.runOnUiThread {
                    progress.setStep(2, a.getString(R.string.oneios_reporting_logs_detail))
                }
                step = R.string.oneios_error_export
                bundle = OneiosLogsJob.collectRedactedBundle(app, null, challenge, LogSelection.Latest).getOrThrow()
                val attestationJson = bundle.attestationJson
                step = R.string.oneios_error_verify_report
                check(!attestationJson.isNullOrBlank()) { "The private profile could not be verified on this phone." }

                val sanitizedConf = OneiosReportDraft.sanitizedConfSettings(OneiosConfJob.readShowSync(app))
                val profileInfo = OneiosReportDraft.privateProfileInfo(
                    hostInfo = statusSnapshot?.hostInfo,
                    automatic = automaticSnapshot,
                    facts = hardwareFacts,
                )
                val sessionInfo = OneiosReportDraft.privateSessionInfo(
                    versions = versions,
                    staged = statusSnapshot?.staged == true,
                    lastReturn = statusSnapshot?.lastReturn,
                    activeSwitches = sanitizedConf,
                )
                val payload = OneiosTrackerReport.deviceProfilePayloadFrom(
                    kind = OneiosTrackerReport.ProfileKind.SESSION_PROFILE,
                    versions = versions,
                    attestationJson = attestationJson,
                    redactions = bundle.redactions,
                    profileInfo = profileInfo,
                    sessionInfo = sessionInfo,
                )
                step = R.string.oneios_error_tracker_upload
                val zipFile = bundle.file
                a.runOnUiThread {
                    progress.setStep(
                        3,
                        a.getString(
                            R.string.oneios_reporting_upload_bytes,
                            OneiosIssueThread.formatUploadSize(0L),
                            OneiosIssueThread.formatUploadSize(zipFile.length()),
                            0,
                        ),
                        indeterminate = false,
                    )
                }
                postPrivateProfile(payload, zipFile) { sentBytes, totalBytes ->
                    a.runOnUiThread { progress.setUploadBytes(sentBytes, totalBytes) }
                }
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                bundle?.file?.delete()
            }
            a.runOnUiThread {
                progress.dismiss()
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { sent ->
                    showPrivateProfileSent(a, sent)
                }.onFailure { err ->
                    val msg = OneiosFailure.cause(err)
                    val advice = when (step) {
                        R.string.oneios_error_export -> R.string.oneios_error_export_hint
                        R.string.oneios_error_verify_report -> R.string.oneios_error_verify_hint
                        else -> R.string.oneios_error_tracker_hint
                    }
                    OneiosErrors.show(
                        a,
                        OneiosFailure(a.getString(step), msg, a.getString(advice)),
                        allowReport = false,
                    )
                }
            }
        }, "oneos-oneios-private-profile").start()
    }

    private fun postPrivateProfile(
        payload: OneiosTrackerReport.DeviceProfilePayload,
        bundleFile: File,
        onProgress: ((sent: Long, total: Long) -> Unit)? = null,
    ): Result<OneiosTrackerReport.DeviceProfileSent> {
        val total = bundleFile.length()
        require(total in 1..OneiosTrackerReport.MAX_BUNDLE_BYTES) { "The compressed log ZIP must be at most 100 MB." }
        val metadata = OneiosTrackerReport.rawProfileHeader(payload)
        val connection = URL("$trackerUrl/api/device-profiles").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 180_000
            connection.setRequestProperty("Authorization", "Bearer ${BuildConfig.ONEIOS_TRACKER_KEY}")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/zip")
            connection.setRequestProperty(OneiosTrackerReport.RAW_PROFILE_HEADER, metadata)
            connection.setFixedLengthStreamingMode(total)
            connection.outputStream.use { stream ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                var lastReportAt = 0L
                bundleFile.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        stream.write(buf, 0, n)
                        sent += n
                        val now = SystemClock.elapsedRealtime()
                        if (onProgress != null && (now - lastReportAt >= 120L || sent >= total)) {
                            lastReportAt = now
                            onProgress(sent, total)
                        }
                    }
                }
                stream.flush()
                onProgress?.invoke(total, total)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { readCapped(it) }.orEmpty()
            if (code != 200 && code != 201) error(trackerError(code, text))
            OneiosTrackerReport.parseDeviceProfileResponse(code, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun showPrivateProfileSent(a: EdgeToEdgeActivity, sent: OneiosTrackerReport.DeviceProfileSent) {
        val statusLine = a.getString(
            if (sent.bootVerified) R.string.oneios_private_profile_verified_yes
            else R.string.oneios_private_profile_verified_no,
        )
        val body = buildString {
            append(a.getString(R.string.oneios_private_profile_sent_body, sent.profileId, statusLine))
            if (sent.warnings.isNotEmpty()) {
                append("\n\n").append(sent.warnings.joinToString("\n"))
            }
        }
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_private_profile_sent_title)
            .setMessage(body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    internal fun fetchTrackerChallenge(): Result<OneiosTrackerReport.Challenge> = runCatching {
        val connection = URL("$trackerUrl/api/reports/challenge").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("Authorization", "Bearer ${BuildConfig.ONEIOS_TRACKER_KEY}")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS/${BuildConfig.VERSION_NAME}")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val err = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { readCapped(it) }
                error(trackerError(code, err))
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { readCapped(it) }
            OneiosTrackerReport.parseChallenge(body).getOrThrow()
        } finally {
            connection.disconnect()
        }
    }

    private fun postTrackerReport(
        payload: OneiosTrackerReport.Payload,
        bundleFile: File?,
        onProgress: ((sent: Long, total: Long) -> Unit)? = null,
    ): Result<OneiosTrackerReport.Submitted> {
        if (bundleFile != null) {
            val total = bundleFile.length()
            return upload(total, OneiosTrackerReport.rawMetadataHeader(payload)) { stream ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                var lastReportAt = 0L
                bundleFile.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        stream.write(buf, 0, n)
                        sent += n
                        val now = SystemClock.elapsedRealtime()
                        if (onProgress != null && (now - lastReportAt >= 120L || sent >= total)) {
                            lastReportAt = now
                            onProgress(sent, total)
                        }
                    }
                }
                stream.flush()
                onProgress?.invoke(total, total)
            }
        }
        val body = OneiosTrackerReport.jsonBody(payload)
        return upload(body.size.toLong(), null) { it.write(body) }
    }

    internal fun upload(
        bytes: Long,
        metadata: String?,
        write: (java.io.OutputStream) -> Unit,
    ): Result<OneiosTrackerReport.Submitted> {
        require(bytes in 1..OneiosTrackerReport.MAX_BUNDLE_BYTES) { "The compressed log ZIP must be at most 100 MB." }
        val connection = URL("$trackerUrl/api/reports").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            // A ZIP up to 100 MB is stored and checked before the tracker answers: 60 s ended good uploads.
            connection.readTimeout = if (metadata != null) 180_000 else 60_000
            connection.setRequestProperty("Authorization", "Bearer ${BuildConfig.ONEIOS_TRACKER_KEY}")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", "application/json")

            if (metadata != null) {
                connection.setRequestProperty("Content-Type", "application/zip")
                connection.setRequestProperty(OneiosTrackerReport.RAW_METADATA_HEADER, metadata)
            } else {
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            connection.setFixedLengthStreamingMode(bytes)
            connection.outputStream.use(write)

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { readCapped(it) }.orEmpty()
            if (code != 201 && code != 202) error(trackerError(code, text))
            OneiosTrackerReport.parseSubmitResponse(trackerUrl, code, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun trackerError(code: Int, text: String?): String {
        val message = OneiosTrackerReport.httpError(code, text)
        return if ("HTTP $code" in message) message else "HTTP $code: $message"
    }

    private fun readCapped(reader: java.io.Reader, max: Int = 256 * 1024): String {
        val out = StringBuilder()
        val buf = CharArray(4096)
        while (out.length < max) {
            val n = reader.read(buf, 0, minOf(buf.size, max - out.length))
            if (n < 0) break
            out.append(buf, 0, n)
        }
        return out.toString()
    }

    private fun showSubmitted(a: EdgeToEdgeActivity, sent: OneiosTrackerReport.Submitted) {
        val ref = OneiosTrackerReport.referenceLine(sent.reportId, trackerUrl, sent.issueNumber)
        val body = buildString {
            append(a.getString(R.string.oneios_reporting_sent_body, sent.reportId, sent.reportUrl))
            sent.issueNumber?.let { append(a.getString(R.string.oneios_reporting_sent_issue, it)) }
            append(a.getString(if (sent.hasBundle) R.string.oneios_reporting_sent_bundle else R.string.oneios_reporting_sent_no_bundle))
            sent.warning?.let { append(a.getString(R.string.oneios_reporting_sent_warning, it)) }
        }
        val builder = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.oneios_reporting_sent_title, sent.reportId))
            .setMessage(body)
            .setPositiveButton(R.string.oneios_reporting_view_issue_comments) { _, _ ->
                a.startActivity(OneiosIssueDetailActivity.intent(a, reportId = sent.reportId, issueNumber = sent.issueNumber))
            }
            .setNeutralButton(R.string.oneios_reporting_copy_id, null)
        if (sent.issueUrl.isNotEmpty()) {
            builder.setNegativeButton(R.string.oneios_reporting_view_github) { _, _ -> openUrl(a, sent.issueUrl) }
        } else {
            builder.setNegativeButton(R.string.oneios_reporting_open_tracker) { _, _ -> openUrl(a, sent.reportUrl) }
        }
        val dialog = builder.show()
        // Keep the dialog open after copying so the user can still tap View issue & comments.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            OneiosErrors.copyContent(a, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
        }
    }

    private fun privateZip(
        a: EdgeToEdgeActivity,
        notes: OneiosReportDraft.Prefill,
        text: String,
        onSubmitted: ((OneiosTrackerReport.Submitted) -> Unit)?,
    ) {
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_private_zip)
            .setMessage(R.string.oneios_reporting_zip_warning)
            .setPositiveButton(R.string.oneios_reporting_prepare_zip) { _, _ ->
                OneiosLogsJob.shareBugReport(a, OneiosLogsActivity.header(a), OneiosLogsActivity.versions(a), text)
            }
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, onSubmitted = onSubmitted) }
            .show()
    }

    // --- Tracker & public GitHub read-only lookups --------------------------------------------

    internal fun fetchTrackerReport(reportId: Int): OneiosTrackerReport.Status {
        val connection = URL("$trackerUrl/api/reports/$reportId").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS/${BuildConfig.VERSION_NAME}")
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) {
                trackerError(code, connection.errorStream?.bufferedReader()?.use { readCapped(it) })
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val out = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    check(out.length + n <= 256 * 1024) { "The tracker response exceeded 256 KiB." }
                    out.append(buf, 0, n)
                }
                out.toString()
            }
            return OneiosTrackerReport.parseReportStatus(trackerUrl, body).getOrThrow()
        } finally {
            connection.disconnect()
        }
    }

    internal fun fetchIssueSummary(issueNumber: Int): OneiosIssueThread.IssueSummary {
        val raw = publicIssueGet("issues/$issueNumber")
        return OneiosIssueThread.parseIssue(raw, expectedNumber = issueNumber).getOrThrow()
    }

    internal fun fetchLatestComment(issueNumber: Int, commentCount: Int): OneiosIssueThread.IssueComment? {
        if (commentCount <= 0) return null
        val endpoint = OneiosIssueThread.latestCommentEndpoint(issueNumber, commentCount)
        return runCatching {
            OneiosIssueThread.parseComments(publicIssueGet(endpoint), limit = 1).getOrThrow().lastOrNull()
        }.getOrNull()
    }

    internal fun fetchIssueThread(issueNumber: Int): OneiosIssueThread.IssueThread {
        val summary = fetchIssueSummary(issueNumber)
        val comments = if (summary.commentCount > 0) {
            val endpoint = OneiosIssueThread.commentsEndpoint(issueNumber, summary.commentCount, OneiosIssueThread.MAX_COMMENTS_PAGE)
            OneiosIssueThread.parseComments(publicIssueGet(endpoint), limit = OneiosIssueThread.MAX_COMMENTS_PAGE).getOrThrow()
        } else {
            emptyList()
        }
        return OneiosIssueThread.IssueThread.from(summary, comments)
    }

    /**
     * Manual unauthenticated public lookups from one pinned HTTPS GitHub API origin.
     * Never sends private data, tokens, or redirects; caps response size at 512 KiB.
     */
    private fun publicIssueGet(endpoint: String): String {
        val connection = URL("${OneiosIssueThread.API_BASE_URL}/$endpoint").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS")
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "GitHub answered HTTP $code." }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val size = reader.read(buffer)
                    if (size < 0) break
                    check(body.length + size <= OneiosIssueThread.MAX_RESPONSE_BYTES) {
                        "The GitHub response exceeded 512 KiB."
                    }
                    body.append(buffer, 0, size)
                }
                body.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun openUrl(a: EdgeToEdgeActivity, url: String) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: RuntimeException) {
            OneiosErrors.show(a, R.string.oneios_error_browser, OneiosFailure.cause(e), R.string.oneios_error_browser_hint, allowReport = false)
        }
    }
}
