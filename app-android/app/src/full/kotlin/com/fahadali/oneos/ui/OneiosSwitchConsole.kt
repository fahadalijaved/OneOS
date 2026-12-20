package com.fahadali.oneos.ui

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.model.OneiosSwitchTrace
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosSteps
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosSwitchReader

/** Uses the boot screen's existing seconds tick. No root work on a tick or a UI thread. */
internal class OneiosSwitchConsole(private val a: OneiosSwitchActivity) {
    private var reader: OneiosSwitchReader? = null
    private var dialog: AlertDialog? = null
    private val checks = ArrayDeque<String>()
    private var seen = OneiosSwitchTrace.Snapshot()
    private var since = 0L
    private var report = ""
    private var reportedAttempt: String? = null

    fun bind(s: OneiosJob.State) {
        val attempt = s.switchAttempt
        if (attempt != null && reader?.attempt != attempt) {
            reader?.stop()
            reader = OneiosSwitchReader(attempt).also { it.start() }
            since = s.since
        } else if (attempt == null && s.job == OneiosFlow.Job.SWITCH) {
            s.message?.let { OneiosErrors.preview(OneiosFailure("", it, "")).reason }?.let {
                if (it != checks.lastOrNull()) checks.addLast(it)
                if (checks.size > 12) checks.removeFirst()
            }
            since = s.since
        }
        render()
    }

    fun stop() {
        reader?.stop()
        reader = null
    }

    fun close() {
        dialog?.dismiss()
    }

    /** Redraw from the most recent *event*, even after the launcher job itself has finished. */
    fun render(): Boolean {
        val r = reader
        val now = SystemClock.elapsedRealtime()
        val snapshot = r?.snapshot
        if (snapshot != null && snapshot != seen && (snapshot.lines.isNotEmpty() || snapshot.ended)) {
            seen = snapshot
            since = now
        }
        val paused = r?.paused == true
        val elapsed = if (since > 0) ((now - since) / 1000).toInt().coerceAtLeast(0) else 0
        val seconds = OneiosSteps.elapsedWords(elapsed)
        val reason = seen.failure
        val attemptId = r?.attempt?.id
        if (reason != null && attemptId != null && reportedAttempt != attemptId) {
            reportedAttempt = attemptId
            val tail = (checks.toList() + seen.lines).takeLast(24)
            OneiosUpgradeReports.reportFailure(
                ctx = a.applicationContext,
                kind = com.fahadali.oneos.core.model.OneiosUpgrade.Kind.SWITCH,
                operation = "Switch to iOS (boot)",
                phase = seen.lines.lastOrNull { it != reason },
                reason = reason,
                logTail = tail,
                status = OneiosJob.state.status,
            )
        }
        val label = when {
            reason != null -> a.getString(R.string.oneios_console_stopped)
            seen.ended && !seen.launched -> a.getString(R.string.oneios_console_ended)
            seen.lines.isNotEmpty() -> seen.lines.last()
            r != null -> a.getString(R.string.oneios_console_wait)
            else -> checks.lastOrNull() ?: a.getString(R.string.oneios_running_switch)
        }
        val status = if (seen.ended) label else a.getString(R.string.oneios_console_status, label, seconds)
        a.findViewById<TextView>(R.id.boot_status).apply {
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = status
        }
        a.findViewById<View>(R.id.boot_spinner).visibility = if (seen.ended) View.GONE else View.VISIBLE
        val advice = when {
            reason != null -> OneiosPlain.refused(reason).line
            paused -> a.getString(R.string.oneios_console_paused)
            !seen.ended && elapsed >= 60 -> a.getString(R.string.oneios_console_long)
            else -> ""
        }
        // Use the summary slot above the recovery instructions. Never displace the way back.
        a.findViewById<TextView>(R.id.boot_apps).apply {
            text = reason ?: advice
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        }
        if (dialog?.isShowing == true) {
            val history = (checks.toList() + seen.lines).asReversed().filter { it != reason && it != label }
            val details = listOfNotNull(r?.problem, reason, advice).filter(String::isNotBlank) + history
            report = OneiosErrors.diagnostic(OneiosFailure(a.getString(R.string.oneios_console_title), status, "", details.joinToString("\n")))
            dialog?.setMessage("$report\n\n${a.getString(R.string.oneios_console_help)}")
        }
        return !seen.ended && !paused
    }

    fun show() {
        if (dialog?.isShowing == true || a.isFinishing || a.isDestroyed) return
        val title = a.getString(R.string.oneios_console_title)
        val hasFailure = seen.failure != null || (seen.ended && !seen.launched)
        val alert = AlertDialog.Builder(a)
            .setTitle(title)
            .setMessage(" ")
            .setPositiveButton(if (hasFailure && OneiosReporting.trackerAvailable) R.string.oneios_reporting_report_error else R.string.oneios_console_share, null)
            .setNeutralButton(R.string.oneios_console_copy, null)
            .setNegativeButton(R.string.setup_close, null)
            .setOnDismissListener { dialog = null }
            .show()
        dialog = alert
        render()
        alert.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            OneiosErrors.copyContent(a, title, report, R.string.oneios_console_copied)
        }
        alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (hasFailure && OneiosReporting.trackerAvailable) {
                val fail = OneiosFailure(
                    step = a.getString(R.string.oneios_running_switch),
                    reason = seen.failure ?: a.getString(R.string.oneios_console_ended),
                    advice = "",
                    detail = (checks.toList() + seen.lines).takeLast(16).joinToString("\n"),
                )
                alert.dismiss()
                a.startActivity(OneiosReportsActivity.intentForFailure(a, fail))
            } else {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                runCatching { a.startActivity(Intent.createChooser(send, title)) }.onFailure {
                    OneiosErrors.show(a, R.string.oneios_error_share, OneiosFailure.cause(it), R.string.oneios_error_share_hint, allowReport = false)
                }
            }
        }
    }

    fun reconnectIfPaused() {
        if (reader?.paused == true) {
            stop()
            bind(OneiosJob.state)
        }
    }

    fun fullLog() {
        AlertDialog.Builder(a).setTitle(R.string.oneios_logs_switch).setMessage(R.string.oneios_console_raw)
            .setPositiveButton(R.string.oneios_console_full) { _, _ ->
                a.startActivity(OneiosLogActivity.intent(a, "switch", a.getString(R.string.oneios_logs_switch)))
            }.setNegativeButton(R.string.setup_close, null).show()
    }
}
