package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosFailureTest {
    @Test fun copiesOnlyReleaseVersions() {
        val failure = OneiosFailure("Switch", "Waiting", "Check the log")
        assertTrue("OneOS 0.5.181 · Runtime v0.1.88" in failure.diagnostic("", "0.5.181", "v0.1.88"))
        assertEquals(failure.diagnostic(), failure.diagnostic("", "0.5.181\nsecret", "https://private"))
    }

    @Test fun onlyMutableErrorsCanOpenTheEditorAtALine() {
        for (error in listOf(
            "xnuhost.conf line 11 needs a value", "PREFLIGHT REFUSED: config/xnuhost.conf:11: bad setting",
            "failed: /data/local/tmp/oneios/config/xnuhost.conf:11: bad setting",
        )) {
            val message = OneiosPlain.refused(error)
            assertEquals(11, OneiosPlain.editableLine(message.detail))
            assertTrue("line 11" in message.line)
        }
        for (source in listOf("image/", "image/overlay/userland/", "image/config/", "defaults: ", "the image's ", "/unknown/")) {
            assertNull(OneiosPlain.editableLine("${source}xnuhost.conf line 11 needs a value"))
        }
        assertNull(OneiosPlain.editableLine("config/xnuhost.conf:0: bad setting"))
        assertNull(OneiosPlain.editableLine("xnuhost.conf line 999999999999 needs a value"))
        assertEquals(OneiosPart.IMAGE, OneiosPlain.refused("image/overlay/userland/xnuhost.conf:3: invalid value").part)
    }

    @Test fun diagnosticNamesOperationStepAdviceAndRefusal() {
        val message = OneiosPlain.refused("PREFLIGHT REFUSED: incomplete iKernel root: missing shared cache")
        assertEquals(OneiosFix.REPAIR_IKERNEL, message.fix)
        val text = OneiosFailure.of("Switch to iOS", message, "Checking native files").diagnostic()
        for (part in listOf("Switch to iOS", "Checking native files", message.title, message.line, "missing shared cache")) {
            assertTrue(part, part in text)
        }
        val unknown = OneiosPlain.refused("driver refused (os error 78)")
        assertTrue("driver refused (os error 78)" in OneiosFailure.of("Repair iKernel", unknown).diagnostic())
        assertEquals("Storage is full", OneiosPlain.refused("The download stopped (ENOSPC)").title)
        assertEquals(OneiosFix.CHECK_AGAIN, OneiosPlain.refused("xnuhost.conf line 11 needs a value").fix)
        assertEquals(OneiosFix.GET_RUNTIME, OneiosPlain.refused("The runtime carries no pairing files for 24B156").fix)
    }

    @Test fun redactsEveryFieldBeforeTruncationAndBoundsLongErrors() {
        val failure = OneiosFailure(
            "Log bundle https://site.invalid/report?token=signedname",
            "HTTP 401\nAuthorization: Bearer abc123\nuser@example.org\ncontent://my.documents/file1",
            "Retry with myBuildKey\nCookie: sessionid=hello\n/ storage /storage/emulated/0/Alice Smith/data",
            "os error 28\npassword=\"two words\"\n{\"api_key\":\"privateValue\"}\n" +
                "192.0.2.1 aa:bb:cc:dd:ee:ff\nserialno=RF123456\n2001:db8::1\n" + "z".repeat(50_000),
        )
        val text = failure.diagnostic("myBuildKey")
        for (s in listOf("signedname", "abc123", "@example.org", "my.documents", "myBuildKey", "hello", "Alice",
            "two words", "privateValue", "192.0.2.1", "aa:bb:cc:dd:ee:ff", "RF123456", "2001:db8::1", "zzzz")) {
            assertFalse(s, s in text)
        }
        assertTrue("HTTP 401" in text && "os error 28" in text && "Retry" in text)
        val long = OneiosFailure("test ".repeat(999), "test ".repeat(999), "test ".repeat(999), "test ".repeat(999))
        assertTrue(long.diagnostic().length <= OneiosFailure.MAX_COPY)
        assertTrue("…" in long.diagnostic())
        assertFalse("secret" in OneiosFailure("test", "x ".repeat(312) + "token=secret value", "try").diagnostic())
    }

    @Test fun preservesToolErrorsWithoutRawEventDataOrUnrelatedResults() {
        val refused = OneiosTool.Event.Refused("1", "log-bundle", "io", "cannot write", mapOf("secret" to "xyz"), plainLine = "Free space")
        assertEquals("io: cannot write: Free space", OneiosFailure.toolError(refused))
        val view = OneiosToolFlow(cmd = "log", current = "read", end = OneiosToolFlow.End.REFUSED,
            code = "not-found", text = "no xnuhost.log")
        val message = requireNotNull(OneiosPlain.tool(view))
        assertEquals(OneiosFix.SESSION_LOGS, message.fix)
        assertEquals("log: not-found: no xnuhost.log", message.detail)
        assertEquals("No log yet", OneiosPlain.tool(view.copy(plainTitle = "No log yet", plainLine = "Check later"))?.title)
        assertNull(OneiosPlain.tool(view.copy(end = OneiosToolFlow.End.OK)))
        assertNull(OneiosPlain.tool(OneiosToolFlow()))
        assertEquals("root was refused", OneiosPlain.tool(view, "root was refused")?.detail)
        assertEquals("Stopped", OneiosPlain.tool(view.copy(end = OneiosToolFlow.End.CANCELLED))?.title)
        val wrapped = IllegalStateException("Opening", java.io.IOException("broken pipe"))
        assertEquals("Opening\nbroken pipe", OneiosFailure.cause(wrapped))
    }

    @Test fun redactsEchoedSettingsAndChallengeFieldsWhileKeepingTheLineAndCode() {
        val text = OneiosFailure("Checking status", "HTTP 400", "Review line 11",
            "config/xnuhost.conf:11: bad setting example=private setting\nidentity-udid=privateid\n" +
                "nonce: signedValue\nsig=signatureValue\nToken tokenValue\n/data/user_de/0/privatefile").diagnostic()
        for (value in listOf("private", "signedValue", "signatureValue", "tokenValue")) assertFalse(value, value in text)
        assertTrue("HTTP 400" in text && "config/xnuhost.conf:11" in text && "bad setting example" in text)
    }

    @Test fun missingMaterialIsNotAPlacementAndPartialWritesAreNotReportedAsUnchanged() {
        for (verb in listOf("addon", "corefp", "corefetch", "sapd", "kit")) {
            val line = "$verb none unsupported profile"
            assertEquals(line, OneiosPatches.notPlaced(listOf("other", line)))
            assertNull(OneiosPatches.notPlaced(listOf("$verb placed file", "patch boot unknown none")))
            assertFalse(OneiosPlain.refused(line).unrecognized)
        }
        val partial = OneiosPlain.refused("failed: the runtime add-on is half in place: rerun")
        assertTrue("Do not switch" in partial.line)
    }
}
