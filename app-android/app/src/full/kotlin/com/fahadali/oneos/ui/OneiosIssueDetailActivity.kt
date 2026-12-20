package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.util.Linkify
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SeslProgressBar
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosIssueThread
import com.fahadali.oneos.core.model.OneiosIssueThread.ProgressStatus
import com.fahadali.oneos.core.model.OneiosTrackerReport
import dev.oneuiproject.oneui.layout.ToolbarLayout
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated One UI **Issue and comments** thread screen:
 * - Shows a clear summary card (status badge, labels, filed/updated dates, linked Report #N and log
 *   bundle status, selectable description with clickable web links).
 * - Fetches up to the latest 30 comments from `GET /repos/akshaynexus/OneiOS/issues/$n/comments?per_page=30&page=$lastPage`
 *   (displaying a clear note + Open on GitHub action if there are >30 comments).
 * - Renders each comment in its own clean card row with author, highlighted **Maintainer** badge for
 *   `akshaynexus`, timestamp, and selectable body with clickable links.
 */
class OneiosIssueDetailActivity : EdgeToEdgeActivity() {
    private lateinit var toolbar: ToolbarLayout
    private val pool = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)

    private var reportId: Int? = null
    private var issueNumber: Int? = null
    private var trackerStatus: OneiosTrackerReport.Status? = null
    private var thread: OneiosIssueThread.IssueThread? = null
    private var loading = false
    private var error: OneiosFailure? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oneios_screen)
        reportId = intent.getIntExtra(EXTRA_REPORT_ID, -1).takeIf { it > 0 }
        issueNumber = intent.getIntExtra(EXTRA_ISSUE_NUMBER, -1).takeIf { it > 0 }
        if (issueNumber == null && reportId != null) {
            issueNumber = OneiosReporting.savedReportLinks(this)[reportId]
        }
        toolbar = findViewById(R.id.oneios_toolbar)
        OneiosScreens.setUp(this, toolbar, screenTitle())
        applyEdgeToEdgeInsets(toolbar)
        bindPrimary()
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    override fun onDestroy() {
        generation.incrementAndGet()
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun screenTitle(): String = when {
        issueNumber != null -> getString(R.string.oneios_reporting_badge_issue, issueNumber)
        reportId != null -> getString(R.string.oneios_reporting_report_item, reportId)
        else -> getString(R.string.oneios_reporting_issue_detail_title)
    }

    private fun load() {
        val gen = generation.incrementAndGet()
        val rId = reportId
        val initialIssue = issueNumber
        loading = true
        error = null
        render()

        pool.execute {
            var fetchedStatus: OneiosTrackerReport.Status? = null
            var trackerErr: Throwable? = null
            if (rId != null && OneiosReporting.trackerAvailable) {
                runCatching { OneiosReporting.fetchTrackerReport(rId) }
                    .onSuccess { fetchedStatus = it }
                    .onFailure { trackerErr = it }
            }
            val resolvedIssue = fetchedStatus?.issueNumber?.takeIf { it > 0 } ?: initialIssue
            if (rId != null && resolvedIssue != null) {
                OneiosReporting.rememberReportLink(applicationContext, rId, resolvedIssue)
            }
            var fetchedThread: OneiosIssueThread.IssueThread? = null
            var githubErr: Throwable? = null
            if (resolvedIssue != null) {
                runCatching { OneiosReporting.fetchIssueThread(resolvedIssue) }
                    .onSuccess {
                        fetchedThread = it
                        OneiosReporting.rememberWatchedIssue(applicationContext, resolvedIssue)
                    }
                    .onFailure { githubErr = it }
            }

            runOnUiThread {
                if (isDestroyed || generation.get() != gen) return@runOnUiThread
                loading = false
                if (fetchedStatus != null) trackerStatus = fetchedStatus
                if (resolvedIssue != null) issueNumber = resolvedIssue
                if (fetchedThread != null) thread = fetchedThread
                val activeErr = when {
                    fetchedThread != null -> null
                    resolvedIssue != null && githubErr != null -> {
                        val reason = if (githubErr is org.json.JSONException) "GitHub returned invalid issue data."
                        else OneiosFailure.cause(githubErr)
                        OneiosFailure(
                            getString(R.string.oneios_error_issue_lookup, resolvedIssue),
                            reason,
                            getString(R.string.oneios_error_lookup_hint),
                        )
                    }
                    fetchedStatus == null && rId != null && trackerErr != null -> {
                        OneiosFailure(
                            getString(R.string.oneios_error_report_lookup, rId),
                            OneiosFailure.cause(trackerErr),
                            getString(R.string.oneios_error_lookup_hint),
                        )
                    }
                    else -> null
                }
                error = activeErr
                toolbar.setTitle(screenTitle())
                bindPrimary()
                render()
            }
        }
    }

    private fun bindPrimary() {
        val btn = findViewById<Button>(R.id.oneios_primary)
        val n = issueNumber
        val rId = reportId
        when {
            n != null -> {
                btn.setText(R.string.oneios_reporting_view_github)
                btn.isEnabled = true
                btn.setOnClickListener { OneiosReporting.openUrl(this, OneiosIssueThread.issueUrl(n)) }
            }
            rId != null && OneiosReporting.trackerAvailable -> {
                btn.setText(R.string.oneios_reporting_open_tracker)
                btn.isEnabled = true
                btn.setOnClickListener { OneiosReporting.openUrl(this, "${OneiosReporting.trackerUrl}/reports/$rId") }
            }
            else -> {
                btn.setText(R.string.oneios_reporting_refresh)
                btn.isEnabled = !loading
                btn.setOnClickListener { load() }
            }
        }
    }

    private fun render() {
        if (isDestroyed) return
        val column = findViewById<LinearLayout>(R.id.oneios_column)
        val scroll = findViewById<NestedScrollView>(R.id.oneios_scroll)
        val scrollY = scroll.scrollY
        column.removeAllViews()

        toolbar.expandedSubtitle = buildSubtitle()

        if (loading) {
            val loadingCard = PrebootCards.section(column, gap = false)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(14))
            }
            box.addView(TextView(this).apply {
                text = getString(R.string.oneios_reporting_detail_loading)
                textSize = 14f
                setTextColor(getColor(R.color.preboot_secondary))
            })
            box.addView(SeslProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.preboot_primary))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(8) })
            loadingCard.addView(box)
        }

        error?.let { fail ->
            val errCard = PrebootCards.section(column, gap = column.childCount > 0)
            OneiosErrors.row(
                this,
                errCard,
                fail,
                OneiosErrors.Action(getString(R.string.oneios_error_retry)) { load() },
                allowReport = false,
            )
        }

        // 1. Summary card
        val summarySection = PrebootCards.section(column, getString(R.string.oneios_reporting_section_summary))
        renderSummaryCard(summarySection)

        // 2. Comments / Discussion thread
        val t = thread
        val commentCount = t?.commentCount ?: 0
        val commentsSection = PrebootCards.section(column, getString(R.string.oneios_reporting_section_comments, commentCount))
        when {
            issueNumber == null && !loading -> {
                PrebootCards.row(
                    commentsSection,
                    getString(R.string.oneios_reporting_no_comments_title),
                    getString(R.string.oneios_reporting_detail_no_issue_yet),
                )
            }
            t == null && loading -> {
                PrebootCards.row(commentsSection, getString(R.string.oneios_reporting_loading))
            }
            t == null -> {
                PrebootCards.row(commentsSection, getString(R.string.oneios_reporting_fetch_failed))
            }
            t.comments.isEmpty() -> {
                PrebootCards.row(
                    commentsSection,
                    getString(R.string.oneios_reporting_no_comments_title),
                    getString(R.string.oneios_reporting_no_comments_body),
                )
            }
            else -> {
                if (t.truncatedEarlier) {
                    PrebootCards.row(
                        commentsSection,
                        getString(R.string.oneios_reporting_earlier_comments_note, t.comments.size, t.commentCount),
                        chevron = true,
                    ) { OneiosReporting.openUrl(this, t.htmlUrl) }
                }
                for (comment in t.comments) {
                    addCommentRow(commentsSection, comment)
                }
            }
        }

        // 3. Actions section
        val actionsSection = PrebootCards.section(column, getString(R.string.oneios_reporting_section_actions))
        PrebootCards.row(actionsSection, getString(R.string.oneios_reporting_refresh), enabled = !loading) { load() }
        reportId?.let { id ->
            val ref = OneiosTrackerReport.referenceLine(id, OneiosReporting.trackerUrl, issueNumber)
            PrebootCards.row(actionsSection, getString(R.string.oneios_reporting_copy_id), ref) {
                OneiosErrors.copyContent(this, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
            }
            if (issueNumber != null && OneiosReporting.trackerAvailable) {
                PrebootCards.row(actionsSection, getString(R.string.oneios_reporting_open_tracker), chevron = true) {
                    OneiosReporting.openUrl(this, "${OneiosReporting.trackerUrl}/reports/$id")
                }
            }
        }
        val forgetRow = PrebootCards.row(actionsSection, getString(R.string.oneios_reporting_forget)) { confirmForget() }
        (forgetRow as? dev.oneuiproject.oneui.widget.CardItemView)?.getTitleView()?.setTextColor(getColor(R.color.oneios_check_fail))

        invalidateOptionsMenu()
        scroll.post { scroll.scrollTo(0, scrollY) }
    }

    private fun buildSubtitle(): String {
        val t = thread
        if (t != null) {
            val statusWord = statusLabel(t.progressStatus, t.hasMaintainerReply).first
            val countWord = when (t.commentCount) {
                0 -> getString(R.string.oneios_reporting_comments_none)
                1 -> getString(R.string.oneios_reporting_comments_one)
                else -> getString(R.string.oneios_reporting_comments_many, t.commentCount)
            }
            return "$statusWord · $countWord"
        }
        val st = trackerStatus
        if (st != null) {
            val state = OneiosIssueThread.IssueState.of(st.issueState)
            return statusLabel(OneiosIssueThread.progressStatus(state), false).first
        }
        return if (loading) getString(R.string.oneios_reporting_loading) else ""
    }

    private fun renderSummaryCard(card: LinearLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val t = thread
        val st = trackerStatus
        val progress = when {
            t != null -> t.progressStatus
            st != null -> OneiosIssueThread.progressStatus(OneiosIssueThread.IssueState.of(st.issueState))
            else -> ProgressStatus.UNKNOWN
        }
        val (badgeLabel, badgeColorRes) = statusLabel(progress, t?.hasMaintainerReply == true)
        val badgeColor = getColor(badgeColorRes)

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = badgeLabel
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(badgeColor)
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(withAlpha(badgeColor, 0.14f))
            }
        })
        val idLine = when {
            reportId != null && issueNumber != null ->
                getString(R.string.oneios_reporting_badge_report_and_issue, reportId, issueNumber)
            reportId != null -> getString(R.string.oneios_reporting_report_item, reportId)
            issueNumber != null -> getString(R.string.oneios_reporting_badge_issue, issueNumber)
            else -> ""
        }
        if (idLine.isNotEmpty()) {
            topRow.addView(TextView(this).apply {
                text = idLine
                textSize = 13f
                setTextColor(getColor(R.color.preboot_secondary))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
            })
        }
        box.addView(topRow)

        val titleText = t?.title
            ?: st?.brokenExcerpt?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
            ?: screenTitle()
        box.addView(TextView(this).apply {
            text = titleText
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.oneios_check_title))
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        if (t != null && t.labels.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = getString(R.string.oneios_reporting_labels, t.labels.joinToString(", "))
                textSize = 13f
                setTextColor(getColor(R.color.preboot_primary))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }

        val datesText = when {
            t != null -> {
                val filed = OneiosIssueThread.dateOnly(t.createdAt).ifEmpty { "—" }
                val updated = OneiosIssueThread.dateOnly(t.updatedAt).ifEmpty { filed }
                getString(R.string.oneios_reporting_detail_dates, filed, updated)
            }
            st != null && st.createdAt.isNotEmpty() -> getString(R.string.oneios_reporting_filed_on, st.createdAt)
            else -> null
        }
        datesText?.let {
            box.addView(TextView(this).apply {
                text = it
                textSize = 13f
                setTextColor(getColor(R.color.preboot_secondary))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }

        st?.let { status ->
            box.addView(TextView(this).apply {
                text = getString(
                    if (status.hasBundle) R.string.oneios_reporting_detail_bundle_yes
                    else R.string.oneios_reporting_detail_bundle_no,
                )
                textSize = 13f
                setTextColor(getColor(R.color.preboot_secondary))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }

        val bodyText = t?.bodyExcerpt?.takeIf { it.isNotBlank() }
            ?: st?.brokenExcerpt?.takeIf { it.isNotBlank() }
        if (bodyText != null) {
            box.addView(
                View(this).apply { setBackgroundColor(getColor(R.color.oneios_check_divider)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    topMargin = dp(12)
                    bottomMargin = dp(12)
                },
            )
            box.addView(TextView(this).apply {
                text = bodyText
                textSize = 14f
                setTextColor(getColor(R.color.oneios_check_title))
                setLineSpacing(0f, 1.15f)
                autoLinkMask = Linkify.WEB_URLS
                linksClickable = true
                setTextIsSelectable(true)
                Linkify.addLinks(this, Linkify.WEB_URLS)
            })
        }
        card.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun addCommentRow(card: LinearLayout, comment: OneiosIssueThread.IssueComment) {
        if (card.childCount > 0) {
            card.addView(
                View(this).apply { setBackgroundColor(getColor(R.color.oneios_check_divider)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(20)
                    marginEnd = dp(20)
                },
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = comment.author
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(if (comment.isMaintainer) R.color.preboot_primary else R.color.oneios_check_title))
        })
        if (comment.isMaintainer) {
            val maintColor = getColor(R.color.oneios_check_pass)
            header.addView(TextView(this).apply {
                text = getString(R.string.oneios_reporting_maintainer_tag)
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(maintColor)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(withAlpha(maintColor, 0.16f))
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
        }
        val stamp = OneiosIssueThread.shortDateTime(comment.createdAt)
        if (stamp.isNotEmpty()) {
            header.addView(TextView(this).apply {
                text = stamp
                textSize = 12f
                gravity = Gravity.END
                setTextColor(getColor(R.color.preboot_secondary))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        }
        box.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        box.addView(TextView(this).apply {
            text = comment.body
            textSize = 14f
            setTextColor(getColor(R.color.oneios_check_title))
            setLineSpacing(0f, 1.18f)
            autoLinkMask = Linkify.WEB_URLS
            linksClickable = true
            setTextIsSelectable(true)
            Linkify.addLinks(this, Linkify.WEB_URLS)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        card.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun statusLabel(status: ProgressStatus, maintainerReplied: Boolean): Pair<String, Int> = when (status) {
        ProgressStatus.FIXED -> getString(R.string.oneios_reporting_issue_completed) to R.color.oneios_check_pass
        ProgressStatus.IN_PROGRESS -> getString(
            if (maintainerReplied) R.string.oneios_reporting_status_maintainer_replied
            else R.string.oneios_reporting_status_in_progress,
        ) to R.color.preboot_primary
        ProgressStatus.OPEN -> getString(R.string.oneios_reporting_issue_open) to R.color.oneios_check_skipped
        ProgressStatus.CLOSED -> getString(R.string.oneios_reporting_issue_closed) to R.color.preboot_secondary
        ProgressStatus.UNKNOWN -> getString(R.string.oneios_reporting_status_checking) to R.color.preboot_secondary
    }

    private fun confirmForget() {
        AlertDialog.Builder(this)
            .setTitle(R.string.oneios_reporting_forget_confirm_title)
            .setMessage(R.string.oneios_reporting_forget_confirm_body)
            .setPositiveButton(R.string.oneios_reporting_forget) { _, _ ->
                OneiosReporting.forgetTracked(this, reportId, issueNumber)
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, M_REFRESH, Menu.NONE, R.string.oneios_reporting_refresh).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isEnabled = !loading
        }
        if (issueNumber != null) {
            menu.add(Menu.NONE, M_GITHUB, Menu.NONE, R.string.oneios_reporting_view_github).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
        }
        if (reportId != null) {
            menu.add(Menu.NONE, M_COPY_ID, Menu.NONE, R.string.oneios_reporting_copy_id).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
        }
        menu.add(Menu.NONE, M_FORGET, Menu.NONE, R.string.oneios_reporting_forget).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_REFRESH -> load()
            M_GITHUB -> issueNumber?.let { OneiosReporting.openUrl(this, OneiosIssueThread.issueUrl(it)) }
            M_COPY_ID -> reportId?.let { id ->
                val ref = OneiosTrackerReport.referenceLine(id, OneiosReporting.trackerUrl, issueNumber)
                OneiosErrors.copyContent(this, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
            }
            M_FORGET -> confirmForget()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun withAlpha(color: Int, factor: Float): Int {
        val alpha = (255 * factor).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    companion object {
        private const val EXTRA_REPORT_ID = "report_id"
        private const val EXTRA_ISSUE_NUMBER = "issue_number"
        private const val M_REFRESH = 1
        private const val M_GITHUB = 2
        private const val M_COPY_ID = 3
        private const val M_FORGET = 4

        fun intent(ctx: Context, reportId: Int?, issueNumber: Int?): Intent =
            Intent(ctx, OneiosIssueDetailActivity::class.java).apply {
                if (reportId != null && reportId > 0) putExtra(EXTRA_REPORT_ID, reportId)
                if (issueNumber != null && issueNumber > 0) putExtra(EXTRA_ISSUE_NUMBER, issueNumber)
            }
    }
}
