package com.fahadali.oneos.core.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OneiosStorageTest {
    // Just over 4 GiB used. Maximum just below 12 GiB. Current limit 8 GiB.
    private val line = """storage {"used_bytes":4294967297,"available_bytes":4294967295,"capacity_bytes":8589934592,"max_bytes":12884901887,"host_available_bytes":10737418238,"reserve_bytes":2147483648,"limit_bytes":8589934592,"live":false}"""

    @Test
    fun integerLimitsRoundInwardsAndRequireADifferentSafeSize() {
        val report = requireNotNull(OneiosStorage.parse(listOf(line)))
        assertEquals(5L, report.minGiB)
        assertEquals(11L, report.maxGiB)
        assertEquals("5", report.change(false, "05"))
        assertEquals("11", report.change(false, "11"))
        assertEquals("auto", report.change(true, ""))
        for (value in listOf("", "0", "-8", "+5", "4", "5.0", "5GiB", "8", "12", "9223372036854775808")) {
            assertNull(value, report.change(false, value))
        }
        val live = requireNotNull(OneiosStorage.parse(listOf(line.replace("false", "true"))))
        assertNull(live.change(true, ""))
        assertNull(live.change(false, "6"))
    }

    @Test
    fun exactFitIsAllowedAndAutomaticNeedsNoRewrite() {
        val exact = """storage {"used_bytes":4294967296,"available_bytes":0,"capacity_bytes":4294967296,"max_bytes":4294967296,"host_available_bytes":0,"reserve_bytes":2147483648,"limit_bytes":0,"live":false}"""
        val report = requireNotNull(OneiosStorage.parse(listOf(exact)))
        assertNull(report.change(true, ""))
        assertEquals("4", report.change(false, "4"))
        assertNull(report.change(false, "3"))
        assertNull(report.change(false, "5"))
    }

    @Test
    fun malformedIncompleteOrInconsistentResultsAreRefused() {
        assertNull(OneiosStorage.parse(emptyList()))
        assertNull(OneiosStorage.parse(listOf(line, line)))
        for (bad in listOf("storage {", "storage {}", line.replace("false", "1"), line.replace("4294967297", "-1"),
            line.replace("8589934592", "8589934593"), line.replace("12884901887", "0"))) {
            assertNull(bad, OneiosStorage.parse(listOf(bad)))
        }
    }
}
