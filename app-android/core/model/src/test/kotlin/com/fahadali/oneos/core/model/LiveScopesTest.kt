package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's floor table for fixes while the other system runs (docs/guest-live-spec.md 3.1). */
class LiveScopesTest {
    private val settings = LiveScopes.app(listOf("com.android.settings"))

    @Test
    fun scopesParseAndUnknownOnesMeanNext() {
        assertEquals(LiveScopes.NONE, LiveScopes.parse("none"))
        assertEquals(LiveScopes.SYSTEMUI, LiveScopes.parse("systemui"))
        assertEquals(LiveScopes.SOFT, LiveScopes.parse("soft"))
        assertEquals(LiveScopes.NEXT, LiveScopes.parse("next"))
        assertEquals(LiveScopes.app(listOf("b.c", "a.b")), LiveScopes.parse("app:a.b,b.c"))
        assertEquals("app:a.b,b.c", LiveScopes.parse("app:b.c,a.b")!!.token)
        for (bad in listOf(null, "", "app", "app:", "app:nodot", "app:a.b,", "app:a.b;rm", "SOFT", "soft ", "restart", "app:" + List(9) { "a.b$it" }.joinToString(","))) {
            assertNull("$bad", LiveScopes.parse(bad))
            assertEquals("$bad", LiveScopes.NEXT, LiveScopes.parseOrNext(bad))
        }
    }

    @Test
    fun maxOrdersTheScopesAndJoinsAppLists() {
        assertEquals(LiveScopes.SOFT, LiveScopes.max(settings, LiveScopes.SOFT))
        assertEquals(LiveScopes.NEXT, LiveScopes.max(LiveScopes.NEXT, LiveScopes.SYSTEMUI))
        assertEquals(LiveScopes.SYSTEMUI, LiveScopes.max(LiveScopes.NONE, LiveScopes.SYSTEMUI))
        assertEquals(LiveScopes.app(listOf("com.android.settings", "a.b")), LiveScopes.max(settings, LiveScopes.app(listOf("a.b"))))
        // Too many apps to restart one by one: the soft restart.
        val many = LiveScopes.app(List(5) { "a.b$it" })
        assertEquals(LiveScopes.SOFT, LiveScopes.max(many, LiveScopes.app(List(5) { "c.d$it" })))
    }

    @Test
    fun neverLiveNames() {
        for (n in listOf("oneos_switch.sh", "guest_prepare.sh", "guest_props.sh", "return_to_oneui.sh", "guest_agent.sh", "bridges.sh",
            "libsec-ril-patch.sh", "check_host_apex.sh", "fold8_coloros.sh", "fold8_pixel.sh", "guest_google.sh", "oneos_btaudio",
            "oneos_essential_key", "oneos_bpf_ringbuf", "OneOSCsc.dex", "guards.txt", "host_installd.txt", "host_installd_a16.txt", "oneos_root.sh")) {
            assertTrue(n, LiveScopes.neverLive(n))
            assertEquals(n, LiveScopes.NEXT, LiveScopes.floor(n, "/system/bin/x", guarded = false, guardsMatch = false, payload = LiveScopes.SOFT))
        }
        assertFalse(LiveScopes.neverLive("guest_start.sh"))
        assertFalse(LiveScopes.neverLive("SystemUI_patched.apk"))
    }

    private fun floor(name: String, target: String?, payload: LiveScope? = null, guarded: Boolean = false, guardsMatch: Boolean = false) =
        LiveScopes.floor(name, target, guarded, guardsMatch, payload)

    @Test
    fun floorsByTarget() {
        assertEquals(LiveScopes.SOFT, floor("services_patched2.jar", "/system/framework/services.jar"))
        assertEquals(LiveScopes.SOFT, floor("x.jar", "/system_ext/priv-app/X/x.jar"))
        assertEquals(LiveScopes.SOFT, floor("surfaceflinger_patched", "/system/bin/surfaceflinger"))
        assertEquals(LiveScopes.SOFT, floor("libfoo_patched.so", "/system/lib64/libfoo.so", settings))
        assertEquals(LiveScopes.SOFT, floor("Rro.apk", "/product/overlay/Rro.apk", settings))
        assertEquals(LiveScopes.SOFT, floor("framework-res_patched.apk", "/system/framework/framework-res.apk"))
        assertEquals(LiveScopes.SOFT, floor("oneos_c2nrect.so", "/vendor/lib64/libc2.so"))
        // SystemUI and launchers: their restart brings the status bar and home back.
        assertEquals(LiveScopes.SYSTEMUI, floor("SystemUI_patched.apk", "/system_ext/priv-app/SystemUI/SystemUI.apk", settings))
        assertEquals(LiveScopes.SYSTEMUI, floor("L.apk", "/product/priv-app/NexusLauncherRelease/NexusLauncherRelease.apk"))
        // An app's APK or library: the payload's packages, else the soft restart.
        assertEquals(settings, floor("Settings_patched.apk", "/system_ext/priv-app/Settings/Settings.apk", settings))
        assertEquals(settings, floor("libsettings.so", "/system/app/Settings/lib/arm64/libsettings.so", settings))
        assertEquals(LiveScopes.SOFT, floor("Settings_patched.apk", "/system_ext/priv-app/Settings/Settings.apk", LiveScopes.SYSTEMUI))
        assertEquals(LiveScopes.SOFT, floor("Settings_patched.apk", "/system_ext/priv-app/Settings/Settings.apk", null))
        // Anything else bound: read by a process the soft restart starts again.
        assertEquals(LiveScopes.SOFT, floor("x.xml", "/system/etc/permissions/x.xml", settings))
        // Neither bound nor a copy: next start only.
        assertEquals(LiveScopes.NEXT, floor("OneOSPixelCorners.apk", null, settings))
    }

    @Test
    fun copiesAndTheGuestApp() {
        for (n in listOf("guest_start.sh", "zygote_exec", "guest_runtime.sh", "boot_status.sh")) {
            assertEquals(n, LiveScopes.SOFT, floor(n, null, LiveScopes.NONE))
            assertTrue(n, n in LiveScopes.COPIES)
        }
        assertEquals(LiveScopes.app(listOf(LiveScopes.GUEST_APP_PKG)), floor("guest_manager.apk", null))
        assertEquals("oem/app/OneOSGuest/OneOSGuest.apk", LiveScopes.COPIES["guest_manager.apk"])
    }

    @Test
    fun guardedFilesNeedTheirGuards() {
        assertEquals(LiveScopes.NEXT, floor("services_patched.jar", "/system/framework/services.jar", LiveScopes.SOFT, guarded = true))
        assertEquals(LiveScopes.SOFT, floor("services_patched.jar", "/system/framework/services.jar", LiveScopes.SOFT, guarded = true, guardsMatch = true))
    }

    @Test
    fun effectiveIsTheHigherAndNoPayloadIsNext() {
        assertEquals(LiveScopes.NEXT, LiveScopes.effective(LiveScopes.SOFT, null))
        assertEquals(LiveScopes.SOFT, LiveScopes.effective(LiveScopes.SOFT, settings))
        assertEquals(LiveScopes.SOFT, LiveScopes.effective(settings, LiveScopes.SOFT))
        assertEquals(LiveScopes.NEXT, LiveScopes.effective(LiveScopes.NEXT, LiveScopes.NONE))
        assertEquals(settings, LiveScopes.effective(settings, settings))
    }

    @Test
    fun apkWithAnotherManifestNeedsTheSoftRestart() {
        val apk = "/system_ext/priv-app/Settings/Settings.apk"
        assertEquals(settings, LiveScopes.raiseForApk(settings, apk, manifestSame = true))
        assertEquals(LiveScopes.SOFT, LiveScopes.raiseForApk(settings, apk, manifestSame = false))
        assertEquals(LiveScopes.SOFT, LiveScopes.raiseForApk(LiveScopes.SYSTEMUI, apk, manifestSame = null))
        // Not an APK, or already soft: unchanged.
        assertEquals(settings, LiveScopes.raiseForApk(settings, "/system/app/Settings/lib/arm64/x.so", manifestSame = false))
        assertEquals(LiveScopes.NEXT, LiveScopes.raiseForApk(LiveScopes.NEXT, apk, manifestSame = false))
    }

    @Test
    fun labelIdsAreTheLevelWords() {
        assertEquals(listOf("none", "app", "systemui", "soft", "next"),
            listOf(LiveScopes.NONE, settings, LiveScopes.SYSTEMUI, LiveScopes.SOFT, LiveScopes.NEXT).map(LiveScopes::labelId))
    }
}
