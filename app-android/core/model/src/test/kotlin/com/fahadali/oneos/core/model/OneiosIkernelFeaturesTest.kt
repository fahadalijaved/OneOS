package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosIkernelFeaturesTest {
    @Test
    fun knowsAllTenIdroidFeaturesAndDefaultsAllOn() {
        assertEquals(
            listOf(
                "port-limit",
                "fault-handlers",
                "export-remap",
                "queued-present",
                "qos-policy",
                "compass-motion",
                "soft-pacga",
                "home-cores",
                "tsd-reads",
                "frame-hint",
            ),
            OneiosIkernelFeatures.KNOWN.map { it.name },
        )
        val parsed = OneiosIkernelFeatures.parse("")
        assertTrue(parsed.isDefault)
        assertTrue(OneiosIkernelFeatures.KNOWN.all { parsed.isEnabled(it.name) })
        assertEquals("", OneiosIkernelFeatures.format(parsed))
        assertNull(OneiosIkernelFeatures.summary(""))
    }

    @Test
    fun lastWordWinsAndUnknownFutureTokensArePreserved() {
        val parsed = OneiosIkernelFeatures.parse("-port-limit, -frame-hint, port-limit, -future-flag, future-on, -future-on")
        assertTrue(parsed.isEnabled("port-limit"))
        assertFalse(parsed.isEnabled("frame-hint"))
        assertTrue(parsed.isEnabled("queued-present"))
        assertEquals(listOf("frame-hint"), parsed.disabledKnown)
        assertEquals(listOf("-future-flag", "-future-on"), parsed.extraTokens)
        assertEquals("-frame-hint,-future-flag,-future-on", OneiosIkernelFeatures.format(parsed))
        assertEquals("1 off: -frame-hint · 2 custom", OneiosIkernelFeatures.summary("-frame-hint,-future-flag,-future-on"))
    }

    @Test
    fun formatsEmptyWhenAllKnownEnabledAndNoExtras() {
        assertEquals("", OneiosIkernelFeatures.format(emptySet()))
        assertEquals("-port-limit,-soft-pacga", OneiosIkernelFeatures.format(setOf("soft-pacga", "port-limit")))
    }

    @Test
    fun validatesXnuhostCharsetAndLengthRule() {
        assertNull(OneiosIkernelFeatures.validate(""))
        assertNull(OneiosIkernelFeatures.validate("-port-limit,-frame-hint,future-feat"))
        assertNotNull(OneiosIkernelFeatures.validate("Bad Name"))
        assertNotNull(OneiosIkernelFeatures.validate("-port-limit, -frame-hint"))
        assertNotNull(OneiosIkernelFeatures.validate("a".repeat(257)))
    }
}
