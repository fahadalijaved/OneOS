package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosIssueThreadTest {
    @Test
    fun parsesIssueSummaryStatesLabelsAndSafeUrl() {
        val openJson = """
            {
              "number": 423,
              "title": "  Touch freezes after wake\r\n  ",
              "state": "open",
              "state_reason": null,
              "created_at": "2026-12-18T10:15:30Z",
              "updated_at": "2026-12-19T14:23:05Z",
              "comments": 4,
              "html_url": "https://evil.example/phish",
              "labels": [
                {"name": "bug"},
                {"name": "in-progress"},
                {"name": "bug"}
              ],
              "body": "Line one\r\n\r\n\r\n\r\nParagraph two\r\n"
            }
        """.trimIndent()
        val open = OneiosIssueThread.parseIssue(openJson, expectedNumber = 423).getOrThrow()
        assertEquals(423, open.number)
        assertEquals("Touch freezes after wake", open.title)
        assertEquals(OneiosIssueThread.IssueState.OPEN, open.state)
        assertEquals("2026-12-18", OneiosIssueThread.dateOnly(open.createdAt))
        assertEquals("2026-12-19 14:23 UTC", OneiosIssueThread.shortDateTime(open.updatedAt))
        assertEquals(4, open.commentCount)
        assertEquals(listOf("bug", "in-progress"), open.labels)
        assertEquals("Line one\n\nParagraph two", open.bodyExcerpt)
        // Never trust remote html_url; always pin to akshaynexus/OneiOS.
        assertEquals("https://github.com/akshaynexus/OneiOS/issues/423", open.htmlUrl)

        val fixedJson = """
            {"number":180,"title":"Audio pop","state":"closed","state_reason":"completed","created_at":"2026-12-10T01:00:00Z","updated_at":"2026-12-12T02:00:00Z","comments":2,"labels":[],"body":""}
        """.trimIndent()
        val fixed = OneiosIssueThread.parseIssue(fixedJson, expectedNumber = 180).getOrThrow()
        assertEquals(OneiosIssueThread.IssueState.FIXED, fixed.state)
        assertEquals(OneiosIssueThread.ProgressStatus.FIXED, OneiosIssueThread.progressStatus(fixed.state))

        val closedNotPlanned = """
            {"number":181,"title":"Duplicate","state":"closed","state_reason":"not_planned","created_at":"2026-12-10T01:00:00Z","updated_at":"2026-12-12T02:00:00Z","comments":0}
        """.trimIndent()
        val closed = OneiosIssueThread.parseIssue(closedNotPlanned).getOrThrow()
        assertEquals(OneiosIssueThread.IssueState.CLOSED, closed.state)
        assertEquals(OneiosIssueThread.ProgressStatus.CLOSED, OneiosIssueThread.progressStatus(closed.state))
    }

    @Test
    fun rejectsPullRequestsMismatchedNumbersAndNeverLeaksJsonInErrors() {
        val prJson = """{"number":99,"title":"PR secret","state":"open","pull_request":{"url":"x"}}"""
        assertTrue(OneiosIssueThread.parseIssue(prJson, expectedNumber = 99).isFailure)

        val wrongNumber = """{"number":100,"title":"Wrong","state":"open"}"""
        assertTrue(OneiosIssueThread.parseIssue(wrongNumber, expectedNumber = 99).isFailure)

        val badJson = """{"secret_report_text":"private-user-content"""
        val err = OneiosIssueThread.parseIssue(badJson).exceptionOrNull()!!
        assertFalse(err.message!!.contains("private-user-content"))
        val commentErr = OneiosIssueThread.parseComments(badJson).exceptionOrNull()!!
        assertFalse(commentErr.message!!.contains("private-user-content"))
    }

    @Test
    fun parsesCommentsDetectsMaintainerAndFormatsPreview() {
        val commentsJson = """
            [
              {
                "id": 1001,
                "user": {"login": "tester42"},
                "created_at": "2026-12-18T11:00:00Z",
                "updated_at": "2026-12-18T11:00:00Z",
                "body": "Happens every time after sleep.\r\n\r\nSteps:\r\n1. Lock\r\n2. Unlock"
              },
              {
                "id": 1002,
                "user": {"login": "AkshayNexus"},
                "created_at": "2026-12-19T09:30:00Z",
                "updated_at": "2026-12-19T09:35:00Z",
                "body": "Fixed on main in ad5c01a4.\r\n\r\nPlease update to v0.1.101 and retest!"
              }
            ]
        """.trimIndent()
        val comments = OneiosIssueThread.parseComments(commentsJson).getOrThrow()
        assertEquals(2, comments.size)
        assertFalse(comments[0].isMaintainer)
        assertEquals("tester42", comments[0].author)
        assertTrue(comments[1].isMaintainer)
        assertEquals("AkshayNexus", comments[1].author)
        assertEquals("Fixed on main in ad5c01a4.\n\nPlease update to v0.1.101 and retest!", comments[1].body)
        assertEquals(
            "AkshayNexus: Fixed on main in ad5c01a4. Please update to v0.1.101 and retest!",
            OneiosIssueThread.commentPreview(comments[1]),
        )
        assertEquals(
            "AkshayNexus: Fixed on main in…",
            OneiosIssueThread.commentPreview(comments[1], maxLen = 30),
        )
    }

    @Test
    fun paginationComputesLastPageOfThirtyComments() {
        assertEquals(1, OneiosIssueThread.commentsPage(0))
        assertEquals(1, OneiosIssueThread.commentsPage(1))
        assertEquals(1, OneiosIssueThread.commentsPage(30))
        assertEquals(2, OneiosIssueThread.commentsPage(31))
        assertEquals(2, OneiosIssueThread.commentsPage(60))
        assertEquals(3, OneiosIssueThread.commentsPage(61))
        assertEquals("issues/423/comments?per_page=30&page=2", OneiosIssueThread.commentsEndpoint(423, 45))
        assertEquals("issues/423/comments?per_page=1&page=45", OneiosIssueThread.latestCommentEndpoint(423, 45))
    }

    @Test
    fun mergesTrackedReportsAndWatchedIssuesWithoutDuplicatesAndComputesProgressStatus() {
        val status33 = OneiosTrackerReport.Status(
            reportId = 33,
            reportUrl = "https://hackios.appaiproxy.com/reports/33",
            issueNumber = 423,
            issueUrl = "https://github.com/akshaynexus/OneiOS/issues/423",
            issueState = "open",
            hasBundle = true,
            brokenExcerpt = "Touch freezes",
            createdAt = "2026-12-18",
        )
        val summary423 = OneiosIssueThread.IssueSummary(
            number = 423,
            title = "Touch freezes after wake",
            state = OneiosIssueThread.IssueState.OPEN,
            stateReason = null,
            createdAt = "2026-12-18T10:00:00Z",
            updatedAt = "2026-12-19T10:00:00Z",
            commentCount = 2,
            labels = listOf("bug"),
            bodyExcerpt = "Details",
        )
        val maintainerReply = OneiosIssueThread.IssueComment(
            id = 5,
            author = "akshaynexus",
            isMaintainer = true,
            createdAt = "2026-12-19T10:00:00Z",
            updatedAt = "2026-12-19T10:00:00Z",
            body = "Working on a fix now",
        )
        val summary150 = OneiosIssueThread.IssueSummary(
            number = 150,
            title = "Audio crackle",
            state = OneiosIssueThread.IssueState.FIXED,
            stateReason = "completed",
            createdAt = "2026-12-01T10:00:00Z",
            updatedAt = "2026-12-05T10:00:00Z",
            commentCount = 1,
            labels = emptyList(),
            bodyExcerpt = "",
        )
        val summary200 = OneiosIssueThread.IssueSummary(
            number = 200,
            title = "Camera green tint",
            state = OneiosIssueThread.IssueState.OPEN,
            stateReason = null,
            createdAt = "2026-12-15T10:00:00Z",
            updatedAt = "2026-12-15T10:00:00Z",
            commentCount = 0,
            labels = listOf("camera"),
            bodyExcerpt = "",
        )

        val entries = OneiosIssueThread.mergeTracked(
            reportIds = listOf(33, 29),
            watchedIssues = listOf(423, 150, 200),
            knownLinks = mapOf(33 to 423),
            reportStatuses = mapOf(33 to status33),
            issueSummaries = mapOf(423 to summary423, 150 to summary150, 200 to summary200),
            latestComments = mapOf(423 to maintainerReply),
            loadingReports = setOf(29),
        )
        // #423 is deduplicated into Report #33 -> total 4 entries, NOT 5!
        assertEquals(4, entries.size)
        assertEquals(33, entries[0].reportId)
        assertEquals(423, entries[0].issueNumber)
        assertEquals("r33-i423", entries[0].key)
        assertEquals(OneiosIssueThread.ProgressStatus.IN_PROGRESS, entries[0].progressStatus)
        assertTrue(entries[0].hasMaintainerReply)
        assertEquals("Touch freezes after wake", entries[0].bestTitle)

        assertEquals(29, entries[1].reportId)
        assertNull(entries[1].issueNumber)
        assertTrue(entries[1].loading)

        assertNull(entries[2].reportId)
        assertEquals(150, entries[2].issueNumber)
        assertEquals(OneiosIssueThread.ProgressStatus.FIXED, entries[2].progressStatus)

        assertNull(entries[3].reportId)
        assertEquals(200, entries[3].issueNumber)
        assertEquals(OneiosIssueThread.ProgressStatus.OPEN, entries[3].progressStatus)
    }

    @Test
    fun reportLinksAndUploadProgressHelpersWorkCleanly() {
        val links = OneiosIssueThread.parseReportLinks("33:423, bad, 29:199, 0:10, 12:#55")
        assertEquals(mapOf(33 to 423, 29 to 199, 12 to 55), links)
        assertEquals("33:423,12:55", OneiosIssueThread.formatReportLinks(links, listOf(33, 12)))

        val p = OneiosIssueThread.uploadProgress(2_500_000L, 10_000_000L)
        assertEquals(25, p.percent)
        assertEquals("2.4 MB", OneiosIssueThread.formatUploadSize(2_500_000L))
        assertEquals("512 KB", OneiosIssueThread.formatUploadSize(512 * 1024L))
        assertEquals("900 B", OneiosIssueThread.formatUploadSize(900L))
    }
}
