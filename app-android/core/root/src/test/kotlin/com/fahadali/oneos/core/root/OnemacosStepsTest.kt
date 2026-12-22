package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** macOS 27's page, OneMacOS: its four steps from root's status and the app's jobs (docs/oneios.md, "OneMacOS"). */
class OnemacosStepsTest {
    private val runtime = OneiosStatus.Runtime("0.1.120", "1", "bin/xnuhost", "1")

    private fun status(
        runtime: OneiosStatus.Runtime? = this.runtime,
        ikernel: Boolean = true,
        engine: OneiosEngine = OneiosEngine.IKERNEL,
        macosRoot: Boolean = false,
        guestOs: String = OneiosStatus.GUEST_OS_IOS,
    ) = OneiosStatus(
        staged = true,
        runtime = runtime,
        engine = engine,
        ikernelAvailable = ikernel,
        ikernelGpuHostAvailable = ikernel,
        macosRootReady = macosRoot,
        guestOs = guestOs,
    )

    private fun states(v: OnemacosSteps.View) = v.steps.map { it.state }

    private val todo = OneiosSteps.State.TODO
    private val done = OneiosSteps.State.DONE
    private val waiting = OneiosSteps.State.WAITING
    private val running = OneiosSteps.State.RUNNING
    private val failed = OneiosSteps.State.FAILED

    @Test
    fun aNewPhoneStartsWithTheRuntime() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(null, null))
        assertEquals(listOf(todo, waiting, waiting, waiting), states(v))
        assertEquals(OnemacosSteps.Id.RUNTIME, v.next)
    }

    @Test
    fun aRuntimeWithoutIkernelAsksForANewerRuntime() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(status(ikernel = false), OneiosEngine.XNU))
        assertEquals(listOf(done, todo, waiting, waiting), states(v))
        assertEquals(OnemacosSteps.Id.IKERNEL, v.next)
        assertTrue(v.step(OnemacosSteps.Id.IKERNEL).line!!.contains("newer runtime"))
    }

    @Test
    fun hostedXnuAsksForIkernelFirst() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(status(engine = OneiosEngine.XNU), OneiosEngine.XNU))
        assertEquals(listOf(done, todo, waiting, waiting), states(v))
        assertEquals(OnemacosSteps.Id.IKERNEL, v.next)
    }

    @Test
    fun ikernelLeadsToTheMacosSetup() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(status(), OneiosEngine.IKERNEL))
        assertEquals(listOf(done, done, todo, waiting), states(v))
        assertEquals(OnemacosSteps.Id.MACOS, v.next)
        assertTrue(v.step(OnemacosSteps.Id.MACOS).line!!.contains("65 GB"))
    }

    @Test
    fun theSetupShowsRootsStepWhileItRuns() {
        val v = OnemacosSteps.of(
            OnemacosSteps.Input(
                status(), OneiosEngine.IKERNEL, running = OneiosFlow.Job.PREPARE_MACOS,
                message = "download macOS 27.2.1 (26B131) IPSW members",
            ),
        )
        assertEquals(running, v.step(OnemacosSteps.Id.MACOS).state)
        assertEquals("download macOS 27.2.1 (26B131) IPSW members", v.step(OnemacosSteps.Id.MACOS).progress?.phase)
        assertNull(v.next)
    }

    @Test
    fun aFailedSetupShowsItsReasonAndCanRunAgain() {
        val v = OnemacosSteps.of(
            OnemacosSteps.Input(
                status(), OneiosEngine.IKERNEL, last = OneiosFlow.Job.PREPARE_MACOS,
                failure = "/data has 20000000 KB free, less than 65 GB needed",
            ),
        )
        assertEquals(failed, v.step(OnemacosSteps.Id.MACOS).state)
        assertEquals(OnemacosSteps.Id.MACOS, v.next)
        assertTrue(v.step(OnemacosSteps.Id.MACOS).reason!!.contains("65 GB"))
    }

    @Test
    fun aReadyRootAsksToUseMacosForTheNextSwitch() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(status(macosRoot = true), OneiosEngine.IKERNEL))
        assertEquals(listOf(done, done, done, todo), states(v))
        assertEquals(OnemacosSteps.Id.SELECT, v.next)
    }

    @Test
    fun everyStepDoneLeavesTheSwitch() {
        val v = OnemacosSteps.of(
            OnemacosSteps.Input(status(macosRoot = true, guestOs = OneiosStatus.GUEST_OS_MACOS), OneiosEngine.IKERNEL),
        )
        assertEquals(listOf(done, done, done, done), states(v))
        assertNull(v.next)
        assertTrue(v.done)
    }

    @Test
    fun aRuntimeDownloadRunsOnTheFirstStep() {
        val v = OnemacosSteps.of(OnemacosSteps.Input(null, null, running = OneiosFlow.Job.DOWNLOAD_RUNTIME, message = "Downloading"))
        assertEquals(running, v.step(OnemacosSteps.Id.RUNTIME).state)
        assertNull(v.next)
    }
}
