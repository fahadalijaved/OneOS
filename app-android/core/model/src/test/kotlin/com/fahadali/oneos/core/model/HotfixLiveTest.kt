package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * The payload's `live` part (docs/guest-live-spec.md 3.2), with a throwaway keypair: whatever it holds, the fix itself
 * is never refused because of it (phones on this APK must take later fields), and only valid entries are kept.
 */
class HotfixLiveTest {
    private companion object {
        val PAIR: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val KEYS = mapOf("k1" to PAIR.public)
        val E = "e".repeat(64)
        val F = "f".repeat(64)
    }

    private fun file(sha: String) = linkedMapOf("sha256" to sha, "bytes" to 1234L)

    private fun payload(live: Any?, withLive: Boolean = true): String {
        val m = linkedMapOf<String, Any?>(
            "schema" to 1, "app" to 222, "channel" to "testing", "serial" to 5, "issued" to "2026-12-20T12:00:00Z",
            "notes" to "n", "rollout" to 100, "profiles" to emptyList<String>(),
            "scripts" to linkedMapOf("base" to "1".repeat(64), "files" to linkedMapOf("guest_manager.apk" to file(E), "guest_start.sh" to file(F))),
            "sets" to linkedMapOf("helloui17" to linkedMapOf("base" to "2".repeat(64), "files" to linkedMapOf("SystemUI_patched.apk" to file(E)))),
            "sources" to listOf("hf"),
        )
        if (withLive) m["live"] = live
        return Json.write(m)
    }

    private fun open(payload: String): Hotfix {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(PAIR.private); update(bytes); sign() }
        val b64 = Base64.getEncoder()
        val env = """{"key": "k1", "payload": "${b64.encodeToString(bytes)}", "sig": "${b64.encodeToString(sig)}"}"""
        return Hotfixes.open(env.toByteArray(), KEYS)
    }

    private val good = linkedMapOf(
        "v" to 1,
        "scripts" to linkedMapOf("guest_manager.apk" to "app:com.fahadali.oneos.guest", "guest_start.sh" to "soft"),
        "sets" to linkedMapOf("helloui17" to linkedMapOf("SystemUI_patched.apk" to "systemui")),
        "ops" to listOf(
            linkedMapOf("op" to "prop", "name" to "persist.sys.x", "value" to "1", "restart" to "systemui"),
            linkedMapOf("op" to "settings", "ns" to "secure", "key" to "k", "value" to "v", "restart" to "none"),
            linkedMapOf("op" to "overlay", "args" to listOf("enable", "--user", "0", "com.android.shell:OneOSWifiOnlyVoice"), "restart" to "systemui"),
            linkedMapOf("op" to "pm", "action" to "disable", "pkg" to "a.b", "restart" to "none"),
        ),
    )

    @Test
    fun noLivePartIsNull() {
        val h = open(payload(null, withLive = false))
        assertNull(h.live)
        assertTrue(Hotfixes.liveProblems(h).isEmpty())
    }

    @Test
    fun aGoodLivePartReads() {
        val h = open(payload(good))
        val live = h.live!!
        assertEquals(emptyList<String>(), live.problems)
        assertEquals(LiveScopes.app(listOf("com.fahadali.oneos.guest")), live.scope(Hotfixes.SCRIPTS, "guest_manager.apk"))
        assertEquals(LiveScopes.SOFT, live.scope(Hotfixes.SCRIPTS, "guest_start.sh"))
        assertEquals(LiveScopes.SYSTEMUI, live.scope("helloui17", "SystemUI_patched.apk"))
        assertNull(live.scope("helloui17", "services_patched.jar"))
        assertEquals(listOf("prop", "settings", "overlay", "pm"), live.ops.map { it.op })
        assertEquals(mapOf("name" to "persist.sys.x", "value" to "1"), live.ops[0].fields)
        // The staged path is the same with or without it.
        val plain = open(payload(null, withLive = false))
        assertEquals(plain.copy(live = null), h.copy(live = null))
    }

    /** The point of admitting `live` now: nothing in it can make this APK refuse a fix. */
    @Test
    fun anythingInLiveNeverRejectsTheFix() {
        val odd = listOf<Any?>(
            "not an object", 5, null, listOf(1, 2),
            linkedMapOf("v" to 2, "scripts" to linkedMapOf("guest_start.sh" to "soft")),
            linkedMapOf("v" to "1"),
            linkedMapOf("v" to 1, "future" to linkedMapOf("x" to 1), "scripts" to linkedMapOf("guest_start.sh" to "soft")),
            linkedMapOf("v" to 1, "scripts" to "soft"),
            linkedMapOf("v" to 1, "scripts" to linkedMapOf("oneos_switch.sh" to "soft", "guest_start.sh" to "sometimes")),
            linkedMapOf("v" to 1, "sets" to linkedMapOf("pixel" to linkedMapOf("x.apk" to "soft"), "scripts" to linkedMapOf("guest_start.sh" to "soft"))),
            linkedMapOf("v" to 1, "ops" to "rm -rf /"),
            linkedMapOf("v" to 1, "ops" to listOf(
                linkedMapOf("op" to "script", "body" to "reboot", "restart" to "none"),
                linkedMapOf("op" to "prop", "name" to "ro.secure", "value" to "0", "restart" to "systemui"),
                linkedMapOf("op" to "prop", "name" to "persist.x", "value" to "a\nb", "restart" to "none"),
                linkedMapOf("op" to "settings", "ns" to "private", "key" to "k", "value" to "v", "restart" to "none"),
                linkedMapOf("op" to "overlay", "args" to listOf("fabricate", "--target", "android", "--name", "Evil", "android:bool/x", "0x12", "0x0"), "restart" to "soft"),
                linkedMapOf("op" to "pm", "action" to "uninstall", "pkg" to "a.b", "restart" to "none"),
                linkedMapOf("op" to "pm", "action" to "disable", "pkg" to "a.b", "restart" to "later"),
                linkedMapOf("op" to "pm", "action" to "disable", "pkg" to "a.b", "restart" to "none", "extra" to 1),
            )),
        )
        for (live in odd) {
            val h = try {
                open(payload(live))
            } catch (e: IllegalArgumentException) {
                fail("live = $live refused the fix: ${e.message}")
                return
            }
            assertNotNull("$live", h.live)
            assertTrue("$live should say what it ignored", Hotfixes.liveProblems(h).isNotEmpty())
            assertTrue("$live", h.live!!.ops.isEmpty())
            assertEquals("$live", emptyList<String>(), Hotfixes.check(h, 222, setOf("guest_manager.apk", "guest_start.sh", "oneos_switch.sh"),
                { if (it == "helloui17") setOf("SystemUI_patched.apk") else null }, { emptySet() }))
        }
    }

    @Test
    fun onlyNamesOfTheSameBlockWithAValidScopeAreKept() {
        val h = open(payload(linkedMapOf("v" to 1,
            "scripts" to linkedMapOf("guest_start.sh" to "soft", "SystemUI_patched.apk" to "systemui", "guest_manager.apk" to "app:"),
            "sets" to linkedMapOf("helloui17" to linkedMapOf("SystemUI_patched.apk" to "systemui", "guest_start.sh" to "soft"), "pixel" to linkedMapOf("a" to "soft")))))
        val live = h.live!!
        assertEquals(mapOf(Hotfixes.SCRIPTS to mapOf("guest_start.sh" to "soft"), "helloui17" to mapOf("SystemUI_patched.apk" to "systemui")), live.files)
        assertEquals(4, live.problems.size)
    }

    @Test
    fun opGrammar() {
        fun ok(vararg kv: Pair<String, Any?>) = HotfixLives.op(linkedMapOf(*kv))
        fun bad(vararg kv: Pair<String, Any?>) {
            try {
                HotfixLives.op(linkedMapOf(*kv))
                fail("accepted ${kv.toList()}")
            } catch (_: IllegalArgumentException) {
            }
        }
        ok("op" to "prop", "name" to "ro.oneos.x", "value" to "1", "restart" to "soft")
        ok("op" to "prop", "name" to "vendor.x_y-z", "value" to "", "restart" to "next")
        bad("op" to "prop", "name" to "ro.oneos.x", "value" to "1", "restart" to "systemui")
        bad("op" to "prop", "name" to "x", "value" to "1", "restart" to "none")
        bad("op" to "prop", "name" to "persist.a", "value" to "x".repeat(92), "restart" to "none")
        ok("op" to "settings", "ns" to "global", "key" to "a:b.c-d_e", "value" to "x".repeat(256), "restart" to "none")
        bad("op" to "settings", "ns" to "global", "key" to "a b", "value" to "v", "restart" to "none")
        bad("op" to "settings", "ns" to "global", "key" to "k", "value" to "x".repeat(257), "restart" to "none")
        ok("op" to "overlay", "args" to listOf("fabricate", "--target", "android", "--name", "OneOSNoLaunchBlur", "android:bool/config_enableAppLaunchBlur", "0x12", "0x0"), "restart" to "systemui")
        ok("op" to "overlay", "args" to listOf("disable", "--user", "0", "com.android.shell:OneOSNoLaunchBlur"), "restart" to "systemui")
        bad("op" to "overlay", "args" to listOf("enable", "--user", "0", "com.evil:OneOSX"), "restart" to "systemui")
        bad("op" to "overlay", "args" to listOf("fabricate", "--target", "android", "--name", "OneOSX", "android:bool/x", "0x12", "\$(reboot)"), "restart" to "systemui")
        ok("op" to "pm", "action" to "enable", "pkg" to "com.example.app", "restart" to "app:com.example.app")
        bad("op" to "pm", "action" to "enable", "pkg" to "com.example.app;reboot", "restart" to "none")
        bad("op" to "pm", "action" to "enable", "pkg" to "com.example.app")
    }
}
