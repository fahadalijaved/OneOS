package com.fahadali.oneos.core.model

import com.fahadali.oneos.core.model.OneiosGpuSupport.Facts
import com.fahadali.oneos.core.model.OneiosGpuSupport.Kind
import com.fahadali.oneos.core.model.OneiosGpuSupport.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GPU refusal of OneiOS issue #549 (Mali): the four phones of the issue, the Vulkan rule, and what stays allowed. */
class OneiosGpuSupportTest {
    private fun unsupported(f: Facts): Result.Unsupported {
        val r = OneiosGpuSupport.evaluate(f)
        assertTrue("expected a refusal, got $r", r is Result.Unsupported)
        return r as Result.Unsupported
    }

    private fun assertTracked(u: Result.Unsupported) {
        assertEquals(549, u.trackingIssue)
        assertTrue(u.message.contains("GPU acceleration is not supported"))
        assertTrue(u.message.contains("iOS cannot run"))
        assertTrue(u.message.contains("OneiOS #549"))
        assertTrue(u.message.contains("no report is needed"))
    }

    @Test
    fun galaxyA16IsRefusedForMissingFeatures() {
        val u = unsupported(Facts("SM-A165F", "a16", "MT6789", "mali", "Mali-G57 MC2", "1.3.0"))
        assertEquals(Kind.MISSING_FEATURES, u.kind)
        assertEquals(514, u.issue)
        assertTrue(u.gpu.contains("Mali-G57 MC2"))
        assertTracked(u)
        // By model or codename alone, with no probe.
        assertEquals(514, unsupported(Facts(model = "SM-A165M")).issue)
        assertEquals(514, unsupported(Facts(device = "a16")).issue)
    }

    @Test
    fun galaxyA17IsRefusedForMissingFeatures() {
        val u = unsupported(Facts("SM-A175F", "a17", "MT6789", "mali", "Mali-G57 MC2", "1.3.0"))
        assertEquals(Kind.MISSING_FEATURES, u.kind)
        assertEquals(562, u.issue)
        assertTrue(u.gpu.contains("Mali-G57 MC2"))
        assertTracked(u)
        assertEquals(562, unsupported(Facts(model = "SM-A175F")).issue)
        assertEquals(562, unsupported(Facts(device = "a17")).issue)
    }

    @Test
    fun galaxyA33IsRefusedForVulkan11() {
        val u = unsupported(Facts("SM-A336E", "a33x", "s5e8825", "mali", "Mali-G68", "1.1.0"))
        assertEquals(Kind.OLD_VULKAN, u.kind)
        assertEquals(504, u.issue)
        assertEquals("1.1", u.vulkan)
        assertTrue(u.reason.contains("Vulkan 1.1"))
        assertTrue(u.reason.contains("Vulkan 1.3"))
        assertTracked(u)
        assertEquals(504, unsupported(Facts(model = "SM-A336B")).issue)
        assertEquals(504, unsupported(Facts(device = "a33x")).issue)
    }

    @Test
    fun galaxyA15IsRefusedThoughItReportsVulkan13() {
        val u = unsupported(Facts("SM-A155M", "a15", "MT6789", "mali", "", "1.3.0"))
        assertEquals(Kind.NO_DEVICE, u.kind)
        assertEquals(507, u.issue)
        assertTracked(u)
        assertEquals(507, unsupported(Facts(model = "SM-A155F")).issue)
    }

    @Test
    fun motoG06IsRefusedThoughItReportsVulkan13() {
        val u = unsupported(Facts("moto g06", "lagos", "MT6769Z", "mali", "", "1.3.0"))
        assertEquals(Kind.NO_DEVICE, u.kind)
        assertEquals(505, u.issue)
        assertTracked(u)
        assertEquals(505, unsupported(Facts(device = "LAGOS")).issue)
    }

    @Test
    fun otherMaliBelowVulkan13IsRefusedByCapability() {
        val u = unsupported(Facts("SM-A000X", "zz", "MT6000", "mali", "", "1.1.177"))
        assertEquals(Kind.OLD_VULKAN, u.kind)
        assertNull(u.issue)
        assertEquals("1.1", u.vulkan)
        assertTracked(u)
        // A Mali-only chip with no EGL prop is Mali too.
        assertEquals(Kind.OLD_VULKAN, unsupported(Facts("SM-X", "x", "s5e8825", "", "", "1.2.0")).kind)
    }

    @Test
    fun maliWithVulkan13OrUnknownIsNotRefused() {
        assertEquals(Result.Unknown, OneiosGpuSupport.evaluate(Facts("SM-A000X", "zz", "MT6000", "mali", "", "1.3.0")))
        assertEquals(Result.Unknown, OneiosGpuSupport.evaluate(Facts("SM-A000X", "zz", "MT6000", "mali", "", null)))
    }

    @Test
    fun galaxyS24UltraStaysSupported() {
        for (model in listOf("SM-S928B", "SM-S928U", "SM-S928U1", "SM-S928W", "SM-S928N", "SM-S9280")) {
            assertEquals(Result.Supported, OneiosGpuSupport.evaluate(Facts(model, "e3q", "SM8650", "adreno", "Adreno (TM) 750", "1.3.0")))
        }
        val s24 = Fixtures.facts(
            model = "SM-S928B", device = "e3q",
            soc = SocProps(manufacturer = "QTI", model = "SM8650", platform = "pineapple", hardware = "qcom", egl = "adreno"),
        ).copy(vulkanVersion = "1.3.275")
        assertEquals(Result.Supported, OneiosGpuSupport.of(s24))
        assertNull(OneiosGpuSupport.unsupported(s24))
    }

    @Test
    fun xclipseIsNotJudgedByTheMaliRule() {
        // Galaxy A56 (Exynos 1580, Xclipse 540) and an S24 Exynos (Xclipse 940), even with an old Vulkan version.
        assertEquals(Result.Supported, OneiosGpuSupport.evaluate(Facts("SM-A566B", "a56x", "s5e8855", "samsung", "Samsung Xclipse 540", "1.3.0")))
        assertEquals(Result.Supported, OneiosGpuSupport.evaluate(Facts("SM-S921B", "e1s", "s5e9945", "samsung", "", "1.1.0")))
    }

    @Test
    fun nothingKnownIsUnknown() {
        assertEquals(Result.Unknown, OneiosGpuSupport.evaluate(Facts()))
        assertEquals(Result.Unknown, OneiosGpuSupport.evaluate(Facts("SM-X000", "x", "", "", "", "garbage")))
    }

    @Test
    fun deviceFactsCarryTheProbe() {
        val a33 = Fixtures.facts(
            model = "SM-A336E", device = "a33x",
            soc = SocProps(manufacturer = "Samsung", model = "s5e8825", platform = "s5e8825", egl = "mali"),
        ).copy(vulkanVersion = "1.1.0")
        assertEquals(504, OneiosGpuSupport.unsupported(a33)?.issue)
    }

    @Test
    fun vulkanParsing() {
        assertEquals(1 to 3, OneiosGpuSupport.vulkanOf("1.3.275"))
        assertNull(OneiosGpuSupport.vulkanOf("1"))
        assertNull(OneiosGpuSupport.vulkanOf(null))
        assertTrue(OneiosGpuSupport.vulkanTooOld("1.1.0")!!)
        assertTrue(OneiosGpuSupport.vulkanTooOld("0.9")!!)
        assertFalse(OneiosGpuSupport.vulkanTooOld("1.3")!!)
        assertFalse(OneiosGpuSupport.vulkanTooOld("2.0")!!)
        assertNull(OneiosGpuSupport.vulkanTooOld(""))
    }
}
