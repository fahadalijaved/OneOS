package com.fahadali.oneos.core.model

import java.util.Base64

/**
 * Pure protocol helpers for the iOSOnAnd tracker app-reports API (`POST /api/reports`, `GET /api/reports/{id}`).
 * Keeps multipart framing, JSON encoding, response parsing, and local report-ID history unit-testable on the JVM.
 */
object OneiosTrackerReport {
    const val MAX_TEXT = 2000
    const val MAX_FIELD = 120
    const val MAX_BUNDLE_BYTES = 100_000_000L
    const val RAW_METADATA_HEADER = "X-OneiOS-Report"
    const val RAW_PROFILE_HEADER = "X-OneiOS-Profile"
    const val MAX_SAVED_REPORTS = 12

    data class Challenge(
        val nonce: String,
        val sig: String,
        val expiresAt: String,
        val difficulty: Int,
        val upgradeFailure: Boolean = false,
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
        val profileInfo: Map<String, Any?>? = null,
        val sessionInfo: Map<String, Any?>? = null,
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
        return Result.success(Challenge(nonce, sig, expiresAt, difficulty, root["upgrade_failure"] == true))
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
        profileInfo: Map<String, Any?>? = null,
        sessionInfo: Map<String, Any?>? = null,
    ): Payload {
        val report = metricsJson == null
        val appVer = if (report) "OneOS ${versions.appName} (versionCode ${versions.appCode})"
            else "${versions.appName} (${versions.appCode})".trim()
        val rt = buildString {
            if (report) {
                append("Current: ").append(versions.runtimeLabel).append(" / ").append(versions.imageLabel)
                versions.engine?.let { append(" / ").append(it) }
                versions.sessionAbi?.let { append(" / ABI ").append(it) }
            } else {
                // Telemetry uses a session's version and never attributes installed kernels to it.
                append(versions.runtimeVersion ?: "not staged")
            }
        }.let { clip(it, MAX_FIELD) }
        // The tracker caps individual fields at 120 characters. Keep both full build IDs
        // on separate allowlisted lines, including for reports without a log attachment.
        val details = buildList {
            if (report) {
                versions.imageKernel?.let { add("current-image-kernel=$it") }
                versions.runtimeKernel?.let { add("current-runtime-kernel=$it") }
                versions.hostKernel?.let { add("android-kernel=$it") }
                versions.androidSdk?.let { add("android-api=$it") }
            }
            addAll(settings)
        }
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
        }.let { clip(it, MAX_FIELD) }
        return Payload(
            works = clip(works.trim(), MAX_TEXT),
            broken = clip(broken.trim(), MAX_TEXT),
            changed = clip(changed.trim(), MAX_TEXT),
            appVersion = clip(appVer, MAX_FIELD),
            runtimeVersion = rt,
            deviceModel = model,
            deviceSlug = deviceSlug?.trim()?.takeIf { it.isNotEmpty() }?.let { clip(it, 64) },
            settings = details.distinct().take(64).map { clip(it, MAX_FIELD) },
            redactions = redactions.filter { (k, v) -> k.isNotEmpty() && k.length <= 40 && v >= 0 },
            metricsJson = metricsJson?.takeIf { it.isNotBlank() },
            attestationJson = attestationJson?.takeIf { it.isNotBlank() },
            profileInfo = profileInfo?.takeIf { it.isNotEmpty() },
            sessionInfo = sessionInfo?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * Cuts [s] to at most [max] UTF-16 units without splitting a surrogate pair: a lone half of an emoji is encoded
     * as "?" in the UTF-8 body and the tracker stored a broken character at the end of a long note.
     */
    fun clip(s: String, max: Int): String {
        if (s.length <= max) return s
        val end = if (max > 0 && Character.isHighSurrogate(s[max - 1])) max - 1 else max
        return s.substring(0, end)
    }

    /**
     * True when an older runtime's `log-bundle` refused a log it could not redact as text (older runtimes took the
     * NUL padding xnuhost printed after the S24 Ultra's sensor names for binary, so every session log failed).
     */
    fun logsNeedRuntimeUpdate(message: String?): Boolean =
        message != null && "cannot be safely redacted as a distinct UTF-8 log" in message

    /** The text a tracker HTTP error shows: the server's `{error, hint}` when it sent one, else the status code. */
    fun httpError(statusCode: Int, body: String?): String {
        val root = body?.let { runCatching { JsonRead.parse(it) as? Map<*, *> }.getOrNull() }
        val err = root?.get("error") as? String
        val hint = root?.get("hint") as? String
        return when {
            !err.isNullOrBlank() && !hint.isNullOrBlank() -> "$err: $hint"
            !err.isNullOrBlank() -> err
            else -> "Tracker answered HTTP $statusCode"
        }
    }

    /** Formats a shareable reference string linking a tracker report ID (and optional GitHub issue) for paste/copy. */
    fun referenceLine(reportId: Int, trackerUrl: String, issueNumber: Int? = null): String {
        val base = trackerUrl.trimEnd('/')
        val suffix = if (issueNumber != null && issueNumber > 0) " (GitHub #$issueNumber)" else ""
        return "Report #$reportId$suffix: $base/reports/$reportId"
    }

    /** Raw ZIP submissions keep metadata out of the 100 MB request-body budget. */
    fun rawMetadataHeader(payload: Payload): String {
        val encoded = Base64.getEncoder().encodeToString(jsonBody(payload))
        require(encoded.length <= 64 * 1024) { "Report details are too long." }
        return encoded
    }

    fun jsonBody(payload: Payload): ByteArray {
        require(OneiosReportDraft.hasProblem(payload.broken)) { "Describe what’s broken." }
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
        payload.profileInfo?.takeIf { it.isNotEmpty() }?.let { parts.add("\"profile_info\":${jsonValue(it)}") }
        payload.sessionInfo?.takeIf { it.isNotEmpty() }?.let { parts.add("\"session_info\":${jsonValue(it)}") }
        return "{${parts.joinToString(",")}}".toByteArray(Charsets.UTF_8)
    }

    // --- Private admin-only device profile & session submission (`POST /api/device-profiles`) ---

    enum class ProfileKind(val wire: String) {
        SESSION_PROFILE("session_profile"),
        DEVICE_TEST("device_test"),
        BUG_REPORT("bug_report"),
    }

    data class DeviceProfilePayload(
        val kind: ProfileKind,
        val appVersion: String,
        val runtimeVersion: String,
        val deviceModel: String,
        val deviceSlug: String? = null,
        val attestationJson: String,
        val redactions: Map<String, Int> = emptyMap(),
        val profileInfo: Map<String, Any?> = emptyMap(),
        val sessionInfo: Map<String, Any?> = emptyMap(),
    )

    data class DeviceProfileSent(
        val profileId: Int,
        val bootVerified: Boolean,
        val returnedCleanly: Boolean,
        val hasBundle: Boolean,
        val runtimeVersion: String?,
        val runtimeEngine: String?,
        val warnings: List<String>,
    )

    fun deviceProfilePayloadFrom(
        kind: ProfileKind,
        versions: OneiosBugReport.Versions,
        attestationJson: String,
        redactions: Map<String, Int> = emptyMap(),
        profileInfo: Map<String, Any?> = emptyMap(),
        sessionInfo: Map<String, Any?> = emptyMap(),
        deviceSlug: String? = null,
    ): DeviceProfilePayload {
        val base = payloadFrom(
            versions = versions,
            settings = emptyList(),
            works = "",
            broken = "",
            changed = "",
            redactions = redactions,
            deviceSlug = deviceSlug,
            attestationJson = attestationJson,
            profileInfo = profileInfo,
            sessionInfo = sessionInfo,
        )
        return DeviceProfilePayload(
            kind = kind,
            appVersion = base.appVersion,
            runtimeVersion = base.runtimeVersion,
            deviceModel = base.deviceModel,
            deviceSlug = base.deviceSlug,
            attestationJson = attestationJson,
            redactions = base.redactions,
            profileInfo = profileInfo,
            sessionInfo = sessionInfo,
        )
    }

    fun deviceProfileJsonBody(payload: DeviceProfilePayload): ByteArray {
        require(payload.attestationJson.isNotBlank()) { "Private profile submissions require PoW attestation." }
        val parts = mutableListOf<String>()
        fun addStr(key: String, value: String) {
            if (value.isNotEmpty()) parts.add("\"$key\":${jsonQuote(value)}")
        }
        addStr("kind", payload.kind.wire)
        addStr("app_version", payload.appVersion)
        addStr("runtime_version", payload.runtimeVersion)
        addStr("device_model", payload.deviceModel)
        payload.deviceSlug?.let { addStr("device_slug", it) }
        parts.add("\"attestation\":${jsonQuote(payload.attestationJson)}")
        if (payload.redactions.isNotEmpty()) parts.add("\"redactions\":${jsonIntMap(payload.redactions)}")
        if (payload.profileInfo.isNotEmpty()) parts.add("\"profile_info\":${jsonValue(payload.profileInfo)}")
        if (payload.sessionInfo.isNotEmpty()) parts.add("\"session_info\":${jsonValue(payload.sessionInfo)}")
        return "{${parts.joinToString(",")}}".toByteArray(Charsets.UTF_8)
    }

    /** Raw ZIP upload metadata header (`X-OneiOS-Profile`) for `POST /api/device-profiles`. */
    fun rawProfileHeader(payload: DeviceProfilePayload): String {
        val encoded = Base64.getEncoder().encodeToString(deviceProfileJsonBody(payload))
        require(encoded.length <= 64 * 1024) { "Profile details are too long." }
        return encoded
    }

    /** Parses the JSON response from `POST /api/device-profiles`. */
    fun parseDeviceProfileResponse(statusCode: Int, body: String): Result<DeviceProfileSent> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
        if (statusCode != 200 && statusCode != 201) {
            return Result.failure(IllegalStateException(httpError(statusCode, body)))
        }
        val profile = root?.get("profile") as? Map<*, *>
            ?: return Result.failure(IllegalStateException("Tracker response did not include profile details."))
        val id = (profile["id"] as? Number)?.toInt()
            ?: return Result.failure(IllegalStateException("Tracker response did not include a profile ID."))
        val verification = root["verification"] as? Map<*, *>
        val bootVerified = (verification?.get("boot_verified") as? Boolean)
            ?: (profile["boot_verified"] as? Boolean) ?: false
        val returnedCleanly = verification?.get("returned_cleanly") as? Boolean ?: false
        val hasBundle = profile["has_bundle"] as? Boolean ?: false
        val runtimeVersion = (verification?.get("runtime_version") as? String)?.takeIf { it.isNotBlank() }
        val runtimeEngine = (verification?.get("runtime_engine") as? String)?.takeIf { it.isNotBlank() }
        val warnings = (verification?.get("warnings") as? List<*>)?.mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }.orEmpty()
        return Result.success(
            DeviceProfileSent(
                profileId = id,
                bootVerified = bootVerified,
                returnedCleanly = returnedCleanly,
                hasBundle = hasBundle,
                runtimeVersion = runtimeVersion,
                runtimeEngine = runtimeEngine,
                warnings = warnings,
            ),
        )
    }

    /** Parses the JSON response from `POST /api/reports` (201/202 success or 4xx/5xx `{error, hint}`). */
    fun parseSubmitResponse(trackerUrl: String, statusCode: Int, body: String): Result<Submitted> {
        val root = runCatching { JsonRead.parse(body) as? Map<*, *> }.getOrNull()
        if (statusCode != 201 && statusCode != 202) {
            return Result.failure(IllegalStateException(httpError(statusCode, body)))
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
    class TelemetryHttpError(val status: Int, message: String) : IllegalStateException(message)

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
        val faults = root["faults"] as? Map<*, *>
        return has("fps", "avg") || has("temp", "soc_max_c", "case_max_c", "battery_max_c") || has("battery", "discharge_avg_ma") ||
            faults?.values?.any { (it as? Number)?.toDouble()?.let { count -> count > 0 } == true } == true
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
            return Result.failure(TelemetryHttpError(statusCode, httpError(statusCode, body)))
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

    private fun jsonValue(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> if (value) "true" else "false"
        is Int, is Long, is Short, is Byte -> value.toString()
        is Double -> if (value.isFinite()) value.toString() else "null"
        is Float -> if (value.isFinite()) value.toString() else "null"
        is String -> jsonQuote(value)
        is Iterable<*> -> value.joinToString(separator = ",", prefix = "[", postfix = "]") { jsonValue(it) }
        is Map<*, *> -> value.entries
            .filter { it.key is String }
            .joinToString(separator = ",", prefix = "{", postfix = "}") { (k, v) -> "${jsonQuote(k as String)}:${jsonValue(v)}" }
        else -> jsonQuote(value.toString())
    }
}
