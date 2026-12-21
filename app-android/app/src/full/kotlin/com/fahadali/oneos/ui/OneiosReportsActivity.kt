package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SeslProgressBar
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosIssueThread
import com.fahadali.oneos.core.model.OneiosIssueThread.ProgressStatus
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosTrackerReport
import dev.oneuiproject.oneui.layout.ToolbarLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated One UI **Reports and issue progress** screen:
 * - Displays all locally submitted tracker reports (manual and automatic) and watched GitHub issues
 *   merged and deduplicated into unified cards with live status badges (**Fixed**, **Being worked on** /
 *   **Maintainer replied**, **Open**, **Closed**), comment counts, dates, and latest-comment previews.
 * - Tapping any item opens [OneiosIssueDetailActivity] with the full comment thread.
 * - Bottom primary button launches guided report creation ([OneiosReporting.edit]).
 * - Tools and telemetry section keeps session log sharing, last failed operation, charts, telemetry,
 *   and log sharing settings cleanly accessible.
 */
class OneiosReportsActivity : EdgeToEdgeActivity() {
    private lateinit var toolbar: ToolbarLayout
    private val pool = Executors.newFixedThreadPool(4)
    private val generation = AtomicInteger(0)

    private val reportStatuses = ConcurrentHashMap<Int, OneiosTrackerReport.Status>()
    private val issueSummaries = ConcurrentHashMap<Int, OneiosIssueThread.IssueSummary>()
    private val latestComments = ConcurrentHashMap<Int, OneiosIssueThread.IssueComment>()
    private val maintainerRepliedIssues = ConcurrentHashMap.newKeySet<Int>()
    private val loadingReports = ConcurrentHashMap.newKeySet<Int>()
    private val loadingIssues = ConcurrentHashMap.newKeySet<Int>()
    private val reportErrors = ConcurrentHashMap<Int, String>()
    private val issueErrors = ConcurrentHashMap<Int, String>()

    private var unsubscribeHistory: (() -> Unit)? = null
    private var handledPrefill = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oneios_screen)
        toolbar = findViewById(R.id.oneios_toolbar)
        OneiosScreens.setUp(this, toolbar, getString(R.string.oneios_reporting_title))
        applyEdgeToEdgeInsets(toolbar)
        toolbar.expandedSubtitle = getString(R.string.oneios_reporting_summary)
        findViewById<Button>(R.id.oneios_primary).apply {
            setText(R.string.oneios_reporting_write)
            setOnClickListener { OneiosReporting.edit(this@OneiosReportsActivity) { refreshAll() } }
        }
        handledPrefill = savedInstanceState?.getBoolean(STATE_PREFILL_HANDLED, false) == true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PREFILL_HANDLED, handledPrefill)
    }

    override fun onStart() {
        super.onStart()
        OneiosUpgradeReports.retryIfEnabled(this)
        unsubscribeHistory = OneiosReporting.observeHistory {
            if (!isDestroyed) refreshAll()
        }
        refreshAll()
        maybeOpenPrefill()
    }

    override fun onStop() {
        unsubscribeHistory?.invoke()
        unsubscribeHistory = null
        super.onStop()
    }

    override fun onDestroy() {
        generation.incrementAndGet()
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun maybeOpenPrefill() {
        if (handledPrefill) return
        val broken = intent?.getStringExtra(EXTRA_PREFILL_BROKEN)?.takeIf { it.isNotBlank() } ?: return
        handledPrefill = true
        val works = intent.getStringExtra(EXTRA_PREFILL_WORKS).orEmpty()
        val changed = intent.getStringExtra(EXTRA_PREFILL_CHANGED).orEmpty()
        window.decorView.post {
            if (!isFinishing && !isDestroyed) {
                OneiosReporting.edit(this, OneiosReportDraft.Prefill(broken, works, changed)) { refreshAll() }
            }
        }
    }

    private fun refreshAll() {
        val gen = generation.incrementAndGet()
        val reports = OneiosReporting.savedReportIds(this)
        val watched = OneiosReporting.watchedIssueNumbers(this)
        val links = OneiosReporting.savedReportLinks(this)

        loadingReports.clear()
        loadingIssues.clear()
        reportErrors.clear()
        issueErrors.clear()

        val initialIssues = LinkedHashSet<Int>()
        for (r in reports) {
            if (OneiosReporting.trackerAvailable) loadingReports += r
            links[r]?.let { initialIssues += it }
        }
        initialIssues += watched
        loadingIssues += initialIssues

        render()

        for (issueNumber in initialIssues) {
            fetchIssueAsync(gen, issueNumber)
        }
        if (OneiosReporting.trackerAvailable) {
            for (reportId in reports) {
                pool.execute {
                    val res = runCatching { OneiosReporting.fetchTrackerReport(reportId) }
                    val discoveredIssue = res.getOrNull()?.issueNumber?.takeIf { it > 0 }
                    if (discoveredIssue != null) {
                        OneiosReporting.rememberReportLink(applicationContext, reportId, discoveredIssue)
                    }
                    runOnUiThread {
                        if (isDestroyed || generation.get() != gen) return@runOnUiThread
                        loadingReports -= reportId
                        res.onSuccess { status ->
                            reportStatuses[reportId] = status
                            reportErrors.remove(reportId)
                            val linked = status.issueNumber?.takeIf { it > 0 }
                            if (linked != null && linked !in initialIssues && !issueSummaries.containsKey(linked) && loadingIssues.add(linked)) {
                                fetchIssueAsync(gen, linked)
                            }
                        }.onFailure { err ->
                            reportErrors[reportId] = safeLookupReason(err)
                        }
                        render()
                    }
                }
            }
        }
    }

    private fun fetchIssueAsync(gen: Int, issueNumber: Int) {
        pool.execute {
            val summaryRes = runCatching { OneiosReporting.fetchIssueSummary(issueNumber) }
            val latest = summaryRes.getOrNull()?.let { summary ->
                if (summary.commentCount > 0) OneiosReporting.fetchLatestComment(issueNumber, summary.commentCount) else null
            }
            runOnUiThread {
                if (isDestroyed || generation.get() != gen) return@runOnUiThread
                loadingIssues -= issueNumber
                summaryRes.onSuccess { summary ->
                    issueSummaries[issueNumber] = summary
                    issueErrors.remove(issueNumber)
                    if (latest != null) {
                        latestComments[issueNumber] = latest
                        if (latest.isMaintainer) maintainerRepliedIssues += issueNumber
                    } else {
                        latestComments.remove(issueNumber)
                    }
                }.onFailure { err ->
                    issueErrors[issueNumber] = safeLookupReason(err)
                }
                render()
            }
        }
    }

    private fun safeLookupReason(err: Throwable): String =
        if (err is org.json.JSONException) "Invalid response data." else OneiosFailure.cause(err)

    private fun trackedEntries(): List<OneiosIssueThread.TrackedEntry> = OneiosIssueThread.mergeTracked(
        reportIds = OneiosReporting.savedReportIds(this),
        watchedIssues = OneiosReporting.watchedIssueNumbers(this),
        knownLinks = OneiosReporting.savedReportLinks(this),
        reportStatuses = reportStatuses,
        issueSummaries = issueSummaries,
        latestComments = latestComments,
        maintainerRepliedIssues = maintainerRepliedIssues,
        loadingReports = loadingReports,
        loadingIssues = loadingIssues,
        reportErrors = reportErrors,
        issueErrors = issueErrors,
    )

    private fun render() {
        if (isDestroyed) return
        val column = findViewById<LinearLayout>(R.id.oneios_column)
        val scroll = findViewById<NestedScrollView>(R.id.oneios_scroll)
        val scrollY = scroll.scrollY
        column.removeAllViews()

        val entries = trackedEntries()
        val anyLoading = loadingReports.isNotEmpty() || loadingIssues.isNotEmpty()
        toolbar.expandedSubtitle = buildSubtitle(entries, anyLoading)

        // Keep the device test visible even with a long report history.
        PrebootCards.row(
            PrebootCards.section(column),
            getString(R.string.oneios_device_test_title),
            getString(R.string.oneios_device_test_summary),
            chevron = true,
        ) { OneiosReporting.deviceTest(this) { refreshAll() } }

        // 1. Your reports and tracked issues
        val trackedSection = PrebootCards.section(column, getString(R.string.oneios_reporting_section_tracked))
        if (entries.isEmpty()) {
            PrebootCards.row(
                trackedSection,
                getString(R.string.oneios_reporting_empty_title),
                getString(R.string.oneios_reporting_empty_body),
            )
            PrebootCards.row(trackedSection, getString(R.string.oneios_reporting_write), chevron = true) {
                OneiosReporting.edit(this) { refreshAll() }
            }
            PrebootCards.row(trackedSection, getString(R.string.oneios_reporting_add_issue), chevron = true) {
                promptLookupIssue()
            }
        } else {
            if (anyLoading) {
                addRefreshingBanner(trackedSection)
            }
            for (entry in entries) {
                addTrackedRow(trackedSection, entry)
            }
            PrebootCards.row(trackedSection, getString(R.string.oneios_reporting_add_issue), chevron = true) {
                promptLookupIssue()
            }
        }

        // 2. Tools and telemetry
        val toolsSection = PrebootCards.section(column, getString(R.string.oneios_reporting_section_tools))
        PrebootCards.row(
            toolsSection,
            getString(R.string.oneios_reporting_session_picker),
            getString(R.string.oneios_reporting_session_share_explain),
            chevron = true,
        ) { OneiosReporting.openSessionPicker(this) }

        if (OneiosUpgradeReports.last(this) != null) {
            PrebootCards.row(
                toolsSection,
                getString(R.string.oneios_upgrade_last),
                getString(if (OneiosUpgradeReports.enabled(this)) R.string.oneios_reporting_auto_on else R.string.oneios_reporting_auto_off),
                chevron = true,
            ) { OneiosReporting.showLastFailedOperation(this) }
        }

        if (OneiosTelemetry.enabled(this)) {
            PrebootCards.row(
                toolsSection,
                getString(R.string.oneios_telemetry_charts),
                chevron = true,
            ) { OneiosTelemetryChartDialog.show(this) }
        }

        if (OneiosReporting.trackerAvailable) {
            if (com.fahadali.oneos.session.OneiosJob.state.status?.staged == true) {
                PrebootCards.row(
                    toolsSection,
                    getString(R.string.oneios_private_profile_title),
                    getString(R.string.oneios_private_profile_summary),
                    chevron = true,
                ) { OneiosReporting.openSendPrivateProfile(this) }
            }
            PrebootCards.row(
                toolsSection,
                getString(R.string.oneios_reporting_send_telemetry),
                OneiosTelemetry.lastResult(this),
                chevron = true,
            ) { OneiosReporting.openSendTelemetry(this) }
        }

        val settingsSummary = listOf(
            getString(if (OneiosUpgradeReports.enabled(this)) R.string.oneios_reporting_auto_on else R.string.oneios_reporting_auto_off),
            getString(if (OneiosTelemetry.enabled(this)) R.string.oneios_reporting_telemetry_on else R.string.oneios_reporting_telemetry_off),
        ).joinToString(" · ")
        PrebootCards.row(
            toolsSection,
            getString(R.string.oneios_reporting_settings),
            settingsSummary,
            chevron = true,
        ) { OneiosReporting.settings(this) { render() } }

        invalidateOptionsMenu()
        scroll.post { scroll.scrollTo(0, scrollY) }
    }

    private fun buildSubtitle(entries: List<OneiosIssueThread.TrackedEntry>, anyLoading: Boolean): String {
        if (entries.isEmpty()) return getString(R.string.oneios_reporting_summary)
        if (anyLoading && entries.all { it.issueSummary == null && it.trackerStatus == null }) {
            return getString(R.string.oneios_reporting_refreshing)
        }
        val fixed = entries.count { it.progressStatus == ProgressStatus.FIXED }
        val working = entries.count { it.progressStatus == ProgressStatus.IN_PROGRESS }
        val open = entries.count { it.progressStatus == ProgressStatus.OPEN }
        return if (working > 0) {
            getString(R.string.oneios_reporting_subtitle_counts_working, entries.size, working, fixed)
        } else {
            getString(R.string.oneios_reporting_subtitle_counts, entries.size, open + working, fixed)
        }
    }

    private fun addRefreshingBanner(card: LinearLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(10))
        }
        box.addView(TextView(this).apply {
            text = getString(R.string.oneios_reporting_refreshing)
            textSize = 13f
            setTextColor(getColor(R.color.preboot_secondary))
        })
        box.addView(SeslProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.preboot_primary))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(6) })
        card.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun addTrackedRow(card: LinearLayout, entry: OneiosIssueThread.TrackedEntry) {
        if (card.childCount > 0) {
            card.addView(
                View(this).apply { setBackgroundColor(getColor(R.color.oneios_check_divider)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(20)
                    marginEnd = dp(20)
                },
            )
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(14))
            val out = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            setBackgroundResource(out.resourceId)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(OneiosIssueDetailActivity.intent(this@OneiosReportsActivity, entry.reportId, entry.issueNumber))
            }
            setOnLongClickListener {
                showQuickActions(entry)
                true
            }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Top line: colored status pill + Report # / GitHub # identifier
        val headerLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val (badgeText, badgeColorRes) = statusPresentation(entry)
        val badgeColor = getColor(badgeColorRes)
        headerLine.addView(TextView(this).apply {
            text = badgeText
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(badgeColor)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(withAlpha(badgeColor, 0.14f))
            }
        })
        val idLabel = when {
            entry.reportId != null && entry.issueNumber != null ->
                getString(R.string.oneios_reporting_badge_report_and_issue, entry.reportId, entry.issueNumber)
            entry.reportId != null -> getString(R.string.oneios_reporting_report_item, entry.reportId)
            entry.issueNumber != null -> getString(R.string.oneios_reporting_badge_issue, entry.issueNumber)
            else -> ""
        }
        if (idLabel.isNotEmpty()) {
            headerLine.addView(TextView(this).apply {
                text = idLabel
                textSize = 13f
                setTextColor(getColor(R.color.preboot_secondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        }
        col.addView(headerLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Title line
        val titleText = entry.bestTitle ?: idLabel
        col.addView(TextView(this).apply {
            text = titleText
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.oneios_check_title))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        // Meta line: comment count + updated/filed date (or loading / error)
        val metaText = when {
            entry.loading && entry.issueSummary == null && entry.trackerStatus == null ->
                getString(R.string.oneios_reporting_loading)
            entry.error != null && entry.issueSummary == null -> entry.error.orEmpty()
            else -> buildList {
                entry.issueSummary?.let { s ->
                    add(
                        when (s.commentCount) {
                            0 -> getString(R.string.oneios_reporting_comments_none)
                            1 -> getString(R.string.oneios_reporting_comments_one)
                            else -> getString(R.string.oneios_reporting_comments_many, s.commentCount)
                        },
                    )
                }
                entry.updatedDate?.let { date ->
                    add(
                        getString(
                            if (entry.issueSummary != null) R.string.oneios_reporting_updated_on else R.string.oneios_reporting_filed_on,
                            date,
                        ),
                    )
                }
            }.joinToString(" · ")
        }
        if (metaText.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = metaText
                textSize = 13f
                setTextColor(getColor(if (entry.error != null && entry.issueSummary == null) R.color.oneios_check_fail else R.color.preboot_secondary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }

        // Latest comment 1-line preview
        entry.latestComment?.let { comment ->
            val preview = OneiosIssueThread.commentPreview(comment)
            val styled = SpannableStringBuilder(preview)
            val authorEnd = minOf(comment.author.length, preview.length)
            if (authorEnd > 0) {
                styled.setSpan(StyleSpan(Typeface.BOLD), 0, authorEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (comment.isMaintainer) {
                    styled.setSpan(ForegroundColorSpan(getColor(R.color.preboot_primary)), 0, authorEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            col.addView(TextView(this).apply {
                text = styled
                textSize = 13f
                setTextColor(getColor(R.color.preboot_secondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }

        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ImageView(this).apply {
            setImageResource(dev.oneuiproject.oneui.R.drawable.ic_oui_keyboard_arrow_right)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(8) })
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun statusPresentation(entry: OneiosIssueThread.TrackedEntry): Pair<String, Int> = when {
        entry.error != null && entry.issueSummary == null && entry.trackerStatus == null ->
            getString(R.string.oneios_reporting_status_error) to R.color.oneios_check_fail
        entry.progressStatus == ProgressStatus.FIXED ->
            getString(R.string.oneios_reporting_status_fixed) to R.color.oneios_check_pass
        entry.progressStatus == ProgressStatus.IN_PROGRESS -> {
            val label = if (entry.hasMaintainerReply) R.string.oneios_reporting_status_maintainer_replied
            else R.string.oneios_reporting_status_in_progress
            getString(label) to R.color.preboot_primary
        }
        entry.progressStatus == ProgressStatus.OPEN ->
            getString(R.string.oneios_reporting_status_open) to R.color.oneios_check_skipped
        entry.progressStatus == ProgressStatus.CLOSED ->
            getString(R.string.oneios_reporting_status_closed) to R.color.preboot_secondary
        else -> getString(R.string.oneios_reporting_status_checking) to R.color.preboot_secondary
    }

    private fun showQuickActions(entry: OneiosIssueThread.TrackedEntry) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += getString(R.string.oneios_reporting_view_issue_comments) to {
            startActivity(OneiosIssueDetailActivity.intent(this, entry.reportId, entry.issueNumber))
        }
        entry.issueNumber?.let { n ->
            actions += getString(R.string.oneios_reporting_view_github) to {
                OneiosReporting.openUrl(this, OneiosIssueThread.issueUrl(n))
            }
        }
        entry.reportId?.let { id ->
            actions += getString(R.string.oneios_reporting_copy_id) to {
                val ref = OneiosTrackerReport.referenceLine(id, OneiosReporting.trackerUrl, entry.issueNumber)
                OneiosErrors.copyContent(this, "OneiOS report ID", ref, R.string.oneios_reporting_id_copied)
            }
        }
        actions += getString(R.string.oneios_reporting_forget) to {
            OneiosReporting.forgetTracked(this, entry.reportId, entry.issueNumber)
            refreshAll()
        }
        AlertDialog.Builder(this)
            .setTitle(entry.bestTitle ?: entry.key)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun promptLookupIssue() {
        OneiosReporting.addIssue(this) { issueNumber ->
            OneiosReporting.rememberWatchedIssue(this, issueNumber)
            startActivity(OneiosIssueDetailActivity.intent(this, reportId = null, issueNumber = issueNumber))
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, M_REFRESH, Menu.NONE, R.string.oneios_reporting_refresh).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        menu.add(Menu.NONE, M_ADD_ISSUE, Menu.NONE, R.string.oneios_reporting_add_issue).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        menu.add(Menu.NONE, M_SETTINGS, Menu.NONE, R.string.oneios_reporting_settings).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_REFRESH -> refreshAll()
            M_ADD_ISSUE -> promptLookupIssue()
            M_SETTINGS -> OneiosReporting.settings(this) { render() }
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
        private const val M_REFRESH = 1
        private const val M_ADD_ISSUE = 2
        private const val M_SETTINGS = 3
        private const val STATE_PREFILL_HANDLED = "prefill_handled"
        private const val EXTRA_PREFILL_BROKEN = "prefill_broken"
        private const val EXTRA_PREFILL_WORKS = "prefill_works"
        private const val EXTRA_PREFILL_CHANGED = "prefill_changed"

        fun intent(ctx: Context): Intent = Intent(ctx, OneiosReportsActivity::class.java)

        fun intentForFailure(ctx: Context, failure: OneiosFailure): Intent {
            val prefill = OneiosReportDraft.prefillFromFailure(failure, BuildConfig.ONEIOS_TRACKER_KEY)
            return Intent(ctx, OneiosReportsActivity::class.java)
                .putExtra(EXTRA_PREFILL_BROKEN, prefill.broken)
                .putExtra(EXTRA_PREFILL_WORKS, prefill.works)
                .putExtra(EXTRA_PREFILL_CHANGED, prefill.changed)
        }
    }
}
