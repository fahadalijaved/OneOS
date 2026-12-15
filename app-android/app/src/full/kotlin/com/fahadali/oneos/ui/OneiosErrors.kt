package com.fahadali.oneos.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.LinearLayout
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

    fun row(a: Activity, card: LinearLayout, failure: OneiosFailure, action: Action? = null) {
        val safe = preview(failure)
        val reason = listOf(safe.reason, safe.detail).filter(String::isNotBlank).distinct().joinToString("\n")
        OneiosStepRow.addParts(
            card, OneiosSteps.State.FAILED, safe.step, line = reason.take(240).let { if (it == reason) it else "$it…" },
            reason = safe.advice, onLog = action?.run, actionLabel = action?.label,
            onTap = { show(a, failure, action) }, onCopy = { copy(a, failure) },
        )
    }

    fun show(
        a: Activity, failure: OneiosFailure, action: Action? = null,
        extra: String? = null, alternative: Action? = null, onClose: (() -> Unit)? = null,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        val safe = preview(failure)
        val builder = AlertDialog.Builder(a)
            .setTitle(safe.step)
            .setMessage(listOfNotNull(safe.body, extra).joinToString("\n\n"))
            .setNegativeButton(R.string.setup_close) { _, _ -> onClose?.invoke() }
            .setOnCancelListener { onClose?.invoke() }
            .setNeutralButton(R.string.oneios_switch_copy_error, null)
        if (action != null) builder.setPositiveButton(action.label) { _, _ -> action.run() }
        if (alternative != null) builder.setNegativeButton(alternative.label) { _, _ -> alternative.run() }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { copy(a, failure) }
    }

    fun show(a: Activity, step: Int, cause: String, advice: Int, action: Action? = null) {
        show(a, OneiosFailure(a.getString(step), cause.ifBlank { a.getString(R.string.oneios_error_no_reason) }, a.getString(advice)), action)
    }

    fun busy(a: Activity, step: Int) = show(a, step, a.getString(R.string.oneios_error_busy), R.string.oneios_error_check)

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
