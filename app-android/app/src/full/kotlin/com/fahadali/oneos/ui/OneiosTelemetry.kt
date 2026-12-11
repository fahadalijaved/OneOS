package com.fahadali.oneos.ui

import android.content.Context
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosReportDraft
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosLogsJob
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Opt-in session performance telemetry (off by default; "Share performance telemetry" in the report settings).
 *
 * After a OneiOS session has ended, the app asks `oneios-tool serve report-attest` on the phone for the summary of
 * the session's redacted `xnuhost.log` (duration, FPS avg/min/max, SoC/case/battery temperatures, battery discharge,
 * panic/fault/jetsam/crash counts, which parts worked or logged an error) together with the proof-of-work over it,
 * and sends that to the iOSOnAnd tracker (`POST /api/telemetry`) with the app's report key. No free text, no log
 * file and no GitHub issue: it exists so the developers can see how each runtime build performs on each phone.
 *
 * It runs at most once every [MIN_INTERVAL_MS] and only when no session is open or returning, no other tool job
 * runs, and the summary differs from the last one sent from this phone (the tracker also answers a re-send as a
 * duplicate). Every failure is silent: telemetry never gets in the way of switching.
 */
object OneiosTelemetry {
    private const val ENABLED = "shareTelemetry"
    private const val LAST_TRY = "telemetryLastTry"
    private const val LAST_SHA = "telemetryLastSha"
    private const val LAST_RESULT = "telemetryLastResult"
    private const val MIN_INTERVAL_MS = 30L * 60 * 1000

    private val running = AtomicBoolean(false)

    fun enabled(ctx: Context): Boolean = OneiosReporting.prefs(ctx).getBoolean(ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        OneiosReporting.prefs(ctx).edit().putBoolean(ENABLED, on).apply()
    }

    /** The last outcome in words (for the settings dialog), or null when nothing was tried yet. */
    fun lastResult(ctx: Context): String? = OneiosReporting.prefs(ctx).getString(LAST_RESULT, null)

    /**
     * Called after every status check: sends the last session's telemetry when the user opted in, the build can
     * reach the tracker, a staged runtime is there and no session is open. Returns at once; the work is on its own
     * thread.
     */
    fun maybeSend(ctx: Context, status: OneiosStatus?) {
        val app = ctx.applicationContext
        if (!enabled(app) || !OneiosReporting.trackerAvailable) return
        if (status == null || !status.staged || status.sessionOpen) return
        val p = OneiosReporting.prefs(app)
        if (System.currentTimeMillis() - p.getLong(LAST_TRY, 0L) < MIN_INTERVAL_MS) return
        send(app, force = false, onDone = null)
    }

    /** "Send performance telemetry now" from the report menu: no interval, same checks; [onDone] on the main thread. */
    fun sendNow(ctx: Context, onDone: (String) -> Unit) {
        send(ctx.applicationContext, force = true, onDone = onDone)
    }

    private fun send(app: Context, force: Boolean, onDone: ((String) -> Unit)?) {
        if (!running.compareAndSet(false, true)) {
            onDone?.let { main { it(app.getString(R.string.oneios_telemetry_busy)) } }
            return
        }
        val p = OneiosReporting.prefs(app)
        p.edit().putLong(LAST_TRY, System.currentTimeMillis()).apply()
        Thread({
            val words = try {
                run(app, force)
            } catch (t: Throwable) {
                app.getString(R.string.oneios_telemetry_failed, t.message ?: t.javaClass.simpleName)
            } finally {
                running.set(false)
            }
            p.edit().putString(LAST_RESULT, words).apply()
            onDone?.let { main { it(words) } }
        }, "oneos-oneios-telemetry").start()
    }

    private fun run(app: Context, force: Boolean): String {
        if (!OneiosReporting.trackerAvailable) return app.getString(R.string.oneios_telemetry_no_tracker)
        val challenge = OneiosReporting.fetchTrackerChallenge().getOrThrow()
        val att = OneiosLogsJob.attestTextReport(challenge)
            ?: return app.getString(R.string.oneios_telemetry_no_tool)
        val metrics = att.metricsJson
        val attestation = att.attestationJson
        if (attestation.isNullOrBlank() || !OneiosTrackerReport.telemetryWorthSending(metrics)) {
            return app.getString(R.string.oneios_telemetry_no_session)
        }
        val sha = sha256(metrics!!)
        val p = OneiosReporting.prefs(app)
        if (!force && p.getString(LAST_SHA, null) == sha) return app.getString(R.string.oneios_telemetry_already)
        val conf = OneiosConfJob.state.takeUnless { it.loading || it.problem != null }?.show
        val payload = OneiosTrackerReport.payloadFrom(
            versions = OneiosLogsActivity.versions(app),
            settings = OneiosReportDraft.settings(conf),
            works = "",
            broken = "",
            changed = "",
            metricsJson = metrics,
            attestationJson = attestation,
        )
        val sent = post(OneiosTrackerReport.telemetryJsonBody(payload)).getOrThrow()
        p.edit().putString(LAST_SHA, sha).apply()
        return if (sent.duplicate) app.getString(R.string.oneios_telemetry_already) else app.getString(R.string.oneios_telemetry_sent, sent.sessionId)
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
