package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.AppUpdate
import com.fahadali.oneos.core.model.OneiosAppReleases
import com.fahadali.oneos.core.model.OneiosChangelog
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosReleases
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.session.AppUpdater
import com.fahadali.oneos.session.UpdateCheck

/**
 * In-app App Updater + Changelog viewer dialogs backed by `akshaynexus/OneiOS` GitHub Releases:
 * - [showUpdate]: Update Available + formatted Changelog sheet with live Download & Install progress, Later (snooze),
 *   and View on GitHub.
 * - [showWhatsNew]: Formatted What's New / Changelog viewer for the installed build or latest release.
 * - [checkForUpdatesWithFeedback]: Manual check entry point for Settings and About.
 */
internal object AppUpdateDialog {
    /** Opens the Update Available + Changelog dialog for [AppUpdater.state.update], observing live transfer progress. */
    fun showUpdate(a: FragmentActivity): AlertDialog? {
        if (a.isFinishing || a.isDestroyed) return null
        val initial = AppUpdater.state
        val next = initial.update ?: return null

        val dp = a.resources.displayMetrics.density
        val pad = (22 * dp).toInt()
        val gap = (10 * dp).toInt()

        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (6 * dp).toInt())
        }

        val versionMeta = TextView(a).apply {
            text = a.getString(R.string.app_update_meta_version, BuildConfig.VERSION_NAME, next.versionName)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(a.getColor(R.color.oneos_primary_text))
        }
        root.addView(versionMeta)

        val detailParts = buildList {
            next.tag?.let { add(it) }
            OneiosChangelog.formatDate(next.publishedAt)?.let { add(it) }
            add(Units.bytes(next.bytes))
        }
        val detailsLine = TextView(a).apply {
            text = a.getString(
                R.string.app_update_meta_details,
                detailParts.dropLast(1).joinToString(" · ").ifEmpty { next.versionName },
                detailParts.last(),
            )
            textSize = 12.5f
            setTextColor(a.getColor(R.color.oneos_text_secondary))
        }
        root.addView(detailsLine, lp(top = (2 * dp).toInt()))

        val errorView = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(errorView, lp(top = gap))

        val progressBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val progressLabel = TextView(a).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }
        val progressBar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        progressBox.addView(progressLabel)
        progressBox.addView(progressBar, lp(top = (4 * dp).toInt()))
        root.addView(progressBox, lp(top = gap))

        val heading = TextView(a).apply {
            setText(R.string.app_update_changelog_heading)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(a.getColor(R.color.oneos_text_secondary))
        }
        root.addView(heading, lp(top = (14 * dp).toInt()))

        val changelogView = TextView(a).apply {
            text = formatChangelogOrFallback(a, next.changelog, next.notes)
            textSize = 14f
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
        }
        root.addView(changelogView, lp(top = (6 * dp).toInt()))

        val footerNote = TextView(a).apply {
            setText(R.string.app_update_install_note)
            textSize = 12f
            setTextColor(a.getColor(R.color.oneos_text_secondary))
        }
        root.addView(footerNote, lp(top = (14 * dp).toInt()))

        val scroll = ScrollView(a).apply { addView(root) }
        val title = next.releaseName?.takeIf { it.isNotBlank() && it != next.tag }
            ?: a.getString(R.string.app_update_dialog_title, next.versionName)

        val dialog = AlertDialog.Builder(a)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(R.string.app_update_download_install, null)
            .setNegativeButton(R.string.app_update_later, null)
            .setNeutralButton(R.string.app_update_view_github, null)
            .create()

        var unsub: (() -> Unit)? = null

        fun bindState(st: AppUpdater.State) {
            val pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            when (st.phase) {
                AppUpdater.Phase.DOWNLOADING -> {
                    errorView.visibility = View.GONE
                    progressBox.visibility = View.VISIBLE
                    progressBar.isIndeterminate = false
                    progressBar.progress = st.percent.coerceIn(0, 100)
                    progressLabel.text = a.getString(R.string.home_update_downloading, st.percent)
                    pos?.isEnabled = false
                    pos?.setText(R.string.app_update_download_install)
                    neg?.setText(R.string.app_update_cancel_download)
                }
                AppUpdater.Phase.INSTALLING -> {
                    errorView.visibility = View.GONE
                    progressBox.visibility = View.VISIBLE
                    progressBar.isIndeterminate = true
                    progressLabel.text = st.message ?: a.getString(R.string.home_app_update_installing)
                    pos?.isEnabled = false
                    neg?.isEnabled = false
                }
                AppUpdater.Phase.CONFIRM -> {
                    errorView.visibility = View.GONE
                    progressBox.visibility = View.VISIBLE
                    progressBar.isIndeterminate = false
                    progressBar.progress = 100
                    progressLabel.text = st.message ?: a.getString(R.string.systems_update_banner_confirm)
                    pos?.isEnabled = true
                    pos?.setText(R.string.systems_update_action_confirm)
                    neg?.isEnabled = true
                    neg?.setText(R.string.app_update_later)
                }
                AppUpdater.Phase.FAILED -> {
                    progressBox.visibility = View.GONE
                    errorView.visibility = View.VISIBLE
                    errorView.removeAllViews()
                    val advice = when (st.failedStep) {
                        R.string.oneios_error_update_verify -> R.string.oneios_error_version_hint
                        R.string.oneios_error_update_install -> R.string.oneios_error_installer_hint
                        else -> R.string.oneios_error_update_hint
                    }
                    OneiosErrors.row(a, errorView, OneiosFailure(a.getString(st.failedStep),
                        st.message ?: a.getString(R.string.systems_update_banner_failed), a.getString(advice)))
                    pos?.isEnabled = true
                    pos?.setText(R.string.systems_update_action_retry)
                    neg?.isEnabled = true
                    neg?.setText(R.string.app_update_later)
                }
                else -> {
                    errorView.visibility = View.GONE
                    progressBox.visibility = View.GONE
                    pos?.isEnabled = true
                    pos?.setText(R.string.app_update_download_install)
                    neg?.isEnabled = true
                    neg?.setText(R.string.app_update_later)
                }
            }
        }

        dialog.setOnShowListener {
            bindState(AppUpdater.state)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val st = AppUpdater.state
                if (st.phase == AppUpdater.Phase.CONFIRM) {
                    AppUpdater.confirm(a)
                } else if (!st.busy) {
                    AppUpdater.install(a)
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                if (AppUpdater.state.phase == AppUpdater.Phase.DOWNLOADING) {
                    AppUpdater.cancel()
                } else {
                    AppUpdater.snooze(a, next)
                    dialog.dismiss()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                openBrowser(a, next.releaseUrl ?: OneiosReleases.PAGE_URL)
            }
            unsub = AppUpdater.observe { st ->
                if (!a.isFinishing && !a.isDestroyed && dialog.isShowing) bindState(st)
            }
        }
        dialog.setOnDismissListener {
            unsub?.invoke()
            unsub = null
        }
        dialog.show()
        return dialog
    }

    /**
     * Shows the formatted What's New / Changelog viewer for the installed version or latest `akshaynexus/OneiOS`
     * release. If no notes are cached yet, kicks off a background release fetch and updates the dialog live.
     */
    fun showWhatsNew(
        a: FragmentActivity,
        notes: OneiosAppReleases.ReleaseNotes? = null,
        isPostUpgrade: Boolean = false,
    ): AlertDialog? {
        if (a.isFinishing || a.isDestroyed) return null
        AppUpdater.markWhatsNewSeen(a)

        val dp = a.resources.displayMetrics.density
        val pad = (22 * dp).toInt()
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (6 * dp).toInt())
        }

        val metaView = TextView(a).apply {
            textSize = 13f
            setTextColor(a.getColor(R.color.oneos_text_secondary))
        }
        root.addView(metaView)

        val bodyView = TextView(a).apply {
            textSize = 14f
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
        }
        root.addView(bodyView, lp(top = (10 * dp).toInt()))
        val failed = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        root.addView(failed)

        var currentUrl = notes?.htmlUrl ?: OneiosReleases.PAGE_URL

        fun bindNotes(n: OneiosAppReleases.ReleaseNotes?, loading: Boolean) {
            failed.removeAllViews()
            if (n != null) {
                currentUrl = n.htmlUrl
                val metaParts = buildList {
                    add(n.title)
                    if (n.title != n.tag) add(n.tag)
                    OneiosChangelog.formatDate(n.publishedAt)?.let { add(it) }
                    n.appVersionName?.let { add("OneOS $it") }
                }
                metaView.text = metaParts.joinToString(" · ")
                metaView.visibility = View.VISIBLE
                bodyView.text = formatChangelogOrFallback(a, n.body, null)
            } else {
                metaView.text = "OneOS ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                metaView.visibility = View.VISIBLE
                bodyView.setText(if (loading) R.string.app_update_whats_new_loading else R.string.app_update_whats_new_unavailable)
                if (!loading) UpdateCheck.lastError?.let {
                    OneiosErrors.row(a, failed, OneiosFailure(a.getString(R.string.app_update_whats_new_title), it, a.getString(R.string.oneios_error_update_hint)))
                }
            }
        }

        val initialNotes = notes ?: UpdateCheck.whatsNewNotes(a)
        bindNotes(initialNotes, loading = initialNotes == null)

        val title = if (isPostUpgrade) {
            a.getString(R.string.app_update_whats_new_version_title, BuildConfig.VERSION_NAME)
        } else {
            a.getString(R.string.app_update_whats_new_title)
        }

        val builder = AlertDialog.Builder(a)
            .setTitle(title)
            .setView(ScrollView(a).apply { addView(root) })
            .setPositiveButton(if (isPostUpgrade) R.string.app_update_whats_new_got_it else R.string.app_update_whats_new_close, null)
            .setNeutralButton(R.string.app_update_view_github) { _, _ -> openBrowser(a, currentUrl) }
        if (!isPostUpgrade) {
            builder.setNegativeButton(R.string.settings_check_updates_title) { _, _ -> checkForUpdatesWithFeedback(a) }
        }
        val dialog = builder.create()
        var unsub: (() -> Unit)? = null
        if (initialNotes == null) {
            dialog.setOnShowListener {
                unsub = UpdateCheck.observe {
                    if (!a.isFinishing && !a.isDestroyed && dialog.isShowing) {
                        bindNotes(UpdateCheck.whatsNewNotes(a), loading = false)
                    }
                }
                UpdateCheck.run(a, force = true)
            }
            dialog.setOnDismissListener {
                unsub?.invoke()
                unsub = null
            }
        }
        dialog.show()
        return dialog
    }

    /** Manual "Check for app updates" action: shows Update + Changelog dialog if newer, else clear feedback toast. */
    fun checkForUpdatesWithFeedback(a: FragmentActivity) {
        if (a.isFinishing || a.isDestroyed) return
        val cur = AppUpdater.state
        if (cur.update?.newerThan(BuildConfig.VERSION_CODE) == true && cur.phase != AppUpdater.Phase.CHECKING) {
            showUpdate(a)
            return
        }
        Toast.makeText(a, R.string.settings_check_updates_checking, Toast.LENGTH_SHORT).show()
        // observe() publishes immediately. Start first so the previous failure is not shown as this result.
        AppUpdater.check(a, force = true)
        var unsub: (() -> Unit)? = null
        var handled = false
        unsub = AppUpdater.observe { st ->
            if (handled || st != AppUpdater.state || st.phase == AppUpdater.Phase.CHECKING || st.phase == AppUpdater.Phase.IDLE) return@observe
            handled = true
            unsub?.invoke()
            unsub = null
            if (a.isFinishing || a.isDestroyed) return@observe
            when (st.phase) {
                AppUpdater.Phase.AVAILABLE -> showUpdate(a)
                AppUpdater.Phase.CURRENT -> Toast.makeText(
                    a, a.getString(R.string.settings_check_updates_current, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG,
                ).show()
                AppUpdater.Phase.FAILED -> OneiosErrors.show(a, R.string.settings_check_updates_title,
                    st.message ?: a.getString(R.string.job_update_no_answer), R.string.oneios_error_update_hint,
                    OneiosErrors.Action(a.getString(R.string.oneios_error_retry)) { checkForUpdatesWithFeedback(a) })
                else -> Unit
            }
        }
        if (handled) unsub?.invoke()
    }

    /** Formats GitHub release markdown into a clean styled [SpannableStringBuilder] with headings and indented bullets. */
    internal fun renderMarkdown(ctx: Context, markdown: String?): CharSequence {
        val blocks = OneiosChangelog.parse(markdown)
        if (blocks.isEmpty()) return ""
        val dp = ctx.resources.displayMetrics.density
        val sb = SpannableStringBuilder()
        for ((index, block) in blocks.withIndex()) {
            if (index > 0) {
                sb.append(if (block.kind == OneiosChangelog.BlockKind.HEADING || blocks[index - 1].kind == OneiosChangelog.BlockKind.PARAGRAPH) "\n\n" else "\n")
            }
            val start = sb.length
            when (block.kind) {
                OneiosChangelog.BlockKind.HEADING -> {
                    sb.append(block.text)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (block.level <= 2) {
                        sb.setSpan(RelativeSizeSpan(1.06f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    sb.setSpan(ForegroundColorSpan(ctx.getColor(R.color.oneos_primary_text)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                OneiosChangelog.BlockKind.BULLET -> {
                    sb.append("• ").append(block.text)
                    val firstIndent = ((4 + block.level * 12) * dp).toInt()
                    val restIndent = ((16 + block.level * 12) * dp).toInt()
                    sb.setSpan(LeadingMarginSpan.Standard(firstIndent, restIndent), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                OneiosChangelog.BlockKind.PARAGRAPH -> sb.append(block.text)
            }
        }
        return sb
    }

    private fun formatChangelogOrFallback(ctx: Context, markdown: String?, fallbackNote: String?): CharSequence {
        val rendered = renderMarkdown(ctx, markdown)
        if (rendered.isNotEmpty()) return rendered
        return fallbackNote?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.app_update_changelog_empty)
    }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
        }

    private fun openBrowser(ctx: FragmentActivity, url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: RuntimeException) {
            OneiosErrors.show(ctx, R.string.oneios_error_browser, OneiosFailure.cause(e), R.string.oneios_error_browser_hint)
        }
    }
}
