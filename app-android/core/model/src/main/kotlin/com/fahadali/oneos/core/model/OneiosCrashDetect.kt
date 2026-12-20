package com.fahadali.oneos.core.model

import java.util.Locale

/**
 * Pure detector for an iOS boot/session crash when returning to Android.
 *
 * Inspects [OneiosLogs.Listing] (latest session log tail and return log) plus the `lastReturn` status
 * reported by root. Distinguishes abnormal crashes, panics, host faults, setup failures, and failsafe
 * returns from clean user-initiated returns (`GUEST_RETURN`, `GUEST_OFF`, volume-key exit 0).
 */
object OneiosCrashDetect {
    const val DEFAULT_MAX_AGE_SECONDS = 86_400L
    const val MAX_HANDLED_KEYS = 24

    enum class CrashKind {
        PANIC,
        KERNEL_FAULT,
        HOST_FAULT,
        RESTART_FAILED,
        SETUP,
        FAILSAFE,
        UNEXPECTED_EXIT,
        GUNYAH_CRASH,
    }

    data class DetectedCrash(
        val sessionKey: String,
        val kind: CrashKind,
        val headline: String,
        val summary: String,
        val redactedTail: List<String>,
        val modifiedEpochSec: Long?,
    ) {
        fun reportBrokenText(): String = buildString {
            appendLine("iOS session crashed and returned to Android: $headline")
            if (summary.isNotBlank()) appendLine(summary)
            if (redactedTail.isNotEmpty()) {
                appendLine()
                appendLine("Last log lines (redacted):")
                redactedTail.forEach { appendLine(it) }
            }
        }.trim().let { OneiosTrackerReport.clip(it, OneiosTrackerReport.MAX_TEXT) }
    }

    private val WATCHER_CRASH_WORDS = listOf(
        "exited",
        "died",
        "crash",
        "failed",
        "killed",
        "timeout",
        "timed out",
        "hung",
        "not running",
        "fault",
        "panic",
        "oom",
    )

    private val WATCHER_CLEAN_WORDS = listOf(
        "keys:",
        "volume",
        "battery",
        "thermal",
        "requested",
        "user",
        "app",
    )

    private val GUNYAH_CRASH_WORDS = listOf(
        "panic",
        "fatal",
        "segfault",
        "aborted",
        "failed",
        "error:",
        "crash",
        "exit status",
        "killed",
    )

    fun detect(
        lastReturn: String?,
        lastReturnDetail: String?,
        listing: OneiosLogs.Listing?,
        returnLogTail: List<String> = emptyList(),
        nowEpochSec: Long? = null,
        maxAgeSeconds: Long = DEFAULT_MAX_AGE_SECONDS,
        engine: OneiosEngine = OneiosEngine.XNU,
        secret: String = "",
    ): DetectedCrash? {
        if (listing?.sessionOpen == true) return null
        val files = listing?.files.orEmpty()
        val sessionFile = files.firstOrNull { it.id == OneiosLogs.SESSION }
        val returnFile = files.firstOrNull { it.id == "return" }
        val returnNotes = OneiosLogs.returns(returnLogTail.ifEmpty { returnFile?.tail.orEmpty() })
        val lastReturnNote = returnNotes.lastOrNull()

        // Check Gunyah crash when Gunyah is the active engine or its log is newer than xnuhost's.
        val gunyahLog = files.filter { it.id in OneiosLogs.GUNYAH }.maxByOrNull { it.modified }
        val gunyahNewer = gunyahLog != null && (sessionFile == null || gunyahLog.modified > sessionFile.modified)
        if (gunyahLog != null && (engine == OneiosEngine.GUNYAH || gunyahNewer)) {
            if (isFresh(gunyahLog.modified, nowEpochSec, maxAgeSeconds)) {
                val tail = gunyahLog.tail
                val hit = tail.lastOrNull { line ->
                    val low = line.lowercase(Locale.ROOT)
                    GUNYAH_CRASH_WORDS.any { it in low }
                }
                if (hit != null) {
                    val scrubbed = scrubTail(tail, secret)
                    val headline = OneiosUpgrade.sanitizeText(hit, 120, secret).ifEmpty { "Gunyah VM session crashed" }
                    return DetectedCrash(
                        sessionKey = "g:${gunyahLog.id}:${gunyahLog.modified}:${gunyahLog.bytes}",
                        kind = CrashKind.GUNYAH_CRASH,
                        headline = "Gunyah session error: $headline",
                        summary = "Gunyah log (${OneiosLogs.fileName(gunyahLog.id)}) ended with an error.",
                        redactedTail = scrubbed,
                        modifiedEpochSec = gunyahLog.modified,
                    )
                }
            }
        }

        val sessionFresh = sessionFile == null || isFresh(sessionFile.modified, nowEpochSec, maxAgeSeconds)
        if (sessionFile != null && sessionFresh) {
            val summary = OneiosLogs.summarize(sessionFile.tail, complete = false, returned = lastReturnNote)
            val key = "s:${sessionFile.modified}:${sessionFile.bytes}"
            val scrubbedTail = scrubTail(sessionFile.tail, secret)

            val kind = when {
                summary.end.kind == OneiosEndKind.PANIC || summary.panics > 0 -> CrashKind.PANIC
                summary.end.kind == OneiosEndKind.KERNEL_FAULT -> CrashKind.KERNEL_FAULT
                summary.end.kind == OneiosEndKind.HOST_FAULT || summary.signalLines > 0 -> CrashKind.HOST_FAULT
                summary.end.kind == OneiosEndKind.RESTART_FAILED -> CrashKind.RESTART_FAILED
                summary.end.kind == OneiosEndKind.SETUP || summary.end.exitCode == 2 -> CrashKind.SETUP
                summary.end.exitCode != null && summary.end.exitCode != 0 -> CrashKind.UNEXPECTED_EXIT
                lastReturn == "failsafe" || isFailsafeNote(lastReturnNote) -> CrashKind.FAILSAFE
                isWatcherCrash(lastReturnNote) -> CrashKind.UNEXPECTED_EXIT
                else -> null
            }

            if (kind != null) {
                val headline = when (kind) {
                    CrashKind.PANIC -> summary.panic?.let { "Kernel panic: ${OneiosUpgrade.sanitizeText(it, 120, secret)}" }
                        ?: "iOS kernel panic"
                    CrashKind.KERNEL_FAULT -> "iOS kernel fault (${summary.end.short})"
                    CrashKind.HOST_FAULT -> "xnuhost fault (${summary.end.short})"
                    CrashKind.RESTART_FAILED -> "Guest restart failed (${summary.end.short})"
                    CrashKind.SETUP -> "Session setup failed (${summary.end.short})"
                    CrashKind.FAILSAFE -> {
                        val detail = lastReturnDetail?.takeIf { it.isNotBlank() } ?: lastReturnNote?.result
                        "Return failsafe triggered" + (detail?.let { ": ${OneiosUpgrade.sanitizeText(it, 100, secret)}" } ?: "")
                    }
                    CrashKind.UNEXPECTED_EXIT -> {
                        val why = lastReturnNote?.why?.takeIf { it.isNotBlank() } ?: summary.end.short
                        "Session ended unexpectedly (${OneiosUpgrade.sanitizeText(why, 100, secret)})"
                    }
                    CrashKind.GUNYAH_CRASH -> "Gunyah session crashed"
                }
                return DetectedCrash(
                    sessionKey = key,
                    kind = kind,
                    headline = headline,
                    summary = OneiosUpgrade.sanitizeText(summary.end.text, 300, secret),
                    redactedTail = scrubbedTail,
                    modifiedEpochSec = sessionFile.modified,
                )
            }
        }

        // Failsafe return reported by status even when no session log file is present (e.g. rotated/early failure).
        if (lastReturn == "failsafe") {
            val detail = OneiosUpgrade.sanitizeText(lastReturnDetail.orEmpty(), 160, secret)
            val key = "r:failsafe:${Hashes.sha256(detail).take(12)}:${returnFile?.modified ?: 0L}"
            return DetectedCrash(
                sessionKey = key,
                kind = CrashKind.FAILSAFE,
                headline = if (detail.isNotEmpty()) "Return failsafe triggered: $detail" else "Return failsafe triggered",
                summary = "A return check failed when leaving iOS and the phone fell back to Android.",
                redactedTail = scrubTail(returnFile?.tail.orEmpty(), secret),
                modifiedEpochSec = returnFile?.modified,
            )
        }

        return null
    }

    private fun isFresh(modifiedEpochSec: Long, nowEpochSec: Long?, maxAgeSeconds: Long): Boolean {
        if (nowEpochSec == null || modifiedEpochSec <= 0L) return true
        val age = nowEpochSec - modifiedEpochSec
        return age <= maxAgeSeconds
    }

    private fun isFailsafeNote(note: OneiosLogs.ReturnNote?): Boolean {
        if (note == null) return false
        if (note.who == "switch-not-armed") return true
        val res = note.result.orEmpty()
        return res.startsWith("FAILSAFE:") || res.startsWith("GUARD:")
    }

    private fun isWatcherCrash(note: OneiosLogs.ReturnNote?): Boolean {
        if (note == null || note.who != "watcher") return false
        val why = note.why?.lowercase(Locale.ROOT) ?: return false
        if (WATCHER_CLEAN_WORDS.any { it in why }) return false
        return WATCHER_CRASH_WORDS.any { it in why }
    }

    private fun scrubTail(lines: List<String>, secret: String): List<String> =
        lines.takeLast(16).mapNotNull { line ->
            OneiosUpgrade.sanitizeText(line, 180, secret).takeIf { it.isNotEmpty() }
        }

    fun parseHandledKeys(raw: String?): List<String> =
        raw.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_HANDLED_KEYS)

    fun rememberHandledKey(current: List<String>, key: String, maxKeys: Int = MAX_HANDLED_KEYS): List<String> {
        val clean = key.trim()
        if (clean.isEmpty()) return current
        return (listOf(clean) + current.filter { it != clean }).take(maxKeys.coerceAtLeast(1))
    }
}
