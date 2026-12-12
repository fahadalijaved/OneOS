package com.fahadali.oneos.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosTelemetryCharts
import com.fahadali.oneos.core.model.OneiosTelemetryConsent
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
 * Optional numeric performance telemetry. Status refreshes may send only the latest finished session;
 * historical data is sent only after the user explicitly selects it in the report menu.
 */
object OneiosTelemetry {
    private const val ENABLED = "shareTelemetry"
    private const val CHARTS = "telemetryCharts"
    private const val COMPARISON = "telemetryVersionComparison"
    private const val SENT = "telemetrySentFingerprints"
    private const val LAST_RESULT = "telemetryLastResult"
    private const val MAX_SENT = 96
    private const val MIN_ATTEMPT_MS = 30_000L
    private val running = AtomicBoolean(false)
    @Volatile private var lastAutoAttempt = -MIN_ATTEMPT_MS

    private fun choice(ctx: Context): Boolean? = OneiosReporting.prefs(ctx).let { prefs ->
        if (prefs.contains(ENABLED)) prefs.getBoolean(ENABLED, false) else null
    }

    fun enabled(ctx: Context): Boolean = OneiosTelemetryConsent.sharingEnabled(choice(ctx))

    fun shouldOfferConsent(ctx: Context, trackerAvailable: Boolean, sessionBusy: Boolean): Boolean =
        OneiosTelemetryConsent.shouldOffer(choice(ctx), trackerAvailable, sessionBusy)

    @Synchronized
    fun setEnabled(ctx: Context, on: Boolean) {
        OneiosReporting.prefs(ctx).edit().apply {
            putBoolean(ENABLED, on)
            if (!on) {
                remove(CHARTS)
                remove(COMPARISON)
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

    fun lastResult(ctx: Context): String? = OneiosReporting.prefs(ctx).getString(LAST_RESULT, null)

    fun maybeSend(ctx: Context, status: OneiosStatus?) {
        val app = ctx.applicationContext
        if (!enabled(app) || !OneiosReporting.trackerAvailable) return
        if (status == null || !status.staged || status.sessionOpen || !online(app)) return
        if (android.os.SystemClock.elapsedRealtime() - lastAutoAttempt < MIN_ATTEMPT_MS) return
        send(app, all = false, onDone = null)
    }

    fun sendNow(ctx: Context, all: Boolean, onDone: (String) -> Unit) {
        send(ctx.applicationContext, all, onDone)
    }

    private fun online(app: Context): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun send(app: Context, all: Boolean, onDone: ((String) -> Unit)?) {
        if (!running.compareAndSet(false, true)) {
            onDone?.let { main { it(app.getString(R.string.oneios_telemetry_busy)) } }
            return
        }
        val automatic = onDone == null
        if (automatic) lastAutoAttempt = android.os.SystemClock.elapsedRealtime()
        Thread({
            try {
                val words = try {
                    run(app, all, automatic)
                } catch (e: Exception) {
                    app.getString(R.string.oneios_telemetry_failed, e.message ?: e.javaClass.simpleName)
                }
                if (words != null) {
                    OneiosReporting.prefs(app).edit().putString(LAST_RESULT, words).apply()
                    onDone?.let { main { it(words) } }
                }
            } finally {
                running.set(false)
            }
        }, "oneos-oneios-telemetry").start()
    }

    private fun run(app: Context, all: Boolean, automatic: Boolean): String? {
        if (!OneiosReporting.trackerAvailable) return app.getString(R.string.oneios_telemetry_no_tracker)
        if (!online(app)) return app.getString(R.string.oneios_telemetry_offline)
        if (OneiosJob.state.status?.sessionOpen == true) return app.getString(R.string.oneios_telemetry_no_session)
        val sessions = OneiosLogsJob.performanceSessions() ?: return app.getString(R.string.oneios_telemetry_history_tool)
        val selected = if (all) sessions else sessions.take(1)
        if (selected.isEmpty()) return app.getString(R.string.oneios_telemetry_no_session)
        val p = OneiosReporting.prefs(app)
        val seen = p.getString(SENT, null).orEmpty().split(',').filter { it.isNotEmpty() }.toMutableList()
        var sentCount = 0
        var skipped = 0
        var unavailable = 0
        var lastSessionId: Int? = null
        for ((index, entry) in selected.withIndex()) {
            if (automatic && !enabled(app)) return null
            if (entry.fingerprint != null && entry.fingerprint in seen) {
                skipped++
                continue
            }
            try {
                val challenge = OneiosReporting.fetchTrackerChallenge().getOrThrow()
                val att = OneiosLogsJob.attestTextReport(challenge, entry)
                val metrics = att?.metricsJson
                val proof = att?.attestationJson
                val version = OneiosTelemetryCharts.performanceRuntime(metrics)
                val charts = OneiosTelemetryCharts.fromMetrics(metrics)
                if (version == null || (entry.runtimeVersion != null && version != entry.runtimeVersion) || proof.isNullOrBlank() || metrics == null ||
                    (entry.fingerprint != null && att?.fingerprint != entry.fingerprint) ||
                    (charts == null && !OneiosTrackerReport.telemetryWorthSending(metrics))
                ) {
                    unavailable++
                    continue
                }
                val key = entry.fingerprint ?: sha256(metrics)
                if (charts != null) saveCharts(app, charts, version, key, latest = index == 0)
                if (key in seen) {
                    skipped++
                    continue
                }
                val versions = OneiosLogsActivity.versions(app).copy(
                    runtimeVersion = version,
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
                if (automatic && !enabled(app)) return null
                val attributed = if (entry.id == "session") payload else payload.copy(appVersion = "")
                val receipt = post(OneiosTrackerReport.telemetryJsonBody(attributed)).getOrThrow()
                if (receipt.duplicate) skipped++ else {
                    sentCount++
                    lastSessionId = receipt.sessionId
                }
                seen.add(key)
                p.edit().putString(SENT, seen.takeLast(MAX_SENT).joinToString(",")).apply()
            } catch (e: Exception) {
                if (!all) throw e
                // Stop on a network or tracker error (including rate limits). The next manual send
                // skips accepted sessions; don't silently restart historic uploads in the background.
                return app.getString(R.string.oneios_telemetry_batch_partial, sentCount, skipped, unavailable, selected.size)
            }
        }
        if (all) return app.getString(R.string.oneios_telemetry_batch_done, sentCount, skipped, unavailable)
        return when {
            lastSessionId != null -> app.getString(R.string.oneios_telemetry_sent, lastSessionId)
            skipped != 0 && automatic -> null
            skipped != 0 -> app.getString(R.string.oneios_telemetry_already)
            else -> app.getString(R.string.oneios_telemetry_no_session)
        }
    }

    private fun post(body: ByteArray): Result<OneiosTrackerReport.TelemetrySent> {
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
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else (connection.errorStream ?: connection.inputStream)
            val text = stream.bufferedReader(Charsets.UTF_8).use { reader ->
                val out = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0 || out.length + n > 64 * 1024) break
                    out.append(buf, 0, n)
                }
                out.toString()
            }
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
