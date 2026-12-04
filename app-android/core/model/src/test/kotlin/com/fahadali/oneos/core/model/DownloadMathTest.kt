package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadMathTest {
    @Test fun speedIsAveragedOverTheWindow() {
        val m = ByteMeter(5_000)
        m.add(0, 0)
        m.add(1_000, 10_000_000)
        m.add(2_000, 30_000_000)
        assertEquals(15_000_000.0, m.speed(), 1.0)
        // Samples older than the window drop out: only the last 5 s count.
        m.add(8_000, 30_000_000 + 5_000_000)
        assertEquals(5_000_000.0 / 6.0, m.speed(), 1.0)
    }

    @Test fun etaFollowsSpeed() {
        val m = ByteMeter()
        assertNull(m.etaSeconds(1000, 0))
        m.add(0, 0); m.add(1_000, 1_000)
        assertEquals(9L, m.etaSeconds(10_000, 1_000))
    }

    @Test fun restartFromZeroResetsMeter() {
        val m = ByteMeter()
        m.add(0, 0); m.add(1_000, 5_000)
        m.add(2_000, 0)
        assertEquals(0.0, m.speed(), 0.0)
    }

    @Test fun textAndPercent() {
        assertEquals("15.2 MB/s", DownloadMath.speedText(15_200_000.0))
        assertEquals(58, DownloadMath.percent(58, 100))
        assertEquals(0, DownloadMath.percent(5, 0))
    }

    @Test fun urls() {
        assertEquals("https://huggingface.co/datasets/fahadalijaved/OneOS-mirror/resolve/main/images/A_b.img.gz", DownloadSources.imageUrl("hf", "A_b.img.gz"))
        assertEquals("https://downloads.sourceforge.net/project/oneos-mirror/images/A_b.img.gz", DownloadSources.imageUrl("sf", "A_b.img.gz"))
        assertThrows(IllegalArgumentException::class.java) { DownloadSources.imageUrl("hf", "../x") }
        val sha = "a".repeat(64)
        assertEquals("https://huggingface.co/datasets/fahadalijaved/OneOS-mirror/resolve/main/files/$sha", DownloadSources.hfSetUrl(sha))
        assertThrows(IllegalArgumentException::class.java) { DownloadSources.hfSetUrl("zz") }
    }

    @Test fun orderAutoIsFastestFirst() {
        val s = listOf("gh:t", "hf", "sf")
        assertEquals(listOf("sf", "hf", "gh:t"), DownloadSources.order("auto", s, mapOf("sf" to 9.0, "hf" to 5.0)))
        // Nothing measured: the given order.
        assertEquals(s, DownloadSources.order("auto", s, emptyMap()))
    }

    @Test fun orderFixedChoiceFirstWithFallbacks() {
        val s = listOf("gh:t", "hf", "sf")
        assertEquals(listOf("hf", "sf", "gh:t"), DownloadSources.order("hf", s, mapOf("sf" to 9.0)))
        assertEquals(listOf("gh:t", "sf", "hf"), DownloadSources.order("gh", s, mapOf("sf" to 9.0)))
        assertEquals(DownloadSources.AUTO, DownloadSources.normalize("junk"))
    }
}

class OverallProgressTest {
    @Test fun weightsDecide() {
        // A done 50-weight row and a 10-weight row half done: 55 of 60.
        assertEquals(55.0 / 60.0, OverallProgress.fraction(listOf(50.0 to 1.0, 10.0 to 0.5)), 1e-9)
        assertEquals(0.0, OverallProgress.fraction(emptyList()), 0.0)
    }

    @Test fun neverGoesBack() {
        val f = OverallProgress.Floor()
        assertEquals(40, f.hold(40))
        assertEquals(40, f.hold(35))
        assertEquals(41, f.hold(41))
        f.reset()
        assertEquals(3, f.hold(3))
    }

    @Test fun elapsed() {
        assertEquals("42 s", OverallProgress.elapsedText(42))
        assertEquals("1 min 17 s", OverallProgress.elapsedText(77))
        assertEquals("1 h 5 min", OverallProgress.elapsedText(3900))
    }
}
