package com.fahadali.oneos.core.model

import java.util.Locale

/**
 * Pure models, parsers, and state-merging helpers for OneiOS GitHub issues, comment threads,
 * unified report/issue tracking, and report upload progress.
 *
 * Security/privacy invariants:
 * - Never leak raw JSON or response text inside parser exceptions.
 * - Always construct trusted GitHub issue URLs from the pinned repository constant.
 * - Cap string lengths, label counts, and comment counts to keep UI memory bounded.
 */
object OneiosIssueThread {
    const val REPO_OWNER = "akshaynexus"
    const val REPO = "akshaynexus/OneiOS"
    const val ISSUE_BASE_URL = "https://github.com/$REPO/issues"
    const val API_BASE_URL = "https://api.github.com/repos/$REPO"
    const val MAX_COMMENTS_PAGE = 30
    const val MAX_RESPONSE_BYTES = 512 * 1024
    const val MAX_TITLE_LEN = 240
    const val MAX_BODY_LEN = 4000
    const val MAX_COMMENT_LEN = 4000
    const val MAX_EXCERPT_LEN = 160
    const val MAX_LABELS = 8
    const val MAX_LABEL_LEN = 80
    private const val MAX_COMMENT_COUNT = 100_000

    enum class IssueState {
        OPEN,
        FIXED,
        CLOSED,
        UNKNOWN,
        ;

        companion object {
            fun of(state: String?, stateReason: String? = null): IssueState = when (state?.trim()?.lowercase(Locale.ROOT)) {
                "open" -> OPEN
                "completed" -> FIXED
                "closed" -> if (stateReason?.trim().equals("completed", ignoreCase = true)) FIXED else CLOSED
                else -> UNKNOWN
            }
        }
    }

    data class IssueSummary(
        val number: Int,
        val title: String,
        val state: IssueState,
        val stateReason: String?,
        val createdAt: String,
        val updatedAt: String,
        val commentCount: Int,
        val labels: List<String>,
        val bodyExcerpt: String,
        val htmlUrl: String = issueUrl(number),
    )

    data class IssueComment(
        val id: Long,
        val author: String,
        val isMaintainer: Boolean,
        val createdAt: String,
        val updatedAt: String,
        val body: String,
    )

    data class IssueThread(
        val number: Int,
        val title: String,
        val state: IssueState,
        val stateReason: String?,
        val createdAt: String,
        val updatedAt: String,
        val commentCount: Int,
        val labels: List<String>,
        val bodyExcerpt: String,
        val comments: List<IssueComment>,
        val truncatedEarlier: Boolean = commentCount > comments.size,
        val htmlUrl: String = issueUrl(number),
    ) {
        val latestComment: IssueComment? get() = comments.lastOrNull()
        val hasMaintainerReply: Boolean get() = comments.any { it.isMaintainer }
        val progressStatus: ProgressStatus get() = progressStatus(state, labels, hasMaintainerReply)

        companion object {
            fun from(summary: IssueSummary, comments: List<IssueComment>): IssueThread = IssueThread(
                number = summary.number,
                title = summary.title,
                state = summary.state,
                stateReason = summary.stateReason,
                createdAt = summary.createdAt,
                updatedAt = summary.updatedAt,
                commentCount = summary.commentCount,
                labels = summary.labels,
                bodyExcerpt = summary.bodyExcerpt,
                comments = comments,
                truncatedEarlier = summary.commentCount > comments.size,
                htmlUrl = summary.htmlUrl,
            )
        }
    }

    enum class ProgressStatus {
        FIXED,
        IN_PROGRESS,
        OPEN,
        CLOSED,
        UNKNOWN,
    }

    private val WORKING_LABELS = listOf(
        "in-progress",
        "in progress",
        "working",
        "wip",
        "fix",
        "fixing",
        "investigating",
        "acknowledged",
    )

    fun isWorkingLabel(label: String): Boolean {
        val norm = label.trim().lowercase(Locale.ROOT)
        return WORKING_LABELS.any { norm == it || norm.contains(it) }
    }

    fun progressStatus(
        state: IssueState,
        labels: List<String> = emptyList(),
        hasMaintainerReply: Boolean = false,
    ): ProgressStatus = when (state) {
        IssueState.FIXED -> ProgressStatus.FIXED
        IssueState.CLOSED -> ProgressStatus.CLOSED
        IssueState.OPEN -> if (hasMaintainerReply || labels.any(::isWorkingLabel)) ProgressStatus.IN_PROGRESS else ProgressStatus.OPEN
        IssueState.UNKNOWN -> ProgressStatus.UNKNOWN
    }

    /** Unified row combining a local tracker report and/or watched GitHub issue into one deduplicated card. */
    data class TrackedEntry(
        val reportId: Int?,
        val issueNumber: Int?,
        val trackerStatus: OneiosTrackerReport.Status? = null,
        val issueSummary: IssueSummary? = null,
        val latestComment: IssueComment? = null,
        val hasMaintainerReply: Boolean = latestComment?.isMaintainer == true,
        val loading: Boolean = false,
        val error: String? = null,
    ) {
        val key: String
            get() = when {
                reportId != null && issueNumber != null -> "r$reportId-i$issueNumber"
                reportId != null -> "r$reportId"
                else -> "i$issueNumber"
            }

        val effectiveState: IssueState
            get() = issueSummary?.state
                ?: trackerStatus?.let { IssueState.of(it.issueState) }
                ?: IssueState.UNKNOWN

        val progressStatus: ProgressStatus
            get() = progressStatus(
                state = effectiveState,
                labels = issueSummary?.labels.orEmpty(),
                hasMaintainerReply = hasMaintainerReply || latestComment?.isMaintainer == true,
            )

        val bestTitle: String?
            get() = issueSummary?.title?.takeIf { it.isNotBlank() }
                ?: trackerStatus?.brokenExcerpt?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
                    ?.let { OneiosTrackerReport.clip(it, 120) }

        val updatedDate: String?
            get() = issueSummary?.updatedAt?.takeIf { it.isNotBlank() }?.let(::dateOnly)?.takeIf { it.isNotEmpty() }
                ?: trackerStatus?.createdAt?.takeIf { it.isNotBlank() }?.let(::dateOnly)?.takeIf { it.isNotEmpty() }
    }

    data class UploadProgress(val sentBytes: Long, val totalBytes: Long, val percent: Int)

    fun issueUrl(number: Int): String = "$ISSUE_BASE_URL/$number"

    fun commentsPage(commentCount: Int, perPage: Int = MAX_COMMENTS_PAGE): Int {
        val pageSize = perPage.coerceIn(1, 100)
        val count = commentCount.coerceIn(0, MAX_COMMENT_COUNT)
        return if (count <= 0) 1 else ((count - 1) / pageSize) + 1
    }

    fun commentsEndpoint(issueNumber: Int, commentCount: Int, perPage: Int = MAX_COMMENTS_PAGE): String {
        val pageSize = perPage.coerceIn(1, 100)
        val page = commentsPage(commentCount, pageSize)
        return "issues/$issueNumber/comments?per_page=$pageSize&page=$page"
    }

    fun latestCommentEndpoint(issueNumber: Int, commentCount: Int): String {
        val page = commentCount.coerceIn(1, MAX_COMMENT_COUNT)
        return "issues/$issueNumber/comments?per_page=1&page=$page"
    }

    /**
     * Parses a GitHub REST issue response (`GET /repos/akshaynexus/OneiOS/issues/{number}`).
     * Never echoes response text in failure messages.
     */
    fun parseIssue(json: String, expectedNumber: Int? = null): Result<IssueSummary> {
        val root = runCatching { JsonRead.parse(json) as? Map<*, *> }.getOrNull()
            ?: return Result.failure(IllegalStateException("GitHub returned invalid issue data."))
        val number = (root["number"] as? Number)?.toInt()?.takeIf { it > 0 }
            ?: return Result.failure(IllegalStateException("GitHub issue response is missing a valid issue number."))
        if (expectedNumber != null && number != expectedNumber) {
            return Result.failure(IllegalStateException("GitHub did not return issue #$expectedNumber."))
        }
        if (root["pull_request"] != null) {
            return Result.failure(IllegalStateException("GitHub #$number is a pull request, not an issue."))
        }
        val rawState = (root["state"] as? String)?.trim()?.lowercase(Locale.ROOT)
        if (rawState != "open" && rawState != "closed") {
            return Result.failure(IllegalStateException("GitHub returned an unknown issue state."))
        }
        val stateReason = (root["state_reason"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { OneiosTrackerReport.clip(it, 40) }
        val title = cleanSingleLine((root["title"] as? String).orEmpty(), MAX_TITLE_LEN)
            .ifEmpty { "Issue #$number" }
        val createdAt = sanitizeTimestamp(root["created_at"] as? String)
        val updatedAt = sanitizeTimestamp(root["updated_at"] as? String).ifEmpty { createdAt }
        val commentCount = (root["comments"] as? Number)?.toInt()?.coerceIn(0, MAX_COMMENT_COUNT) ?: 0
        val labels = (root["labels"] as? List<*>).orEmpty()
            .asSequence()
            .mapNotNull { entry ->
                val name = (entry as? Map<*, *>)?.get("name") as? String ?: return@mapNotNull null
                cleanSingleLine(name, MAX_LABEL_LEN).takeIf { it.isNotEmpty() }
            }
            .distinct()
            .take(MAX_LABELS)
            .toList()
        val bodyExcerpt = cleanBody((root["body"] as? String).orEmpty(), MAX_BODY_LEN)
        return Result.success(
            IssueSummary(
                number = number,
                title = title,
                state = IssueState.of(rawState, stateReason),
                stateReason = stateReason,
                createdAt = createdAt,
                updatedAt = updatedAt,
                commentCount = commentCount,
                labels = labels,
                bodyExcerpt = bodyExcerpt,
                htmlUrl = issueUrl(number),
            ),
        )
    }

    /**
     * Parses a GitHub REST issue comments array (`GET /repos/akshaynexus/OneiOS/issues/{number}/comments`).
     * Never echoes response text in failure messages.
     */
    fun parseComments(
        json: String,
        repoOwner: String = REPO_OWNER,
        limit: Int = MAX_COMMENTS_PAGE,
    ): Result<List<IssueComment>> {
        val list = runCatching { JsonRead.parse(json) as? List<*> }.getOrNull()
            ?: return Result.failure(IllegalStateException("GitHub returned invalid comment data."))
        val cap = limit.coerceIn(1, 100)
        val out = ArrayList<IssueComment>(minOf(list.size, cap))
        for (item in list) {
            if (out.size >= cap) break
            val m = item as? Map<*, *> ?: continue
            val id = (m["id"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            val user = m["user"] as? Map<*, *>
            val author = cleanSingleLine((user?.get("login") as? String).orEmpty(), 80).ifEmpty { "unknown" }
            val createdAt = sanitizeTimestamp(m["created_at"] as? String)
            val updatedAt = sanitizeTimestamp(m["updated_at"] as? String).ifEmpty { createdAt }
            val body = cleanBody((m["body"] as? String).orEmpty(), MAX_COMMENT_LEN)
            out += IssueComment(
                id = id,
                author = author,
                isMaintainer = repoOwner.isNotBlank() && author.equals(repoOwner, ignoreCase = true),
                createdAt = createdAt,
                updatedAt = updatedAt,
                body = body,
            )
        }
        return Result.success(out)
    }

    /**
     * Merges locally saved tracker report IDs and watched GitHub issue numbers into unified entries.
     * When a report is linked to GitHub issue `#N` (either from cached [knownLinks] or live [reportStatuses]),
     * the report and issue appear as ONE combined card rather than two duplicate cards.
     */
    fun mergeTracked(
        reportIds: List<Int>,
        watchedIssues: List<Int>,
        knownLinks: Map<Int, Int> = emptyMap(),
        reportStatuses: Map<Int, OneiosTrackerReport.Status> = emptyMap(),
        issueSummaries: Map<Int, IssueSummary> = emptyMap(),
        latestComments: Map<Int, IssueComment> = emptyMap(),
        maintainerRepliedIssues: Set<Int> = emptySet(),
        loadingReports: Set<Int> = emptySet(),
        loadingIssues: Set<Int> = emptySet(),
        reportErrors: Map<Int, String> = emptyMap(),
        issueErrors: Map<Int, String> = emptyMap(),
    ): List<TrackedEntry> {
        val out = ArrayList<TrackedEntry>()
        val claimedIssues = HashSet<Int>()
        for (reportId in reportIds.asSequence().filter { it > 0 }.distinct()) {
            val status = reportStatuses[reportId]
            val linkedIssue = status?.issueNumber?.takeIf { it > 0 } ?: knownLinks[reportId]?.takeIf { it > 0 }
            if (linkedIssue != null) claimedIssues += linkedIssue
            val summary = linkedIssue?.let { issueSummaries[it] }
            val comment = linkedIssue?.let { latestComments[it] }
            val loading = (reportId in loadingReports) || (linkedIssue != null && linkedIssue in loadingIssues)
            val error = when {
                loading -> null
                linkedIssue != null -> if (summary != null) null else issueErrors[linkedIssue] ?: reportErrors[reportId]
                else -> if (status != null) null else reportErrors[reportId]
            }
            out += TrackedEntry(
                reportId = reportId,
                issueNumber = linkedIssue,
                trackerStatus = status,
                issueSummary = summary,
                latestComment = comment,
                hasMaintainerReply = (linkedIssue != null && linkedIssue in maintainerRepliedIssues) || comment?.isMaintainer == true,
                loading = loading,
                error = error,
            )
        }
        for (issueNumber in watchedIssues.asSequence().filter { it > 0 }.distinct()) {
            if (issueNumber in claimedIssues) continue
            val summary = issueSummaries[issueNumber]
            val comment = latestComments[issueNumber]
            val loading = issueNumber in loadingIssues
            val error = if (loading || summary != null) null else issueErrors[issueNumber]
            out += TrackedEntry(
                reportId = null,
                issueNumber = issueNumber,
                trackerStatus = null,
                issueSummary = summary,
                latestComment = comment,
                hasMaintainerReply = (issueNumber in maintainerRepliedIssues) || comment?.isMaintainer == true,
                loading = loading,
                error = error,
            )
        }
        return out
    }

    /** Parses persisted `reportId:issueNumber` comma-separated links (e.g. `"33:423,29:199"`). */
    fun parseReportLinks(raw: String?): Map<Int, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<Int, Int>()
        for (token in raw.split(',')) {
            val parts = token.trim().split(':')
            if (parts.size != 2) continue
            val reportId = OneiosTrackerReport.reportId(parts[0]) ?: continue
            val issueNum = OneiosReportDraft.issueNumber(parts[1]) ?: continue
            out[reportId] = issueNum
        }
        return out
    }

    /** Serializes links restricted to [activeReportIds] so local storage never grows unbounded. */
    fun formatReportLinks(links: Map<Int, Int>, activeReportIds: Collection<Int>): String {
        val active = activeReportIds.toHashSet()
        return links.entries
            .asSequence()
            .filter { (r, i) -> r > 0 && i > 0 && r in active }
            .joinToString(",") { (r, i) -> "$r:$i" }
    }

    /** Clean CRLF, drop control characters (keeping newlines and tabs), collapse excess blank lines, and cap length. */
    fun cleanBody(raw: String, maxLen: Int = MAX_BODY_LEN): String {
        if (raw.isEmpty() || maxLen <= 0) return ""
        val normalized = StringBuilder(minOf(raw.length, maxLen + 64))
        var i = 0
        var blankRun = 0
        while (i < raw.length && normalized.length < maxLen + 32) {
            val c = raw[i++]
            when {
                c == '\r' -> {
                    if (i < raw.length && raw[i] == '\n') i++
                    blankRun++
                    if (blankRun <= 2) normalized.append('\n')
                }
                c == '\n' -> {
                    blankRun++
                    if (blankRun <= 2) normalized.append('\n')
                }
                c == '\t' -> {
                    blankRun = 0
                    normalized.append(' ')
                }
                c.code < 0x20 || c.code == 0x7F -> continue
                else -> {
                    blankRun = 0
                    normalized.append(c)
                }
            }
        }
        val trimmed = normalized.toString().trim()
        if (trimmed.length <= maxLen && i >= raw.length) return trimmed
        if (maxLen == 1) return "…"
        return OneiosTrackerReport.clip(trimmed, maxLen - 1).trimEnd() + "…"
    }

    /** Single-line preview of a comment (`"akshaynexus: Fixed on main..."`). */
    fun commentPreview(comment: IssueComment, maxLen: Int = MAX_EXCERPT_LEN): String {
        val snippet = WHITESPACE.replace(comment.body, " ").trim()
        val combined = if (snippet.isEmpty()) comment.author else "${comment.author}: $snippet"
        if (combined.length <= maxLen) return combined
        if (maxLen <= 1) return "…"
        return OneiosTrackerReport.clip(combined, maxLen - 1).trimEnd() + "…"
    }

    /** Extracts `YYYY-MM-DD` from an ISO-8601 timestamp, or empty string if absent. */
    fun dateOnly(iso: String?): String {
        val s = iso?.trim().orEmpty()
        if (s.length >= 10 && DATE_PREFIX.matches(s.substring(0, 10))) return s.substring(0, 10)
        return s.take(10)
    }

    /** Formats `2026-12-19T14:23:05Z` as `2026-12-19 14:23 UTC`, falling back cleanly to date-only. */
    fun shortDateTime(iso: String?): String {
        val s = iso?.trim().orEmpty()
        if (s.length >= 16 && s[10] == 'T' && DATE_PREFIX.matches(s.substring(0, 10))) {
            val time = s.substring(11, 16)
            if (TIME_HM.matches(time)) {
                val tz = if (s.endsWith("Z", ignoreCase = true)) " UTC" else ""
                return "${s.substring(0, 10)} $time$tz"
            }
        }
        return dateOnly(s)
    }

    fun uploadProgress(sentBytes: Long, totalBytes: Long): UploadProgress {
        val total = totalBytes.coerceAtLeast(0L)
        val sent = if (total > 0L) sentBytes.coerceIn(0L, total) else sentBytes.coerceAtLeast(0L)
        val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else 0
        return UploadProgress(sent, total, pct)
    }

    /** Human-readable upload size (`"4.2 MB"`, `"512 KB"`, `"800 B"`). */
    fun formatUploadSize(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        val mib = 1024.0 * 1024.0
        val kib = 1024.0
        return when {
            b >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", b / mib)
            b >= 1024L -> String.format(Locale.ROOT, "%.0f KB", b / kib)
            else -> "$b B"
        }
    }

    private fun cleanSingleLine(raw: String, maxLen: Int): String {
        val flat = WHITESPACE.replace(CONTROL.replace(raw, " "), " ").trim()
        return OneiosTrackerReport.clip(flat, maxLen)
    }

    private fun sanitizeTimestamp(raw: String?): String =
        raw?.trim()?.take(32)?.takeIf { it.isNotEmpty() && TIMESTAMP_CHARS.matches(it) }.orEmpty()

    private val WHITESPACE = Regex("""\s+""")
    private val CONTROL = Regex("""[\p{Cc}\p{Cf}]""")
    private val DATE_PREFIX = Regex("""\d{4}-\d{2}-\d{2}""")
    private val TIME_HM = Regex("""\d{2}:\d{2}""")
    private val TIMESTAMP_CHARS = Regex("""[0-9T:Z.+\-]+""")
}
