package com.fahadali.oneos.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosMessage
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.model.OneiosTool
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosSteps
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob

/** One error, shared by the checklist, details and dialogs. Copy never dismisses a fix or retries a job. */
internal object OneiosErrors {
    data class Action(val label: CharSequence, val run: () -> Unit)

    fun root(a: EdgeToEdgeActivity, s: OneiosJob.State, message: OneiosMessage): OneiosFailure {
        val job = if (s.failure != null) s.last else null
        return OneiosFailure.of(OneiosActions.runningTitle(a, job ?: OneiosFlow.Job.CHECK), message, s.failureAt)
    }

    fun tool(step: String, s: OneiosToolJob.State): OneiosFailure? {
        if (s.busy) return null
        val problem = s.plain ?: OneiosPlain.tool(s.view, s.problem) ?: s.refusals.firstOrNull()?.let { OneiosPlain.refused(it) } ?: return null
        // A root step (finish, kbinput, etc.) can fail after the tool has already reported success.
        val current = s.view.steps.firstOrNull { it.state == OneiosTool.StepState.FAILED || it.state == OneiosTool.StepState.REFUSED }
        return OneiosFailure.of(step, problem, s.failureAt ?: current?.let { it.text ?: it.id } ?: s.view.current)
    }

    fun preview(failure: OneiosFailure) = failure.sanitized(BuildConfig.ONEIOS_TRACKER_KEY)

    fun row(a: Activity, card: LinearLayout, failure: OneiosFailure, action: Action? = null, allowReport: Boolean = true) {
        val safe = preview(failure)
        val reason = listOf(safe.reason, safe.detail).filter(String::isNotBlank).distinct().joinToString("\n")
        val cardAction = action ?: if (allowReport && OneiosReporting.trackerAvailable && com.fahadali.oneos.session.OneiosGpu.unsupportedCached() == null) {
            Action(a.getString(R.string.oneios_reporting_report_error)) {
                a.startActivity(OneiosReportsActivity.intentForFailure(a, safe))
            }
        } else null
        OneiosStepRow.addParts(
            card, OneiosSteps.State.FAILED, safe.step, line = reason.take(240).let { if (it == reason) it else "$it…" },
            reason = safe.advice, onLog = cardAction?.run, actionLabel = cardAction?.label,
            onTap = { show(a, failure, action, allowReport = allowReport) }, onCopy = { copy(a, failure) },
        )
    }

    fun show(
        a: Activity, failure: OneiosFailure, action: Action? = null,
        extra: String? = null, alternative: Action? = null, onClose: (() -> Unit)? = null,
        allowReport: Boolean = true,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        val safe = preview(failure)
        val canReport = allowReport && OneiosReporting.trackerAvailable && com.fahadali.oneos.session.OneiosGpu.unsupportedCached() == null
        val bodyText = listOfNotNull(safe.body, extra).joinToString("\n\n")
        val builder = AlertDialog.Builder(a)
            .setTitle(safe.step)
            .setNegativeButton(R.string.setup_close) { _, _ -> onClose?.invoke() }
            .setOnCancelListener { onClose?.invoke() }
            .setNeutralButton(R.string.oneios_switch_copy_error, null)
        var inlineReportBtn: Button? = null
        if (canReport && action != null) {
            val pad = (24 * a.resources.displayMetrics.density).toInt()
            val top = (12 * a.resources.displayMetrics.density).toInt()
            val box = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, top, pad, 0)
            }
            box.addView(TextView(a).apply {
                text = bodyText
                textSize = 15f
                setTextIsSelectable(true)
            })
            val btn = Button(a, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.oneios_reporting_report_error)
                setTextColor(a.getColor(R.color.preboot_primary))
            }
            inlineReportBtn = btn
            box.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = top
            })
            builder.setView(ScrollView(a).apply { addView(box) })
            builder.setPositiveButton(action.label) { _, _ -> action.run() }
        } else {
            builder.setMessage(bodyText)
            if (action != null) {
                builder.setPositiveButton(action.label) { _, _ -> action.run() }
            } else if (canReport) {
                builder.setPositiveButton(R.string.oneios_reporting_report_error) { _, _ ->
                    a.startActivity(OneiosReportsActivity.intentForFailure(a, safe))
                }
            }
        }
        if (alternative != null) builder.setNegativeButton(alternative.label) { _, _ -> alternative.run() }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { copy(a, failure) }
        inlineReportBtn?.setOnClickListener {
            dialog.dismiss()
            a.startActivity(OneiosReportsActivity.intentForFailure(a, safe))
        }
    }

    fun show(a: Activity, step: Int, cause: String, advice: Int, action: Action? = null, allowReport: Boolean = true) {
        show(a, OneiosFailure(a.getString(step), cause.ifBlank { a.getString(R.string.oneios_error_no_reason) }, a.getString(advice)), action, allowReport = allowReport)
    }

    fun busy(a: Activity, step: Int) {
        val active = OneiosJob.activeBlocker()
        val cause = if (active != null) {
            "${a.getString(R.string.oneios_error_busy)} ($active)"
        } else {
            a.getString(R.string.oneios_error_busy)
        }
        show(a, step, cause, R.string.oneios_error_check, allowReport = false)
    }

    private fun clipboard(a: Activity, label: CharSequence, content: CharSequence) = runCatching {
        val clip = ClipData.newPlainText(label, content)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        checkNotNull(a.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
    }

    /** Explicit Copy log / Copy report. The selected content never becomes part of a Copy error. */
    fun copyContent(a: Activity, label: CharSequence, content: CharSequence, success: Int): Boolean {
        return clipboard(a, label, content).onSuccess {
            Toast.makeText(a, success, Toast.LENGTH_SHORT).show()
        }.onFailure {
            show(a, R.string.oneios_error_clipboard, OneiosFailure.cause(it), R.string.oneios_error_clipboard_hint)
        }.isSuccess
    }

    fun diagnostic(failure: OneiosFailure) = failure.diagnostic(
        BuildConfig.ONEIOS_TRACKER_KEY, BuildConfig.VERSION_NAME, OneiosJob.state.status?.runtime?.version,
    )

    fun copy(a: Activity, failure: OneiosFailure) {
        val diagnostic = diagnostic(failure)
        val result = clipboard(a, a.getString(R.string.oneios_switch_copy_error), diagnostic)
        if (result.isSuccess) {
            Toast.makeText(a, R.string.oneios_switch_error_copied, Toast.LENGTH_SHORT).show()
        } else if (!a.isFinishing && !a.isDestroyed) {
            val dialog = AlertDialog.Builder(a).setTitle(R.string.oneios_error_copy_failed)
                .setMessage(diagnostic).setPositiveButton(android.R.string.ok, null).show()
            dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        }
    }
}
