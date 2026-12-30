package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The fix hosts moved from the app's HotfixStore (12-20): the same URLs, now shared with the guest app. */
class HotfixHostsTest {
    private val sha = "ab".repeat(32)

    @Test
    fun envelopeHosts() {
        assertEquals("hotfix-222-stable.json", HotfixHosts.envelopeName(222, "stable"))
        assertEquals(
            listOf(
                "GitHub" to "https://github.com/fahadalijaved/OneOS-files/releases/download/hotfix/hotfix-222-stable.json?check=5",
                "Hugging Face" to "https://huggingface.co/datasets/fahadalijaved/OneOS-mirror/resolve/main/hotfix/hotfix-222-stable.json",
                "SourceForge" to "https://downloads.sourceforge.net/project/oneos-mirror/hotfix/hotfix-222-stable.json",
            ),
            HotfixHosts.hosts("hotfix-222-stable.json", now = 5),
        )
    }

    @Test
    fun fileUrlsOnlyForTheAllowedSources() {
        assertEquals("https://github.com/fahadalijaved/OneOS-files/releases/download/hotfix-files/$sha", HotfixHosts.fileUrl("gh:hotfix-files", sha))
        assertEquals("https://github.com/fahadalijaved/OneOS-files/releases/download/hotfix-files/$sha", HotfixHosts.fileUrl("gh:fahadalijaved/OneOS-files:hotfix-files", sha))
        assertEquals(DownloadSources.hfSetUrl(sha), HotfixHosts.fileUrl("hf", sha))
        assertEquals("https://downloads.sourceforge.net/project/oneos-mirror/files/$sha", HotfixHosts.fileUrl("sf", sha))
        assertNull(HotfixHosts.fileUrl("gh:someone/repo:tag", sha))
        assertNull(HotfixHosts.fileUrl("1AbCdEfGhIjKlMnOp", sha))
        assertNull(HotfixHosts.fileUrl("hf", "../x"))
    }
}
