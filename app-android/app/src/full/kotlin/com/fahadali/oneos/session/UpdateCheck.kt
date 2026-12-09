package com.fahadali.oneos.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.AppUpdate
import com.fahadali.oneos.core.model.OneiosAppReleases
import com.fahadali.oneos.core.model.OneiosReleases
import com.fahadali.oneos.core.model.OneiosUpdates
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The one look for updates (the owner, 2026-11-28: "updates should be checked automatically: the runtime, the kernel
 * and the app itself"; docs/oneios.md, "Updates"). One request to GitHub lists recent OneiOS releases. It finds the runtime and APK independently
 * so a runtime-only release does not hide an APK. The future upstream APK channel is a code setting only.
 * Asked at app start and whenever the main screen or iOS 27's page is shown, at most once an hour
 * ([OneiosUpdates.CHECK_EVERY_MS]; 10 minutes after a look that got no answer): no loop, no background timer.
 * Whether the kernel is due is the phone's own state (the image's kernel.kc against the staged runtime's kernel),
 * read by the screens, not from GitHub.
 */
object UpdateCheck {
    private const val PREFS = "oneios_auto"
    private const val KEY_CHECKED = "checked_at"
    private const val KEY_LATEST = "latest"

    private enum class AppSource { ONEIOS_RELEASES, UPSTREAM_ONEOS }

    // Switch only once upstream publishes a compatible package signed by the installed build's key.
    private val appSource = AppSource.ONEIOS_RELEASES

    @Volatile private var running = false
    @Volatile private var nextTryAt = 0L

    /** The available APK whose metadata and checksum were fetched; installation still verifies the APK itself. */
    @Volatile var app: AppUpdate? = null
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Called on the main thread after each answered look; returns the call that stops listening. */
    fun observe(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    fun latestRuntime(ctx: Context): String? = prefs(ctx).getString(KEY_LATEST, null)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Looks now when due ([force]: now, as Check for updates); one small request on a thread of its own. */
    fun run(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        // (A start of the app always looks once: the APK on offer is not kept across runs.)
        val due = OneiosUpdates.checkDue(now, if (lookedThisRun) prefs(app).getLong(KEY_CHECKED, 0) else 0, nextTryAt, force)
        if (running || !due) return
        running = true
        AppUpdater.markChecking(app, force)
        Thread({
            val r = runCatching { fetch(checkApp = !AppUpdater.testChannel(app)) }
            val at = System.currentTimeMillis()
            r.onSuccess { (runtime, apk) ->
                lookedThisRun = true
                prefs(app).edit().putLong(KEY_CHECKED, at).apply { if (runtime != null) putString(KEY_LATEST, runtime) }.apply()
                this.app = apk.getOrNull()
                AppUpdater.offer(app, apk)
            }.onFailure {
                nextTryAt = at + OneiosUpdates.RETRY_MS
                AppUpdater.offerFailed("Could not check for an update: ${it.message ?: it.javaClass.simpleName}")
            }
            running = false
            Handler(Looper.getMainLooper()).post {
                listeners.forEach { it() }
                OneiosJob.nudge()
            }
        }, "oneos-update-check").start()
    }

    @Volatile private var lookedThisRun = false

    private fun fetch(checkApp: Boolean): Pair<String?, Result<AppUpdate?>> {
        val recent = OneiosAppReleases.recent(get(OneiosAppReleases.RECENT_API, 1 shl 20)).getOrThrow()
        val apk = runCatching {
            if (!checkApp) null else when (appSource) {
                AppSource.ONEIOS_RELEASES -> recent.app?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }?.let { r ->
                    val sha = OneiosReleases.parseSha256(get(r.sha256Url, 4096), r.assetName)
                        ?: throw IOException("${r.assetName}.sha256 does not match the release APK")
                    r.update(sha)
                }
                AppSource.UPSTREAM_ONEOS -> AppUpdate.parse(get(AppUpdate.URL, 4096)).getOrThrow()
                    .takeIf { it.newerThan(BuildConfig.VERSION_CODE) }
            }
        }
        return recent.runtime?.version to apk
    }

    private fun get(url: String, max: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "OneOS")
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("GitHub answered HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readNBytes(max + 1) }
            if (bytes.size > max) throw IOException("GitHub response exceeds $max bytes")
            return bytes.toString(Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }
}
