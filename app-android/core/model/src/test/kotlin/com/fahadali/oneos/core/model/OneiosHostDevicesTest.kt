package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The device list fetched from the OneiOS repo's committed `devices.json` (docs/oneios.md, "The device list is
 * de-centralized into the OneiOS repo"): the resolution order (the fresh fetch, the last-good cache, the staged
 * runtime's copy, the built-in profiles), the manifest gate (an unparseable source falls through, never hides a good
 * one) and the files-dir cache with its timestamp. The network fetch itself ([OneiosHostDevices.fetch]) is not unit
 * tested: it needs a network, and on the phone it is the same few-seconds GET the runtime and APK checks do.
 */
class OneiosHostDevicesTest {
    @Test
    fun trialProfilesRequireArm64IdentityAndNeverReplaceARejectedOrListedDevice() {
        fun offer(model: String, device: String, soc: String, abis: List<String> = listOf("arm64-v8a"), rows: Set<HostDeviceRow>? = null) =
            OneiosSystem.offer(Profiles.resolve(model, device, soc), rows, model, device, soc, abis)
        assertEquals(OneiosSystem.Offer.AUTOMATIC, offer("SM-A576B", "a57x", "s5e8865"))
        assertEquals(OneiosSystem.Offer.AUTOMATIC, offer("Other", "other", "SM8650"))
        assertEquals(OneiosSystem.Offer.LISTED, offer("SM-S928B", "e3q", "SM8650"))
        assertEquals(OneiosSystem.Offer.LISTED, offer("SM-S731B", "r13s", "s5e9945"))
        assertEquals(OneiosSystem.Offer.LISTED, offer("SM-S731U1", "r13s", "s5e9945"))
        val s25FeRows = setOf(HostDeviceRow("galaxy-s25-fe", listOf("SM-S731"), listOf("s5e9945"), takeover = false, tested = false))
        assertEquals("galaxy-s25-fe", OneiosSystem.hostDeviceFor(s25FeRows, "SM-S731B", "s5e9945", "r13s")?.name)
        assertEquals("galaxy-s25-fe", OneiosSystem.hostDeviceFor(s25FeRows, "SM-S731U", "s5e9945", "r13s")?.name)
        // Documented A56 model spoof (SM-S731B on a56x/s5e8855) and other Exynos 2400 codenames must never match S25 FE.
        assertNull(OneiosSystem.hostDeviceFor(s25FeRows, "SM-S731B", "s5e8855", "a56x"))
        assertNull(OneiosSystem.hostDeviceFor(s25FeRows, "SM-S731B", "s5e9945", "r12s"))
        assertEquals(OneiosSystem.Offer.UNAVAILABLE, offer("SM-S928B", "e3q", "wrong"))
        assertEquals(OneiosSystem.Offer.UNAVAILABLE, offer("SM-A356E", "a35x", "s5e8835"))
        assertEquals(OneiosSystem.Offer.UNAVAILABLE, offer("Other", "unknown", "SM8650"))
        assertEquals(OneiosSystem.Offer.UNAVAILABLE, offer("Other", "other", "SM8650", listOf("x86_64")))
        val rows = setOf(HostDeviceRow("example", listOf("Other"), listOf("SM8650")))
        assertEquals(OneiosSystem.Offer.LISTED, offer("Other", "other", "SM8650", rows = rows))
        assertEquals(OneiosSystem.Offer.UNAVAILABLE, offer("Other", "other", "different", rows = rows))
        assertEquals(Level.WARN, OneiosSystem.gate(null, true).level)
        assertFalse(OneiosSystem.takeoverTestedOn(null))
        for (engine in OneiosEngine.entries) {
            assertEquals(listOf("42", "1", "takeover", "ikernel-metal"), OneiosSystem.switchArgs(42, false, engine, true))
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val manifest = """
        {"devices":[
          {"name":"galaxy-s24-ultra","models":["SM-S928"],"socs":["SM8650"],"takeover":true},
          {"name":"galaxy-s23","models":["SM-S911"],"socs":["SM8550"],"takeover":false}
        ]}
    """.trimIndent()

    private val other = """{"devices":[{"name":"galaxy-s25","models":["SM-S931"],"socs":["SM8750"],"takeover":false}]}"""

    @Test
    fun theFreshFetchWinsOverTheCacheAndTheStagedCopy() {
        val r = OneiosHostDevices.resolve(manifest, other, other)
        assertEquals(OneiosHostDevices.Source.FETCHED, r.source)
        assertTrue(OneiosSystem.offeredOnHost(r.devices!!, "SM-S928B", "SM8650"))
        assertFalse(OneiosSystem.offeredOnHost(r.devices!!, "SM-S931B", "SM8750"))
    }

    @Test
    fun aFetchWithNoAnswerFallsToTheCacheThenTheStagedCopy() {
        assertEquals(OneiosHostDevices.Source.CACHED, OneiosHostDevices.resolve(null, other, manifest).source)
        assertEquals(OneiosHostDevices.Source.STAGED, OneiosHostDevices.resolve(null, null, manifest).source)
        // A blank answer (an empty body) is no answer either: the cache still stands.
        assertEquals(OneiosHostDevices.Source.CACHED, OneiosHostDevices.resolve(" ", other, manifest).source)
        assertEquals(OneiosHostDevices.Source.STAGED, OneiosHostDevices.resolve(null, " ", manifest).source)
    }

    @Test
    fun anUnparseableSourceFallsToTheNextOne() {
        assertEquals(OneiosHostDevices.Source.CACHED, OneiosHostDevices.resolve("not json", other, manifest).source)
        // A manifest without rows is no answer either (it would silently un-offer every phone).
        assertEquals(OneiosHostDevices.Source.STAGED, OneiosHostDevices.resolve("not json", """{"devices": "x"}""", manifest).source)
        assertEquals(OneiosHostDevices.Source.STAGED, OneiosHostDevices.resolve("""{"devices": []}""", null, manifest).source)
    }

    @Test
    fun nothingAnsweredIsTheBuiltInProfiles() {
        val r = OneiosHostDevices.resolve(null, null, null)
        assertEquals(OneiosHostDevices.Source.BUILT_IN, r.source)
        assertNull(r.devices)
        assertFalse(r.fromHostTable)
        // With no list the built-in offer stands alone, exactly as before: the S23 is on it, an unknown phone is not.
        assertTrue(OneiosSystem.offeredOn(Profiles.resolve("SM-S911B", "dm1q", "SM8550").profile, r.devices, "SM-S911B", "SM8550"))
        assertFalse(OneiosSystem.offeredOn(null, r.devices, "SM-S941B", "SM8850"))
    }

    @Test
    fun aHostRowOffersAPhoneTheBuiltInProfilesDoNotKnow() {
        // An SM-S941 (an S26 model no built-in profile matches) on a matching host row: offered, and warned by the
        // gate as an unknown phone (OneiosTest's gate cases) — this is the de-centralized list's whole point.
        val r = OneiosHostDevices.resolve(
            """{"devices":[{"name":"galaxy-s26","models":["SM-S941","SM-S942"],"socs":["SM8850"],"takeover":false}]}""",
            null, null,
        )
        assertTrue(OneiosSystem.offeredOn(null, r.devices, "SM-S941B", "SM8850"))
        assertFalse(OneiosSystem.offeredOn(null, null, "SM-S941B", "SM8850"))
        // The SoC has to match too: an S941 on the Exynos SoC is not the galaxy-s26 row.
        assertFalse(OneiosSystem.offeredOn(null, r.devices, "SM-S941B", "s5e9965"))
    }

    @Test
    fun theCacheRoundTripsWithItsTimestamp() {
        val dir = tmp.root
        assertNull(OneiosHostDevices.loadCache(dir))
        OneiosHostDevices.saveCache(dir, manifest, 1_700_000_000_000)
        assertEquals(manifest to 1_700_000_000_000L, OneiosHostDevices.loadCache(dir))
        // A refresh overwrites both files, and the copy stays the exact text that was saved.
        OneiosHostDevices.saveCache(dir, other, 1_700_000_100_000)
        assertEquals(other to 1_700_000_100_000L, OneiosHostDevices.loadCache(dir))
    }

    @Test
    fun theStagedCopyIsSeparateFromTheCacheAndClearable() {
        val dir = tmp.root
        OneiosHostDevices.saveCache(dir, manifest, 1L)
        OneiosHostDevices.saveStaged(dir, other, 2L)
        assertEquals(other to 2L, OneiosHostDevices.loadStaged(dir))
        assertEquals(manifest to 1L, OneiosHostDevices.loadCache(dir))
        OneiosHostDevices.clearStaged(dir)
        assertNull(OneiosHostDevices.loadStaged(dir))
        assertEquals(manifest to 1L, OneiosHostDevices.loadCache(dir))
    }

    @Test
    fun aBrokenCacheFileIsNoSource() {
        val dir = tmp.root
        OneiosHostDevices.saveCache(dir, manifest, 1L)
        java.io.File(dir, OneiosHostDevices.CACHE_NAME).writeText("   ")
        assertNull(OneiosHostDevices.loadCache(dir))
        java.io.File(dir, OneiosHostDevices.CACHE_NAME).writeText(manifest)
        java.io.File(dir, OneiosHostDevices.CACHE_AGE_NAME).writeText("not a time")
        assertNull(OneiosHostDevices.loadCache(dir))
    }
}
