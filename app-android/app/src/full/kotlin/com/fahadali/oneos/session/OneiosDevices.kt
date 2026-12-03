package com.fahadali.oneos.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.fahadali.oneos.core.model.OneiosHostDevices
import java.io.File

/**
 * The supported OneiOS host devices, read from the OneiOS repo itself (docs/oneios.md, "The device list is
 * de-centralized into the OneiOS repo"). OneiOS commits the manifest its host table generates at the repo root
 * (`devices.json`, kept in step by oneios-tool's guard test), and this fetches it from
 * [OneiosHostDevices.REMOTE_URL] so the app knows a new phone before any runtime is staged. The resolution order is
 * [OneiosHostDevices.resolve]'s: the fresh fetch of this run, the last-good cached copy in the app's files dir, the
 * staged runtime's `lib/devices.json` copy ([noteStagedRuntime] saves it when the app stages the package,
 * [clearStagedRuntime] forgets it when the runtime is removed), then the built-in `Profiles.BUILT_IN`.
 *
 * Like [UpdateCheck]: one small request at most once a day ([FETCH_EVERY_MS]; [RETRY_MS] after one that got no
 * answer), on a thread of its own with a few seconds' timeouts ([OneiosHostDevices.TIMEOUT_MS]) — no screen waits
 * for it, and offline it stays silent and the order falls through (the cache, the staged copy, the built-in list).
 * The screens read [state] (published after every background change) and hear [observe]; a job that already runs off
 * the main thread computes [current] itself.
 */
object OneiosDevices {
    /** How often the committed manifest is fetched by itself: at most once a day (no loop: a screen's check asks). */
    const val FETCH_EVERY_MS = 24L * 60 * 60 * 1000

    /** After a fetch that got no answer (offline, GitHub refused), the next one in 30 minutes. */
    const val RETRY_MS = 30L * 60 * 1000

    /** The resolution the screens see; [OneiosHostDevices.Source.BUILT_IN] with no rows until something answers. */
    @Volatile var state: OneiosHostDevices.Resolved = OneiosHostDevices.Resolved(null, OneiosHostDevices.Source.BUILT_IN)
        private set

    @Volatile private var running = false
    @Volatile private var nextTryAt = 0L

    /** The fresh fetch of this run, with the time it landed (epoch ms); null before the first answered one. */
    @Volatile private var fresh: String? = null
    @Volatile private var freshAt: Long? = null

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Called on the main thread after every published change; returns the call that stops listening. */
    fun observe(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    private fun dir(app: Context): File = app.applicationContext.filesDir

    /**
     * The current resolution, computed now from memory and the two small cache files — never from the network. Call
     * it off the main thread (a job's background work); the screens read [state] instead.
     */
    fun current(app: Context): OneiosHostDevices.Resolved {
        val dir = dir(app)
        val cached = OneiosHostDevices.loadCache(dir)
        val staged = OneiosHostDevices.loadStaged(dir)
        val r = OneiosHostDevices.resolve(fresh, cached?.first, staged?.first)
        val at = when (r.source) {
            OneiosHostDevices.Source.FETCHED -> freshAt
            OneiosHostDevices.Source.CACHED -> cached?.second
            OneiosHostDevices.Source.STAGED -> staged?.second
            OneiosHostDevices.Source.BUILT_IN -> null
        }
        return r.copy(at = at)
    }

    /**
     * Fetches the committed manifest when it is due ([force]: now, as Check again's side look): one small request on
     * a thread of its own, the answer cached and published. A look that got no answer stays silent.
     */
    fun maybeFetch(app: Context, force: Boolean = false) {
        if (running) return
        val a = app.applicationContext
        val now = System.currentTimeMillis()
        val age = OneiosHostDevices.loadCache(dir(a))?.second ?: 0
        if (!force && (now < nextTryAt || now - age < FETCH_EVERY_MS)) return
        running = true
        Thread({
            val text = OneiosHostDevices.fetch()
            val at = System.currentTimeMillis()
            if (text != null) {
                fresh = text
                freshAt = at
                OneiosHostDevices.saveCache(dir(a), text, at)
                nextTryAt = 0
            } else {
                nextTryAt = at + RETRY_MS
            }
            running = false
            publish(a)
        }, "oneos-devices").start()
    }

    /**
     * The staged runtime's `lib/devices.json`, read from the package while it is staged ([json] is its text): saved
     * as source 3 of the order, with [now] (the staging's time) beside it. A failed save only loses the source.
     */
    fun noteStagedRuntime(app: Context, json: String, now: Long = System.currentTimeMillis()) {
        OneiosHostDevices.saveStaged(dir(app), json, now)
        publish(app)
    }

    /** Forgets the staged runtime's copy (the runtime was removed); the fetched cache stays. */
    fun clearStagedRuntime(app: Context) {
        OneiosHostDevices.clearStaged(dir(app))
        publish(app)
    }

    /** Recomputes [state] and tells the listeners on the main thread. */
    private fun publish(app: Context) {
        state = current(app)
        Handler(Looper.getMainLooper()).post { listeners.forEach { it() } }
    }
}
