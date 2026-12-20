package com.fahadali.oneos.core.model

import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class OneiosUpgradeTest {
    private val now = 10_000L
    private fun upgrade() = OneiosUpgrade(OneiosUpgrade.Kind.NATIVE, "0.5.183", "0.1.93", "24B156", "24C69", now)
    private val challenge = OneiosTrackerReport.Challenge("n", "signed", "expires", 8, upgradeFailure = true)

    @Test fun privateZipHasOnlyBoundedUpgradeEventsNotSessionDataOrToolMessages() {
        val log = upgrade()
        log.progress(OneiosUpgrade.Stage.DOWNLOAD, now + 1234)
        log.progress(OneiosUpgrade.Stage.DOWNLOAD, now + 2244)
        log.progress(OneiosUpgrade.Stage.VERIFY, now + 3456)
        log.progress(OneiosUpgrade.Stage.COPY, now + 4567)
        log.progress(OneiosUpgrade.Stage.CHECK_COPY, now + 6789)
        val report = log.failure("error: copied iOS data differs: /private/var/me token=mysecret\nemail@example.org", now + 8790, "24B156")
        assertEquals(OneiosUpgrade.Cause.INTEGRITY, report.cause)
        val expected = """
            OneOS 0.5.183; OneiOS runtime 0.1.93
            native upgrade: 24B156 -> 24C69
            0 ms: check
            1234 ms: download
            3456 ms: verify
            4567 ms: copy
            6789 ms: check_copy
            8790 ms: failed at check_copy: copied iOS data differs
            After failure: previous version active (24B156)
        """.trimIndent()
        ZipInputStream(report.bundle().inputStream()).use { zip ->
            val entry = zip.nextEntry
            assertEquals("upgrade.txt", entry.name)
            assertEquals(ZipEntry.STORED, entry.method)
            assertEquals(expected, zip.readBytes().toString(Charsets.UTF_8))
            assertNull(zip.nextEntry)
        }
    }

    @Test fun nativeUpgradeRefusalsKeepDistinctSanitizedReports() {
        val log = upgrade()
        val prefix = "iOS update failed. oneios-tool phone ikernel: "
        val missing = log.failure(prefix +
            "original iKernel disks unavailable; restore the native installation before upgrading: " +
            "/private/var/me: No such file or directory (os error 2) exit=1", now)
        val wrongFilesystem = log.failure(prefix +
            "original iKernel system and disks must be on the OneiOS stage filesystem exit=1", now)
        assertEquals(OneiosUpgrade.Cause.BLOCKED, missing.cause)
        assertEquals(OneiosUpgrade.Cause.BLOCKED, wrongFilesystem.cause)
        assertTrue(missing.log.contains("the original iKernel disks are unavailable for rollback"))
        assertTrue(wrongFilesystem.log.contains("the original iKernel installation is on the wrong filesystem for rollback"))

        log.progress(OneiosUpgrade.Stage.CHECK_COPY, now + 1)
        val hardLinks = log.failure(prefix +
            "could not verify the iOS data copy. Original installation kept: guest hard links changed exit=1", now + 2, "24B156")
        val differentBytes = log.failure(prefix + "copied iOS data differs", now + 3)
        val retry = log.failure(prefix + "guest hard links changed: /private/var/other", now + 4)
        assertEquals(OneiosUpgrade.Cause.INTEGRITY, hardLinks.cause)
        assertTrue(hardLinks.log.contains("failed at check_copy: the copied iOS data changed hard links"))
        assertTrue(hardLinks.log.contains("previous version active"))
        val queue = listOf(missing, wrongFilesystem, hardLinks, differentBytes, retry)
            .fold(emptyList<OneiosUpgradeQueue.Entry>()) { entries, report ->
                OneiosUpgradeQueue.enqueue(entries, report, now + 4, true)
            }
        assertEquals(4, queue.size)
        assertEquals(hardLinks.key, retry.key)
        for (entry in queue) {
            ZipInputStream(Base64.getDecoder().decode(entry.zip).inputStream()).use { zip ->
                assertEquals("upgrade.txt", zip.nextEntry.name)
                assertFalse(zip.readBytes().toString(Charsets.UTF_8).contains("/private/var"))
                assertNull(zip.nextEntry)
            }
        }
    }

    @Test fun freshChallengeMustAdvertiseSupportAndHeaderPublishesOnlyCause() {
        val report = upgrade().failure("iOS 27.3 needs at least 37 GiB free (11 GiB available)", now + 100)
        assertTrue(report.log.contains("need 37 GiB, available 11 GiB"))
        val item = OneiosUpgradeQueue.enqueue(emptyList(), report, now, true).single()
        val zip = Base64.getDecoder().decode(item.zip)
        val legacy = """{"nonce":"n","sig":"s","expires_at":"t"}"""
        val old = OneiosTrackerReport.parseChallenge(legacy).getOrThrow()
        assertFalse(old.upgradeFailure)
        assertTrue(OneiosTrackerReport.parseChallenge(legacy.dropLast(1) + ""","upgrade_failure":true}""").getOrThrow().upgradeFailure)
        fun create(c: OneiosTrackerReport.Challenge, allowed: Boolean = true) =
            OneiosUpgrade.metadata(c, item.cause, zip, item.incident) { allowed }
        assertTrue(runCatching { create(old) }.isFailure)
        assertTrue(runCatching { create(challenge.copy(difficulty = 80)) }.isFailure)
        assertTrue(runCatching { create(challenge, false) }.isFailure)
        val header = Base64.getDecoder().decode(create(challenge)).toString(Charsets.UTF_8)
        val data = JsonRead.parse(header) as Map<*, *>
        assertEquals(setOf("kind", "cause", "attestation"), data.keys)
        assertEquals("upgrade_failure", data["kind"])
        assertEquals("storage", data["cause"])
        val proof = data["attestation"] as Map<*, *>
        assertEquals(setOf("nonce", "sig", "expires_at", "difficulty", "device_fp", "counter"), proof.keys)
        assertEquals(item.incident, proof["device_fp"])
        val input = "oneios-report-v1:n:${item.incident}:${Hashes.sha256(zip)}::${proof["counter"]}"
        assertTrue(Hashes.sha256(input).startsWith("00"))
        for (secret in listOf("24B156", "24C69", "GiB", "0.5.183", "0.1.93")) assertFalse(header.contains(secret))
    }

    @Test fun offMeansNoQueueAndRetriesCannotCreateANewIncident() {
        val report = upgrade().failure("no connection to GitHub", now)
        assertEquals(OneiosUpgrade.Cause.NETWORK, report.cause)
        assertTrue(OneiosUpgradeQueue.enqueue(emptyList(), report, now, false).isEmpty())
        val first = OneiosUpgradeQueue.enqueue(emptyList(), report, now, true)
        val restarted = OneiosUpgradeQueue.decode(OneiosUpgradeQueue.encode(first))
        assertEquals(first, restarted)
        assertEquals(first, OneiosUpgradeQueue.enqueue(restarted, report, now + 1, true))
        assertNull(OneiosUpgradeQueue.due(first, now, false))
        val retry = first.single().attempted(now)
        assertNull(OneiosUpgradeQueue.due(listOf(retry), now + 1, true))
        val second = OneiosUpgradeQueue.due(listOf(retry), retry.next, true)!!
        assertEquals(first.single().zip, second.zip)
        assertEquals(first.single().incident, second.incident)
        assertNull(OneiosUpgradeQueue.due(listOf(retry.copy(attempts = 4)), retry.next, true))
        val ack = listOf(retry.done())
        assertNull(OneiosUpgradeQueue.due(ack, retry.next, true))
        assertEquals(ack, OneiosUpgradeQueue.enqueue(ack, report, retry.next, true))
        assertNotEquals(first.single().incident, OneiosUpgradeQueue.enqueue(ack, report, now + 86_400_000L, true).single().incident)
        assertTrue(OneiosUpgradeQueue.enqueue(first, report, now + 1, false).isEmpty())
    }

    @Test fun interruptedUpgradeNeedsIndependentStatusAndUsesTheActualBuildPair() {
        val next = OneiosUpgrade(OneiosUpgrade.Kind.NATIVE, "0.5.184", "0.2.1", "24C69", "25A127", now)
        next.progress(OneiosUpgrade.Stage.COPY, now + 1000)
        val checkpoint = next.checkpoint(now + 1000)
        assertNotNull(checkpoint)
        assertNull(OneiosUpgrade.reconcile(checkpoint, null))
        assertNull(OneiosUpgrade.reconcile(checkpoint, "runtime"))
        assertNull(OneiosUpgrade.reconcile(checkpoint, "24B156"))
        assertNull(OneiosUpgrade.reconcile(checkpoint, "25A127")!!.failure)
        val failed = OneiosUpgrade.reconcile(checkpoint, "24C69")!!.failure!!
        assertEquals(OneiosUpgrade.Cause.INTERRUPTED, failed.cause)
        assertTrue(failed.log.contains("24C69 -> 25A127"))
        assertTrue(failed.log.contains("failed at copy"))
    }

    @Test fun rejectArbitraryVersionOrStepTextAndNeverInferRollback() {
        val other = OneiosUpgrade(OneiosUpgrade.Kind.IMAGE, "bob", "abc", "x@z", "/mine", now)
        other.progress(OneiosUpgrade.nativeStep("not a step /secret"), now + 1)
        val f = other.failure("secret untrusted raw details", now + 2, "token")
        assertFalse(f.log.contains("secret"))
        assertTrue(f.log.contains("unknown -> unknown"))
        assertTrue(f.log.contains("After failure: unknown (unknown)"))
        assertEquals(OneiosUpgrade.Stage.CHECK_COPY, OneiosUpgrade.nativeStep("Checking the copy of your iOS data…"))
        assertTrue(upgrade().failure("postcheck", now + 1, "24C69").log.contains("target version active"))
        assertEquals(OneiosUpgrade.Cause.COMPANION, upgrade().failure("incomplete OneiOS.app", now).cause)
    }

    @Test fun broadOperationFailuresIncludeSanitizedContextAndKeepStableDedupKey() {
        val gunyahA = OneiosUpgrade(OneiosUpgrade.Kind.GUNYAH, "0.5.190", "0.1.101", "24B156", "24B156", now)
        gunyahA.progress(OneiosUpgrade.Stage.PREPARE, now + 500)
        val ctxA = OneiosUpgrade.Context(
            operation = "Gunyah setup",
            engine = "gunyah",
            deviceModel = "SM-S928B (e3q) · Android 16",
            phaseLabel = "Starting crosvm guest",
            errorSummary = "crosvm failed on /private/var/secret/file token=xyz123",
            settings = listOf("engine=ikernel", "ikernel-features=-port-limit"),
            logTail = listOf("step 1 ok", "crosvm: error at /storage/emulated/0/mine email@example.org"),
        )
        val failA = gunyahA.failure("gunyah firmware refused unsigned QTVM", now + 1000, "24B156", ctxA, secret = "xyz123")
        assertEquals(OneiosUpgrade.Cause.UNSUPPORTED, failA.cause)
        assertTrue(failA.log.contains("Operation: Gunyah setup"))
        assertTrue(failA.log.contains("Engine: gunyah"))
        assertTrue(failA.log.contains("ikernel-features=-port-limit"))
        assertTrue(failA.log.contains("Recent output:"))
        assertFalse(failA.log.contains("/private/var/secret"))
        assertFalse(failA.log.contains("/storage/emulated/0"))
        assertFalse(failA.log.contains("email@example.org"))
        assertFalse(failA.log.contains("xyz123"))

        // Same classified failure with different transient log tail produces the SAME dedup key.
        val gunyahB = OneiosUpgrade(OneiosUpgrade.Kind.GUNYAH, "0.5.190", "0.1.101", "24B156", "24B156", now + 5000)
        gunyahB.progress(OneiosUpgrade.Stage.PREPARE, now + 5200)
        val failB = gunyahB.failure(
            "gunyah firmware refused unsigned QTVM",
            now + 6000,
            "24B156",
            ctxA.copy(logTail = listOf("different pid 9999")),
        )
        assertEquals(failA.key, failB.key)
    }
}
