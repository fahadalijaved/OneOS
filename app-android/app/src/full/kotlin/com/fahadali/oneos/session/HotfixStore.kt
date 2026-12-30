package com.fahadali.oneos.session

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.Hotfix
import com.fahadali.oneos.core.model.HotfixCard
import com.fahadali.oneos.core.model.HotfixCards
import com.fahadali.oneos.core.model.HotfixHosts
import com.fahadali.oneos.core.model.HotfixKeys
import com.fahadali.oneos.core.model.HotfixSnapshot
import com.fahadali.oneos.core.model.Hotfixes
import com.fahadali.oneos.core.model.LiveGate
import com.fahadali.oneos.core.model.LiveState
import com.fahadali.oneos.core.model.PackageSets
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * OneOS fixes without a new APK (12-20, docs/hotfix-spec.md; owner: script and set fixes on phones in seconds instead
 * of a rebuilt and published APK). This keeps the signed manifest of this app version's fix ([Hotfix]) and says which
 * one the next setup uses ([current]); [AppAssets] turns it into the effective lists.
 *
 * - The manifest is `hotfix-<versionCode>-<channel>.json` from the GitHub release `hotfix` of OneOS-files, else the
 *   Hugging Face and SourceForge mirrors' `hotfix/` folders. The signature makes any of them safe.
 * - Every host is asked within the check's time, and the highest verified serial wins (review 12-20: the first
 *   host that answered was kept, so a mirror that missed a revert could hand the reverted fix to a phone whose
 *   GitHub failed).
 * - Cached per accepted serial in `files/hotfix/<versionCode>-<channel>-<serial>.json` (AtomicFile, the last
 *   [KEEP] per channel) and verified again on every read: a file changed on disk is no fix.
 * - Anti-rollback: per versionCode and channel, a fetched manifest whose serial is below the highest one seen is
 *   refused (the serial is in the signed payload, so an older signed manifest cannot be served again). Per channel
 *   because a stable fix may stay below a newer testing one (serials are shared by both channels), and the channel is
 *   signed too, so a testing manifest cannot pass as stable. Older manifests this phone accepted when they were new
 *   stay cached: [current] takes the highest one that applies here, so a fix for other phones only (profiles,
 *   rollout, another build of this version) or one marked bad falls back to the fix before it, not the built-in files.
 * - A fix marked bad ([markBad]: the session that used it failed to start) is skipped from then on, and so is any
 *   later manifest with the same files (a testing fix promoted to stable under a new serial); the next lower one, or
 *   the built-in files, are used instead.
 *
 * Nothing here throws to its callers: a broken cache, a refused manifest or no network all mean "no fix", and the
 * app works exactly as without this channel.
 */
object HotfixStore {
    private const val TAG = "OneOS"
    private const val PREFS = "hotfix"
    const val STABLE = "stable"
    const val TESTING = "testing"

    /** Home checks again when the last check is older than this (spec: on resume, after 30 min). */
    const val REFRESH_EVERY_MS = 30 * 60_000L

    /** Accepted manifests kept per channel (the fallbacks of [current]); a few KiB each. */
    private const val KEEP = 8

    /** Short: a fix is small, and setup waits for the check (spec: 5 s connect, 10 s read). */
    private const val CONNECT_MS = 5_000
    private const val READ_MS = 10_000

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "oneos-hotfix") }

    /** One check at a time: the background one and Prepare's never write the cache together. */
    private val lock = ReentrantLock()
    private val inFlight = AtomicBoolean(false)
    private val waiting = CopyOnWriteArrayList<() -> Unit>()

    /** The last verified bytes per cache file and what they said, so Home's redraws do not verify the signature each time. */
    private class Opened(val bytes: ByteArray, val hotfix: Hotfix)

    @Volatile private var memo: Map<String, Opened> = emptyMap()

    private val vc: Int get() = BuildConfig.VERSION_CODE

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cacheDir(ctx: Context) = File(ctx.applicationContext.filesDir, "hotfix")

    private fun cacheFile(ctx: Context, channel: String, serial: Long) = File(cacheDir(ctx), "$vc-$channel-$serial.json")

    /** The cache files of [channel] by serial, highest first. */
    private fun cacheFiles(ctx: Context, channel: String): List<Pair<Long, File>> {
        val name = Regex("^${vc}-${Regex.escape(channel)}-([0-9]{1,16})\\.json$")
        return cacheDir(ctx).listFiles().orEmpty().mapNotNull { f ->
            name.matchEntire(f.name)?.groupValues?.get(1)?.toLongOrNull()?.let { it to f }
        }.sortedByDescending { it.first }
    }

    private fun fileName(channel: String) = HotfixHosts.envelopeName(vc, channel)

    private fun log(msg: String) {
        runCatching { android.util.Log.w(TAG, "hotfix: $msg") }
    }

    // ---------------------------------------------------------------- settings

    fun isOptOut(ctx: Context): Boolean = runCatching { prefs(ctx).getBoolean("opt_out", false) }.getOrDefault(false)

    fun setOptOut(ctx: Context, on: Boolean) {
        runCatching { prefs(ctx).edit().putBoolean("opt_out", on).commit() }
    }

    fun isTesting(ctx: Context): Boolean = runCatching { prefs(ctx).getBoolean("testing", false) }.getOrDefault(false)

    fun setTesting(ctx: Context, on: Boolean) {
        runCatching { prefs(ctx).edit().putBoolean("testing", on).commit() }
    }

    private fun channels(ctx: Context) = if (isTesting(ctx)) listOf(STABLE, TESTING) else listOf(STABLE)

    /** A random id made once per install: the rollout bucket ([Hotfixes.bucket]) stays the same across app versions. */
    private fun installId(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("install_id", null)?.let { return it }
        val id = java.util.UUID.randomUUID().toString()
        p.edit().putString("install_id", id).commit()
        return id
    }

    private fun highest(ctx: Context, channel: String): Long = prefs(ctx).getLong("highest_${vc}_$channel", 0L)

    // ---------------------------------------------------------------- bad fixes

    /** What a fix changes, whatever its serial and channel ([Hotfixes.contentKey]: a promoted copy stays off too). */
    private fun contentKey(h: Hotfix): String? = Hotfixes.contentKey(h)

    /** [serial] made a session fail on this phone: it, and any fix with the same files, is never used here again (until [clearBad]). */
    fun markBad(ctx: Context, serial: Long, reason: String) {
        runCatching {
            val p = prefs(ctx)
            val bad = p.getStringSet("bad_$vc", emptySet()).orEmpty() + serial.toString()
            val e = p.edit().putStringSet("bad_$vc", bad).putString("bad_reason_${vc}_$serial", reason.take(300))
            listOf(STABLE, TESTING).flatMap { cachedAll(ctx, it) }.firstOrNull { it.serial == serial }?.let(::contentKey)?.let { key ->
                e.putStringSet("bad_keys_$vc", p.getStringSet("bad_keys_$vc", emptySet()).orEmpty() + "$key $serial")
            }
            e.commit()
            log("fix $serial marked bad: $reason")
        }
    }

    /** True when [serial] was turned off on this phone. */
    fun isBad(ctx: Context, serial: Long): Boolean = serial in badSerials(ctx)

    /** Uses [serial] again (null: every fix marked bad for this app version). */
    fun clearBad(ctx: Context, serial: Long? = null) {
        runCatching {
            val p = prefs(ctx)
            val bad = p.getStringSet("bad_$vc", emptySet()).orEmpty()
            val gone = if (serial == null) bad else bad.filter { it == serial.toString() }.toSet()
            val e = p.edit().putStringSet("bad_$vc", bad - gone)
            gone.forEach { e.remove("bad_reason_${vc}_$it") }
            val keys = p.getStringSet("bad_keys_$vc", emptySet()).orEmpty()
            e.putStringSet("bad_keys_$vc", keys.filter { it.substringAfter(' ') !in gone }.toSet())
            e.commit()
        }
    }

    private fun badSerials(ctx: Context): Map<Long, String> = runCatching {
        val p = prefs(ctx)
        p.getStringSet("bad_$vc", emptySet()).orEmpty().mapNotNull { s ->
            s.toLongOrNull()?.let { it to p.getString("bad_reason_${vc}_$s", null).orEmpty() }
        }.toMap()
    }.getOrDefault(emptyMap())

    /** Content key -> the serial it was turned off as ([contentKey]). */
    private fun badKeys(ctx: Context): Map<String, Long> = runCatching {
        prefs(ctx).getStringSet("bad_keys_$vc", emptySet()).orEmpty().mapNotNull { e ->
            e.substringAfter(' ').toLongOrNull()?.let { e.substringBefore(' ') to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    // ---------------------------------------------------------------- the manifest in use

    /**
     * [bytes] as a fix for this app: the signature ([HotfixKeys]), the channel it was asked for, and
     * [Hotfixes.check] against this APK's scripts list and sets. Throws with a plain reason.
     */
    private fun verify(ctx: Context, bytes: ByteArray, channel: String): Hotfix {
        val h = Hotfixes.open(bytes)
        require(h.channel == channel) { "the $channel manifest says it is ${h.channel.take(20)}" }
        val scripts = AppAssets.scriptNames(ctx)
        val problems = Hotfixes.check(h, vc, scripts, { id -> PackageSets.byId(id)?.names?.toSet() })
        require(problems.isEmpty()) { problems.first() }
        return h
    }

    /** One cache file, verified again (its name's channel and serial included); null when it does not pass. */
    private fun opened(ctx: Context, channel: String, serial: Long, f: File): Hotfix? {
        val bytes = try {
            AtomicFile(f).openRead().use { it.readBytes() }
        } catch (e: Exception) {
            log("cache ${f.name} not read: ${e.message}")
            return null
        }
        memo[f.name]?.takeIf { it.bytes.contentEquals(bytes) }?.let { return it.hotfix }
        return try {
            verify(ctx, bytes, channel).also {
                require(it.serial == serial) { "the file of serial $serial holds serial ${it.serial}" }
                memo = memo + (f.name to Opened(bytes, it))
            }
        } catch (e: Exception) {
            log("cache ${f.name} refused: ${e.message}")
            null
        }
    }

    /** Every cached manifest of [channel] that verifies, highest serial first. */
    private fun cachedAll(ctx: Context, channel: String): List<Hotfix> =
        cacheFiles(ctx, channel).mapNotNull { (serial, f) -> opened(ctx, channel, serial, f) }

    /** The cached manifests of the channels in use, highest serial first. */
    private fun allCached(ctx: Context): List<Hotfix> = channels(ctx).flatMap { cachedAll(ctx, it) }.sortedByDescending { it.serial }

    /**
     * What decides a fix besides the fix itself, read once: the serials turned off here, their content keys, this
     * install's rollout bucket, and whether a fix is for this APK's lists ([AppAssets.builtFor]).
     */
    private fun snapshot(ctx: Context): HotfixSnapshot =
        HotfixSnapshot(badSerials(ctx), badKeys(ctx), Hotfixes.bucket(installId(ctx)), AppAssets::builtFor)

    /**
     * Why [h] is not used on this phone now, or null when it is. Pure ([Hotfixes.skipReason]): the host CLI's plan for
     * a fix while the other system runs applies the same rules from the launch's hotfix.env (docs/guest-live-spec.md).
     */
    fun skipReason(snapshot: HotfixSnapshot, h: Hotfix, profile: String?): String? = Hotfixes.skipReason(snapshot, h, profile)

    /**
     * The manifest the next setup uses for [profile] (a profile id; null = not known yet), or null for the built-in
     * files: the highest cached serial (stable, and testing when on) that is verified, not opted out, not marked bad,
     * inside its rollout, for this profile and built for this APK. A fix that does not apply here falls back to the
     * one before it. An empty manifest (a remote revert) is returned as it is: its higher serial is what turns an
     * older fix off.
     */
    fun current(ctx: Context, profile: String?): Hotfix? = try {
        if (isOptOut(ctx) || HotfixKeys.ALL.isEmpty()) {
            null
        } else {
            val snap = snapshot(ctx)
            allCached(ctx).firstOrNull { skipReason(snap, it, profile) == null }
        }
    } catch (e: Throwable) {
        log("current: ${e.message}")
        null
    }

    // ---------------------------------------------------------------- the last setup's fix

    /** The serial the last completed setup staged files of, or null (built-in files only). */
    fun activeSerial(ctx: Context): Long? = runCatching {
        val p = prefs(ctx)
        if (p.contains("active_$vc")) p.getLong("active_$vc", 0L) else null
    }.getOrNull()

    /** The staged names the last completed setup took from a fix (StageCheck: "A OneOS fix is ready" when only these differ). */
    fun activeNames(ctx: Context): Set<String> =
        runCatching { prefs(ctx).getStringSet("active_names_$vc", emptySet()).orEmpty() }.getOrDefault(emptySet())

    /**
     * A setup finished with [hotfix] and these files from it ([changed]: staged name -> sha256; empty = it changed
     * nothing on this phone, so no fix counts as used). The hashes of the fix before stay kept ([keepHashes]), so
     * going back to it needs no download.
     */
    internal fun recordActive(ctx: Context, hotfix: Hotfix?, changed: Map<String, String>) {
        runCatching {
            val p = prefs(ctx)
            val before = p.getStringSet("active_hashes_$vc", emptySet()).orEmpty()
            val e = p.edit()
            if (before.isNotEmpty()) e.putStringSet("prev_hashes_$vc", before)
            if (hotfix != null && changed.isNotEmpty()) {
                e.putLong("active_$vc", hotfix.serial)
                    .putString("active_channel_$vc", hotfix.channel)
                    .putStringSet("active_names_$vc", changed.keys.toSet())
                    .putStringSet("active_hashes_$vc", changed.values.toSet())
            } else {
                e.remove("active_$vc").remove("active_channel_$vc").remove("active_names_$vc").remove("active_hashes_$vc")
            }
            e.commit()
        }.onFailure { log("active fix not recorded: ${it.message}") }
    }

    /**
     * The fix files the download cache keeps (AppAssets.allSetHashes): every file of the cached manifests in use
     * (stable, and testing when on), and those of the last setup's fix and the one before it.
     */
    fun keepHashes(ctx: Context): Set<String> = runCatching {
        val p = prefs(ctx)
        val fromManifests = allCached(ctx).flatMap { h ->
            h.scripts?.files?.values.orEmpty().map { it.sha256 } + h.sets.values.flatMap { b -> b.files.values.map { it.sha256 } }
        }
        fromManifests.toSet() + p.getStringSet("active_hashes_$vc", emptySet()).orEmpty() +
            p.getStringSet("prev_hashes_$vc", emptySet()).orEmpty()
    }.getOrDefault(emptySet())

    // ---------------------------------------------------------------- fetching

    private sealed class Outcome {
        data class Got(val hotfix: Hotfix, val isNew: Boolean) : Outcome()
        object None : Outcome()
        data class Failed(val why: String) : Outcome()
    }

    /** The hosts in order (core:model [HotfixHosts], shared with the guest app's fix download since 12-20). */
    private fun hosts(name: String): List<Pair<String, String>> = HotfixHosts.hosts(name)

    /**
     * The body of [url] (null: 404, not published there); at most [Hotfixes.MAX_ENVELOPE] bytes. [pageIsMissing]:
     * SourceForge answers a missing file with its download page, which is "not published", not a failure.
     */
    private fun get(url: String, deadline: Long, pageIsMissing: Boolean = false): ByteArray? {
        val left = deadline - SystemClock.elapsedRealtime()
        if (left <= 0) throw IOException("time ran out")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = minOf(CONNECT_MS.toLong(), left).toInt().coerceAtLeast(1)
        c.readTimeout = minOf(READ_MS.toLong(), left).toInt().coerceAtLeast(1)
        c.instanceFollowRedirects = true
        c.useCaches = false
        try {
            val code = c.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            // SourceForge answers a missing file with its download page (the normal state: no fix for this version).
            if (c.contentType.orEmpty().startsWith("text/html")) {
                if (pageIsMissing) return null
                throw IOException("a page instead of the file")
            }
            return c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > Hotfixes.MAX_ENVELOPE) throw IOException("larger than ${Hotfixes.MAX_ENVELOPE} bytes")
                    out.write(buf, 0, n)
                    if (SystemClock.elapsedRealtime() > deadline) throw IOException("time ran out")
                }
                out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    private fun store(ctx: Context, channel: String, bytes: ByteArray, h: Hotfix): Boolean {
        val f = cacheFile(ctx, channel, h.serial)
        val old = runCatching { if (f.isFile) AtomicFile(f).openRead().use { it.readBytes() } else null }.getOrNull()
        // New for the summary: a serial this phone did not have (the same serial again, re-read from a mirror, is not).
        val isNew = old == null
        if (old == null || !old.contentEquals(bytes)) {
            f.parentFile?.mkdirs()
            val atomic = AtomicFile(f)
            val out = atomic.startWrite()
            try {
                out.write(bytes)
                atomic.finishWrite(out)
            } catch (e: Throwable) {
                atomic.failWrite(out)
                throw e
            }
            memo = memo + (f.name to Opened(bytes, h))
        }
        val p = prefs(ctx)
        if (h.serial > highest(ctx, channel)) p.edit().putLong("highest_${vc}_$channel", h.serial).commit()
        // The last [KEEP] serials stay as fallbacks of [current]; older ones go.
        cacheFiles(ctx, channel).drop(KEEP).forEach { (_, old) ->
            old.delete()
            memo = memo - old.name
        }
        return isNew
    }

    /**
     * Asks every host (within [deadline]) and keeps the highest verified serial that is not older than the highest
     * seen. Not the first answer: a mirror whose envelope upload failed, or SourceForge minutes behind, may still
     * serve the fix a revert took back, and GitHub may be down or blocked where the phone is (11-08: 504 for hours).
     */
    private fun fetchChannel(ctx: Context, channel: String, deadline: Long): Outcome {
        var problem: String? = null
        var missing = 0
        var best: Pair<ByteArray, Hotfix>? = null
        for ((label, url) in hosts(fileName(channel))) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                if (best == null) problem = problem ?: "time ran out"
                break
            }
            val bytes = try {
                get(url, deadline, pageIsMissing = label == "SourceForge")
            } catch (e: Exception) {
                problem = "$label: ${e.message ?: e.javaClass.simpleName}"
                continue
            }
            if (bytes == null) {
                missing++
                continue
            }
            val h = try {
                verify(ctx, bytes, channel)
            } catch (e: Exception) {
                problem = "$label: ${e.message ?: e.javaClass.simpleName}"
                continue
            }
            val top = highest(ctx, channel)
            if (h.serial < top) {
                // An older mirror copy (or a replayed manifest): another host may have the current one.
                problem = "$label: serial ${h.serial} is older than $top"
                continue
            }
            if (best == null || h.serial > best.second.serial) best = bytes to h
        }
        best?.let { (bytes, h) -> return Outcome.Got(h, store(ctx, channel, bytes, h)) }
        return if (problem == null && missing > 0) Outcome.None else Outcome.Failed(problem ?: "no answer")
    }

    /** Fix files of other app versions go (an APK update makes them useless; prefs keys and cache files alike). */
    private fun dropOtherVersions(ctx: Context) {
        runCatching {
            cacheDir(ctx).listFiles()?.filter { !it.name.startsWith("$vc-") }?.forEach { it.delete() }
            val p = prefs(ctx)
            val key = Regex("^(highest|bad|bad_reason|bad_keys|active|active_channel|active_names|active_hashes|prev_hashes|live_applied)_([0-9]+)(_.*)?$")
            val old = p.all.keys.filter { k -> key.matchEntire(k)?.groupValues?.get(2)?.let { it != vc.toString() } == true }
            if (old.isNotEmpty()) p.edit().apply { old.forEach { remove(it) } }.commit()
        }
    }

    /**
     * Fetches this app version's manifests (stable, and testing when on) from the hosts in order and keeps each one
     * that verifies and is not older than the highest seen. Runs on the caller's thread for at most about [budgetMs]
     * (Prepare waits for it); never throws. Returns one line for the UI and logs.
     */
    fun refresh(ctx: Context, budgetMs: Long = 60_000L): String {
        val app = ctx.applicationContext
        return try {
            val deadline = SystemClock.elapsedRealtime() + budgetMs
            val waited = !lock.tryLock()
            if (waited && !lock.tryLock(budgetMs, TimeUnit.MILLISECONDS)) return app.getString(R.string.hotfix_store_busy)
            try {
                // The check this one waited for has just finished (Prepare right after the app-start check): its
                // answer stands, and the setup does not wait for a second round.
                if (waited) {
                    val p = prefs(app)
                    val last = p.getString("refresh_result", null)
                    if (last != null && System.currentTimeMillis() - p.getLong("refreshed_at", 0L) in 0 until 60_000L) return last
                }
                if (HotfixKeys.ALL.isEmpty()) {
                    // A build without the keys: every manifest would be refused, so none is fetched.
                    return app.getString(R.string.hotfix_store_none_for_version).also { note(app, it) }
                }
                val results = channels(app).map { it to fetchChannel(app, it, deadline) }
                dropOtherVersions(app)
                val line = summary(app, results)
                results.forEach { (ch, r) -> if (r is Outcome.Failed) log("$ch: ${r.why}") }
                note(app, line)
                line
            } finally {
                lock.unlock()
            }
        } catch (e: Throwable) {
            log("refresh: ${e.message}")
            runCatching { app.getString(R.string.hotfix_store_check_failed, e.message ?: e.javaClass.simpleName) }.getOrDefault("")
        }
    }

    private fun note(ctx: Context, line: String) {
        runCatching {
            prefs(ctx).edit().putLong("refreshed_at", System.currentTimeMillis()).putString("refresh_result", line).apply()
        }
    }

    private fun summary(ctx: Context, results: List<Pair<String, Outcome>>): String {
        val got = results.mapNotNull { (it.second as? Outcome.Got) }
        val failed = results.mapNotNull { (it.second as? Outcome.Failed)?.why }
        return when {
            got.any { it.isNew && !it.hotfix.empty } -> ctx.getString(R.string.hotfix_store_new, got.filter { it.isNew }.maxOf { it.hotfix.serial })
            got.any { it.isNew } -> ctx.getString(R.string.hotfix_store_reverted)
            // A fix fetched earlier (app start, Home) is not "new" on a later Check now: "up to date" then hid a fix that
            // was waiting for the next setup (owner's A36, 12-20). Name the newest fix instead.
            got.any { !it.hotfix.empty } ->
                ctx.getString(R.string.hotfix_store_unchanged, got.filter { !it.hotfix.empty }.maxOf { it.hotfix.serial })
            got.isNotEmpty() -> ctx.getString(R.string.hotfix_store_up_to_date)
            failed.isNotEmpty() -> ctx.getString(R.string.hotfix_store_check_failed, failed.first())
            else -> ctx.getString(R.string.hotfix_store_none_for_version)
        }
    }

    /** [refresh] on its own thread; [onDone] gets its line, on that thread. */
    fun refreshAsync(ctx: Context, onDone: (String) -> Unit) {
        val app = ctx.applicationContext
        inFlight.set(true)
        runCatching {
            executor.execute {
                val before = stamp(app)
                val line = refresh(app)
                val changed = stamp(app) != before
                inFlight.set(false)
                runCatching { onDone(line) }.onFailure { log("refresh callback: ${it.message}") }
                val callbacks = waiting.toList()
                waiting.clear()
                if (changed) callbacks.forEach { runCatching { it() } }
            }
        }.onFailure {
            inFlight.set(false)
            log("refresh not started: ${it.message}")
        }
    }

    /**
     * Home's and a system page's resume, and the Switch confirm (12-20, with a shorter [maxAgeMs]): a check when the
     * last one is older than [maxAgeMs]. [onChanged] runs (on the check's thread) when it, or the check already
     * running, brought another manifest, so the screen can show the fix at once.
     */
    fun refreshIfStale(ctx: Context, maxAgeMs: Long = REFRESH_EVERY_MS, onChanged: () -> Unit = {}) {
        runCatching {
            val app = ctx.applicationContext
            if (inFlight.get()) {
                waiting += onChanged
                return
            }
            val last = prefs(app).getLong("refreshed_at", 0L)
            val now = System.currentTimeMillis()
            if (now - last in 0 until maxAgeMs) return
            waiting += onChanged
            refreshAsync(app) {}
        }
    }

    /** What the cache holds now (to tell whether a check changed anything). */
    private fun stamp(ctx: Context): String = runCatching {
        listOf(STABLE, TESTING).joinToString("|") { ch ->
            cacheFiles(ctx, ch).joinToString(",") { (serial, f) -> "$serial:${Hashes.sha256(f.readBytes())}" }
        }
    }.getOrDefault("")

    // ---------------------------------------------------------------- fixes while the system runs

    /**
     * The root script's 14th launch argument (docs/guest-live-spec.md 3.3): this phone's fix state for the host CLI,
     * which decides a fix offered inside the running system by the same rules as [current]. Root checks it against
     * [LiveGate.PATTERN] and keeps it in `$STAGE/session/hotfix.env`. Never throws: a state that cannot be read is
     * sent as "built-in files only", so nothing applies live.
     */
    fun launchToken(ctx: Context): String = try {
        val testing = isTesting(ctx)
        LiveGate(
            testing = testing,
            bucket = Hotfixes.bucket(installId(ctx)),
            highest = channels(ctx).maxOf { highest(ctx, it) },
            staged = activeSerial(ctx) ?: 0L,
            bad = badSerials(ctx).keys,
            optOut = isOptOut(ctx) || HotfixKeys.ALL.isEmpty(),
        ).render()
    } catch (e: Throwable) {
        log("launch token: ${e.message}")
        LiveGate(testing = false, bucket = 100, highest = 0, staged = 0, bad = emptySet(), optOut = true).render()
    }

    /** The fixes may apply while the session runs (not "built-in files only", and the app has keys). */
    fun liveFixesOn(ctx: Context): Boolean = !isOptOut(ctx) && HotfixKeys.ALL.isNotEmpty()

    /**
     * After a return: the agent's `$STAGE/live/state.json` of that session ([LiveState]). Only the serials it turned off
     * (marked bad here, as a failed start would) and what it applied (for hotfix.txt) come in; never "highest seen",
     * which only the app's own verified fetches move (spec 8.10). Returns the number of serials newly turned off.
     */
    fun importLive(ctx: Context, stateJson: String?): Int = try {
        val state = LiveState.parse(stateJson)
        var n = 0
        for ((serial, reason) in state.bad) {
            if (isBad(ctx, serial)) continue
            markBad(ctx, serial, "live: ${reason.ifEmpty { "undone while the system ran" }}")
            n++
        }
        if (state.applied.isNotEmpty()) {
            val p = prefs(ctx)
            val lines = state.applied.map { a ->
                val off = if (a.off > 0) " (off at ${a.off})" else ""
                "serial ${a.serial} ${a.scope} at ${a.at}$off: ${a.names.joinToString(",")}".take(300)
            }
            // The last few, newest last: hotfix.txt says what ran live recently, not every session's.
            val kept = (p.getString("live_applied_$vc", null)?.split('\n').orEmpty().filter { it.isNotBlank() } + lines).takeLast(8)
            p.edit().putString("live_applied_$vc", kept.joinToString("\n")).commit()
        }
        n
    } catch (e: Throwable) {
        log("live state not imported: ${e.message}")
        0
    }

    /** The fixes applied while the system ran, as [importLive] kept them (newest last). */
    fun liveApplied(ctx: Context): List<String> = runCatching {
        prefs(ctx).getString("live_applied_$vc", null)?.split('\n').orEmpty().filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    // ---------------------------------------------------------------- a system's page

    /**
     * The fixes [set]'s system page lists (12-20, owner: fixes belong with the system they fix; empty = none):
     * [HotfixCards.forSystem] with what this phone has cached and turned off. A fix of the scripts shows on every
     * system's page, one of a set only on that set's systems. Reads the asset lists and hashes them: call it off the
     * main thread. Never throws.
     */
    fun cardsFor(ctx: Context, profile: String?, set: com.fahadali.oneos.core.model.PackageSet, pending: Boolean): List<HotfixCard> = try {
        HotfixCards.forSystem(allCached(ctx), snapshot(ctx), profile, set.id, isOptOut(ctx) || HotfixKeys.ALL.isEmpty(), pending) {
            AppAssets.hotfixChangesByList(ctx, set, it).mapValues { (_, names) -> names.keys }
        }
    } catch (e: Throwable) {
        log("card: ${e.message}")
        emptyList()
    }

    /** Try again on a system's page: [serials] are used again from the next start ([HotfixCard.retrySerials]). */
    fun tryAgain(ctx: Context, serials: List<Long>) {
        serials.forEach { clearBad(ctx, it) }
        log("turned on again: ${serials.joinToString()}")
    }

    /** Changes when the cache, the checks or the turned-off fixes change (a page's key for [cardsFor]). */
    fun cardKey(ctx: Context): String = runCatching {
        val p = prefs(ctx)
        "${p.getLong("refreshed_at", 0L)}|${p.getStringSet("bad_$vc", emptySet()).orEmpty().sorted()}|${isOptOut(ctx)}|${isTesting(ctx)}"
    }.getOrDefault("")

    // ---------------------------------------------------------------- status

    private fun describe(h: Hotfix): String = "serial ${h.serial} (${h.channel}, ${h.issued}): ${h.notes}"

    /** The fix in use as one line for the team's page: "None", "Built-in files only", or the fix's number and notes. */
    fun statusLine(ctx: Context): String = try {
        val profile = profileId(ctx)
        val h = current(ctx, profile)
        val bad = badSerials(ctx)
        when {
            isOptOut(ctx) -> ctx.getString(R.string.hotfix_store_line_opt_out)
            h != null && !h.empty -> ctx.getString(R.string.hotfix_store_line_fix, h.serial, h.issued.take(10),
                Hotfixes.displayNotes(h.notes) ?: ctx.getString(R.string.hotfix_os_notes_fallback))
            bad.isNotEmpty() && allCached(ctx).any { it.serial in bad } ->
                ctx.getString(R.string.hotfix_store_line_turned_off, bad.keys.max())
            else -> ctx.getString(R.string.hotfix_store_line_none)
        }
    } catch (e: Throwable) {
        log("status line: ${e.message}")
        runCatching { ctx.getString(R.string.hotfix_store_line_none) }.getOrDefault("")
    }

    /** The phone's profile id as the last check resolved it (null before the first check). */
    private fun profileId(ctx: Context): String? = runCatching {
        StageCheck.state.result?.facts?.let { com.fahadali.oneos.core.model.Profiles.resolve(it).profile?.id }
    }.getOrNull()

    /** Everything about the fixes on this phone, as plain text for the logs and reports (hotfix.txt). */
    fun status(ctx: Context): String = try {
        val profile = profileId(ctx)
        val snap = snapshot(ctx)
        val p = prefs(ctx)
        buildString {
            appendLine("OneOS fixes for app ${BuildConfig.VERSION_NAME} ($vc)")
            appendLine("keys in this app: ${HotfixKeys.ALL.keys.sorted().joinToString().ifEmpty { "none (fixes are off in this build)" }}")
            appendLine("built-in files only: ${if (isOptOut(ctx)) "yes" else "no"}; testing fixes: ${if (isTesting(ctx)) "yes" else "no"}")
            appendLine("profile: ${profile ?: "not known yet"}; rollout bucket: ${Hotfixes.bucket(installId(ctx))}")
            val h = current(ctx, profile)
            appendLine("in use for the next setup: ${h?.let { if (it.empty) "none (serial ${it.serial} reverts to the built-in files)" else describe(it) } ?: "none"}")
            if (h != null && !h.empty) {
                val names = AppAssets.hotfixNames(ctx, h)
                appendLine("  changes: ${names.entries.joinToString("; ") { (id, n) -> "$id: ${n.joinToString()}" }.ifEmpty { "nothing in this app's lists (built for another build)" }}")
            }
            for (ch in listOf(STABLE, TESTING)) {
                val all = cachedAll(ctx, ch)
                appendLine("$ch: ${if (all.isEmpty()) "none cached" else "${all.size} cached"}; highest seen ${highest(ctx, ch)}")
                for (c in all) {
                    val why = if (c.serial == h?.serial) null else skipReason(snap, c, profile) ?: "a higher serial is used"
                    appendLine("  ${describe(c)}${why?.let { w -> " [not used: $w]" } ?: " [in use]"}")
                }
            }
            appendLine("last setup used: ${activeSerial(ctx)?.let { "serial $it (${p.getString("active_channel_$vc", "")}): ${activeNames(ctx).sorted().joinToString()}" } ?: "built-in files"}")
            appendLine("turned off on this phone: ${snap.bad.entries.sortedBy { it.key }.joinToString("; ") { "${it.key} (${it.value})" }.ifEmpty { "none" }}")
            appendLine("applied while the system ran (last sessions): ${liveApplied(ctx).joinToString("; ").ifEmpty { "none" }}")
            val at = p.getLong("refreshed_at", 0L)
            appendLine(
                "last check: ${if (at == 0L) "never" else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", java.util.Locale.ROOT)
                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(at))}: ${p.getString("refresh_result", "")}",
            )
        }
    } catch (e: Throwable) {
        "OneOS fixes: status not read (${e.message})\n"
    }
}
