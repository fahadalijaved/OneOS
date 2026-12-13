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
    private const val KEY_NOTES_TAG = "notes_tag"
    private const val KEY_NOTES_TITLE = "notes_title"
    private const val KEY_NOTES_BODY = "notes_body"
    private const val KEY_NOTES_DATE = "notes_date"
    private const val KEY_NOTES_URL = "notes_url"
    private const val KEY_NOTES_APP_VER = "notes_app_ver"
    private const val KEY_NOTES_APP_CODE = "notes_app_code"
    private const val KEY_INST_TAG = "inst_notes_tag"
    private const val KEY_INST_TITLE = "inst_notes_title"
    private const val KEY_INST_BODY = "inst_notes_body"
    private const val KEY_INST_DATE = "inst_notes_date"
    private const val KEY_INST_URL = "inst_notes_url"
    private const val KEY_INST_APP_VER = "inst_notes_app_ver"
    private const val KEY_INST_APP_CODE = "inst_notes_app_code"
    private const val MAX_CACHED_BODY = 32_768

    private enum class AppSource { ONEIOS_RELEASES, UPSTREAM_ONEOS }

    // Switch only once upstream publishes a compatible package signed by the installed build's key.
    private val appSource = AppSource.ONEIOS_RELEASES

    @Volatile private var running = false
    @Volatile private var nextTryAt = 0L

    /** The available APK whose metadata and checksum were fetched; installation still verifies the APK itself. */
    @Volatile var app: AppUpdate? = null
        private set

    /** Last non-fatal check error message (null when the last check succeeded). */
    @Volatile var lastError: String? = null
        private set

    val isRunning: Boolean get() = running

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Called on the main thread after each answered look; returns the call that stops listening. */
    fun observe(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    fun latestRuntime(ctx: Context): String? = prefs(ctx).getString(KEY_LATEST, null)

    fun lastCheckedAt(ctx: Context): Long = prefs(ctx).getLong(KEY_CHECKED, 0L)

    /** Cached release notes for the newest `akshaynexus/OneiOS` release seen; null before any check succeeds. */
    fun latestReleaseNotes(ctx: Context): OneiosAppReleases.ReleaseNotes? = readNotes(
        prefs(ctx), KEY_NOTES_TAG, KEY_NOTES_TITLE, KEY_NOTES_BODY, KEY_NOTES_DATE, KEY_NOTES_URL, KEY_NOTES_APP_VER, KEY_NOTES_APP_CODE,
    )

    /** Cached release notes specifically matching this installed `BuildConfig.VERSION_CODE`, if found in GitHub releases. */
    fun installedReleaseNotes(ctx: Context): OneiosAppReleases.ReleaseNotes? {
        val notes = readNotes(
            prefs(ctx), KEY_INST_TAG, KEY_INST_TITLE, KEY_INST_BODY, KEY_INST_DATE, KEY_INST_URL, KEY_INST_APP_VER, KEY_INST_APP_CODE,
        )
        return notes?.takeIf { it.appVersionCode == BuildConfig.VERSION_CODE }
    }

    /** Best release notes for the What's New viewer: installed version match first, else latest release. */
    fun whatsNewNotes(ctx: Context): OneiosAppReleases.ReleaseNotes? =
        installedReleaseNotes(ctx)?.takeIf { it.body.isNotBlank() } ?: latestReleaseNotes(ctx)

    private fun readNotes(
        p: android.content.SharedPreferences,
        kTag: String,
        kTitle: String,
        kBody: String,
        kDate: String,
        kUrl: String,
        kAppVer: String,
        kAppCode: String,
    ): OneiosAppReleases.ReleaseNotes? {
        val tag = p.getString(kTag, null)?.takeIf { it.isNotBlank() } ?: return null
        val title = p.getString(kTitle, null)?.takeIf { it.isNotBlank() } ?: tag
        val body = p.getString(kBody, null).orEmpty()
        val date = p.getString(kDate, null)?.takeIf { it.isNotBlank() }
        val url = p.getString(kUrl, null)?.takeIf { it.isNotBlank() } ?: "${OneiosReleases.PAGE_URL}/tag/$tag"
        val appVer = p.getString(kAppVer, null)?.takeIf { it.isNotBlank() }
        val appCode = p.getInt(kAppCode, 0).takeIf { it > 0 }
        return OneiosAppReleases.ReleaseNotes(tag, title, body, date, url, appVer, appCode)
    }

    private fun writeNotes(
        edit: android.content.SharedPreferences.Editor,
        n: OneiosAppReleases.ReleaseNotes,
        kTag: String,
        kTitle: String,
        kBody: String,
        kDate: String,
        kUrl: String,
        kAppVer: String,
        kAppCode: String,
    ) {
        edit.putString(kTag, n.tag)
            .putString(kTitle, n.title)
            .putString(kBody, n.body.take(MAX_CACHED_BODY))
            .putString(kDate, n.publishedAt)
            .putString(kUrl, n.htmlUrl)
            .putString(kAppVer, n.appVersionName)
            .putInt(kAppCode, n.appVersionCode ?: 0)
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Looks now when due ([force]: now, as Check for updates); one small request on a thread of its own. */
    fun run(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        // (A start of the app always looks once: the APK on offer is not kept across runs.)
        val due = OneiosUpdates.checkDue(now, if (lookedThisRun) prefs(app).getLong(KEY_CHECKED, 0) else 0, nextTryAt, force)
        if (running || !due) return
        running = true
        if (force) AppUpdater.clearSnooze(app)
        AppUpdater.markChecking(app, force)
        Thread({
            val r = runCatching { fetch(checkApp = !AppUpdater.testChannel(app)) }
            val at = System.currentTimeMillis()
            r.onSuccess { fetched ->
                lookedThisRun = true
                lastError = null
                val edit = prefs(app).edit().putLong(KEY_CHECKED, at)
                if (fetched.runtime != null) edit.putString(KEY_LATEST, fetched.runtime)
                fetched.releases.firstOrNull { it.body.isNotBlank() }?.let { latest ->
                    writeNotes(
                        edit, latest, KEY_NOTES_TAG, KEY_NOTES_TITLE, KEY_NOTES_BODY, KEY_NOTES_DATE, KEY_NOTES_URL,
                        KEY_NOTES_APP_VER, KEY_NOTES_APP_CODE,
                    )
                }
                OneiosAppReleases.notesForInstalled(fetched.releases, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
                    ?.takeIf { it.body.isNotBlank() }
                    ?.let { installed ->
                        writeNotes(
                            edit, installed, KEY_INST_TAG, KEY_INST_TITLE, KEY_INST_BODY, KEY_INST_DATE, KEY_INST_URL,
                            KEY_INST_APP_VER, KEY_INST_APP_CODE,
                        )
                    }
                edit.apply()
                this.app = fetched.apk.getOrNull()
                AppUpdater.offer(app, fetched.apk)
            }.onFailure {
                nextTryAt = at + OneiosUpdates.RETRY_MS
                val msg = it.message ?: it.javaClass.simpleName
                lastError = msg
                AppUpdater.offerFailed("Could not check for an update: $msg")
            }
            running = false
            Handler(Looper.getMainLooper()).post {
                listeners.forEach { it() }
                OneiosJob.nudge()
            }
        }, "oneos-update-check").start()
    }

    @Volatile private var lookedThisRun = false

    private data class Fetched(
        val runtime: String?,
        val apk: Result<AppUpdate?>,
        val releases: List<OneiosAppReleases.ReleaseNotes>,
    )

    private fun fetch(checkApp: Boolean): Fetched {
        val recent = runCatching {
            OneiosAppReleases.recent(get(OneiosAppReleases.RECENT_API, 1 shl 20)).getOrThrow()
        }.getOrElse { primaryErr ->
            runCatching {
                OneiosAppReleases.latestFallback(get(OneiosReleases.LATEST_API, 256 * 1024)).getOrThrow()
            }.getOrElse { throw primaryErr }
        }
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
        return Fetched(recent.runtime?.version, apk, recent.releases)
    }

    private fun get(url: String, max: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "OneOS/${BuildConfig.VERSION_NAME}")
            val code = c.responseCode
            if (code == 403 || code == 429) throw IOException("GitHub rate limit reached (HTTP $code). Try again later.")
            if (code != HttpURLConnection.HTTP_OK) throw IOException("GitHub answered HTTP $code")
            val bytes = c.inputStream.use { it.readNBytes(max + 1) }
            if (bytes.size > max) throw IOException("GitHub response exceeds $max bytes")
            return bytes.toString(Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }
}
