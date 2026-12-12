package com.fahadali.oneos.core.model

import java.io.File
import java.io.OutputStream
import java.util.Base64

/**
 * Pure protocol helpers for the iOSOnAnd tracker app-reports API (`POST /api/reports`, `GET /api/reports/{id}`).
 * Keeps multipart framing, JSON encoding, response parsing, and local report-ID history unit-testable on the JVM.
 */
object OneiosTrackerReport {
    const val MAX_TEXT = 2000
    const val MAX_FIELD = 120
    const val MAX_BUNDLE_BYTES = 100_000_000L
    const val LEGACY_MULTIPART_LIMIT = 32L * 1024 * 1024
    const val RAW_METADATA_HEADER = "X-OneiOS-Report"
    const val MAX_SAVED_REPORTS = 12

    data class Challenge(
        val nonce: String,
        val sig: String,
        val expiresAt: String,
        val difficulty: Int,
    )

    data class Payload(
        val works: String,
        val broken: String,
        val changed: String,
        val appVersion: String,
        val runtimeVersion: String,
        val deviceModel: String,
        val deviceSlug: String? = null,
        val settings: List<String> = emptyList(),
        val redactions: Map<String, Int> = emptyMap(),
        val metricsJson: String? = null,
        val attestationJson: String? = null,
    )

    fun parseChallenge(body: String): Result<Challenge> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
            ?: return Result.failure(IllegalStateException("Could not parse tracker challenge."))
        val nonce = (root["nonce"] as? String)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Tracker challenge missing nonce."))
        val sig = (root["sig"] as? String)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Tracker challenge missing sig."))
        val expiresAt = (root["expires_at"] as? String)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Tracker challenge missing expires_at."))
        val difficulty = (root["difficulty"] as? Number)?.toInt() ?: 16
        return Result.success(Challenge(nonce, sig, expiresAt, difficulty))
    }

    data class Submitted(
        val reportId: Int,
        val reportUrl: String,
        val issueNumber: Int?,
        val issueUrl: String,
        val issueState: String,
        val hasBundle: Boolean,
        val warning: String?,
    )

    data class Status(
        val reportId: Int,
        val reportUrl: String,
        val issueNumber: Int?,
        val issueUrl: String,
        val issueState: String,
        val hasBundle: Boolean,
        val brokenExcerpt: String,
        val createdAt: String,
    )

    fun payloadFrom(
        versions: OneiosBugReport.Versions,
        settings: List<String>,
        works: String,
        broken: String,
        changed: String,
        redactions: Map<String, Int> = emptyMap(),
        deviceSlug: String? = null,
        metricsJson: String? = null,
        attestationJson: String? = null,
    ): Payload {
        val appVer = "${versions.appName} (${versions.appCode})".trim().take(MAX_FIELD)
        val rt = buildString {
            append(versions.runtimeVersion ?: "not staged")
            if (versions.imageVersion != null) {
                append(" / iOS ").append(versions.imageVersion)
                if (versions.imageBuild != null) append(" (").append(versions.imageBuild).append(')')
            }
            val k = versions.imageKernel?.takeIf { it.isNotBlank() } ?: versions.runtimeKernel?.takeIf { it.isNotBlank() }
            if (k != null) append(" / k:").append(k.take(16))
        }.take(MAX_FIELD)
        val model = buildString {
            append(versions.phoneModel.trim())
            val dev = versions.phoneDevice.trim()
            if (dev.isNotEmpty() && dev != versions.phoneModel.trim()) {
                if (isNotEmpty()) append(' ')
                append('(').append(dev).append(')')
            }
            val rel = versions.androidRelease.trim()
            val bld = versions.androidBuild.trim()
            if (rel.isNotEmpty() || bld.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append("Android")
                if (rel.isNotEmpty()) append(' ').append(rel)
                if (bld.isNotEmpty()) append(" (").append(bld.take(36)).append(')')
            }
        }.take(MAX_FIELD)
        return Payload(
            works = works.trim().take(MAX_TEXT),
            broken = broken.trim().take(MAX_TEXT),
            changed = changed.trim().take(MAX_TEXT),
            appVersion = appVer,
            runtimeVersion = rt,
            deviceModel = model,
            deviceSlug = deviceSlug?.trim()?.takeIf { it.isNotEmpty() }?.take(64),
            settings = settings.take(64).map { it.take(120) },
            redactions = redactions.filter { (k, v) -> k.isNotEmpty() && k.length <= 40 && v >= 0 },
            metricsJson = metricsJson?.takeIf { it.isNotBlank() },
            attestationJson = attestationJson?.takeIf { it.isNotBlank() },
        )
    }

    /** Formats a shareable reference string linking a tracker report ID (and optional GitHub issue) for paste/copy. */
    fun referenceLine(reportId: Int, trackerUrl: String, issueNumber: Int? = null): String {
        val base = trackerUrl.trimEnd('/')
        val suffix = if (issueNumber != null && issueNumber > 0) " (GitHub #$issueNumber)" else ""
        return "Report #$reportId$suffix: $base/reports/$reportId"
    }

    /**
     * Builds a `multipart/form-data` payload with all text fields BEFORE the optional `file` part,
     * returning the exact `Content-Length` and a streaming writer so large ZIP bundles never buffer in RAM.
     */
    fun multipartBody(
        boundary: String,
        payload: Payload,
        bundleFile: File?,
        bundleName: String = "oneios-log-bundle.zip",
    ): Pair<Long, (OutputStream) -> Unit> {
        val prefix = StringBuilder()
        fun addField(name: String, value: String) {
            if (value.isEmpty()) return
            prefix.append("--").append(boundary).append("\r\n")
            prefix.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
            prefix.append(value).append("\r\n")
        }
        addField("works", payload.works)
        addField("broken", payload.broken)
        addField("changed", payload.changed)
        addField("app_version", payload.appVersion)
        addField("runtime_version", payload.runtimeVersion)
        addField("device_model", payload.deviceModel)
        payload.deviceSlug?.let { addField("device_slug", it) }
        if (payload.settings.isNotEmpty()) addField("settings", jsonStringArray(payload.settings))
        if (payload.redactions.isNotEmpty()) addField("redactions", jsonIntMap(payload.redactions))
        payload.metricsJson?.let { addField("metrics", it) }
        payload.attestationJson?.let { addField("attestation", it) }

        val fileHeaderBytes: ByteArray
        val fileLen: Long
        val closingBytes: ByteArray
        if (bundleFile != null) {
            val safeName = bundleName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val fh = buildString {
                append("--").append(boundary).append("\r\n")
                append("Content-Disposition: form-data; name=\"file\"; filename=\"").append(safeName).append("\"\r\n")
                append("Content-Type: application/zip\r\n\r\n")
            }
            fileHeaderBytes = fh.toByteArray(Charsets.UTF_8)
            fileLen = bundleFile.length()
            closingBytes = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        } else {
            fileHeaderBytes = ByteArray(0)
            fileLen = 0L
            closingBytes = "--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        }

        val prefixBytes = prefix.toString().toByteArray(Charsets.UTF_8)
        val totalLen = prefixBytes.size.toLong() + fileHeaderBytes.size.toLong() + fileLen + closingBytes.size.toLong()
        val writer: (OutputStream) -> Unit = { out ->
            out.write(prefixBytes)
            if (bundleFile != null) {
                out.write(fileHeaderBytes)
                bundleFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            out.write(closingBytes)
            out.flush()
        }
        return totalLen to writer
    }

    /** Encodes a text-only report (no log bundle) as `application/json`. */
    /** Raw ZIP submissions keep metadata out of the 100 MB request-body budget. */
    fun rawMetadataHeader(payload: Payload): String {
        val encoded = Base64.getEncoder().encodeToString(jsonBody(payload))
        require(encoded.length <= 64 * 1024) { "Report details are too long." }
        return encoded
    }

    fun jsonBody(payload: Payload): ByteArray {
        val parts = mutableListOf<String>()
        fun addStr(key: String, value: String) {
            if (value.isNotEmpty()) parts.add("\"$key\":${jsonQuote(value)}")
        }
        addStr("works", payload.works)
        addStr("broken", payload.broken)
        addStr("changed", payload.changed)
        addStr("app_version", payload.appVersion)
        addStr("runtime_version", payload.runtimeVersion)
        addStr("device_model", payload.deviceModel)
        payload.deviceSlug?.let { addStr("device_slug", it) }
        if (payload.settings.isNotEmpty()) parts.add("\"settings\":${jsonStringArray(payload.settings)}")
        if (payload.redactions.isNotEmpty()) parts.add("\"redactions\":${jsonIntMap(payload.redactions)}")
        payload.metricsJson?.let { parts.add("\"metrics\":${jsonQuote(it)}") }
        payload.attestationJson?.let { parts.add("\"attestation\":${jsonQuote(it)}") }
        return "{${parts.joinToString(",")}}".toByteArray(Charsets.UTF_8)
    }

    /** Parses the JSON response from `POST /api/reports` (201/202 success or 4xx/5xx `{error, hint}`). */
    fun parseSubmitResponse(trackerUrl: String, statusCode: Int, body: String): Result<Submitted> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
        if (statusCode != 201 && statusCode != 202) {
            val err = root?.get("error") as? String
            val hint = root?.get("hint") as? String
            val msg = when {
                !err.isNullOrBlank() && !hint.isNullOrBlank() -> "$err: $hint"
                !err.isNullOrBlank() -> err
                else -> "Tracker answered HTTP $statusCode"
            }
            return Result.failure(IllegalStateException(msg))
        }
        val report = root?.get("report") as? Map<*, *>
            ?: return Result.failure(IllegalStateException("Tracker response did not include report details."))
        val id = (report["id"] as? Number)?.toInt()
            ?: return Result.failure(IllegalStateException("Tracker response did not include a report ID."))
        val issueNum = (report["issue_number"] as? Number)?.toInt()?.takeIf { it > 0 }
        val issueUrl = (report["issue_url"] as? String).orEmpty()
        val issueState = (report["issue_state"] as? String).orEmpty().ifEmpty { "unknown" }
        val hasBundle = report["has_bundle"] as? Boolean ?: false
        val warning = (root["warning"] as? String)?.takeIf { it.isNotBlank() }
        val base = trackerUrl.trimEnd('/')
        return Result.success(
            Submitted(
                reportId = id,
                reportUrl = "$base/reports/$id",
                issueNumber = issueNum,
                issueUrl = issueUrl,
                issueState = issueState,
                hasBundle = hasBundle,
                warning = warning,
            ),
        )
    }

    /** Parses the JSON response from `GET /api/reports/{id}`. */
    fun parseReportStatus(trackerUrl: String, body: String): Result<Status> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
            ?: return Result.failure(IllegalStateException("Could not parse tracker response."))
        val report = root["report"] as? Map<*, *>
            ?: return Result.failure(IllegalStateException("Tracker response did not include report details."))
        val id = (report["id"] as? Number)?.toInt()
            ?: return Result.failure(IllegalStateException("Tracker response did not include a report ID."))
        val base = trackerUrl.trimEnd('/')
        return Result.success(
            Status(
                reportId = id,
                reportUrl = "$base/reports/$id",
                issueNumber = (report["issue_number"] as? Number)?.toInt()?.takeIf { it > 0 },
                issueUrl = (report["issue_url"] as? String).orEmpty(),
                issueState = (report["issue_state"] as? String).orEmpty().ifEmpty { "unknown" },
                hasBundle = report["has_bundle"] as? Boolean ?: false,
                brokenExcerpt = (report["broken_excerpt"] as? String).orEmpty(),
                createdAt = (report["created_at"] as? String).orEmpty().take(10),
            ),
        )
    }


    // --- Opt-in session performance telemetry (`POST /api/telemetry`) ---------------------------------------

    /** What the tracker stored for one session: its row id, and whether it already had these exact metrics. */
    data class TelemetrySent(val sessionId: Int, val duplicate: Boolean)

    /**
     * True when `oneios-tool serve report-attest`'s metrics describe a session worth sending: it ran
     * (`duration_s` > 0) and logged at least one frame-rate, temperature or battery sample. A phone that has
     * never booted iOS, or whose session log is gone, gives an empty summary and sends nothing.
     */
    fun telemetryWorthSending(metricsJson: String?): Boolean {
        val root = metricsJson?.takeIf { it.isNotBlank() }?.let { runCatching { JsonRead.parse(it) as? Map<*, *> }.getOrNull() }
            ?: return false
        val duration = (root["duration_s"] as? Number)?.toLong() ?: 0L
        if (duration <= 0L) return false
        fun has(section: String, vararg keys: String): Boolean {
            val m = root[section] as? Map<*, *> ?: return false
            return keys.any { m[it] is Number }
        }
        return has("fps", "avg") || has("temp", "soc_max_c", "battery_max_c") || has("battery", "discharge_avg_ma")
    }

    /**
     * The `POST /api/telemetry` body: the versions and phone as a report carries them ([payloadFrom]), the switch
     * lines, and the metrics and attestation as the exact strings `report-attest` produced (the attestation's
     * proof covers the metrics' SHA-256, so they are sent unchanged, as JSON strings). No free text.
     */
    fun telemetryJsonBody(payload: Payload): ByteArray {
        val metrics = requireNotNull(payload.metricsJson) { "telemetry needs metrics" }
        val attestation = requireNotNull(payload.attestationJson) { "telemetry needs an attestation" }
        val parts = mutableListOf<String>()
        fun addStr(key: String, value: String) {
            if (value.isNotEmpty()) parts.add("\"$key\":${jsonQuote(value)}")
        }
        addStr("app_version", payload.appVersion)
        addStr("runtime_version", payload.runtimeVersion)
        addStr("device_model", payload.deviceModel)
        payload.deviceSlug?.let { addStr("device_slug", it) }
        if (payload.settings.isNotEmpty()) parts.add("\"settings\":${jsonStringArray(payload.settings)}")
        parts.add("\"metrics\":${jsonQuote(metrics)}")
        parts.add("\"attestation\":${jsonQuote(attestation)}")
        return "{${parts.joinToString(",")}}".toByteArray(Charsets.UTF_8)
    }

    /** Parses `POST /api/telemetry`'s answer: 201 stored, 200 `duplicate`, anything else `{error, hint}`. */
    fun parseTelemetryResponse(statusCode: Int, body: String): Result<TelemetrySent> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
        if (statusCode != 200 && statusCode != 201) {
            val err = root?.get("error") as? String
            val hint = root?.get("hint") as? String
            val msg = when {
                !err.isNullOrBlank() && !hint.isNullOrBlank() -> "$err: $hint"
                !err.isNullOrBlank() -> err
                else -> "Tracker answered HTTP $statusCode"
            }
            return Result.failure(IllegalStateException(msg))
        }
        val session = root?.get("session") as? Map<*, *>
            ?: return Result.failure(IllegalStateException("Tracker response did not include the session."))
        val id = (session["id"] as? Number)?.toInt()
            ?: return Result.failure(IllegalStateException("Tracker response did not include a session ID."))
        return Result.success(TelemetrySent(id, root["duplicate"] == true))
    }

    fun reportId(raw: String): Int? =
        raw.trim().removePrefix("#").takeIf { it.length <= 9 && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it > 0 }

    fun rememberReport(current: List<Int>, id: Int): List<Int> =
        (listOf(id) + current.filter { it != id }).take(MAX_SAVED_REPORTS)

    private fun jsonQuote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    private fun jsonStringArray(items: List<String>): String =
        items.joinToString(separator = ",", prefix = "[", postfix = "]") { jsonQuote(it) }

    private fun jsonIntMap(map: Map<String, Int>): String =
        map.entries.sortedBy { it.key }.joinToString(separator = ",", prefix = "{", postfix = "}") { (k, v) -> "${jsonQuote(k)}:$v" }
}
