package com.fahadali.oneos.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosConf.Kind
import com.fahadali.oneos.core.model.OneiosConfLint.Issue
import com.fahadali.oneos.core.model.OneiosConfLint.Reason
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.session.OneiosConfJob

/** Both screens use the same wording. Neither the draft nor a tool message quoting it is a diagnostic. */
internal class OneiosConfUi(private val a: Activity) {
    fun location(issue: Issue): String {
        val line = issue.line ?: return "xnuhost.conf"
        val name = issue.rule?.name ?: return a.getString(R.string.oneios_conf_line_number, line)
        return a.getString(R.string.oneios_conf_location, line, name)
    }

    fun summary(issue: Issue): String {
        val text = reason(issue)
        return if (issue.rule?.kind == Kind.BOOL && issue.choices.isNotEmpty()) {
            a.getString(R.string.oneios_conf_boolean_hint, text)
        } else text
    }

    fun reason(issue: Issue): String = when (issue.reason) {
        Reason.MISSING -> a.getString(R.string.oneios_conf_missing)
        Reason.INVALID -> a.getString(R.string.oneios_conf_invalid)
        Reason.FORMAT -> a.getString(R.string.oneios_conf_format)
        Reason.UNKNOWN -> a.getString(R.string.oneios_conf_unknown)
        Reason.BOOT_KEY -> a.getString(R.string.oneios_conf_boot_key)
        Reason.BOOT_WORD -> a.getString(R.string.oneios_conf_boot_invalid)
        Reason.DUPLICATE -> a.getString(R.string.oneios_conf_duplicate)
        Reason.DUPLICATE_WORD -> a.getString(R.string.oneios_conf_duplicate_word)
        Reason.SHADOWED -> a.getString(R.string.oneios_conf_shadowed)
        Reason.CONF_WORD -> a.getString(R.string.oneios_conf_conf_word)
        Reason.WARNING -> issue.rule?.warning ?: a.getString(R.string.oneios_conf_warning_generic)
    }

    fun failure(issue: Issue): OneiosFailure {
        val title = a.getString(R.string.oneios_conf_file_issue, location(issue))
        val rule = issue.rule
        val hint = when {
            issue.reason == Reason.BOOT_KEY -> a.getString(R.string.oneios_conf_boot_hint)
            issue.reason == Reason.UNKNOWN -> a.getString(R.string.oneios_conf_check_name)
            rule == null || issue.reason == Reason.FORMAT -> a.getString(R.string.oneios_conf_format_hint)
            rule.kind == Kind.BOOL -> a.getString(R.string.oneios_conf_boolean, rule.name)
            rule.kind == Kind.CHOICE && !rule.values.isNullOrEmpty() -> a.getString(R.string.oneios_conf_choice, rule.values.orEmpty().joinToString())
            rule.kind == Kind.INT && rule.min != null && rule.max != null -> a.getString(R.string.oneios_conf_number, rule.min, rule.max)
            rule.kind == Kind.INT -> a.getString(R.string.oneios_conf_integer)
            rule.kind == Kind.SIZE && rule.min != null && rule.max != null -> a.getString(R.string.oneios_conf_size, rule.min, rule.max)
            rule.items.isNotEmpty() -> a.getString(R.string.oneios_conf_items, rule.items.joinToString()) +
                if (rule.unique) " " + a.getString(R.string.oneios_conf_unique) else ""
            (rule.maxLen ?: 0) > 0 -> a.getString(R.string.oneios_conf_text_limit, rule.maxLen)
            else -> a.getString(R.string.oneios_conf_format_hint)
        }
        val also = rule?.also?.takeIf { it.isNotEmpty() }?.let { a.getString(R.string.oneios_conf_also, it.joinToString()) }
        return OneiosFailure(title, reason(issue), listOfNotNull(hint, also).joinToString("\n"))
    }

    fun operation(c: OneiosConfJob.State): OneiosFailure? {
        val problem = c.problem ?: return null
        val step = a.getString(when (c.lastOp) {
            "check" -> R.string.oneios_conf_check_failed
            "load" -> R.string.oneios_conf_load_failed
            "restore" -> R.string.oneios_conf_restore_failed
            else -> R.string.oneios_conf_save_failed
        })
        // set/unset refusals may echo an entire NAME=VALUE pair. Never pass that payload to Copy error.
        val detail = problem.takeUnless { '=' in it || "identity-" in it.lowercase() }
        val advice = when {
            "64 KiB" in problem || "65536 bytes" in problem -> R.string.oneios_conf_limit_hint
            c.lastOp == "check" -> R.string.oneios_conf_check_hint
            c.lastOp == "restore" && "backup" in problem -> R.string.oneios_conf_restore_hint
            c.lastOp == "load" -> R.string.oneios_conf_root_hint
            detail == null -> R.string.oneios_conf_rejected_hint
            else -> R.string.oneios_conf_write_hint
        }
        return OneiosFailure(step, detail ?: a.getString(R.string.oneios_conf_rejected), a.getString(advice), "conf " + c.lastOp.orEmpty())
    }

    fun review(issues: List<Issue>, warnings: Boolean, select: (Issue) -> Unit) {
        if (issues.size == 1) return select(issues.single())
        val title = if (warnings) R.string.oneios_conf_warning_count else R.string.oneios_conf_error_count
        val labels = issues.map { "${location(it)}\n${reason(it)}" }.toTypedArray()
        AlertDialog.Builder(a).setTitle(a.getString(title, issues.size))
            .setItems(labels) { _, index -> select(issues[index]) }
            .setNegativeButton(R.string.setup_close, null).show()
    }

    fun warnings(issues: List<Issue>, action: Int, go: (Issue) -> Unit) {
        review(issues, warnings = true) { issue ->
            val dialog = AlertDialog.Builder(a).setTitle(location(issue))
                .setMessage(reason(issue) + "\n\n" + a.getString(R.string.oneios_conf_warning_info))
                .setNegativeButton(R.string.setup_close, null)
            if (issue.line != null) dialog.setPositiveButton(action) { _, _ -> go(issue) }
            dialog.show()
        }
    }
}
