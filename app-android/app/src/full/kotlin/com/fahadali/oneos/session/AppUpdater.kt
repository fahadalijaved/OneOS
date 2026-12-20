package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.AppUpdate
import com.fahadali.oneos.core.model.AppUpdatePolicy
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.SuState
import com.fahadali.oneos.core.root.RootScript
import com.fahadali.oneos.core.root.SuProbe
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * OneOS updates itself (0.4.41; owner: "include apk updater in OneOS rather than
 * shipping APK over and over ... all of them have root"). [check] reads the
 * configured release source (rate-limited, or when asked);
 * [install] downloads the APK it names into `files/oneos-update/OneOS.apk`,
 * checks its size and SHA-256, that it is this app (package name), signed with
 * the certificate this copy is signed with and a higher versionCode, and root
 * `selfupdate` installs it: the app closes and opens again as the new version.
 * The package set files are downloaded by Prepare (SetDownloader), so the APK
 * is small and an update does not download any system's files again.
 *
 * Without root (0.4.45; owner: a phone whose root was off after a restart got
 * "The update didn't install" on every try) Android's own installer installs
 * the same checked APK and asks the user to confirm ([Phase.CONFIRM]);
 * setting up and switching still need root.
 */
object AppUpdater : BackgroundJob<AppUpdater.State>(State(), "oneos-update") {
    enum class Phase { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, INSTALLING, CONFIRM, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val update: AppUpdate? = null,
        val percent: Int = 0,
        val message: String? = null,
        val failedStep: Int = if (update == null) R.string.settings_check_updates_title else R.string.oneios_error_update_install,
    ) {
        val busy: Boolean get() = phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.INSTALLING
    }

    private const val PREFS = "oneos-update"
    private const val KEY_SNOOZED = "snoozed_release"
    private const val KEY_LAST_SEEN_CODE = "last_seen_version_code"
    private const val APK = "OneOS.apk"
    private const val ROOT_PROBE_MS = 15_000L
    private val NO_ROOT get() = AppText.get(R.string.job_update_no_root)
    private const val CHECK_EVERY_MS = 6 * 3600_000L

    @Volatile private var cancelled = false

    /** Android installer's confirmation for the update handed to it without root ([Phase.CONFIRM]). */
    @Volatile private var confirmIntent: Intent? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Records the initial versionCode baseline on a fresh install without triggering a post-upgrade What's New dialog. */
    fun initVersionTracking(ctx: Context) {
        val p = prefs(ctx)
        if (p.getInt(KEY_LAST_SEEN_CODE, 0) <= 0) {
            p.edit().putInt(KEY_LAST_SEEN_CODE, BuildConfig.VERSION_CODE).apply()
        }
    }

    fun lastSeenVersionCode(ctx: Context): Int = prefs(ctx).getInt(KEY_LAST_SEEN_CODE, BuildConfig.VERSION_CODE)

    fun markWhatsNewSeen(ctx: Context) {
        prefs(ctx).edit().putInt(KEY_LAST_SEEN_CODE, BuildConfig.VERSION_CODE).apply()
    }

    fun shouldShowWhatsNew(ctx: Context): Boolean {
        val notes = UpdateCheck.installedReleaseNotes(ctx)
        val hasAvailableUpdate = state.update?.newerThan(BuildConfig.VERSION_CODE) == true
        return AppUpdatePolicy.shouldShowWhatsNewAfterUpgrade(
            currentCode = BuildConfig.VERSION_CODE,
            lastSeenCode = lastSeenVersionCode(ctx),
            changelogBody = notes?.body,
            hasAvailableUpdate = hasAvailableUpdate,
            busy = state.busy,
        )
    }

    /** Snoozes update banners/prompts for [update]'s release tag ("Later"). Manual checks still offer it. */
    fun snooze(ctx: Context, update: AppUpdate) {
        prefs(ctx).edit().putString(KEY_SNOOZED, AppUpdatePolicy.snoozeKey(update)).apply()
        update(state)
    }

    fun snoozedKey(ctx: Context): String? = prefs(ctx).getString(KEY_SNOOZED, null)

    fun isSnoozed(ctx: Context, update: AppUpdate? = state.update): Boolean =
        AppUpdatePolicy.isSnoozed(update, snoozedKey(ctx))

    fun clearSnooze(ctx: Context) {
        prefs(ctx).edit().remove(KEY_SNOOZED).apply()
    }

    fun shouldShowBanner(ctx: Context, update: AppUpdate? = state.update): Boolean {
        val active = state.busy || state.phase == Phase.FAILED || state.phase == Phase.CONFIRM
        return AppUpdatePolicy.shouldShowBanner(update, BuildConfig.VERSION_CODE, snoozedKey(ctx), active)
    }

    /**
     * The team's test channel (Debug settings): update.json from the owner's Drive instead of GitHub, on
     * while a test channel code is stored (0.4.56: [AppUpdate.testUrl]; the 0.4.41-0.4.55 switch is gone).
     */
    fun testCode(ctx: Context): String? =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("test_code", null)
            ?.takeIf { AppUpdate.testUrl(it) != null }

    fun testChannel(ctx: Context): Boolean = testCode(ctx) != null

    /** Stores [code] (empty: test channel off); false when it is no test channel code. */
    fun setTestCode(ctx: Context, code: String): Boolean {
        if (replacingApp) return false
        val c = code.trim()
        if (c.isNotEmpty() && AppUpdate.testUrl(c) == null) return false
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("test_code", c.ifEmpty { null }).remove("test_channel").apply()
        if (!state.busy) update(State())
        check(ctx, force = true)
        return true
    }

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, "oneos-update").apply { mkdirs() }

    internal val replacingApp: Boolean
        get() = state.phase == Phase.DOWNLOADING || state.phase == Phase.INSTALLING || state.phase == Phase.CONFIRM

    private fun othersBusy(): Boolean = AppUpdateBusyCheck.isBlocked(
        oneiosPhase = OneiosJob.state.phase,
        toolFlow = OneiosToolJob.state.flow,
        stageCheckBusy = StageCheck.state.busy,
        prepareBusy = PrepareJob.state.busy,
        launchBusy = LaunchJob.state.busy,
        logJobBusy = LogJob.state.busy,
        oldStagesPhase = OldStagesJob.state.phase,
        removeBusy = RemoveJob.state.busy,
        confWriting = OneiosConfJob.state.writing,
        storageSaving = OneiosStorageJob.state.saving,
    )

    /**
     * Checks for a newer OneOS APK: the test channel keeps its own update.json; normal builds check recent OneiOS
     * GitHub releases through [UpdateCheck] (signed with the OneiOS debug key, shared with the runtime check).
     */
    fun check(ctx: Context, force: Boolean = false) {
        if (state.busy || state.phase == Phase.CONFIRM) return
        val app = ctx.applicationContext
        val testUrl = AppUpdate.testUrl(testCode(app))
        if (testUrl == null) {
            UpdateCheck.run(app, force)
            return
        }
        if (force) clearSnooze(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && state.phase != Phase.IDLE && now - prefs.getLong("checked", 0) < CHECK_EVERY_MS) return
        update(state.copy(phase = Phase.CHECKING, message = null))
        executor.execute {
            val r = runCatching { AppUpdate.parse(fetchText(testUrl), test = true).getOrThrow() }
            prefs.edit().putLong("checked", now).apply()
            val u = r.getOrNull()
            update(
                when {
                    u == null -> State(Phase.FAILED, message = AppText.get(R.string.job_update_check_failed, r.exceptionOrNull()?.let(OneiosFailure::cause) ?: AppText.get(R.string.job_update_no_answer)))
                    u.newerThan(BuildConfig.VERSION_CODE) -> State(Phase.AVAILABLE, u)
                    else -> State(Phase.CURRENT, u)
                },
            )
            cleanOldApks(app, u)
        }
    }

    /** Publish metadata from the selected source; download/install still verifies hash, package, newer code and signer. */
    internal fun offer(app: Context, candidate: Result<AppUpdate?>) {
        if (testCode(app) != null) return
        if (replacingApp) return
        val failure = candidate.exceptionOrNull()
        val u = candidate.getOrNull()?.takeIf { it.newerThan(BuildConfig.VERSION_CODE) }
        update(
            when {
                failure != null -> State(Phase.FAILED, message = AppText.get(R.string.job_update_check_failed, OneiosFailure.cause(failure)))
                u != null -> State(Phase.AVAILABLE, u)
                else -> State(Phase.CURRENT)
            },
        )
        cleanOldApks(app, u)
    }

    internal fun markChecking(app: Context, force: Boolean) {
        if (testCode(app) != null || state.busy || state.phase == Phase.CONFIRM) return
        if (force || state.phase == Phase.IDLE) update(state.copy(phase = Phase.CHECKING, message = null))
    }

    internal fun offerFailed(message: String) {
        if (state.phase == Phase.CHECKING) update(State(Phase.FAILED, message = message))
    }

    private fun cleanOldApks(app: Context, u: AppUpdate?) {
        // The APK an earlier update installed stayed in files/oneos-update (0.4.44): only the
        // update on offer is kept (its part, to resume, or its download, checked again before use).
        val keep = u?.takeIf { it.newerThan(BuildConfig.VERSION_CODE) }?.let { setOf("OneOS-${it.versionCode}.part", APK) }.orEmpty()
        dir(app).listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
    }

    fun canInstall(): Boolean =
        state.phase == Phase.AVAILABLE || ((state.phase == Phase.FAILED || state.phase == Phase.CONFIRM) && state.update != null)

    /** A failed confirmation must not implicitly start a second installation. */
    fun confirm(ctx: Context) {
        if (state.phase != Phase.CONFIRM) return
        runCatching {
            ctx.startActivity(checkNotNull(confirmIntent) { AppText.get(R.string.oneios_error_update_confirm) })
        }.onFailure {
            update(State(Phase.FAILED, state.update, message = OneiosFailure.cause(it), failedStep = R.string.oneios_error_update_install))
        }
    }

    /** Downloads, checks and installs [State.update]; the app is replaced and reopened. */
    fun install(ctx: Context) {
        val u = state.update ?: return
        if (state.busy || state.phase == Phase.CONFIRM || !u.newerThan(BuildConfig.VERSION_CODE)) return
        if (othersBusy()) {
            update(State(Phase.FAILED, u, message = AppText.get(R.string.job_update_busy)))
            return
        }
        val app = ctx.applicationContext
        cancelled = false
        update(State(Phase.DOWNLOADING, u))
        executor.execute {
            var step = R.string.oneios_error_update_download
            val r = runCatching {
                val apk = File(dir(app), APK)
                val part = File(dir(app), "OneOS-${u.versionCode}.part")
                // The download an earlier try checked is used again (0.4.45): Try again downloaded it each time.
                val have = apk.length() == u.bytes && runCatching { SetDownloader.verify(apk, u.bytes, u.sha256, "OneOS ${u.versionName}") }.isSuccess
                if (!have) {
                    dir(app).listFiles()?.filter { it != part }?.forEach { it.delete() }
                    if (part.length() > u.bytes) part.delete()
                    SetDownloader.download(part, u.apk, u.bytes, "OneOS ${u.versionName}", { cancelled }) { done ->
                        val pct = (done * 100 / u.bytes).toInt()
                        if (pct != state.percent) update(State(Phase.DOWNLOADING, u, pct))
                    }
                    step = R.string.oneios_error_update_verify
                    SetDownloader.verify(part, u.bytes, u.sha256, "OneOS ${u.versionName}")
                    if (!part.renameTo(apk)) throw IOException(AppText.get(R.string.job_update_keep_failed))
                }
                step = R.string.oneios_error_update_verify
                apk.setReadable(true, false)
                checkApk(app, apk, u)
                step = R.string.oneios_error_update_install
                update(State(Phase.INSTALLING, u, 100))
                val su = SuProbe.runId(ROOT_PROBE_MS)
                if (su.state == SuState.GRANTED && su.uid == 0) {
                    val reply = RootVerbs.run(app, RootScript.Verb.SELFUPDATE, listOf(u.bytes.toString(), u.sha256, u.versionCode.toString()), silenceMs = 5 * 60_000L)
                    // On success the install closes this app before the reply ends; still here means it did not install.
                    if (!reply.ok) throw IOException(reply.problem ?: AppText.get(R.string.job_update_root_failed))
                    false
                } else {
                    installWithAndroid(app, apk)
                    true
                }
            }
            when {
                r.isFailure -> update(State(Phase.FAILED, u, message = AppText.get(R.string.job_update_not_installed,
                    r.exceptionOrNull()?.let(OneiosFailure::cause) ?: AppText.get(R.string.job_update_unknown_error)), failedStep = step))
                // Android's installer may have answered already ([onInstallerResult]).
                r.getOrNull() == true -> if (state.phase == Phase.INSTALLING) update(State(Phase.CONFIRM, u, 100, NO_ROOT))
                else -> update(State(Phase.INSTALLING, u, 100, AppText.get(R.string.job_update_installed_as, u.versionName)))
            }
        }
    }

    /**
     * The checked APK to Android's installer, for a phone without root: the same app, the same
     * certificate, a newer build, so Android updates it in place once the user confirms (and, the
     * first time, allows OneOS to install apps). [ResultReceiver] gets the answer.
     */
    private fun installWithAndroid(app: Context, apk: File) {
        confirmIntent = null
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { s ->
                s.openWrite(APK, 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    s.fsync(out)
                }
                val result = Intent(app, ResultReceiver::class.java).setPackage(app.packageName)
                val pending = PendingIntent.getBroadcast(app, id, result, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw IOException(AppText.get(R.string.job_update_installer_refused, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Android installer's answers for [installWithAndroid]. */
    class ResultReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = AppUpdater.onInstallerResult(ctx, intent)
    }

    private fun onInstallerResult(ctx: Context, intent: Intent) {
        val u = state.update
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = (
                    if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    ) ?: run {
                    confirmIntent = null
                    update(State(Phase.FAILED, u, message = AppText.get(R.string.oneios_error_update_confirm), failedStep = R.string.oneios_error_update_install))
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                confirmIntent = confirm
                update(State(Phase.CONFIRM, u, 100, NO_ROOT))
                // Opens while OneOS is in front; else the Update line opens it ([confirm]).
                runCatching { ctx.startActivity(confirm) }
            }
            PackageInstaller.STATUS_SUCCESS -> update(State(Phase.INSTALLING, u, 100, AppText.get(R.string.job_update_installed_open)))
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                confirmIntent = null
                update(State(Phase.FAILED, u, message = AppText.get(R.string.job_update_cancelled)))
            }
            else -> {
                confirmIntent = null
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                update(State(Phase.FAILED, u, message = AppText.get(R.string.job_update_installer_said, why)))
            }
        }
    }

    fun cancel() {
        cancelled = true
    }

    /** This app, signed with this copy's certificate, and newer than it. */
    private fun checkApk(ctx: Context, apk: File, u: AppUpdate) {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException(AppText.get(R.string.job_update_not_app))
        if (info.packageName != ctx.packageName) throw IOException(AppText.get(R.string.job_update_wrong_package, info.packageName))
        if (info.longVersionCode != u.versionCode.toLong()) throw IOException(AppText.get(R.string.job_update_wrong_build, info.longVersionCode, u.versionCode))
        if (info.longVersionCode <= BuildConfig.VERSION_CODE) throw IOException(AppText.get(R.string.job_update_not_newer))
        val mine = pm.getPackageInfo(ctx.packageName, flags).signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val theirs = info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        if (mine.isEmpty() || mine != theirs) {
            throw IOException(AppText.get(R.string.job_update_wrong_key))
        }
    }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 20_000
        c.instanceFollowRedirects = true
        try {
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { AppUpdate.readMetadata(it, 4096) }
        } finally {
            c.disconnect()
        }
    }
}

/** Pure JVM-testable bridge from app session job states to [AppUpdatePolicy.isBlockedByOtherJobs] (issue #436). */
internal object AppUpdateBusyCheck {
    fun activeJobs(
        oneiosPhase: OneiosJob.Phase = OneiosJob.Phase.IDLE,
        toolFlow: OneiosToolJob.Flow? = null,
        stageCheckBusy: Boolean = false,
        prepareBusy: Boolean = false,
        launchBusy: Boolean = false,
        logJobBusy: Boolean = false,
        oldStagesPhase: OldStagesJob.Phase = OldStagesJob.Phase.IDLE,
        removeBusy: Boolean = false,
        confWriting: Boolean = false,
        storageSaving: Boolean = false,
    ): AppUpdatePolicy.ActiveJobs = AppUpdatePolicy.ActiveJobs(
        oneiosMutating = oneiosPhase != OneiosJob.Phase.IDLE && oneiosPhase != OneiosJob.Phase.CHECKING,
        oneiosToolWork = toolFlow?.mode == "work",
        prepareBusy = prepareBusy,
        launchBusy = launchBusy,
        oldStagesMutating = oldStagesPhase == OldStagesJob.Phase.DELETING || oldStagesPhase == OldStagesJob.Phase.RESTORING,
        removeBusy = removeBusy,
        confWriting = confWriting,
        storageSaving = storageSaving,
        oneiosChecking = oneiosPhase == OneiosJob.Phase.CHECKING,
        oneiosToolRead = toolFlow?.mode == "read",
        stageCheckBusy = stageCheckBusy,
        logJobBusy = logJobBusy,
        oldStagesListing = oldStagesPhase == OldStagesJob.Phase.LISTING,
    )

    fun isBlocked(
        oneiosPhase: OneiosJob.Phase = OneiosJob.Phase.IDLE,
        toolFlow: OneiosToolJob.Flow? = null,
        stageCheckBusy: Boolean = false,
        prepareBusy: Boolean = false,
        launchBusy: Boolean = false,
        logJobBusy: Boolean = false,
        oldStagesPhase: OldStagesJob.Phase = OldStagesJob.Phase.IDLE,
        removeBusy: Boolean = false,
        confWriting: Boolean = false,
        storageSaving: Boolean = false,
    ): Boolean = AppUpdatePolicy.isBlockedByOtherJobs(
        activeJobs(
            oneiosPhase = oneiosPhase,
            toolFlow = toolFlow,
            stageCheckBusy = stageCheckBusy,
            prepareBusy = prepareBusy,
            launchBusy = launchBusy,
            logJobBusy = logJobBusy,
            oldStagesPhase = oldStagesPhase,
            removeBusy = removeBusy,
            confWriting = confWriting,
            storageSaving = storageSaving,
        ),
    )
}
