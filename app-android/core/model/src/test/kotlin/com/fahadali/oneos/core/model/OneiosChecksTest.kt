package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hardware checks' reading of each tool's output: what OneiOS's bridgectl,
 * gpuctl, displayctl, brightctl and camctl print (their sources and READMEs
 * there), and what root's `check` verb reports around it.
 */
class OneiosChecksTest {
    private fun check(id: String) = OneiosChecks.byId(id)!!

    private fun ran(id: String, exit: Int, text: String) =
        OneiosChecks.classify(check(id), OneiosChecks.Run(exit = exit, output = text.trimIndent().lines()))

    private fun assertPass(r: OneiosCheckResult, part: String = "") {
        assertEquals(r.toString(), OneiosCheckOutcome.PASS, r.outcome)
        assertTrue("'${r.line}' lacks '$part'", r.line.contains(part))
    }

    private fun assertFail(r: OneiosCheckResult, part: String, hint: String? = null) {
        assertEquals(r.toString(), OneiosCheckOutcome.FAIL, r.outcome)
        assertTrue("'${r.line}' lacks '$part'", r.line.contains(part))
        if (hint != null) assertTrue("'${r.hint}' lacks '$hint'", r.hint.orEmpty().contains(hint))
    }

    @Test
    fun theListNamesEveryPartOnce() {
        assertEquals(OneiosChecks.ALL.size, OneiosChecks.ALL.map { it.id }.toSet().size)
        for (id in listOf("cpu", "gpu", "display", "haptic", "haptic-pattern", "audio", "bt", "brightness", "levels", "als", "camera-list", "camera")) {
            assertTrue(id, OneiosChecks.RUN_ALL.any { it.id == id })
        }
        // The HAL rows are there, marked experimental, and not part of Run all.
        assertTrue(check("camera-hal").experimental && check("camera-hal-list").experimental)
        assertTrue(OneiosChecks.RUN_ALL.none { it.experimental })
        // Every check has a time limit, and what the owner has to know is said for the ones that show, sound or need something.
        assertTrue(OneiosChecks.ALL.all { it.limitSeconds in 5..120 })
        // gpuctl with no argument runs all its steps (nodes, routes, probe, submit, large) from runtime 0.1.5.
        assertEquals(120, check("gpu").limitSeconds)
        for (id in listOf("display", "haptic", "haptic-pattern", "audio", "bt", "levels", "als", "camera", "camera-hal")) assertNotNull(id, check(id).notice)
        assertTrue(check("bt").notice!!.contains("Bluetooth has to be off"))
        assertTrue(check("levels").notice!!.contains("Adaptive brightness has to be off"))
        assertTrue(check("display").notice!!.contains("Colour bars"))
        assertTrue(check("camera").notice!!.contains("camera is used"))
        assertTrue(check("camera").picture && check("camera-hal").picture)
    }

    @Test
    fun rootsAnswerIsRead() {
        val lines = listOf("| host: 8 CPUs, 6 P, 2 E", "|", "| ok", "something else")
        val run = OneiosChecks.parseRun("cpu", listOf("check cpu exit 0"), lines)!!
        assertEquals(0, run.exit)
        assertEquals(listOf("host: 8 CPUs, 6 P, 2 E", "", "ok"), run.output)
        assertEquals("gpuctl", OneiosChecks.parseRun("gpu", listOf("check gpu missing gpuctl"), emptyList())!!.missing)
        assertEquals(30, OneiosChecks.parseRun("levels", listOf("check levels timeout 30"), emptyList())!!.timeoutSeconds)
        // Another check's line, or none, is no result.
        assertNull(OneiosChecks.parseRun("cpu", listOf("check gpu exit 0"), lines))
        assertNull(OneiosChecks.parseRun("cpu", listOf("check cpu exit x"), lines))
        assertNull(OneiosChecks.parseRun("cpu", emptyList(), lines))
    }

    @Test
    fun aMissingToolIsSkippedAndAHungOneFails() {
        val missing = OneiosChecks.classify(check("camera"), OneiosChecks.Run(missing = "camctl"))
        assertEquals(OneiosCheckOutcome.SKIPPED, missing.outcome)
        assertEquals("Not in this runtime: bin/camctl", missing.line)
        val hung = OneiosChecks.classify(check("levels"), OneiosChecks.Run(timeoutSeconds = 30, output = listOf("slider   5% -> wanted 3, the node was written 3")))
        assertFail(hung, "Ended after 30 s", "put back")
        assertTrue(hung.line.contains("slider   5%"))
        assertFail(OneiosChecks.classify(check("gpu"), OneiosChecks.Run()), "No result")
        assertFail(ran("gpu", 137, "/dev/kgsl-3d0            opens"), "signal 9")
    }

    @Test
    fun prefersToolVerdictAndFallsBackGenerically() {
        val withVerdict = OneiosChecks.parseRun(
            "camera",
            listOf(
                "check camera exit 1",
                "verdict camera fail the picture is black: 1280x720 NV12",
                "hint camera The lens is covered, or the stream is not what it says.",
            ),
            listOf("| picture: 1280x720 NV12 (black)"),
        )!!
        val res = OneiosChecks.classify(check("camera"), withVerdict)
        assertFail(res, "the picture is black", "lens is covered")

        assertPass(ran("cpu", 0, "host: 8 CPUs\nok"), "ok")
        assertFail(ran("bt", 1, "the HAL did not become ready (state -1)\nfailed"), "failed: the HAL did not become ready (state -1)", "Bluetooth off")
        assertFail(ran("audio", 2, "unknown command"), "unknown command", "newer runtime")
        assertNull(ran("display", 2, "displayctl: missing").hint)
    }

    @Test
    fun theLogsAreOneText() {
        val cpu = check("cpu")
        val r = OneiosCheckResult(OneiosCheckOutcome.PASS, "host: 8 CPUs")
        val log = OneiosChecks.log(cpu, r, listOf("host: 8 CPUs, 6 P, 2 E", "ok"))
        assertTrue(log.startsWith("== CPU layout (cpu): PASS: host: 8 CPUs\n$ bridgectl cpu   (limit 15 s)\nhost: 8 CPUs, 6 P, 2 E\nok\n"))
        assertTrue(OneiosChecks.log(cpu, null, emptyList()).contains("not run"))
        assertTrue(OneiosChecks.log(cpu, r, listOf("x".repeat(500)), maxChars = 100).contains("(400 more characters)"))
        val all = OneiosChecks.report(
            listOf("OneOS 0.4.75, OneiOS runtime 0.1.0"),
            OneiosChecks.ALL.map { c ->
                when (c.id) {
                    "cpu" -> Triple(c, r, listOf("ok"))
                    "gpu" -> Triple(c, OneiosCheckResult(OneiosCheckOutcome.FAIL, "FAILED at: the device nodes", null), listOf("FAILED at: the device nodes"))
                    "bt" -> Triple(c, OneiosChecks.skipped("Bluetooth is on"), emptyList())
                    else -> Triple(c, null, emptyList())
                }
            },
        )
        assertTrue(all.startsWith("OneiOS hardware checks\nOneOS 0.4.75, OneiOS runtime 0.1.0\n1 passed, 1 failed, 1 skipped, ${OneiosChecks.ALL.size - 3} not run\n"))
        for (c in OneiosChecks.ALL) assertTrue(c.id, all.contains("== ${c.title} (${c.id}): "))
        assertTrue(all.contains("FAIL: FAILED at: the device nodes") && all.contains("SKIPPED: Bluetooth is on"))
    }
}
