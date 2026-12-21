package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosFix
import com.fahadali.oneos.core.model.OneiosKind
import com.fahadali.oneos.core.model.OneiosPart
import com.fahadali.oneos.core.model.OneiosPlain
import com.fahadali.oneos.core.model.OneiosStaged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The iOS flow's screens (docs/oneios.md, "In the app") from root's `status`: the steps and their
 * marks, each package's check, the one next action, and every refusal the scripts can print in plain
 * words. Pure Kotlin on the scripts' text and on status lines: no shell and no tool runs here, so it
 * runs as it is on Linux and macOS.
 */
class OneiosFlowTest {
    private fun status(vararg lines: String) = OneiosStatus.parse(lines.toList())

    private val runtime = "runtime 0.1.6 1 bin/xnuhost 1 0"
    private val image = "image 1 27.0.1 24A446 17900000000"

    private fun flow(
        st: OneiosStatus?,
        running: OneiosFlow.Job? = null,
        last: OneiosFlow.Job? = null,
        failure: String? = null,
        offered: Boolean? = true,
        runtimeRecord: OneiosStaged? = null,
        imageRecord: OneiosStaged? = null,
    ) = OneiosFlow.of(OneiosFlow.Input(st, offered, running, last, failure, runtimeRecord, imageRecord))

    private fun marks(v: OneiosFlow.View) = v.rows.map { it.mark }

    // --- Every refusal of the scripts has plain words ----------------------------------

    /** `refuse "..."` of a script, its shell expansions filled in with values like the phone's. */
    private fun refusals(text: String): List<String> {
        val samples = mapOf(
            "STAGE" to "/data/local/tmp/oneios", "S" to "/data/local/tmp/oneios", "f" to "oneios_switch.sh", "name" to "bin/xnuhost",
            "path" to "os.img", "R_VERSION" to "0.1.6", "R_ABI" to "2", "ABI" to "1", "R_XNUHOST" to "bin/xnuhost", "R_FORMATS" to "1",
            "I_FORMAT" to "2", "CAP" to "12", "P_MODEL" to "SM-S918B", "P_DEVICE" to "dm3q", "P_SOC" to "SM8550", "BB" to "/data/adb/ksu/bin/busybox",
            "xnuhost" to "bin/xnuhost", "got" to "3", "files" to "21", "onDisk" to "4", "man" to "manifest.json", "n" to "/data/local/tmp/oneios/image.new",
            "d" to "/data/local/tmp/oneios/image.new/overlay", "to" to "/data/local/tmp/oneios/oneios_switch.sh", "op" to "812", "old" to "901 ",
            "left" to "/data/local/tmp/oneios/x ", "extra" to "x ", "bad" to "3: x", "missing" to " nsenter", "a" to "nsenter", "m" to "/proc/1/mountinfo",
            "SESSION" to "/data/local/tmp/oneios/session", "CTL" to "/data/local/tmp/oneios/control", "SELF_NS" to "mnt:[1]", "INIT_NS" to "mnt:[2]",
            "2" to "9", "why" to "",
            // The FairPlay, Apple ID shim and SAPD pieces: what the placing verbs' refusals call themselves.
            "tp_what" to "the runtime add-on",
        )
        val out = mutableListOf<String>()
        for (m in Regex("""refuse "([^"]*(?:"[^"]*"\)[^"]*)?)"""").findAll(text)) {
            var t = m.groupValues[1]
            if (t == "\$*" || t == "\$why") continue
            t = t.replace(Regex("""\$\(\(BTEMP / 10\)\)"""), "44")
                .replace(Regex("""\$\(cat "\${'$'}CTL/state"\)"""), "running")
                .replace(Regex("""\$\(printf .*"""), "x")
                .replace(Regex("""\$\{f##\*/\}"""), "os.img")
                .replace(Regex("""\$\{to%/\*\}"""), "/data/local/tmp/oneios")
                .replace(Regex("""\$\{([A-Za-z_0-9]+)(:-[^}]*)?\}""")) { samples[it.groupValues[1]] ?: "x" }
            // ikernel_bins_ok reports the actual path for both missing and mismatched executables.
            val variants = if ("\$ik_bin" in t) {
                listOf("bin/ikernel", "bin/ikernel-gpuhost").map { t.replace("\$ik_bin", it) }
            } else listOf(t)
            for (variant in variants) for (kind in listOf("runtime", "image")) {
                out += variant.replace("\$kind", kind).replace(Regex("""\$([A-Za-z_][A-Za-z_0-9]*|[0-9])""")) { samples[it.groupValues[1]] ?: "x" }
            }
        }
        return out.distinct()
    }

    /** Lines that are generic by design: the test root's, the shell's argument check, a read that failed. */
    private val generic = Regex("""^(test root|could not read|could not make|ONEIOS_TEST_ROOT)""")

    @Test
    fun everyRefusalOfTheRootScriptHasPlainWords() {
        val root = File(Shipped.fullAssets, OneiosRoot.ASSET).readText()
        // The hardware checks' refusals are their own screen's (OneiosChecks), not this flow's; so are the switches' (conf,
        // just before them: the Switches screen shows root's words as they are).
        val rootFlow = root.substringBefore("# --- xnuhost's switches").also { assertTrue(it.length < root.substringBefore("# --- Hardware checks").length) }
        val launcher = Regex("""@@REFUSED ([^"]*)"""").findAll(OneiosRoot.TEMPLATE).map { it.groupValues[1].replace("\$S", "/data/local/tmp/oneios").replace("\$m", "/proc/1/mountinfo") }.toList()
        val all = refusals(rootFlow) + launcher
        assertTrue("found only ${all.size} refusals", all.size > 40)
        for (p in all) {
            for (kind in listOf(null, OneiosKind.RUNTIME, OneiosKind.IMAGE)) {
                val m = OneiosPlain.refused(p, kind)
                assertTrue("$p: title '${m.title}'", m.title.length <= OneiosPlain.MAX_TITLE)
                assertTrue("$p: line '${m.line}'", m.line.length <= OneiosPlain.MAX_LINE)
                if (!generic.containsMatchIn(p)) assertNotEquals("no plain words for: $p", "Couldn't finish", m.title)
                assertEquals(p.trim(), m.detail)
            }
        }
    }

    // --- The steps -----------------------------------------------------------------------

    @Test
    fun aPhoneWithNoStageStartsWithTheRuntime() {
        val v = flow(status("stage none"))
        assertEquals(OneiosFlow.Mark.DONE, v.mark(OneiosFlow.Step.PHONE))
        assertEquals(OneiosFlow.Mark.NEXT, v.mark(OneiosFlow.Step.RUNTIME))
        assertEquals(OneiosFlow.Mark.PENDING, v.mark(OneiosFlow.Step.IMAGE))
        assertEquals(OneiosFlow.Next.GET_RUNTIME, v.next)
        assertEquals(OneiosFlow.Step.RUNTIME, v.current)
        assertEquals(OneiosFlow.Step.IMAGE, v.then)
        assertTrue(v.problem!!.isNextStep)
        assertEquals(OneiosFlow.Check.NOT_STAGED, v.runtime)
        assertFalse(v.ready)
    }

    @Test
    fun beforeRootAnsweredTheFirstStepRuns() {
        val v = flow(null, running = OneiosFlow.Job.CHECK)
        assertEquals(OneiosFlow.Mark.RUNNING, v.mark(OneiosFlow.Step.PHONE))
        assertEquals(OneiosFlow.Next.WAIT, v.next)
        val failed = flow(null, last = OneiosFlow.Job.CHECK, failure = "root did not answer in time")
        assertEquals(OneiosFlow.Mark.FAILED, failed.mark(OneiosFlow.Step.PHONE))
        assertEquals("Allow root access", failed.problem!!.title)
        assertEquals(OneiosFlow.Next.CHECK_AGAIN, failed.next)
        // Not the S24 Ultra: warned, and the setup flows as usual (the owner, 2026-11-16).
        assertEquals(OneiosFlow.Next.CHECK_AGAIN, flow(null, offered = false).next)
        assertEquals(OneiosFlow.Mark.DONE, flow(null, offered = false).mark(OneiosFlow.Step.PHONE))
    }

    /** The phone row names the Galaxy A56 (offered, untested there); the S24 Ultra's row is as before. */
    @Test
    fun thePhoneRowNamesAnOfferedPhoneThatIsNotTheTestedOne() {
        val st = status("stage none")
        assertEquals("Galaxy S24 Ultra · root allowed", flow(st).row(OneiosFlow.Step.PHONE).line)
        val a56 = OneiosFlow.of(OneiosFlow.Input(st, true, phone = "Galaxy A56, iOS 16.5, untested there"))
        assertEquals("Galaxy A56, iOS 16.5, untested there · root allowed", a56.row(OneiosFlow.Step.PHONE).line)
        assertEquals(OneiosFlow.Mark.DONE, a56.mark(OneiosFlow.Step.PHONE))
        // Everything else of the flow is the S24 Ultra's.
        assertEquals(flow(st).rows.drop(1), a56.rows.drop(1))
        assertEquals(flow(st).next, a56.next)
    }

    @Test
    fun aRuntimeAloneAsksForTheImageSet() {
        val st = status("stage present", runtime, "image none", "session none never", "outcome none",
            "ready 0 no iOS image set is staged: import the one you built with OneiOS's scripts in the OneOS app")
        val record = OneiosStaged(OneiosKind.RUNTIME, "0.1.6", null, 12, 12_000_000, 1)
        val v = flow(st, runtimeRecord = record)
        assertEquals(listOf(OneiosFlow.Mark.DONE, OneiosFlow.Mark.DONE, OneiosFlow.Mark.NEXT, OneiosFlow.Mark.PENDING, OneiosFlow.Mark.PENDING), marks(v))
        assertEquals(OneiosFlow.Next.IMPORT_IMAGE, v.next)
        // The image refusal comes after the runtime's checks: the runtime passed them.
        assertEquals(OneiosFlow.Check.PASSED, v.runtime)
        assertEquals(OneiosFlow.Check.NOT_STAGED, v.image)
        assertEquals("Version 0.1.6 · 12 files, 12 MB · every file as staged", v.runtimeLine)
        // The app's record of another version is not shown.
        assertEquals("Version 0.1.6 · every file as staged", flow(st, runtimeRecord = record.copy(version = "0.1.5")).runtimeLine)
    }

    @Test
    fun bothStagedAndThePreflightPassedIsReady() {
        val st = status("stage present", runtime, image, "session none returned", "outcome inplace 1763000000", "ready 1")
        val v = flow(st)
        assertTrue(marks(v).all { it == OneiosFlow.Mark.DONE })
        assertEquals(OneiosFlow.Next.SWITCH, v.next)
        assertTrue(v.ready)
        assertNull(v.current)
        assertNull(v.problem)
        assertEquals(OneiosFlow.Check.PASSED, v.image)
        assertEquals("iOS 27.0.1 (24A446) · 17.9 GB · every file as staged", v.imageLine)
        assertEquals("Kept from earlier sessions", v.dataLine)
        assertEquals("Back in One UI without a restart", OneiosFlow.lastReturn(st)!!.title)
    }

    @Test
    fun aPhoneStateRefusalMeansBothPackagesPassed() {
        val st = status("stage present", runtime, image, "session none never", "outcome none", "ready 0 battery at 12% and not charging")
        val v = flow(st)
        assertEquals(OneiosFlow.Check.PASSED, v.runtime)
        assertEquals(OneiosFlow.Check.PASSED, v.image)
        assertEquals(OneiosFlow.Mark.FAILED, v.mark(OneiosFlow.Step.READY))
        assertEquals("Charge your phone", v.problem!!.title)
        assertEquals(OneiosFlow.Next.CHECK_AGAIN, v.next)
        assertFalse(v.ready)
        assertEquals("New: made at the first switch", v.dataLine)
        assertTrue(OneiosFlow.dataNew(st))
    }

    @Test
    fun aChangedImageFailsItsStepAndAsksForItAgain() {
        val st = status("stage present", runtime, image, "session none returned", "outcome none",
            "ready 0 image/os.img changed since it was staged: stage the image again")
        val v = flow(st)
        assertEquals(OneiosFlow.Check.PASSED, v.runtime)
        assertEquals(OneiosFlow.Check.FAILED, v.image)
        assertEquals(OneiosFlow.Mark.FAILED, v.mark(OneiosFlow.Step.IMAGE))
        assertEquals(OneiosFlow.Mark.PENDING, v.mark(OneiosFlow.Step.READY))
        assertEquals(OneiosFlow.Next.IMPORT_IMAGE, v.next)
        assertEquals("iOS 27.0.1 (24A446) · 17.9 GB · check failed", v.imageLine)
    }

    @Test
    fun aPlaceholderRuntimeFailsTheRuntimeStepAndLeavesTheImageUnchecked() {
        val st = status("stage present", "runtime 0.1.0 1 bin/xnuhost 1 1", image, "session none never", "outcome none",
            "ready 0 the runtime 0.1.0 carries a placeholder instead of xnuhost (OneiOS has not built xnuhost yet): it cannot start iOS")
        val v = flow(st)
        assertEquals(OneiosFlow.Check.FAILED, v.runtime)
        assertEquals(OneiosFlow.Check.NOT_CHECKED, v.image)
        assertEquals(OneiosFlow.Mark.FAILED, v.mark(OneiosFlow.Step.RUNTIME))
        assertEquals(OneiosFlow.Next.GET_RUNTIME, v.next)
        assertEquals("Version 0.1.0 · placeholder, can't start iOS", v.runtimeLine)
    }

    @Test
    fun anOpenSessionsOnlyActionIsBackToOneUi() {
        val st = status("stage present", runtime, image, "session open running", "outcome none",
            "ready 0 an iOS session of this boot is still open (running): restart the phone first")
        val v = flow(st)
        assertFalse(st.sessionReturning)
        assertEquals(OneiosFlow.Next.BACK_TO_ONE_UI, v.next)
        assertEquals(OneiosFix.BACK_TO_ONE_UI, v.problem!!.fix)
        assertFalse(v.ready)
    }

    @Test
    fun aFinishingReturnAsksToCheckAgainNotBackToOneUi() {
        val st = status("stage present", runtime, image, "session open returning", "outcome none",
            "ready 0 returning to One UI is still finishing: wait a moment and check again")
        val v = flow(st)
        assertTrue(st.sessionOpen)
        assertTrue(st.sessionReturning)
        assertEquals(OneiosFlow.Next.CHECK_AGAIN, v.next)
        assertEquals("Finishing return to One UI", v.problem!!.title)
        assertEquals(OneiosFix.CHECK_AGAIN, v.problem.fix)
        assertFalse(v.ready)
    }

    @Test
    fun aJobShowsOnItsStepAndItsFailureStaysThere() {
        val st = status("stage present", runtime, "image none", "session none never", "outcome none",
            "ready 0 no iOS image set is staged: import the one you built with OneiOS's scripts in the OneOS app")
        val importing = flow(st, running = OneiosFlow.Job.IMPORT_IMAGE)
        assertEquals(OneiosFlow.Mark.RUNNING, importing.mark(OneiosFlow.Step.IMAGE))
        assertEquals(OneiosFlow.Next.WAIT, importing.next)
        val failed = flow(st, last = OneiosFlow.Job.IMPORT_IMAGE, failure = "os.img did not arrive intact (SHA-256 differs)")
        assertEquals(OneiosFlow.Mark.FAILED, failed.mark(OneiosFlow.Step.IMAGE))
        assertEquals("The iOS image set is damaged", failed.problem!!.title)
        assertEquals(OneiosFlow.Next.IMPORT_IMAGE, failed.next)
        // A download that lost its connection: download again, the runtime's step.
        val none = status("stage none")
        val offline = flow(none, last = OneiosFlow.Job.DOWNLOAD_RUNTIME, failure = "No connection to GitHub (timeout).")
        assertEquals(OneiosFlow.Mark.FAILED, offline.mark(OneiosFlow.Step.RUNTIME))
        assertEquals(OneiosFlow.Next.DOWNLOAD_RUNTIME, offline.next)
    }

    @Test
    fun nativeUpdateCanRefreshOldRuntimeAndNeverReplacesTheHostedImage() {
        val update = OneiosNativeUpdate()
        val old = status("stage present", runtime, "image 1 27.2.1 24B156 12345", "engine ikernel 1 1", "native runtime", "ready 1")
        val eligible = old.copy(nativeBuild = "24B156")
        val installed = old.copy(nativeBuild = "24C69")
        val steps = mutableListOf<String>()
        val install = {
            steps += "install"
            listOf("native 24C69")
        }
        assertTrue(old.canUpdateNative)
        assertTrue(eligible.canUpdateNative)
        assertFalse(old.copy(sessionOpen = true).canUpdateNative)
        assertFalse(old.copy(checking = true).canUpdateNative)
        assertFalse(old.copy(ikernelGpuHostAvailable = false).canUpdateNative)
        assertFalse(installed.canUpdateNative)
        assertEquals("27.3", installed.bootVersion)
        assertEquals("24B156", installed.image?.build)
        assertTrue(installed.hostedOlderThanNative)
        assertFalse(installed.nativeOlderThanHosted)
        assertEquals("27.3", installed.nativeVersion)
        assertEquals("27.2.1", installed.copy(engine = com.fahadali.oneos.core.model.OneiosEngine.XNU).bootVersion)
        val aligned = installed.copy(image = OneiosStatus.Image("1", "27.3", "24C69", 12345))
        assertFalse(aligned.hostedOlderThanNative)
        assertFalse(aligned.nativeOlderThanHosted)
        val nativeBehind = aligned.copy(nativeBuild = "24B156")
        assertTrue(nativeBehind.nativeOlderThanHosted)
        assertTrue(nativeBehind.canUpdateNative)
        assertEquals("27.2.1", nativeBehind.bootVersion)
        assertEquals("27.3", nativeBehind.copy(engine = com.fahadali.oneos.core.model.OneiosEngine.XNU).bootVersion)
        assertNull(status("native 24C69", "native 24B156").nativeBuild)
        assertNull(status("native unknown").nativeBuild)
        assertTrue(runCatching { update.install(old, { old }, install) }.isFailure)
        assertTrue(runCatching { update.install(eligible, { error("unneeded") }, { emptyList() }) }.isFailure)
        update.install(old, { steps += it; eligible }, install)
        assertEquals(listOf("0.1.6", "install"), steps)
        update.install(old, { installed }, install)
        assertEquals(listOf("0.1.6", "install"), steps)
        assertTrue(runCatching { update.install(old, { eligible.copy(sessionOpen = true) }, install) }.isFailure)
    }

    @Test
    fun onlyAPhoneWithNoIosIsOfferedTheLatestFirst() {
        val fresh = status("stage present", "engine xnu 0 0", "session none never", "outcome none", "ready 0 nothing yet")
        assertTrue(OneiosNativeUpdate.offerLatest(fresh))
        assertTrue(OneiosNativeUpdate.offerLatest(status("stage none")))
        assertFalse(OneiosNativeUpdate.offerLatest(null))
        assertFalse(OneiosNativeUpdate.offerLatest(fresh.copy(checking = true)))
        assertFalse(OneiosNativeUpdate.offerLatest(fresh.copy(sessionState = "returned")))
        assertFalse(OneiosNativeUpdate.offerLatest(fresh.copy(lastReturn = "inplace")))
        val image = status("stage present", runtime, "image 1 27.2.1 24B156 12345", "engine ikernel 1 1", "native unprepared", "ready 1")
        assertFalse(OneiosNativeUpdate.offerLatest(image))
        // The pick starts the update only when the image is made and iKernel is on, and only when it was picked.
        assertTrue(OneiosNativeUpdate.startLatest(true, image))
        assertFalse(OneiosNativeUpdate.startLatest(false, image))
        assertFalse(OneiosNativeUpdate.startLatest(true, image.copy(engine = com.fahadali.oneos.core.model.OneiosEngine.XNU)))
        assertFalse(OneiosNativeUpdate.startLatest(true, image.copy(nativeBuild = "24C69")))
        assertEquals(21_474_836_480L, OneiosNativeUpdate.freed(listOf("native-old-freed 21474836480")))
        assertNull(OneiosNativeUpdate.freed(emptyList()))
        assertTrue(status("native 24C69", "native-old 1").nativeOldCopy)
        assertFalse(status("native 24C69").nativeOldCopy)
    }

    @Test
    fun nativeUpdateRefreshesMissingCompanionAndRechecksBeforeMigration() {
        val update = OneiosNativeUpdate()
        val partial = status("stage present", runtime, "image 1 27.2.1 24B156 12345", "engine ikernel 1 1",
            "native 24B156", "native-companion missing", "ready 1")
        assertTrue(partial.canUpdateNative && partial.needsNativeRuntime)
        val steps = mutableListOf<String>()
        val refusal = runCatching {
            update.install(partial, { partial }, { error("must not enter migration") })
        }.exceptionOrNull()
        assertTrue(refusal?.message.orEmpty().contains("companion kit"))
        val complete = partial.copy(nativeCompanionMissing = false)
        update.install(partial, { steps += it; complete }, { steps += "migrate"; listOf("native 24C69") })
        assertEquals(listOf("0.1.6", "migrate"), steps)
        update.install(complete, { error("already complete") }, { listOf("native 24C69") })
        assertFalse(partial.copy(nativeBuild = "24C69").needsNativeRuntime)
    }

    @Test
    fun bootOfferNeedsSuccessfulUpdateAndAnIndependentReadyStatusAndAppearsOnce() {
        val update = OneiosNativeUpdate()
        val job = OneiosFlow.Job.UPDATE_IKERNEL
        val st = status("stage present", runtime, "image 1 27.2.1 24B156 12345", "engine ikernel 1 1", "native 24C69", "ready 1")
        assertTrue(flow(st, last = job).ready)
        assertFalse(flow(st, last = job, failure = "failed").ready)
        assertEquals(OneiosFlow.Next.WAIT, flow(st, running = job).next)
        update.completed(OneiosFlow.Job.CHECK, true, st)
        assertFalse(update.takePrompt(st, true))
        update.completed(job, false, st)
        assertFalse(update.takePrompt(st, true))
        for (bad in listOf(null, st.copy(ready = false), st.copy(nativeBuild = "24B156"), st.copy(sessionOpen = true))) {
            update.completed(job, true, bad)
            assertFalse(update.takePrompt(st, true))
        }
        update.completed(job, true, st)
        assertFalse(update.takePrompt(st, false))
        update.completed(OneiosFlow.Job.CHECK, true, st)
        assertTrue(update.takePrompt(st, true))
        assertFalse(update.takePrompt(st, true))
    }

    @Test
    fun incompleteNativeRootOffersARealRepairAndKeepsAnyFailure() {
        val why = "incomplete iKernel root /data/local/tmp/oneios/ikernel-root: dyld_shared_cache_arm64e missing"
        fun native(session: String, ready: String) = status(
            "stage present", runtime, "image 1 27.2.1 24B156 12345", "engine ikernel 1 1", session, ready,
        )
        val st = native("session none never", "ready 0 $why")
        val v = flow(st)
        assertEquals(OneiosFlow.Next.REPAIR_IKERNEL, v.next)
        assertEquals("Repair iKernel", v.problem!!.fixLabel)
        assertEquals(why, v.problem!!.detail)
        val missing = native("session none never", "ready 0 iKernel root is still missing after preparation")
        assertEquals(OneiosFlow.Next.RUNTIME_ENGINE, flow(missing).next)
        val job = OneiosFlow.Job.REPAIR_IKERNEL
        val busy = flow(st, running = job)
        assertEquals(OneiosFlow.Next.WAIT, busy.next)
        assertEquals(OneiosFlow.Mark.RUNNING, busy.mark(OneiosFlow.Step.READY))
        assertEquals(OneiosFlow.Next.BACK_TO_ONE_UI, flow(native("session open running", "ready 0 $why")).next)

        val ready = native("session none never", "ready 1")
        val refusal = "iKernel repair (restore): $why. This repair restores the dyld cache only"
        val failed = flow(ready, last = job, failure = refusal)
        assertFalse(failed.ready)
        assertEquals(OneiosFlow.Mark.FAILED, failed.mark(OneiosFlow.Step.READY))
        assertEquals(OneiosFlow.Next.RUNTIME_ENGINE, failed.next)
        assertEquals(refusal, failed.problem!!.detail)
        val old = flow(st, last = job, failure = "iKernel repair (restore): error: unexpected argument '--repair' found")
        assertEquals(OneiosFlow.Next.GET_RUNTIME, old.next)
        val lowSpace = flow(st, last = job, failure = "iKernel repair (restore): iKernel needs 10 GiB free on /data (7 GiB available)")
        assertEquals("Not enough space for iKernel", lowSpace.problem!!.title)
        assertEquals(OneiosFlow.Next.SWITCH, flow(ready, last = job).next)
    }

    @Test
    fun aRefusedSwitchIsTheLastChecksFailure() {
        val st = status("stage present", runtime, image, "session none returned", "outcome none", "ready 1")
        val v = flow(st, last = OneiosFlow.Job.SWITCH, failure = "battery too warm (44 C)")
        assertEquals(OneiosFlow.Mark.FAILED, v.mark(OneiosFlow.Step.READY))
        assertEquals("Your phone is too warm", v.problem!!.title)
        // A check that failed itself: the stage shown is the last answer, so no Switch is offered.
        val stale = flow(st, last = OneiosFlow.Job.CHECK, failure = "root did not answer in time")
        assertEquals(OneiosFlow.Mark.FAILED, stale.mark(OneiosFlow.Step.PHONE))
        assertEquals(OneiosFlow.Next.CHECK_AGAIN, stale.next)
        assertFalse(stale.ready)
    }

    @Test
    fun howTheLastSessionCameBack() {
        assertNull(OneiosFlow.lastReturn(status("stage present", "outcome none")))
        assertEquals("Back in One UI by a restart", OneiosFlow.lastReturn(status("outcome reboot 1763000000"))!!.title)
        val failsafe = OneiosFlow.lastReturn(status("outcome failsafe 1763000000 Gate A: vold changed"))!!
        assertEquals("Back in One UI by the failsafe", failsafe.title)
        assertTrue(failsafe.line, failsafe.line.endsWith("Gate A: vold changed"))
        assertEquals(OneiosFix.SESSION_LOGS, failsafe.fix)
    }

    /**
     * Root's status as it comes (OneiosStatus.partial): nothing before `outcome`, the stage with `checking` once only
     * the preflight's `ready` is left, nothing once it came; and while it checks, no refusal, the stage's steps done and
     * the last check running.
     */
    @Test
    fun theStageShowsWhileTheLastCheckStillRuns() {
        val head = listOf("stage present", "runtime 0.1.14 1 bin/xnuhost 1 0", "image 1 27.0.1 24A446 17900000000")
        val tail = listOf("kernel runtime none none", "kernel image none", "kb none 0", "session none never", "outcome none")
        assertNull(OneiosStatus.partial(head))
        val st = OneiosStatus.partial(head + tail)!!
        assertTrue(st.checking)
        assertEquals("0.1.14", st.runtime!!.version)
        assertNull(OneiosStatus.partial(head + tail + "ready 1"))
        assertFalse(OneiosStatus.parse(head + tail + "ready 1").checking)
        assertNull(OneiosStatus.partial(listOf("stage none")))

        val v = flow(st, running = OneiosFlow.Job.CHECK)
        assertNull(v.problem)
        assertEquals(OneiosFlow.Mark.DONE, v.mark(OneiosFlow.Step.PHONE))
        assertEquals(OneiosFlow.Mark.DONE, v.mark(OneiosFlow.Step.RUNTIME))
        assertEquals(OneiosFlow.Mark.DONE, v.mark(OneiosFlow.Step.IMAGE))
        assertEquals(OneiosFlow.Mark.RUNNING, v.mark(OneiosFlow.Step.READY))
        assertEquals(OneiosFlow.Next.WAIT, v.next)
    }

    @Test
    fun macosGuestIsReadyWithoutHostedImageWhileIosDefaultStillRequiresImage() {
        val macosSt = status(
            "stage present",
            runtime,
            "image none",
            "engine ikernel 1 1",
            "macos-root ready",
            "guest-os macos",
            "session none never",
            "outcome none",
            "ready 1",
        )
        assertTrue(macosSt.macosRootReady)
        assertEquals(OneiosStatus.GUEST_OS_MACOS, macosSt.guestOs)
        assertTrue(macosSt.macosGuestActive)
        val macosFlow = flow(macosSt)
        assertTrue(macosFlow.ready)
        assertEquals(OneiosFlow.Next.SWITCH, macosFlow.next)

        // Default iOS still requires an image set even if macos-root is ready.
        val iosSt = macosSt.copy(guestOs = OneiosStatus.GUEST_OS_IOS, ready = false, notReady = "no iOS image set is staged")
        assertFalse(iosSt.macosGuestActive)
        val iosFlow = flow(iosSt)
        assertFalse(iosFlow.ready)
        assertEquals(OneiosFlow.Next.IMPORT_IMAGE, iosFlow.next)
    }
}
