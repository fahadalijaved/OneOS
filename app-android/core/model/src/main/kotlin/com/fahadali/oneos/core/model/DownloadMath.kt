package com.fahadali.oneos.core.model

import java.util.Locale

/**
 * A moving-average speed meter for a download (0.5.57). [add] takes the bytes done at a time; [speed] is the
 * average over the last [windowMs] of samples, so one slow second does not swing the time left.
 */
class ByteMeter(private val windowMs: Long = 5_000) {
    private val times = ArrayDeque<Long>()
    private val bytes = ArrayDeque<Long>()

    /** Starts over (a new source, a resume): the old samples would give a false speed. */
    fun reset() {
        times.clear()
        bytes.clear()
    }

    fun add(nowMs: Long, done: Long) {
        // A restart from 0 (the server ignored Range) makes the byte count go back: the old samples are void.
        if (bytes.isNotEmpty() && done < bytes.last()) reset()
        times.addLast(nowMs)
        bytes.addLast(done)
        while (times.size > 2 && nowMs - times.first() > windowMs) {
            times.removeFirst()
            bytes.removeFirst()
        }
    }

    /** Bytes per second over the window, 0 until two samples are apart in time. */
    fun speed(): Double {
        if (times.size < 2) return 0.0
        val ms = times.last() - times.first()
        return if (ms <= 0) 0.0 else (bytes.last() - bytes.first()) * 1000.0 / ms
    }

    /** Seconds left at the current speed, null while the speed is unknown. */
    fun etaSeconds(total: Long, done: Long): Long? = DownloadMath.etaSeconds(total - done, speed())
}

object DownloadMath {
    fun etaSeconds(remaining: Long, bytesPerSecond: Double): Long? =
        if (bytesPerSecond < 1.0 || remaining < 0) null else Math.ceil(remaining / bytesPerSecond).toLong()

    fun percent(done: Long, total: Long): Int = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)

    /** "15.2 MB/s" in the same decimal units as [Units.bytes]. */
    fun speedText(bytesPerSecond: Double): String = when {
        bytesPerSecond >= 1e6 -> String.format(Locale.ROOT, "%.1f MB/s", bytesPerSecond / 1e6)
        bytesPerSecond >= 1e3 -> String.format(Locale.ROOT, "%.0f kB/s", bytesPerSecond / 1e3)
        else -> String.format(Locale.ROOT, "%.0f B/s", bytesPerSecond)
    }
}

/** Where the in-app downloads come from, and in which order they are tried (0.5.57). */
object DownloadSources {
    const val AUTO = "auto"
    const val HF = "hf"
    const val SF = "sf"
    const val GH = "gh"

    private const val HF_BASE = "https://huggingface.co/datasets/fahadalijaved/OneOS-mirror/resolve/main/"
    private const val SF_IMAGES = "https://downloads.sourceforge.net/project/oneos-mirror/images/"
    private val SHA = Regex("[0-9a-f]{64}")
    private val GZ_NAME = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*\\.img\\.gz")

    /** The in-app sources an image has, in their default order. */
    val IMAGE_SOURCES = listOf(HF, SF)

    /** A system image's file on [source] ("hf" or "sf"). */
    fun imageUrl(source: String, gzName: String): String {
        require(GZ_NAME.matches(gzName)) { "bad image file name" }
        return when (source) {
            HF -> "${HF_BASE}images/$gzName"
            SF -> SF_IMAGES + gzName
            else -> throw IllegalArgumentException("no image on $source")
        }
    }

    /** A set file's copy on Hugging Face: every set file is there under its SHA-256. */
    fun hfSetUrl(sha256: String): String {
        require(SHA.matches(sha256))
        return "${HF_BASE}files/$sha256"
    }

    /** The preference's choice for a stored string; anything unknown means [AUTO]. */
    fun normalize(pref: String?): String = if (pref == HF || pref == SF || pref == GH) pref else AUTO

    /** The key of [source] in a preference: "gh:<tag>" is GH, "hf"/"sf" themselves, Drive ids none. */
    fun kind(source: String): String? = when {
        source == HF -> HF
        source == SF -> SF
        source.startsWith("gh:") -> GH
        else -> null
    }

    /**
     * [sources] in the order to try them: with [pref] fixed, that source's entries first; the others follow, fastest
     * first by [speeds] (bytes per second; a source that was not measured or did not answer comes after the ones
     * that did, in its given order). Stable, so equal speeds keep the given order.
     */
    fun order(pref: String, sources: List<String>, speeds: Map<String, Double>): List<String> {
        val chosen = normalize(pref)
        val byRank = sources.withIndex().sortedWith(
            compareBy<IndexedValue<String>>(
                { if (chosen != AUTO && kind(it.value) == chosen) 0 else 1 },
                { -(speeds[it.value] ?: 0.0) },
                { it.index },
            ),
        )
        return byRank.map { it.value }
    }
}

/**
 * The whole setup's progress (0.5.57): each row of the step list counts by its weight (the download is most of the
 * time, the small steps still move the bar), and the shown percent never goes back within a run.
 */
object OverallProgress {
    /** Weighted share done, 0..1, of rows given as (weight, own fraction 0..1). */
    fun fraction(rows: List<Pair<Double, Double>>): Double {
        val total = rows.sumOf { it.first }
        if (total <= 0) return 0.0
        return (rows.sumOf { it.first * it.second.coerceIn(0.0, 1.0) } / total).coerceIn(0.0, 1.0)
    }

    /** Holds the highest percent shown so far; [reset] at the start of a run. */
    class Floor {
        private var best = 0
        fun reset() { best = 0 }
        fun hold(percent: Int): Int { if (percent > best) best = percent.coerceAtMost(100); return best }
    }

    /** "1 min 17 s", "42 s", "1 h 5 min": the time a step has run. */
    fun elapsedText(seconds: Long): String = when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
        else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
    }
}
