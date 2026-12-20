package com.fahadali.oneos.core.model

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Operation log, never a session-log export. Only record closed vocabulary, build numbers,
 * timings and numeric storage/error codes. A tool failure may contain arbitrary output.
 */
class OneiosUpgrade(
    val kind: Kind,
    app: String,
    runtime: String?,
    from: String?,
    to: String?,
    private val started: Long,
) {
    enum class Kind { NATIVE, RUNTIME, IMAGE, KERNEL, ADDON, GUNYAH, IKERNEL, SWITCH, CRASH }
    enum class Stage { CHECK, RUNTIME, DOWNLOAD, VERIFY, STAGE, COPY, CHECK_COPY, BUILD, INSTALL, ACTIVATE, POSTCHECK, PREPARE, PREFLIGHT, LAUNCH }
    enum class Cause { STORAGE, TIMEOUT, NETWORK, INTEGRITY, COMPANION, BLOCKED, UNSUPPORTED, ROOT, INTERRUPTED, INSTALLER, OTHER }

    /**
     * Optional sanitized context for broad operation/setup/boot/crash failure reports.
     * All free-text fields are scrubbed through [sanitizeText] before entering `upgrade.txt`.
     */
    data class Context(
        val operation: String,
        val engine: String? = null,
        val deviceModel: String? = null,
        val phaseLabel: String? = null,
        val errorSummary: String? = null,
        val settings: List<String> = emptyList(),
        val logTail: List<String> = emptyList(),
    )

    private val appVersion = version(app)
    private var runtimeVersion = version(runtime)
    private var source = version(from)
    private var target = version(to)
    private var stage = Stage.CHECK
    private val steps = mutableListOf("0 ms: check")

    fun progress(next: Stage, now: Long, expected: String? = null) {
        if (expected != null) target = version(expected)
        if (stage == next) return
        stage = next
        if (steps.size < 32) steps += "${elapsed(now)} ms: ${stage.name.lowercase()}"
    }

    fun installed(runtime: String?, from: String?) {
        runtimeVersion = version(runtime)
        if (source == UNKNOWN) source = version(from)
    }

    private fun elapsed(now: Long) = (now - started).coerceAtLeast(0)

    fun failure(reason: String, now: Long, observed: String? = null): Failure =
        failure(reason, now, observed, context = null, secret = "")

    fun failure(
        reason: String,
        now: Long,
        observed: String? = null,
        context: Context?,
        secret: String = "",
    ): Failure {
        val message = reason.take(4096).lowercase()
        val (cause, detail) = classify(message)
        val active = version(observed)
        val outcome = when {
            active == UNKNOWN || source == target -> "unknown"
            active == source -> "previous version active"
            active == target -> "target version active"
            else -> "unknown"
        }
        val opLabel = context?.operation?.let { sanitizeText(it, 80, secret) }?.takeIf { it.isNotEmpty() }
        val eng = context?.engine?.trim()?.lowercase()?.takeIf { it in setOf("xnu", "ikernel", "gunyah") }
        val log = buildString {
            appendLine("OneOS $appVersion; OneiOS runtime $runtimeVersion")
            if (context != null) {
                context.deviceModel?.let { sanitizeText(it, 120, secret) }?.takeIf { it.isNotEmpty() }
                    ?.let { appendLine("Device: $it") }
                eng?.let { appendLine("Engine: $it") }
                if (opLabel != null) appendLine("Operation: $opLabel ($source -> $target)")
                else appendLine("${kind.name.lowercase()} upgrade: $source -> $target")
            } else {
                appendLine("${kind.name.lowercase()} upgrade: $source -> $target")
            }
            steps.forEach { appendLine(it) }
            appendLine("${elapsed(now)} ms: failed at ${stage.name.lowercase()}: $detail")
            if (context != null) {
                context.phaseLabel?.let { sanitizeText(it, 160, secret) }?.takeIf { it.isNotEmpty() }
                    ?.let { appendLine("Phase: $it") }
                context.errorSummary?.let { sanitizeText(it, 600, secret) }?.takeIf { it.isNotEmpty() }
                    ?.let { appendLine("Error: $it") }
            }
            ROOM.find(message)?.let { appendLine("Free space: need ${it.groupValues[1]} GiB, available ${it.groupValues[2]} GiB") }
            HTTP.find(message)?.let { appendLine("HTTP ${it.groupValues[1]}") }
            OS_ERROR.find(message)?.let { appendLine("OS error ${it.groupValues[1]}") }
            if (context != null && context.settings.isNotEmpty()) {
                appendLine("Config (non-identity):")
                context.settings.take(64).forEach { line ->
                    sanitizeText(line, 120, secret).takeIf { it.isNotEmpty() }?.let { appendLine("  $it") }
                }
            }
            if (context != null && context.logTail.isNotEmpty()) {
                val scrubbedTail = context.logTail.takeLast(24)
                    .mapNotNull { line -> sanitizeText(line, 200, secret).takeIf { it.isNotEmpty() } }
                if (scrubbedTail.isNotEmpty()) {
                    appendLine("Recent output:")
                    scrubbedTail.forEach { appendLine("  $it") }
                }
            }
            append("After failure: $outcome ($active)")
        }.let { text ->
            if (text.length <= MAX_LOG_CHARS) text else OneiosTrackerReport.clip(text, MAX_LOG_CHARS - 1) + "…"
        }
        // Repeated failures of the same operation should not file one issue per tap.
        // The dedup key uses only fixed classifier/vocabulary tokens, never raw log tails or timestamps.
        val keyParts = buildList {
            add(kind.name)
            add(appVersion)
            add(runtimeVersion)
            add(source)
            add(target)
            add(stage.name)
            add(cause.name)
            add(detail)
            if (opLabel != null) add(opLabel)
            if (eng != null) add(eng)
        }
        val key = Hashes.sha256(keyParts.joinToString(":"))
        return Failure(key, cause, log)
    }

    /** Remember only a known pair and an already-filtered log. Never infer a
     * failure from a temporarily unavailable or unrelated installed build. */
    fun checkpoint(now: Long): String? {
        if (source == UNKNOWN || target == UNKNOWN || source == target) return null
        val snapshot = failure("interrupted", now, source)
        return listOf(source, target, snapshot.key, snapshot.log).joinToString("\n")
    }

    data class Recovery(val failure: Failure?)

    data class Failure(val key: String, val cause: Cause, val log: String) {
        fun bundle(): ByteArray {
            val bytes = log.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..MAX_BUNDLE_UNCOMPRESSED)
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                val entry = ZipEntry("upgrade.txt").apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            return out.toByteArray()
        }
    }

    companion object {
        const val UNKNOWN = "unknown"
        private const val MAX_LOG_CHARS = 24_000
        private const val MAX_BUNDLE_UNCOMPRESSED = 32_768
        private val PRIVATE_GUEST_PATH = Regex("""(?i)/(?:private/var|var/mobile)/[^\s"']*""")
        private val VERSION = Regex("""(?:[0-9]{1,4}\.[0-9]{1,4}(?:\.[0-9]{1,6})?|[0-9]{2}[A-Z][0-9]{1,6}[a-z]?)""")
        private val ROOM = Regex("""needs at least ([0-9]{1,5}) gib free \(([0-9]{1,5}) gib available\)""")
        private val HTTP = Regex("""\b(?:http|github answered) ([45][0-9]{2})\b""")
        private val OS_ERROR = Regex("""\bos error ([0-9]{1,4})\b""")

        /** Scrubs arbitrary operation text before placing it into a private report ZIP. */
        fun sanitizeText(raw: String, maxLen: Int = 512, secret: String = ""): String {
            if (raw.isBlank() || maxLen <= 0) return ""
            val pre = PRIVATE_GUEST_PATH.replace(raw, "[redacted]")
            val scrubbed = OneiosFailure("", pre, "").sanitized(secret).reason
            return if (scrubbed.length <= maxLen) scrubbed
            else if (maxLen == 1) "…"
            else OneiosTrackerReport.clip(scrubbed, maxLen - 1).trimEnd() + "…"
        }

        private fun version(value: String?) = value?.takeIf(VERSION::matches) ?: UNKNOWN

        fun reconcile(checkpoint: String?, active: String?): Recovery? {
            val parts = checkpoint?.split('\n', limit = 4) ?: return null
            if (parts.size != 4 || version(active) == UNKNOWN) return null
            return when (active) {
                parts[1] -> Recovery(null)
                parts[0] -> Recovery(Failure(parts[2], Cause.INTERRUPTED, parts[3]))
                else -> null
            }
        }

        private fun classify(s: String): Pair<Cause, String> = when {
            "no space" in s || "gib free" in s || "not enough" in s || "os error 28" in s -> Cause.STORAGE to "insufficient space"
            "oneios.app" in s || "companion kit" in s -> Cause.COMPANION to "missing or incomplete companion"
            "guest hard links changed" in s ->
                Cause.INTEGRITY to "the copied iOS data changed hard links"
            "original ikernel disks unavailable" in s ->
                Cause.BLOCKED to "the original iKernel disks are unavailable for rollback"
            "original ikernel system and disks must be on the oneios stage filesystem" in s ->
                Cause.BLOCKED to "the original iKernel installation is on the wrong filesystem for rollback"
            "copied ios data differs" in s -> Cause.INTEGRITY to "copied iOS data differs"
            "checksum" in s || "sha256" in s || "sha-256" in s || "not the file that was staged" in s ->
                Cause.INTEGRITY to "checksum verification failed"
            "mismatch" in s || "damaged" in s || "corrupt" in s -> Cause.INTEGRITY to "validation failed"
            "no such file" in s -> Cause.INSTALLER to "required file missing"
            "cannot allocate" in s || "out of memory" in s -> Cause.INSTALLER to "out of memory"
            "timed out" in s || "timeout" in s || "in time" in s -> Cause.TIMEOUT to "timed out"
            "download" in s || "no connection" in s || "network" in s || "resolve host" in s || HTTP.containsMatchIn(s) -> Cause.NETWORK to "transfer failed"
            "previous" in s && "exists" in s -> Cause.BLOCKED to "previous migration retained"
            "session is running" in s || "already running" in s || "another ikernel" in s -> Cause.BLOCKED to "installation in use"
            "unsupported" in s || "update-v54" in s || "needs oneos" in s -> Cause.UNSUPPORTED to "incompatible version"
            "permission denied" in s || "root access" in s || "root did not" in s -> Cause.ROOT to "root unavailable"
            "interrupted" in s || "tool ended" in s -> Cause.INTERRUPTED to "interrupted before completion"
            "could not confirm" in s || "did not confirm" in s -> Cause.INSTALLER to "installation not confirmed"
            "gunyah" in s && ("firmware" in s || "locked" in s || "unsigned" in s || "refused" in s) ->
                Cause.UNSUPPORTED to "gunyah blocked by device firmware"
            "gunyah" in s || "crosvm" in s -> Cause.INSTALLER to "gunyah setup or launch failed"
            "kernel panic" in s || "panic(" in s -> Cause.INSTALLER to "guest kernel panic"
            "failsafe" in s -> Cause.INTERRUPTED to "return failsafe triggered"
            "preflight" in s -> Cause.BLOCKED to "pre-switch check refused"
            "xnuhost" in s && ("exit" in s || "fault" in s || "signal" in s) -> Cause.INSTALLER to "session exited unexpectedly"
            else -> Cause.OTHER to "unclassified failure"
        }

        /** Called only with the root launcher's fixed @@STEP labels, never arbitrary tool output. */
        fun nativeStep(label: String): Stage = when {
            label.startsWith("Downloading") -> Stage.DOWNLOAD
            label.startsWith("Verifying") -> Stage.VERIFY
            label.startsWith("Copying") -> Stage.COPY
            label.startsWith("Checking the copy") -> Stage.CHECK_COPY
            label.startsWith("Checking the new") -> Stage.ACTIVATE
            else -> Stage.CHECK
        }

        /**
         * The staged tool may be the part that failed. Prove this small ZIP without
         * requiring root, collecting unrelated sessions or using a persistent device ID.
         * Same challenge and binding as oneios-log/attest.rs. Never contact older
         * report handlers that do not explicitly support cause-only publication.
         */
        fun metadata(
            challenge: OneiosTrackerReport.Challenge,
            cause: Cause,
            bundle: ByteArray,
            anonymous: String,
            maySend: () -> Boolean,
        ): String {
            require(challenge.upgradeFailure && challenge.difficulty in 0..24)
            require(challenge.nonce.length in 1..256 && challenge.sig.length in 1..256 && challenge.expiresAt.length in 1..64)
            require(anonymous.matches(Regex("[0-9a-f]{32}")))
            val prefix = "oneios-report-v1:${challenge.nonce}:$anonymous:${Hashes.sha256(bundle)}::".toByteArray()
            val digest = MessageDigest.getInstance("SHA-256")
            // Bound work on malformed challenges. Check revocation during longer proofs.
            val counter = (0 until (1 shl minOf(challenge.difficulty + 4, 23))).first { n ->
                if (n % 2048 == 0) check(maySend())
                digest.update(prefix)
                val hash = digest.digest(n.toString().toByteArray())
                val bits = ((hash[0].toInt() and 255) shl 16) or ((hash[1].toInt() and 255) shl 8) or (hash[2].toInt() and 255)
                bits ushr (24 - challenge.difficulty) == 0
            }
            val json = Json.write(mapOf(
                "kind" to "upgrade_failure",
                "cause" to cause.name.lowercase(),
                "attestation" to mapOf(
                    "nonce" to challenge.nonce, "sig" to challenge.sig, "expires_at" to challenge.expiresAt,
                    "difficulty" to challenge.difficulty, "device_fp" to anonymous, "counter" to counter,
                ),
            ))
            return Base64.getEncoder().encodeToString(json.toByteArray())
        }
    }
}
