package com.fahadali.oneos.core.model

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The supported OneiOS host devices from the OneiOS repo itself, not only from a staged runtime. OneiOS commits the
 * manifest its host table generates (`oneios-tool devices --json`, from `runtime/bridges/hw/host_device.rs`, the
 * source of truth) at the repo root as `devices.json`, and [OneiosSystem.hostDevicesOf] parses it (docs/oneios.md,
 * "The device list is de-centralized into the OneiOS repo"). A runtime package carries it too (`lib/devices.json`),
 * but before any runtime is staged the app had only the built-in [Profiles.BUILT_IN]; this fetches the committed
 * manifest from raw.githubusercontent.com instead, keeps the last-good copy in the app's files dir, and
 * [resolve] answers in one order:
 *
 *  1. the fresh fetch of this run (the background fetch's last answer),
 *  2. the last-good cached copy of an earlier fetch,
 *  3. the staged runtime's `lib/devices.json` (its copy, captured when the app staged the package),
 *  4. the built-in [Profiles.BUILT_IN] ([Resolved.devices] null).
 *
 * A source that is missing, blank or not a manifest falls to the next one, so a half answer never hides a good one.
 * The fetch ([fetch]) times out in a few seconds and runs on a background thread of the caller: no screen waits for
 * it, and offline it simply answers null and the order falls through. Pure JVM (no Android class), so the resolution
 * and the cache are unit tested on the JVM; only [fetch] itself needs a network.
 */
object OneiosHostDevices {
    /** The OneiOS repo the manifest is fetched from ([OneiosReleases.REPO]'s main branch, the committed file). */
    const val REPO = OneiosReleases.REPO

    /** The committed manifest's path in the repo (OneiOS's root; the oneios-phone guard test keeps it in step). */
    const val REMOTE_PATH = "devices.json"

    /** Where the committed manifest is served from. */
    const val REMOTE_URL = "https://raw.githubusercontent.com/$REPO/main/$REMOTE_PATH"

    /** The fetch's connect and read timeouts: a few seconds, so a stuck network never holds a screen's data. */
    const val TIMEOUT_MS = 5_000

    /** Larger than the committed manifest will ever be (10 rows are ~2 KB); a bigger answer is refused. */
    const val MAX_BYTES = 1 shl 20

    /** The cache file's names in the app's files dir: the last-good manifest and its fetch time (epoch ms). */
    const val CACHE_NAME = "oneios-devices.json"
    const val CACHE_AGE_NAME = "oneios-devices.age"

    /** The copy of the staged runtime's `lib/devices.json`, beside the cache with its staging time. */
    const val STAGED_NAME = "oneios-devices-runtime.json"
    const val STAGED_AGE_NAME = "oneios-devices-runtime.age"

    /** Which source [Resolved.devices] came from; [BUILT_IN] is the fallback with no host rows at all. */
    enum class Source(val word: String) {
        FETCHED("fetched"),
        CACHED("cached"),
        STAGED("runtime"),
        BUILT_IN("built-in"),
    }

    /**
     * The resolved device list: [devices] null (with [Source.BUILT_IN]) means the app decides from
     * [Profiles.BUILT_IN] as before; otherwise the phone is offered on a matching host row
     * ([OneiosSystem.offeredOnHost]) as well. [at] is the source's time (the fetch's, the cache's or the
     * staging's; epoch ms, null for [BUILT_IN]).
     */
    data class Resolved(val devices: Set<HostDeviceRow>?, val source: Source, val at: Long? = null) {
        /** Whether a host-device list stands behind the decision (not the built-in profiles alone). */
        val fromHostTable: Boolean get() = devices != null
    }

    /**
     * The device list in the resolution order: the first source that is there and parses as a manifest with at least
     * one row wins, a missing, blank or unparseable one falls to the next, and all falling through is the built-in
     * profiles. A manifest without rows (`{"devices": []}`) is no answer either — an empty list would silently
     * un-offer every phone, and the committed manifest always has rows. The texts are the caller's to read (the
     * fetch's answer, the cache, the staged runtime's copy); null or blank = not there.
     */
    fun resolve(fresh: String?, cached: String?, staged: String?): Resolved {
        if (!fresh.isNullOrBlank()) rows(fresh)?.let { return Resolved(it, Source.FETCHED) }
        if (!cached.isNullOrBlank()) rows(cached)?.let { return Resolved(it, Source.CACHED) }
        if (!staged.isNullOrBlank()) rows(staged)?.let { return Resolved(it, Source.STAGED) }
        return Resolved(null, Source.BUILT_IN)
    }

    /** [OneiosSystem.hostDevicesOf]'s rows when the manifest parses and has at least one row; null when not. */
    private fun rows(text: String): Set<HostDeviceRow>? = OneiosSystem.hostDevicesOf(text)?.takeIf { it.isNotEmpty() }

    /**
     * Downloads [REMOTE_URL] and answers its text, or null when there is no answer (offline, a timeout, GitHub's
     * answer is not 200, the body is too big or not a manifest). Never throws: the caller falls through the order.
     */
    fun fetch(timeoutMs: Int = TIMEOUT_MS): String? = runCatching {
        val c = URL(REMOTE_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "OneOS")
            if (c.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = c.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) return null
            val text = bytes.toString(Charsets.UTF_8)
            if (OneiosSystem.hostDevicesOf(text) == null) return null
            text
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    /** The last-good cached copy with its fetch time (epoch ms); null when there is none or it cannot be read. */
    fun loadCache(dir: File): Pair<String, Long>? = load(dir, CACHE_NAME, CACHE_AGE_NAME)

    /** The staged runtime's `lib/devices.json` copy with its staging time; null when no runtime was staged here. */
    fun loadStaged(dir: File): Pair<String, Long>? = load(dir, STAGED_NAME, STAGED_AGE_NAME)

    /** Saves [text] as the last-good copy, with [now] beside it. A failed write only loses the cache. */
    fun saveCache(dir: File, text: String, now: Long) = save(dir, CACHE_NAME, CACHE_AGE_NAME, text, now)

    /** Saves the staged runtime's `lib/devices.json` copy, with [now] (the staging's time) beside it. */
    fun saveStaged(dir: File, text: String, now: Long) = save(dir, STAGED_NAME, STAGED_AGE_NAME, text, now)

    /** Forgets the staged runtime's copy (the runtime was removed); the fetched cache stays. */
    fun clearStaged(dir: File) {
        for (name in listOf(STAGED_NAME, STAGED_AGE_NAME)) runCatching { File(dir, name).delete() }
    }

    /** A small file's text with the age file's whole number, or null: both have to be there and readable. */
    private fun load(dir: File, name: String, ageName: String): Pair<String, Long>? = runCatching {
        val f = File(dir, name)
        if (!f.isFile) return null
        val text = f.readText()
        if (text.isBlank()) return null
        val at = File(dir, ageName).readText().trim().toLongOrNull() ?: return null
        text to at
    }.getOrNull()

    /** Writes both files (temp file + rename, so a kill mid-write leaves the earlier copy). */
    private fun save(dir: File, name: String, ageName: String, text: String, now: Long) {
        runCatching {
            dir.mkdirs()
            write(File(dir, "$name.new"), text) { it.renameTo(File(dir, name)) }
            write(File(dir, "$ageName.new"), now.toString()) { it.renameTo(File(dir, ageName)) }
        }
    }

    private inline fun write(tmp: File, text: String, place: (File) -> Boolean) {
        try {
            tmp.writeText(text)
            place(tmp)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
