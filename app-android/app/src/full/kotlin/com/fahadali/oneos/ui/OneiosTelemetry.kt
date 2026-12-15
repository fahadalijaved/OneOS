package com.fahadali.oneos.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosTelemetryCharts
import com.fahadali.oneos.core.model.OneiosTelemetryConsent
import com.fahadali.oneos.core.model.OneiosTool
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosLogsJob
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional numeric performance telemetry. The default automatic scope is the latest finished session.
 * Only a separately approved backfill can continue sending history on later status refreshes.
 */
object OneiosTelemetry {
    private const val ENABLED = "shareTelemetry"
    private const val HISTORY_PENDING = "telemetryHistoryPending"
    private const val HISTORY_RETRY_AT = "telemetryHistoryRetryAt"
    private const val CHARTS = "telemetryCharts"
    private const val COMPARISON = "telemetryVersionComparison"
    private const val SENT = "telemetrySentFingerprints"
    private const val LAST_RESULT = "telemetryLastResult"
    private const val LAST_FAILED = "telemetryLastFailed"
    private const val MAX_SENT = 96
    private const val MIN_ATTEMPT_MS = 30_000L
    private const val TRACKER_RATE_LIMIT_MS = 60 * 60 * 1_000L
    private val running = AtomicBoolean(false)
    @Volatile private var lastAutoAttempt = -MIN_ATTEMPT_MS
    @Volatile private var consentRevision = 0L

    private fun choice(ctx: Context): Boolean? = OneiosReporting.prefs(ctx).let { prefs ->
        if (prefs.contains(ENABLED)) prefs.getBoolean(ENABLED, false) else null
    }

    fun enabled(ctx: Context): Boolean = OneiosTelemetryConsent.sharingEnabled(choice(ctx))

    fun shouldOfferConsent(ctx: Context, trackerAvailable: Boolean, sessionBusy: Boolean): Boolean =
        OneiosTelemetryConsent.shouldOffer(choice(ctx), trackerAvailable, sessionBusy)

    @Synchronized
    fun setEnabled(ctx: Context, on: Boolean, includeHistory: Boolean = false) {
        if (!on) consentRevision++
        OneiosReporting.prefs(ctx).edit().apply {
            putBoolean(ENABLED, on)
            if (!on) {
                remove(CHARTS)
                remove(COMPARISON)
                remove(HISTORY_PENDING)
                remove(HISTORY_RETRY_AT)
            } else if (includeHistory) {
                putBoolean(HISTORY_PENDING, true)
            }
        }.apply()
    }

    fun charts(ctx: Context): OneiosTelemetryCharts? =
        if (enabled(ctx)) OneiosTelemetryCharts.fromCache(OneiosReporting.prefs(ctx).getString(CHARTS, null)) else null

    private fun comparisonRows(ctx: Context): List<JSONObject> {
        val encoded = OneiosReporting.prefs(ctx).getString(COMPARISON, null) ?: return emptyList()
        val rows = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        return (0 until rows.length().coerceAtMost(32)).mapNotNull { rows.optJSONObject(it) }
    }

    fun comparison(ctx: Context): List<OneiosTelemetryCharts.Summary> {
        if (!enabled(ctx)) return emptyList()
        return comparisonRows(ctx).mapNotNull { r ->
            val version = r.optString("version").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            fun point(k: String) = r.optDouble(k).takeIf { it.isFinite() }
            OneiosTelemetryCharts.Summary(version, point("fps"), point("soc"), point("case"), point("bat"))
        }
    }

    @Synchronized
    private fun saveCharts(ctx: Context, charts: OneiosTelemetryCharts, version: String, key: String, latest: Boolean) {
        if (!enabled(ctx)) return
        val summary = charts.summarize(version)
        val new = JSONObject().apply {
            put("key", key)
            put("version", version)
            put("fps", summary.fps)
            put("soc", summary.socC)
            put("case", summary.caseC)
            put("bat", summary.batteryC)
        }
        val past = comparisonRows(ctx).filterNot { it.optString("key") == key }.take(31)
        OneiosReporting.prefs(ctx).edit().apply {
            if (latest) putString(CHARTS, charts.encode())
            putString(COMPARISON, JSONArray(listOf(new) + past).toString())
        }.apply()
    }

    fun lastResult(ctx: Context): String? = OneiosReporting.prefs(ctx).getString(LAST_RESULT, null)?.let {
        // Older versions stored the exception as-is.
        OneiosErrors.preview(OneiosFailure("", it, "")).reason
    }

    fun lastFailure(ctx: Context): OneiosFailure? = lastResult(ctx)?.takeIf {
        OneiosReporting.prefs(ctx).getBoolean(LAST_FAILED, false)
    }?.let { failure(ctx, it) }

    private fun failure(ctx: Context, reason: String) = OneiosFailure(
        ctx.getString(R.string.oneios_reporting_send_telemetry), reason, ctx.getString(R.string.oneios_error_telemetry_hint),
    )

    fun maybeSend(ctx: Context, status: OneiosStatus?) {
        val app = ctx.applicationContext
        if (!OneiosReporting.trackerAvailable) return
        val prefs = OneiosReporting.prefs(app)
        val scope = OneiosTelemetryConsent.automaticScope(
            choice(app),
            prefs.getBoolean(HISTORY_PENDING, false),
            prefs.getLong(HISTORY_RETRY_AT, 0L),
            System.currentTimeMillis(),
        ) ?: return
        if (status == null || !status.staged || status.sessionOpen || !online(app)) return
        if (android.os.SystemClock.elapsedRealtime() - lastAutoAttempt < MIN_ATTEMPT_MS) return
        send(app, all = scope == OneiosTelemetryConsent.AutomaticScope.PENDING_HISTORY, onDone = null)
    }

    fun sendNow(ctx: Context, all: Boolean, resumeHistory: Boolean, onDone: (String, OneiosFailure?) -> Unit) {
        send(ctx.applicationContext, all, onDone, resumeHistory)
    }

    private fun online(app: Context): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun send(app: Context, all: Boolean, onDone: ((String, OneiosFailure?) -> Unit)?, resumeHistory: Boolean = false) {
        if (!running.compareAndSet(false, true)) {
            onDone?.let { main { it(app.getString(R.string.oneios_telemetry_busy), null) } }
            return
        }
        val automatic = onDone == null || resumeHistory
        val consentAtStart = consentRevision
        if (automatic) lastAutoAttempt = android.os.SystemClock.elapsedRealtime()
        Thread({
            try {
                var problem: OneiosFailure? = null
                val words = try {
                    run(app, all, automatic, quiet = onDone == null, consentAtStart = consentAtStart)
                } catch (e: Exception) {
                    val issue = OneiosErrors.preview(failure(app, OneiosFailure.cause(e)))
                    problem = issue
                    issue.reason
                }
                if (words != null) {
                    OneiosReporting.prefs(app).edit().putString(LAST_RESULT, words).putBoolean(LAST_FAILED, problem != null).apply()
                    onDone?.let { main { it(words, problem) } }
                }
            } finally {
                running.set(false)
            }
        }, "oneos-oneios-telemetry").start()
    }

    @Synchronized
    private fun finishHistory(app: Context, consentAtStart: Long) {
        if (consentAtStart == consentRevision) {
            OneiosReporting.prefs(app).edit().remove(HISTORY_PENDING).remove(HISTORY_RETRY_AT).apply()
        }
    }

    @Synchronized
    private fun delayHistory(app: Context, consentAtStart: Long) {
        val prefs = OneiosReporting.prefs(app)
        if (consentAtStart == consentRevision && prefs.getBoolean(HISTORY_PENDING, false)) {
            prefs.edit().putLong(HISTORY_RETRY_AT, System.currentTimeMillis() + TRACKER_RATE_LIMIT_MS).apply()
        }
    }

    private fun run(app: Context, all: Boolean, automatic: Boolean, quiet: Boolean, consentAtStart: Long): String? {
        val prefs = OneiosReporting.prefs(app)
        fun maySend() = OneiosTelemetryConsent.mayContinue(automatic, choice(app), consentAtStart, consentRevision) &&
            (!automatic || !all || prefs.getBoolean(HISTORY_PENDING, false))
        val stopped = if (quiet) null else app.getString(R.string.oneios_telemetry_stopped)
        if (!maySend()) return stopped
        check(OneiosReporting.trackerAvailable) { app.getString(R.string.oneios_telemetry_no_tracker) }
        check(online(app)) { app.getString(R.string.oneios_telemetry_offline) }
        check(OneiosJob.state.status?.sessionOpen != true) { app.getString(R.string.oneios_error_session_open) }
        val sessions = OneiosLogsJob.performanceSessions()
        val selected = if (all) sessions else sessions.take(1)
        if (selected.isEmpty()) {
            if (all) finishHistory(app, consentAtStart)
            return app.getString(R.string.oneios_telemetry_no_session)
        }
        val seen = prefs.getString(SENT, null).orEmpty().split(',').filter { it.isNotEmpty() }.toMutableList()
        var sentCount = 0
        var skipped = 0
        var unavailable = 0
        var unfinished: Exception? = null
        var lastSessionId: Int? = null
        for ((index, entry) in selected.withIndex()) {
            if (!maySend()) return stopped
            if (entry.fingerprint != null && entry.fingerprint in seen) {
                skipped++
                continue
            }
            try {
                val challenge = OneiosReporting.fetchTrackerChallenge().getOrThrow()
                if (!maySend()) return stopped
                val att = try {
                    OneiosLogsJob.attestTextReport(challenge, entry)
                } catch (e: Exception) {
                    if (!all) throw e
                    if (unfinished == null) unfinished = e
                    unavailable++
                    continue
                }
                val metrics = att.metricsJson
                val proof = att.attestationJson
                val runtime = OneiosTelemetryCharts.performanceRuntime(metrics)
                val fingerprint = OneiosTool.telemetryFingerprint(att.fingerprint)
                val charts = OneiosTelemetryCharts.fromMetrics(metrics)
                if (runtime == null || (entry.runtimeVersion != null && runtime.version != entry.runtimeVersion) ||
                    (entry.runtimeEngine != null && runtime.engine != entry.runtimeEngine) || proof.isNullOrBlank() || metrics == null ||
                    (entry.fingerprint != null && fingerprint != entry.fingerprint) ||
                    (charts == null && !OneiosTrackerReport.telemetryWorthSending(metrics))
                ) {
                    unavailable++
                    continue
                }
                val metricsHash = sha256(metrics)
                val key = fingerprint ?: metricsHash
                if (!maySend()) return stopped
                if (charts != null) saveCharts(app, charts, runtime.version, key, latest = index == 0)
                if (key in seen || metricsHash in seen) {
                    skipped++
                    continue
                }
                val versions = OneiosLogsActivity.versions(app).copy(
                    runtimeVersion = runtime.version,
                    imageVersion = null,
                    imageBuild = null,
                    imageKernel = null,
                    runtimeKernel = null,
                )
                val payload = OneiosTrackerReport.payloadFrom(
                    versions = versions,
                    settings = emptyList(),
                    works = "",
                    broken = "",
                    changed = "",
                    metricsJson = metrics,
                    attestationJson = proof,
                )
                if (!maySend()) return stopped
                val attributed = if (entry.id == "session") payload else payload.copy(appVersion = "")
                val receipt = post(OneiosTrackerReport.telemetryJsonBody(attributed), ::maySend)?.getOrThrow() ?: return stopped
                if (receipt.duplicate) skipped++ else {
                    sentCount++
                    lastSessionId = receipt.sessionId
                }
                seen.add(key)
                prefs.edit().putString(SENT, seen.takeLast(MAX_SENT).joinToString(",")).apply()
            } catch (e: Exception) {
                if (!maySend()) return stopped
                if (!all) throw e
                // Accepted fingerprints stay recorded. A separately approved backfill can resume
                // at a later eligible status check; a one-time send started in the menu stays manual.
                val partial = app.getString(R.string.oneios_telemetry_batch_partial, sentCount, skipped, unavailable, selected.size)
                val progress = if (e is OneiosTrackerReport.TelemetryHttpError && e.status == 429) {
                    delayHistory(app, consentAtStart)
                    app.getString(R.string.oneios_telemetry_rate_limited, partial)
                } else partial
                throw IllegalStateException(progress, e)
            }
        }
        if (all) {
            if (unfinished != null) throw IllegalStateException(
                app.getString(R.string.oneios_telemetry_batch_partial, sentCount, skipped, unavailable, selected.size), unfinished,
            )
            finishHistory(app, consentAtStart)
            return app.getString(R.string.oneios_telemetry_batch_done, sentCount, skipped, unavailable)
        }
        return when {
            lastSessionId != null -> app.getString(R.string.oneios_telemetry_sent, lastSessionId)
            skipped != 0 && automatic -> null
            skipped != 0 -> app.getString(R.string.oneios_telemetry_already)
            else -> app.getString(R.string.oneios_telemetry_no_session)
        }
    }

    private fun post(body: ByteArray, maySend: () -> Boolean): Result<OneiosTrackerReport.TelemetrySent>? {
        val connection = URL("${OneiosReporting.trackerUrl}/api/telemetry").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer ${BuildConfig.ONEIOS_TRACKER_KEY}")
            connection.setRequestProperty("User-Agent", "OneOS-OneiOS/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(body.size)
            if (!maySend()) return null
            connection.outputStream.use {
                if (!maySend()) return null
                it.write(body)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val out = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0 || out.length + n > 64 * 1024) break
                    out.append(buf, 0, n)
                }
                out.toString()
            }.orEmpty()
            OneiosTrackerReport.parseTelemetryResponse(code, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private fun main(block: () -> Unit) {
        handler.post(block)
    }
}
