package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosChangelogAndUpdaterTest {
    private fun releaseJson(
        tag: String = "v0.2.0",
        name: String = "OneiOS v0.2.0 — iKernel Alpha",
        apk: String = "OneOS-oneios-0.5.166-debug.apk",
        size: Long = 45_000_000L,
        body: String = "## Highlights\\n- Added iKernel Alpha runtime\\n- Fixed [bug #42](https://github.com/akshaynexus/OneiOS/issues/42)\\n\\nOneOS app: versionName **0.5.166**, versionCode **295**",
        publishedAt: String = "2026-12-13T08:47:40Z",
        htmlUrl: String = "https://github.com/akshaynexus/OneiOS/releases/tag/$tag",
        includeSha: Boolean = true,
        prerelease: Boolean = false,
        draft: Boolean = false,
        repo: String = OneiosReleases.REPO,
    ): String {
        val base = "https://github.com/$repo/releases/download/$tag"
        val shaEntry = if (includeSha) """,{"name":"$apk.sha256","size":96,"browser_download_url":"$base/$apk.sha256"}""" else ""
        return """{"tag_name":"$tag","name":"$name","body":"$body","published_at":"$publishedAt","html_url":"$htmlUrl","prerelease":$prerelease,"draft":$draft,"assets":[{"name":"$apk","size":$size,"browser_download_url":"$base/$apk"}$shaEntry]}"""
    }

    @Test
    fun parsesReleaseMetadataBroaderApkNamesAndLatestFallback() {
        val parsed = OneiosAppReleases.parse(releaseJson())
        assertNotNull(parsed)
        assertEquals("v0.2.0", parsed!!.tag)
        assertEquals("OneiOS v0.2.0 — iKernel Alpha", parsed.releaseName)
        assertEquals("0.5.166", parsed.versionName)
        assertEquals(295, parsed.versionCode)
        assertEquals("2026-12-13T08:47:40Z", parsed.publishedAt)
        assertEquals("https://github.com/akshaynexus/OneiOS/releases/tag/v0.2.0", parsed.htmlUrl)
        assertTrue(parsed.body!!.contains("Added iKernel Alpha runtime"))

        val update = parsed.update("B".repeat(64))
        assertTrue(update.newerThan(294))
        assertFalse(update.newerThan(295))
        assertFalse(update.newerThan(296))
        assertEquals("v0.2.0", update.tag)
        assertEquals("v0.2.0", update.releaseKey)
        assertEquals("OneiOS v0.2.0 — iKernel Alpha", update.releaseName)
        assertEquals("2026-12-13T08:47:40Z", update.publishedAt)
        assertEquals("https://github.com/akshaynexus/OneiOS/releases/tag/v0.2.0", update.releaseUrl)

        // Release and plain APK naming variants + plain versionCode formats.
        val releaseApk = OneiosAppReleases.parse(
            releaseJson(apk = "OneOS-oneios-0.5.170-release.apk", body = "OneOS app versionCode: 300"),
        )
        assertNotNull(releaseApk)
        assertEquals("0.5.170", releaseApk!!.versionName)
        assertEquals(300, releaseApk.versionCode)

        val plainApk = OneiosAppReleases.parse(
            releaseJson(apk = "OneOS-0.5.171.apk", body = "Release notes (versionCode=301)"),
        )
        assertNotNull(plainApk)
        assertEquals("0.5.171", plainApk!!.versionName)
        assertEquals(301, plainApk.versionCode)

        // Spoofed html_url is sanitized back to akshaynexus/OneiOS.
        val spoofedUrl = OneiosAppReleases.parse(releaseJson(htmlUrl = "https://evil.example/phish"))
        assertEquals("https://github.com/akshaynexus/OneiOS/releases/tag/v0.2.0", spoofedUrl!!.htmlUrl)

        // Prereleases, drafts, and missing .sha256 are ignored.
        assertNull(OneiosAppReleases.parse(releaseJson(prerelease = true)))
        assertNull(OneiosAppReleases.parse(releaseJson(draft = true)))
        assertNull(OneiosAppReleases.parse(releaseJson(includeSha = false)))

        // Single-object /releases/latest fallback parses app + release notes cleanly.
        val fallback = OneiosAppReleases.latestFallback(releaseJson()).getOrThrow()
        assertEquals(295, fallback.app?.versionCode)
        assertEquals(1, fallback.releases.size)
        assertEquals("v0.2.0", fallback.releases.first().tag)
        assertTrue(OneiosAppReleases.latestFallback("[]").isFailure)
    }

    @Test
    fun semverComparisonAndInstalledNotesMatching() {
        assertTrue(OneiosAppReleases.compareVersions("0.5.166", "0.5.165") > 0)
        assertTrue(OneiosAppReleases.compareVersions("0.5.166", "0.5.166-alpha") > 0)
        assertTrue(OneiosAppReleases.compareVersions("v0.5.166", "0.5.166") == 0)
        assertTrue(OneiosAppReleases.compareVersions("0.5.9", "0.5.10") < 0)
        assertTrue(OneiosAppReleases.compareVersions("0.5.166-beta", "0.5.166-alpha") > 0)

        val list = listOf(
            OneiosAppReleases.ReleaseNotes("v0.2.1", "v0.2.1", "Latest", appVersionName = "0.5.167", appVersionCode = 296),
            OneiosAppReleases.ReleaseNotes("v0.2.0", "v0.2.0", "Current", appVersionName = "0.5.166", appVersionCode = 295),
        )
        assertEquals("v0.2.0", OneiosAppReleases.notesForInstalled(list, 295, "0.5.166")?.tag)
        assertEquals("v0.2.0", OneiosAppReleases.notesForInstalled(list, 999, "0.5.166-debug")?.tag)
        assertNull(OneiosAppReleases.notesForInstalled(list, 200, "0.5.100"))
    }

    @Test
    fun parsesAndFormatsChangelogMarkdownCleanly() {
        val md = """
            <!-- internal comment -->
            ## What's Changed
            - **iKernel Alpha**: Native runtime via [PR #210](https://github.com/akshaynexus/OneiOS/pull/210)
              - Improved `thermals` and frame pacing
            * Fixed audio bridge reconnect
            ---
            ### Verification
            Tested on Galaxy S24 Ultra.
        """.trimIndent()

        val blocks = OneiosChangelog.parse(md)
        assertEquals(6, blocks.size)
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.HEADING, "What's Changed", 2), blocks[0])
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.BULLET, "iKernel Alpha: Native runtime via PR #210", 0), blocks[1])
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.BULLET, "Improved thermals and frame pacing", 1), blocks[2])
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.BULLET, "Fixed audio bridge reconnect", 0), blocks[3])
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.HEADING, "Verification", 3), blocks[4])
        assertEquals(OneiosChangelog.Block(OneiosChangelog.BlockKind.PARAGRAPH, "Tested on Galaxy S24 Ultra.", 0), blocks[5])

        val plain = OneiosChangelog.formatPlain(md)
        assertTrue(plain.contains("What's Changed"))
        assertTrue(plain.contains("• iKernel Alpha: Native runtime via PR #210"))
        assertTrue(plain.contains("  • Improved thermals and frame pacing"))
        assertTrue(plain.contains("Tested on Galaxy S24 Ultra."))

        assertEquals("iKernel Alpha: Native runtime via PR #210", OneiosChangelog.firstHighlight(md))
        assertEquals("iKernel\u2026", OneiosChangelog.firstHighlight("- iKernel Alpha runtime", maxChars = 8))
        assertEquals("2026-12-13", OneiosChangelog.formatDate("2026-12-13T08:47:40Z"))
        assertNull(OneiosChangelog.formatDate("not-a-date"))
        assertTrue(OneiosChangelog.parse("").isEmpty())
    }

    @Test
    fun updateSnoozeAndWhatsNewEligibilityPolicy() {
        val u1 = AppUpdate(295, "0.5.166", "https://github.com/akshaynexus/OneiOS/releases/download/v0.2.0/OneOS-oneios-0.5.166-debug.apk", 1000L, "a".repeat(64), tag = "v0.2.0")
        val u2 = u1.copy(versionCode = 296, versionName = "0.5.167", tag = "v0.2.1")

        // Banner shown when newer and not snoozed; hidden when snoozed for same tag; shown again for newer tag.
        assertTrue(AppUpdatePolicy.shouldShowBanner(u1, currentCode = 294, snoozedKey = null, activeTransferOrError = false))
        assertFalse(AppUpdatePolicy.shouldShowBanner(u1, currentCode = 294, snoozedKey = "v0.2.0", activeTransferOrError = false))
        assertTrue(AppUpdatePolicy.shouldShowBanner(u1, currentCode = 294, snoozedKey = "v0.2.0", activeTransferOrError = true))
        assertTrue(AppUpdatePolicy.shouldShowBanner(u2, currentCode = 294, snoozedKey = "v0.2.0", activeTransferOrError = false))
        // Same or older build never shows banner.
        assertFalse(AppUpdatePolicy.shouldShowBanner(u1, currentCode = 295, snoozedKey = null, activeTransferOrError = false))
        assertFalse(AppUpdatePolicy.shouldShowBanner(u1, currentCode = 300, snoozedKey = null, activeTransferOrError = false))

        // Post-upgrade What's New: skipped on fresh install (0) or same version, shown once after upgrade with notes.
        assertFalse(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 0, changelogBody = "## Notes", hasAvailableUpdate = false, busy = false))
        assertFalse(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 295, changelogBody = "## Notes", hasAvailableUpdate = false, busy = false))
        assertTrue(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 294, changelogBody = "## Notes", hasAvailableUpdate = false, busy = false))
        assertFalse(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 294, changelogBody = "   ", hasAvailableUpdate = false, busy = false))
        assertFalse(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 294, changelogBody = "## Notes", hasAvailableUpdate = true, busy = false))
        assertFalse(AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(295, lastSeenCode = 294, changelogBody = "## Notes", hasAvailableUpdate = false, busy = true))
    }

    @Test
    fun appUpdateInstallIgnoresReadOnlyChecksAndBlocksMutatingJobs() {
        // Regression for #436: read-only status/stage/log checks run automatically when opening OneOS
        // and must never fail app self-update with "OneOS is busy".
        assertFalse(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs()))
        assertFalse(
            AppUpdatePolicy.isBlockedByOtherJobs(
                AppUpdatePolicy.ActiveJobs(
                    oneiosChecking = true,
                    oneiosToolRead = true,
                    stageCheckBusy = true,
                    logJobBusy = true,
                    oldStagesListing = true,
                ),
            ),
        )

        // Mutating operations must still block APK replacement so active staging/switching is not aborted.
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(oneiosMutating = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(oneiosToolWork = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(prepareBusy = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(launchBusy = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(oldStagesMutating = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(removeBusy = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(confWriting = true)))
        assertTrue(AppUpdatePolicy.isBlockedByOtherJobs(AppUpdatePolicy.ActiveJobs(storageSaving = true)))
    }
}
