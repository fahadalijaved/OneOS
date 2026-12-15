package com.fahadali.oneos.core.model

import com.fahadali.oneos.core.model.OneiosConfLint.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosConfLintTest {
    // The relevant fields of the 0.1.88 catalog. native-cellular is a key, not a Switches row.
    private val catalog = OneiosConf.parseCatalog(
        """{"version":1,"switches":[
            {"name":"display-hz","where":"conf","kind":"choice","values":["auto","60","120"],"warning":"Runs hotter"},
            {"name":"vm-backend","where":"conf","kind":"choice","values":["xnuhost","auto","kvm","gunyah"],"warning":"Experimental"},
            {"name":"oneios-blur-render-pass","where":"boot-arg","kind":"bool","warning":"Requires a rebuilt add-on"}
        ],"keys":[
            {"name":"native-cellular","kind":"bool","values":null,"many":false},
            {"name":"scale","kind":"choice","values":["2","3"]},
            {"name":"hz","kind":"int","min":24,"max":240,"also":["0"]},
            {"name":"ram","kind":"size","min":1,"max":9223372036854775807,"also":["auto"]},
            {"name":"identity-serial","kind":"text","max_len":21},
            {"name":"boot-args-add","kind":"text","max_len":4096},
            {"name":"disk","kind":"text","many":true},
            {"name":"custom","kind":"choice","values":["ok","bad\nother=1","a=b","","#comment","one two"]}
        ]}""",
    ).getOrThrow()

    // out/share/s24-ultra/xnuhost.conf with the last "=1" removed, as in the Edit file report.
    private val draft = """
        scale=3
        display=drm
        session-mode=takeover
        display-hz=120
        boot-args-add=oneios-blur-render-pass=1 oneios-als-spu=1 oneios-dont-care=1 oneios-complete-on-post=1 oneios-gpu-role=1 oneios-display-trim-layers=1 oneios-screenrec=1 oneios-prewarm=1
        vm-backend=auto
        gunyah-mem-mib=9000
        gunyah-vcpus=8
        engine=ikernel
        ikernel-root=/data/ikernel-root
        native-cellular
    """.trimIndent() + "\n"

    private fun lint(source: String, line: Int = 1, message: String = "bad setting") =
        OneiosConfLint(source, catalog, listOf(OneiosConf.LineError(line, message)), emptyList())

    private fun apply(lint: OneiosConfLint, text: String, value: String): String {
        val issue = lint.errors.single()
        return text.replaceRange(issue.start, issue.end, requireNotNull(lint.fix(text, issue, value)))
    }

    @Test
    fun reportedMissingValueHasTwoExplicitChoicesAndThreeIndependentWarnings() {
        val answer = OneiosConf.parseAnswer(
            """{"errors":[{"line":11,"message":"\"native-cellular\" is not KEY=VALUE (ignored with a warning by xnuhost; older xnuhost refuses the file)"}],
                "unknown":["native-cellular"],"warnings":[
                    {"line":4,"message":"display-hz=120: Runs hotter"},
                    {"line":6,"message":"vm-backend=auto: Experimental"},
                    {"line":5,"message":"boot-args-add: oneios-blur-render-pass=1: Requires a rebuilt add-on"}]}""",
        )!!
        val lint = OneiosConfLint(draft, catalog, answer.errors, answer.warnings)
        val issue = lint.errors.single()
        assertFalse(answer.ok)
        assertEquals(11, issue.line)
        assertEquals("native-cellular", issue.rule?.name)
        assertEquals(Reason.MISSING, issue.reason)
        assertEquals(listOf("1", "0"), issue.choices)
        assertEquals(listOf(4, 6, 5), lint.warnings.map { it.line })
        assertEquals(listOf("Runs hotter", "Experimental", "Requires a rebuilt add-on"), lint.warnings.map { it.rule?.warning })
        assertTrue(lint.warnings.all { it.choices.isEmpty() })
        assertEquals(draft.trimEnd() + "=1\n", apply(lint, draft, "1"))
        assertEquals(draft.trimEnd() + "=0\n", apply(lint, draft, "0"))
        assertNull(lint.fix(draft, issue, "auto"))
        assertNull(lint.fix(draft, issue, "1\nother=1"))
        assertNull(lint.fix(draft, lint.warnings.first(), "60"))
    }

    @Test
    fun onlyTheCheckedOccurrenceChangesAndOlderResultsCannotRedirectIt() {
        val text = "# keep\r\nnative-cellular=0\r\n\tnative-cellular=  \r\n# more\r\nscale=2"
        val lint = lint(text, 3)
        val issue = lint.errors.single()
        assertEquals(text.replace("=  ", "=1  "), apply(lint, text, "1"))
        assertNull(lint.fix(text.replace("scale=2", "scale=3"), issue, "1"))
        assertNull(lint.fix("\n$text", issue, "1"))
        assertNull(lint.fix(text, lint(text, 3).errors.single(), "1"))
        assertNull(lint.fix(text.replace("native-cellular=", "scale="), issue, "1"))
        val last = "scale=bad"
        assertEquals("scale=2", apply(lint(last), last, "2"))
    }

    @Test
    fun choiceAndNumericGuidanceUseTheLoadedRulesWithoutInventingValues() {
        assertEquals(listOf("auto", "60", "120"), lint("display-hz=fast").errors.single().choices)
        assertEquals(listOf("2", "3"), lint("scale").errors.single().choices)
        val hz = lint("hz=10").errors.single()
        assertEquals(Reason.INVALID, hz.reason)
        assertEquals(24L, hz.rule?.min)
        assertEquals(240L, hz.rule?.max)
        assertTrue(hz.choices.isEmpty())
        assertEquals(listOf("0"), hz.rule?.also)
        assertEquals(Long.MAX_VALUE, lint("ram").errors.single().rule?.max)
        assertEquals(listOf("ok"), lint("custom").errors.single().choices)
        assertEquals(Reason.BOOT_KEY, lint("oneios-blur-render-pass=1").errors.single().reason)
        val word = lint("boot-args-add=oneios-blur-render-pass=9", 1, "boot-args-add: oneios-blur-render-pass=9: takes 0 or 1").errors.single()
        assertEquals(Reason.BOOT_WORD, word.reason)
        assertTrue(word.choices.isEmpty())
    }

    @Test
    fun noGuessForUnknownKeysIdentityValuesCommentsInvalidLocationsOrAbsentCatalog() {
        for (text in listOf("unknown", "disk", "# native-cellular", "native-cellular=1 # keep", "scale=bad=1",
                "native-cellular other=1", "oneios-blur-render-pass", "identity-serial=private", "native-cellular=1 other")) {
            val issue = lint(text, 1, "identity-serial=private is invalid").errors.single()
            assertTrue(text, issue.choices.isEmpty())
            assertFalse(issue.rule?.name.orEmpty().contains("private"))
        }
        for (line in listOf(0, -1, 2, Int.MAX_VALUE)) {
            assertNull(lint("native-cellular\n", line).errors.single().line)
        }
        val note = OneiosConf.LineError(1, "missing value")
        assertTrue(OneiosConfLint("native-cellular", null, listOf(note), emptyList()).errors.single().choices.isEmpty())
        val legacy = OneiosConf.parseCatalog(
            """{"version":1,"switches":[{"name":"old","kind":"bool"}],"keys":["native-cellular"]}""",
        ).getOrThrow()
        assertEquals("old", legacy.switches.single().name)
        assertTrue(OneiosConfLint("native-cellular", legacy, listOf(note), emptyList()).errors.single().choices.isEmpty())
    }

    @Test
    fun cleanCheckClearsSavedFindingsAndBadRepliesAreNeverCleanChecks() {
        val saved = OneiosConf.Show.plain(draft).copy(errors = listOf(OneiosConf.LineError(11, "missing value")))
        val result = OneiosConf.parseAnswer("""{"errors":[],"warnings":[]}""")!!
        val fixed = draft.trimEnd() + "=1\n"
        val check = OneiosConfLint(fixed, catalog, result.errors, result.warnings)
        assertTrue(result.ok)
        assertTrue(check.matches(fixed))
        assertTrue(check.errors.isEmpty() && check.warnings.isEmpty())
        assertFalse(OneiosConfLint.saved(saved, catalog).matches(fixed))
        assertNull(OneiosConf.parseAnswer("{}"))
        assertNull(OneiosConf.parseAnswer("""{"errors":[{}]}"""))
        assertTrue(OneiosConf.parseShow("""{"error":"read failed"}""").isFailure)
        assertFalse(OneiosConf.parseAnswer("""{"ok":true,"errors":[{"line":1,"message":"bad"}]}""")!!.ok)
    }
}
