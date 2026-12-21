package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The live-fix files guest_agent.sh writes for the guest app (docs/guest-live-spec.md 3.6 and 6). */
class LiveAgentTest {
    @Test
    fun statusLines() {
        val s = LiveScopes.SYSTEMUI
        assertNull(LiveAgent.parseStatus(null))
        assertNull(LiveAgent.parseStatus("  "))
        assertEquals(LiveAgent.FixStatus.Checking, LiveAgent.parseStatus("checking"))
        assertEquals(LiveAgent.FixStatus.Planned(9, 2, 1, s), LiveAgent.parseStatus("planned 9 2 1 systemui\n"))
        assertEquals(LiveAgent.FixStatus.Planned(9, 0, 3, LiveScopes.NONE), LiveAgent.parseStatus("planned 9 0 3 none"))
        assertEquals(LiveAgent.FixStatus.Staging, LiveAgent.parseStatus("staging"))
        assertEquals(LiveAgent.FixStatus.Applying(1, 3), LiveAgent.parseStatus("applying 1/3"))
        assertEquals(LiveAgent.FixStatus.Working, LiveAgent.parseStatus("applying 4/3"))
        assertEquals(LiveAgent.FixStatus.Restarting(LiveScopes.app(listOf("com.android.settings"))), LiveAgent.parseStatus("restarting app:com.android.settings"))
        assertEquals(LiveAgent.FixStatus.Watching(45, s), LiveAgent.parseStatus("watching 45 systemui"))
        assertEquals(LiveAgent.FixStatus.Done(9, LiveScopes.SOFT), LiveAgent.parseStatus("done 9 soft"))
        assertEquals(LiveAgent.FixStatus.Undone("SystemUI stopped twice"), LiveAgent.parseStatus("undone: SystemUI stopped twice"))
        assertEquals(LiveAgent.FixStatus.Failed("battery below 20 %"), LiveAgent.parseStatus("failed: battery below 20 %"))
        assertEquals(LiveAgent.FixStatus.Failed("no reason given"), LiveAgent.parseStatus("failed"))
        // A newer agent's words, and an unknown scope (never shown as live).
        assertEquals(LiveAgent.FixStatus.Working, LiveAgent.parseStatus("verifying 3"))
        assertEquals(LiveAgent.FixStatus.Restarting(LiveScopes.NEXT), LiveAgent.parseStatus("restarting everything"))
        assertTrue(LiveAgent.parseStatus("done 9 soft")!!.finished)
        assertFalse(LiveAgent.parseStatus("watching 3 soft")!!.finished)
    }

    @Test
    fun planSummary() {
        val notes = java.util.Base64.getEncoder().encodeToString("Moto: fingerprint".toByteArray())
        val text = """
            S 9 testing $notes
            A systemui 2 2
            F helloui17 SystemUI_patched.apk systemui
            F scripts guest_manager.apk app:com.fahadali.oneos.guest
            N services_patched.jar next it is only read at the start
            N oneos_switch.sh next it never changes while the system runs
            O prop systemui
            garbage
        """.trimIndent()
        val p = LiveAgent.parsePlan(text)!!
        assertEquals(9L, p.serial)
        assertEquals("testing", p.channel)
        assertEquals("Moto: fingerprint", p.notes)
        assertEquals(LiveScopes.SYSTEMUI, p.scope)
        assertEquals(listOf("SystemUI_patched.apk", "guest_manager.apk"), p.files.map { it.name })
        assertEquals(LiveScopes.app(listOf(LiveScopes.GUEST_APP_PKG)), p.files[1].scope)
        assertEquals(LiveAgent.PlanSummary.Next("services_patched.jar", "it is only read at the start"), p.next[0])
        assertEquals(listOf(LiveAgent.PlanSummary.Op("prop", LiveScopes.SYSTEMUI)), p.ops)
        assertNull(LiveAgent.parsePlan("A none 0 0"))
        assertNull(LiveAgent.parsePlan("S 9 stable x"))
        assertNull(LiveAgent.parsePlan(null))
    }

    @Test
    fun theCliPlanReadsAsTheSummary() {
        // The agent keeps S, A, N and O lines and cuts F to its first three fields: what the CLI prints must still read.
        val cli = listOf(
            "S 8 stable eA==",
            "A soft 1 0",
            "F scripts guest_start.sh ${"a".repeat(64)} soft copy /data/local/tmp/oneos/data/guest_start.sh",
        )
        val ui = cli.map { l -> if (l.startsWith("F ")) l.split(' ').let { "F ${it[1]} ${it[2]} ${it[4]}" } else l }
        val p = LiveAgent.parsePlan(ui.joinToString("\n"))!!
        assertEquals(LiveScopes.SOFT, p.files.single().scope)
        assertEquals("x", p.notes)
    }

    @Test
    fun aFileBoundInSeveralPlacesIsOneFile() {
        // The CLI writes one F line per mount point (SystemUI under /system_ext and /system/system_ext); the A line
        // counts files, and so does the summary.
        val sha = "b".repeat(64)
        val cli = listOf(
            "S 10 stable eA==",
            "A systemui 2 0",
            "F helloui17 SystemUIMoto_patched.apk $sha systemui bind /data/local/tmp/oneos/rootfs/system/system_ext/priv-app/SystemUI/SystemUI.apk",
            "F helloui17 SystemUIMoto_patched.apk $sha systemui bind /data/local/tmp/oneos/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk",
            "F scripts guest_manager.apk ${"c".repeat(64)} app:com.fahadali.oneos.guest copy /data/local/tmp/oneos/oem/app/OneOSGuest/OneOSGuest.apk",
        )
        val ui = cli.map { l -> if (l.startsWith("F ")) l.split(' ').let { "F ${it[1]} ${it[2]} ${it[4]}" } else l }
        // fix.plan as an agent that keeps every point's line writes it (this agent writes one per file).
        val p = LiveAgent.parsePlan(ui.joinToString("\n"))!!
        assertEquals(listOf("SystemUIMoto_patched.apk", "guest_manager.apk"), p.files.map { it.name })
        assertEquals(LiveScopes.SYSTEMUI, p.files[0].scope)
        // The same name in another list is another file.
        val two = LiveAgent.parsePlan("S 10 stable eA==\nA soft 2 0\nF scripts x.sh soft\nF set1 x.sh soft")!!
        assertEquals(2, two.files.size)
    }

    @Test
    fun liveFile() {
        assertEquals(LiveAgent.Live(9, LiveScopes.SYSTEMUI, 1766235700, true), LiveAgent.parseLive("serial=9 scope=systemui at=1766235700 state=ok\n"))
        assertEquals(false, LiveAgent.parseLive("serial=9 scope=soft at=1 state=watching")!!.healthy)
        assertNull(LiveAgent.parseLive("serial=0 scope=soft"))
        assertNull(LiveAgent.parseLive("scope=soft"))
        assertNull(LiveAgent.parseLive(null))
    }

    @Test
    fun requestNames() {
        assertEquals("in-${"a".repeat(64)}", LiveAgent.fileIn("a".repeat(64)))
        try {
            LiveAgent.fileIn("../x")
            fail()
        } catch (_: IllegalArgumentException) {
        }
        // The agent reads at most 8 bytes of a request and keeps a-z only.
        assertTrue(LiveAgent.Request.entries.all { it.word.length <= 8 && it.word.all { c -> c in 'a'..'z' } })
    }
}
