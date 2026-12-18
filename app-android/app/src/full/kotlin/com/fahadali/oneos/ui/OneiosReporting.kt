package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosBugReport
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosTool.LogSelection
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosLogsJob
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Guided OneiOS issue reporting:
 * - Sends reports (with an optional on-device redacted log bundle from `oneios-tool serve log-bundle`) to the
 *   iOSOnAnd tracker (`POST /api/reports`), returning a Report ID and linked GitHub issue.
 * - Keeps manual clipboard + GitHub issue draft and local private ZIP sharing available as fallbacks.
 * - Tracks submitted Report IDs (`GET /api/reports/{id}`) and GitHub issue numbers on demand.
 */
object OneiosReporting {
    private const val REPO = "akshaynexus/OneiOS"
    private const val ISSUE_PAGE = "https://github.com/$REPO/issues"
    private const val ZIP = "offerPrivateZip"
    private const val WATCHED = "watchedIssues"
    private const val REPORTS = "submittedReports"

    internal val trackerUrl: String
        get() = BuildConfig.ONEIOS_TRACKER_URL.trimEnd('/')

    internal val trackerAvailable: Boolean
        get() = trackerUrl.startsWith("https://") && BuildConfig.ONEIOS_TRACKER_KEY.isNotEmpty()

    internal fun prefs(ctx: Context) = ctx.getSharedPreferences("oneios_reporting", Context.MODE_PRIVATE)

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

    /** A one-time choice for future iOS upgrades, never inferred from session sharing. */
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

    fun menu(a: EdgeToEdgeActivity) {
        val items = buildList {
            add(R.string.oneios_reporting_write)
            if (OneiosUpgradeReports.last(a) != null) add(R.string.oneios_upgrade_last)
            add(R.string.oneios_reporting_session_picker)
            add(R.string.oneios_reporting_track)
            add(R.string.oneios_reporting_settings)
            if (OneiosTelemetry.enabled(a)) add(R.string.oneios_telemetry_charts)
            if (trackerAvailable) add(R.string.oneios_reporting_send_telemetry)
        }
        AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_title)
            .setItems(items.map { a.getString(it) }.toTypedArray()) { _, which ->
                when (items[which]) {
                    R.string.oneios_reporting_write -> edit(a)
                    R.string.oneios_upgrade_last -> OneiosUpgradeReports.last(a)?.let { text ->
                        val label = a.getString(R.string.oneios_upgrade_last)
                        AlertDialog.Builder(a).setTitle(label).setMessage(text)
                            .setPositiveButton(R.string.oneios_switch_copy_error) { _, _ ->
                                OneiosErrors.copyContent(a, label, text, R.string.oneios_switch_error_copied)
                            }
                            .setNegativeButton(R.string.setup_close, null).show()
                    }
                    R.string.oneios_reporting_session_picker -> sessionPicker(a) { session -> sessionActions(a, session) }
                    R.string.oneios_reporting_track -> issues(a)
                    R.string.oneios_reporting_settings -> settings(a)
                    R.string.oneios_telemetry_charts -> OneiosTelemetryChartDialog.show(a)
                    R.string.oneios_reporting_send_telemetry -> sendTelemetryNow(a)
                }
            }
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
            if (failure != null) OneiosErrors.show(a, failure)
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

    private fun settings(a: EdgeToEdgeActivity) {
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
                arrayOf(a.getString(R.string.oneios_reporting_opt_enable), a.getString(R.string.oneios_reporting_opt_telemetry),
                    a.getString(R.string.oneios_upgrade_enable)),
                choices,
            ) { _, which, checked -> choices[which] = checked }
            .setView(explainView(a, explain))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                p.edit().putBoolean(ZIP, choices[0]).apply()
                OneiosTelemetry.setEnabled(a, choices[1])
                OneiosUpgradeReports.setEnabled(a, choices[2])
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (failure != null) builder.setNeutralButton(R.string.oneios_switch_copy_error, null)
        val dialog = builder.show()
        if (failure != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { OneiosErrors.copy(a, failure) }
    }

    private data class Notes(val works: String = "", val broken: String = "", val changed: String = "")

    private fun edit(a: EdgeToEdgeActivity, notes: Notes = Notes(), selection: LogSelection? = null) {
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
        content.addView(TextView(a).apply { setText(R.string.oneios_reporting_write_explain) })
        val broken = field(R.string.oneios_reporting_broken, notes.broken)
        val works = field(R.string.oneios_reporting_works, notes.works)
        val changed = field(R.string.oneios_reporting_changed, notes.changed)
        val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_write)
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
                    broken.error = a.getString(R.string.oneios_reporting_empty_report)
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
            preview(a, Notes(works.text.toString(), problem, changed.text.toString()), selection)
        }
    }

    private fun preview(a: EdgeToEdgeActivity, notes: Notes, selection: LogSelection? = null) {
        val versions = OneiosLogsActivity.versions(a)
        val conf = OneiosConfJob.state.takeUnless { it.loading || it.problem != null }?.show
        val settings = if (selection?.hasArchived == true) emptyList() else OneiosReportDraft.settings(conf)
        val text = OneiosReportDraft.markdown(versions, settings, notes.works, notes.broken, notes.changed)
        val staged = OneiosJob.state.status?.staged == true

        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_preview)
            .setMessage(
                a.getString(R.string.oneios_reporting_preview_explain) +
                    (if (trackerAvailable) "" else "\n\n" + a.getString(R.string.oneios_reporting_no_tracker)) +
                    "\n\n" + text,
            )
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> edit(a, notes, selection) }

        if (trackerAvailable) {
            dialog.setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ ->
                confirmSendTracker(a, notes, versions, settings, text, staged, selection)
            }
            dialog.setNeutralButton(R.string.oneios_reporting_open_issue) { _, _ ->
                copyAndOpenGithub(a, text)
            }
        } else {
            dialog.setPositiveButton(R.string.oneios_reporting_open_issue) { _, _ ->
                copyAndOpenGithub(a, text)
            }
            if (prefs(a).getBoolean(ZIP, false) && staged) {
                dialog.setNeutralButton(R.string.oneios_reporting_private_zip) { _, _ -> privateZip(a, notes, text) }
            }
        }
        dialog.show()
    }

    private fun copyAndOpenGithub(a: EdgeToEdgeActivity, text: String) {
        if (OneiosErrors.copyContent(a, "OneiOS issue draft", text, R.string.oneios_reporting_copied)) {
            open(a, "$ISSUE_PAGE/new")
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
                    OneiosErrors.show(a, R.string.oneios_error_log_list, OneiosFailure.cause(it), R.string.oneios_error_log_hint,
                        OneiosErrors.Action(a.getString(R.string.oneios_error_retry)) { sessionPicker(a, choose) })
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
                    OneiosErrors.show(a, R.string.oneios_error_export, OneiosFailure.cause(error), R.string.oneios_error_export_hint,
                        OneiosErrors.Action(a.getString(R.string.oneios_reporting_session_picker)) { sessionPicker(a) { sessionActions(a, it) } })
                }
            }
        }, "oneos-oneios-session-share").start()
    }

    private fun confirmSendTracker(
        a: EdgeToEdgeActivity,
        notes: Notes,
        versions: OneiosBugReport.Versions,
        settings: List<String>,
        draftMarkdown: String,
        staged: Boolean,
        selection: LogSelection?,
    ) {
        fun submit(scope: LogSelection?) {
            if (!OneiosReportDraft.hasProblem(notes.broken)) {
                OneiosErrors.show(a, R.string.oneios_reporting_send_title, a.getString(R.string.oneios_error_empty_report),
                    R.string.oneios_reporting_empty_report, OneiosErrors.Action(a.getString(R.string.oneios_reporting_write)) { edit(a, notes, scope) })
                return
            }
            val historical = scope?.hasArchived == true
            sendToTracker(
                a, notes, versions,
                if (historical) emptyList() else settings,
                if (historical) OneiosReportDraft.markdown(versions, emptyList(), notes.works, notes.broken, notes.changed)
                else draftMarkdown,
                scope,
            )
        }

        if (selection != null) {
            AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setMessage(R.string.oneios_reporting_selected_confirm)
                .setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ -> submit(selection) }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes, selection) }
                .show()
        } else if (staged) {
            val options = intArrayOf(
                R.string.oneios_reporting_send_without_logs, R.string.oneios_reporting_scope_latest,
                R.string.oneios_reporting_scope_all, R.string.oneios_reporting_scope_pick,
            )
            val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setItems(options.map { a.getString(it) }.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> submit(null)
                        1 -> confirmSendTracker(a, notes, versions, settings, draftMarkdown, staged, LogSelection.Latest)
                        2 -> AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_scope_all)
                            .setMessage(R.string.oneios_reporting_scope_all_explain)
                            .setPositiveButton(R.string.oneios_reporting_send_tracker) { _, _ -> submit(LogSelection.All) }
                            .setNegativeButton(android.R.string.cancel, null).show()
                        3 -> sessionPicker(a) { confirmSendTracker(a, notes, versions, settings, draftMarkdown, staged, it) }
                    }
                }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes) }
            if (prefs(a).getBoolean(ZIP, false)) {
                dialog.setNeutralButton(R.string.oneios_reporting_private_zip) { _, _ -> privateZip(a, notes, draftMarkdown) }
            }
            dialog.show()
        } else {
            AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_send_title)
                .setMessage(R.string.oneios_reporting_send_explain)
                .setPositiveButton(R.string.oneios_reporting_send_without_logs) { _, _ -> submit(null) }
                .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes) }
                .show()
        }
    }

    private fun sendToTracker(
        a: EdgeToEdgeActivity,
        notes: Notes,
        versions: OneiosBugReport.Versions,
        settings: List<String>,
        draftMarkdown: String,
        selection: LogSelection?,
    ) {
        val progress = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_reporting_send_title)
            .setMessage(if (selection != null) R.string.oneios_reporting_sending_logs else R.string.oneios_reporting_uploading)
            .setCancelable(false)
            .show()
        val app = a.applicationContext
        Thread({
            var bundle: OneiosLogsJob.RedactedBundle? = null
            var step = R.string.oneios_error_challenge
            val outcome = try {
                val challenge = fetchTrackerChallenge().getOrThrow()
                val attestationJson = if (selection != null) {
                    step = R.string.oneios_error_export
                    bundle = OneiosLogsJob.collectRedactedBundle(app, draftMarkdown, challenge, selection).getOrThrow()
                    check(bundle.metricsJson == null) { "Update OneiOS before sending a diagnostic-only report." }
                    a.runOnUiThread {
                        if (!a.isFinishing && !a.isDestroyed && progress.isShowing) {
                            progress.setMessage(a.getString(R.string.oneios_reporting_uploading))
                        }
                    }
                    bundle.attestationJson
                } else {
                    step = R.string.oneios_error_verify_report
                    val att = OneiosLogsJob.attestTextReport(challenge, includeMetrics = false)
                    check(att.metricsJson == null) { "Update OneiOS before sending a diagnostic-only report." }
                    att.attestationJson
                }
                step = R.string.oneios_error_verify_report
                check(!attestationJson.isNullOrBlank()) { "The report could not be verified on this phone." }
                val payload = OneiosTrackerReport.payloadFrom(
                    versions = versions,
                    settings = bundle?.let { OneiosReportDraft.sessionVersions(it.file) }.orEmpty() + settings,
                    works = notes.works,
                    broken = notes.broken,
                    changed = notes.changed,
                    redactions = bundle?.redactions.orEmpty(),
                    attestationJson = attestationJson,
                )
                step = R.string.oneios_error_tracker_upload
                postTrackerReport(payload, bundle?.file)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                bundle?.file?.delete()
            }
            a.runOnUiThread {
                if (progress.isShowing) progress.dismiss()
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { sent ->
                    rememberSubmitted(a, sent)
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
                    val back = OneiosErrors.Action(a.getString(R.string.oneios_reporting_preview)) { preview(a, notes, selection) }
                    val withoutLogs = if (oldRuntime && hasNotes) {
                        OneiosErrors.Action(a.getString(R.string.oneios_reporting_send_without_logs)) {
                            sendToTracker(a, notes, versions, settings, draftMarkdown, null)
                        }
                    } else null
                    OneiosErrors.show(a, OneiosFailure(a.getString(step), msg, a.getString(advice)), back, alternative = withoutLogs)
                }
            }
        }, "oneos-oneios-report-send").start()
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
                // "Check failed." told the user nothing: say what the tracker answered.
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
    ): Result<OneiosTrackerReport.Submitted> {
        if (bundleFile != null) {
            return upload(bundleFile.length(), OneiosTrackerReport.rawMetadataHeader(payload)) { stream ->
                bundleFile.inputStream().use { it.copyTo(stream, 64 * 1024) }
            }
        }
        val body = OneiosTrackerReport.jsonBody(payload)
        return upload(body.size.toLong(), null) { it.write(body) }
    }

    internal fun upload(
        bytes: Long, metadata: String?, write: (java.io.OutputStream) -> Unit,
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
            // An error without a body has no errorStream, and inputStream then throws FileNotFoundException with the
            // URL as its only message: read nothing and let the status code speak.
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

    @Synchronized
    internal fun rememberSubmitted(ctx: Context, sent: OneiosTrackerReport.Submitted) {
        val p = prefs(ctx)
        val reports = p.getString(REPORTS, "").orEmpty().split(",").mapNotNull(OneiosTrackerReport::reportId)
        val edit = p.edit().putString(REPORTS, OneiosTrackerReport.rememberReport(reports, sent.reportId).joinToString(","))
        sent.issueNumber?.let { n ->
            val watched = p.getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber)
            edit.putString(WATCHED, OneiosReportDraft.rememberIssue(watched, n).joinToString(","))
        }
        edit.apply()
    }

    private fun showSubmitted(a: EdgeToEdgeActivity, sent: OneiosTrackerReport.Submitted) {
        val ref = OneiosTrackerReport.referenceLine(sent.reportId, trackerUrl, sent.issueNumber)
        val body = buildString {
            append(a.getString(R.string.oneios_reporting_sent_body, sent.reportId, sent.reportUrl))
            sent.issueNumber?.let { append(a.getString(R.string.oneios_reporting_sent_issue, it)) }
            append(a.getString(if (sent.hasBundle) R.string.oneios_reporting_sent_bundle else R.string.oneios_reporting_sent_no_bundle))
            sent.warning?.let { append(a.getString(R.string.oneios_reporting_sent_warning, it)) }
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.oneios_reporting_sent_title, sent.reportId))
            .setMessage(body)
            .setPositiveButton(R.string.oneios_reporting_copy_id) { _, _ ->
                OneiosErrors.copyContent(a, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
            }
            .setNegativeButton(android.R.string.ok, null)
        if (sent.issueUrl.isNotEmpty()) {
            dialog.setNeutralButton(R.string.oneios_reporting_view_github) { _, _ -> open(a, sent.issueUrl) }
        } else {
            dialog.setNeutralButton(R.string.oneios_reporting_open_tracker) { _, _ -> open(a, sent.reportUrl) }
        }
        dialog.show()
    }

    private fun privateZip(a: EdgeToEdgeActivity, notes: Notes, text: String) {
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_private_zip)
            .setMessage(R.string.oneios_reporting_zip_warning)
            .setPositiveButton(R.string.oneios_reporting_prepare_zip) { _, _ ->
                OneiosLogsJob.shareBugReport(a, OneiosLogsActivity.header(a), OneiosLogsActivity.versions(a), text)
            }
            .setNegativeButton(R.string.oneios_reporting_back) { _, _ -> preview(a, notes) }
            .show()
    }

    private fun issues(a: EdgeToEdgeActivity) {
        val reports = prefs(a).getString(REPORTS, "").orEmpty().split(",").mapNotNull(OneiosTrackerReport::reportId)
        val watched = prefs(a).getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber)
        val options = buildList {
            add(a.getString(R.string.oneios_reporting_add_issue))
            for (id in reports) add(a.getString(R.string.oneios_reporting_report_item, id))
            for (n in watched) add("#$n")
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_track)
            .setItems(options.toTypedArray()) { _, which ->
                when {
                    which == 0 -> addIssue(a)
                    which <= reports.size -> trackerReport(a, reports[which - 1])
                    else -> issue(a, watched[which - 1 - reports.size])
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun trackerReport(a: EdgeToEdgeActivity, reportId: Int) {
        val p = prefs(a)
        val reportUrl = "$trackerUrl/reports/$reportId"
        val dialog = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.oneios_reporting_report_item, reportId))
            .setMessage(R.string.oneios_reporting_report_loading)
            .setPositiveButton(R.string.oneios_reporting_copy_id) { _, _ ->
                val ref = OneiosTrackerReport.referenceLine(reportId, trackerUrl, null)
                OneiosErrors.copyContent(a, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
            }
            .setNeutralButton(R.string.oneios_reporting_open_tracker) { _, _ -> open(a, reportUrl) }
            .setNegativeButton(R.string.oneios_reporting_forget) { _, _ ->
                val ids = p.getString(REPORTS, "").orEmpty().split(",").mapNotNull(OneiosTrackerReport::reportId).filter { it != reportId }
                p.edit().putString(REPORTS, ids.joinToString(",")).apply()
            }
            .show()
        Thread({
            val res = runCatching { fetchTrackerReport(reportId) }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return@runOnUiThread
                res.onSuccess { st ->
                    val stateLabel = when (st.issueState) {
                        "open" -> a.getString(R.string.oneios_reporting_issue_open)
                        "completed" -> a.getString(R.string.oneios_reporting_issue_completed)
                        "closed" -> a.getString(R.string.oneios_reporting_issue_closed)
                        else -> st.issueState
                    }
                    val bundleText = a.getString(
                        if (st.hasBundle) R.string.oneios_reporting_sent_bundle else R.string.oneios_reporting_sent_no_bundle,
                    ).trim()
                    val msg = buildString {
                        append(a.getString(R.string.oneios_reporting_report_status, stateLabel, st.createdAt, bundleText))
                        st.issueNumber?.let { append(a.getString(R.string.oneios_reporting_sent_issue, it)) }
                        if (st.brokenExcerpt.isNotEmpty()) append("\n\n").append(st.brokenExcerpt)
                        append("\n\n").append(st.reportUrl)
                    }
                    dialog.setMessage(msg)
                    val ref = OneiosTrackerReport.referenceLine(st.reportId, trackerUrl, st.issueNumber)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                        OneiosErrors.copyContent(a, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
                    }
                    if (st.issueUrl.isNotEmpty()) {
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                            setText(R.string.oneios_reporting_view_github)
                            setOnClickListener { open(a, st.issueUrl) }
                        }
                    }
                }.onFailure {
                    lookupFailure(a, dialog, AlertDialog.BUTTON_POSITIVE, a.getString(R.string.oneios_error_report_lookup, reportId), it)
                }
            }
        }, "oneos-oneios-report-status").start()
    }

    private fun fetchTrackerReport(reportId: Int): OneiosTrackerReport.Status {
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

    private fun addIssue(a: EdgeToEdgeActivity) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(9))
            setHint(R.string.oneios_reporting_number)
        }
        val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_reporting_add_issue).setView(input)
            .setMessage(R.string.oneios_reporting_number_explain)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = OneiosReportDraft.issueNumber(input.text.toString())
            if (n == null) input.error = a.getString(R.string.oneios_reporting_number)
            else {
                dialog.dismiss()
                issue(a, n)
            }
        }
    }

    private fun issue(a: EdgeToEdgeActivity, n: Int) {
        val p = prefs(a)
        val found = AlertDialog.Builder(a).setTitle("#$n")
            .setMessage(R.string.oneios_reporting_loading)
            .setPositiveButton(R.string.oneios_reporting_view_github) { _, _ -> open(a, "$ISSUE_PAGE/$n") }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.oneios_reporting_forget) { _, _ ->
                val numbers = p.getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber).filter { it != n }
                p.edit().putString(WATCHED, numbers.joinToString(",")).apply()
            }
            .show()
        Thread({
            val result = runCatching { fetchIssue(n) }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed || !found.isShowing) return@runOnUiThread
                result.onSuccess { latest ->
                    val numbers = p.getString(WATCHED, "").orEmpty().split(",").mapNotNull(OneiosReportDraft::issueNumber)
                    p.edit().putString(WATCHED, OneiosReportDraft.rememberIssue(numbers, n).joinToString(",")).apply()
                    val status = when {
                        !latest.closed -> R.string.oneios_reporting_issue_open
                        latest.completed -> R.string.oneios_reporting_issue_completed
                        else -> R.string.oneios_reporting_issue_closed
                    }
                    found.setTitle("#$n • ${latest.title}")
                    found.setMessage(buildString {
                        append(a.getString(R.string.oneios_reporting_issue_state, a.getString(status), latest.updated, latest.comments))
                        if (latest.labels.isNotEmpty()) append("\n").append(a.getString(R.string.oneios_reporting_labels, latest.labels.joinToString(", ")))
                        latest.lastComment?.let { append("\n\n").append(a.getString(R.string.oneios_reporting_last_comment)).append("\n").append(it) }
                        append("\n\n").append(a.getString(R.string.oneios_reporting_github_details))
                    })
                }.onFailure {
                    lookupFailure(a, found, AlertDialog.BUTTON_NEGATIVE, a.getString(R.string.oneios_error_issue_lookup, n), it)
                }
            }
        }, "oneos-oneios-issue-status").start()
    }

    private fun lookupFailure(a: EdgeToEdgeActivity, dialog: AlertDialog, button: Int, step: String, error: Throwable) {
        // Android's JSON parser can quote the entire response, including report text.
        val reason = if (error is org.json.JSONException) "GitHub returned invalid issue data." else OneiosFailure.cause(error)
        val issue = OneiosFailure(step, reason, a.getString(R.string.oneios_error_lookup_hint))
        dialog.setTitle(step)
        dialog.setMessage(OneiosErrors.preview(issue).body)
        dialog.getButton(button).apply {
            setText(R.string.oneios_switch_copy_error)
            setOnClickListener { OneiosErrors.copy(a, issue) }
        }
    }

    private data class Issue(
        val title: String,
        val closed: Boolean,
        val completed: Boolean,
        val updated: String,
        val comments: Int,
        val labels: List<String>,
        val lastComment: String?,
    )

    private fun fetchIssue(n: Int): Issue {
        val data = JSONObject(publicIssueGet("issues/$n"))
        check(data.getInt("number") == n && !data.has("pull_request")) { "GitHub did not return issue #$n." }
        val state = data.getString("state").also { check(it == "open" || it == "closed") { "Unknown GitHub issue state." } }
        val comments = data.optInt("comments").coerceAtLeast(0)
        val labels = data.optJSONArray("labels") ?: JSONArray()
        // The documented issue-comments list is chronological. A page size of one avoids loading all comments.
        // If the count changes between the two requests, status still works without the excerpt.
        val recent = if (comments in 1..10_000) runCatching {
            val list = JSONArray(publicIssueGet("issues/$n/comments?per_page=1&page=$comments"))
            list.optJSONObject(0)?.optString("body")?.trim()?.take(500)?.takeIf(String::isNotEmpty)
        }.getOrNull() else null
        return Issue(data.getString("title").take(240), state == "closed", data.optString("state_reason") == "completed",
            data.getString("updated_at").take(10), comments,
            (0 until labels.length().coerceAtMost(8)).mapNotNull { labels.optJSONObject(it)?.optString("name")?.take(80) },
            recent)
    }

    /** Manual unauthenticated lookups from one known HTTPS origin; never send private data. */
    private fun publicIssueGet(endpoint: String): String {
        val connection = URL("https://api.github.com/repos/$REPO/$endpoint").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS")
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "GitHub answered HTTP $code." }
            return connection.inputStream.bufferedReader().use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val size = reader.read(buffer)
                    if (size < 0) break
                    check(body.length + size <= 256 * 1024) { "The GitHub response exceeded 256 KiB." }
                    body.append(buffer, 0, size)
                }
                body.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(a: EdgeToEdgeActivity, url: String) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: RuntimeException) {
            OneiosErrors.show(a, R.string.oneios_error_browser, OneiosFailure.cause(e), R.string.oneios_error_browser_hint)
        }
    }
}
