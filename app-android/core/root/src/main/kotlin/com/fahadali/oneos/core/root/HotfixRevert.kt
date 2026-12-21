package com.fahadali.oneos.core.root

/**
 * Auto-revert of a OneOS fix (hotfix, docs/hotfix-spec.md, 12-20): a session that used fix serial N and
 * failed to start marks N bad for this phone, so the next setup goes back to the app's built-in files.
 * Pure: the app passes what it read (the active serial, the session, how it ended, the clocks).
 */
object HotfixRevert {
    /** A failed start: the end came within this many seconds of the session's start. */
    const val WINDOW_S = 180

    /** The ends that can be a fix's fault. REFUSED is not (nothing ran), nor any end the user chose. */
    val FAILED_START: Set<OutcomeKind> = setOf(
        OutcomeKind.BOOT_TIMEOUT, OutcomeKind.BLACK_SCREEN, OutcomeKind.PREPARE_FAILED,
        OutcomeKind.HARD_RESET, OutcomeKind.GUEST_DEAD,
    )

    data class Decision(val serial: Long, val reason: String)

    /**
     * The fix to turn off after session [sessionId], or null. [activeSerial]: the fix the last setup staged
     * (null: none, nothing to do); [handledSession]: the session this was already decided for (one decision
     * per session, so collecting its logs again does not mark twice); [launchWallMs]: when the app launched
     * the session; [bootWallMs]: when the phone's current boot began (both wall clock, for HARD_RESET only).
     */
    fun decide(
        activeSerial: Long?,
        sessionId: String?,
        handledSession: String?,
        kind: OutcomeKind,
        afterSeconds: Int?,
        launchWallMs: Long?,
        bootWallMs: Long?,
        /**
         * The session had a soft restart before it ended ([softRestarted]). The watcher's "after Ns" starts again at 0
         * after each one (the user's Restart, an animation change, a live fix), so a black screen or a death soon after
         * it is not a failed start: the system had started (guest-live-spec.md section 8, note for the hfx work).
         */
        softRestarted: Boolean = false,
    ): Decision? {
        val serial = activeSerial ?: return null
        if (sessionId.isNullOrBlank() || sessionId == handledSession) return null
        if (softRestarted && (kind == OutcomeKind.BLACK_SCREEN || kind == OutcomeKind.GUEST_DEAD)) return null
        if (!failedStart(kind, afterSeconds, launchWallMs, bootWallMs)) return null
        val at = when {
            afterSeconds != null -> " after ${afterSeconds}s"
            kind == OutcomeKind.HARD_RESET && launchWallMs != null && bootWallMs != null -> " ${(bootWallMs - launchWallMs) / 1000}s after the launch"
            else -> ""
        }
        return Decision(serial, "${kind.name}$at (session $sessionId)")
    }

    fun failedStart(kind: OutcomeKind, afterSeconds: Int?, launchWallMs: Long?, bootWallMs: Long?): Boolean = when (kind) {
        // Before the other system started at all: always the setup or the switch.
        OutcomeKind.PREPARE_FAILED -> true
        // It never finished starting. Its line always says ONEOS_RETURN_MAX (300..900 s, oneos_switch.sh), so the
        // 180 s window would never match it; not booted at all is a failed start whatever the limit.
        OutcomeKind.BOOT_TIMEOUT -> true
        // The watcher's seconds since the switch: a black screen at boot (ONEOS_RETURN_BLACK, 150 s by default) or a
        // system that died early. Later is a session that ran, not a start the fix broke. No seconds: not known.
        OutcomeKind.BLACK_SCREEN, OutcomeKind.GUEST_DEAD -> afterSeconds != null && afterSeconds in 0..WINDOW_S
        // No line, only the boot: the phone's current boot began within the window after the launch. A later restart
        // (the user's, or one more after the crash) reads as outside it, and the fix stays.
        OutcomeKind.HARD_RESET -> launchWallMs != null && bootWallMs != null && bootWallMs - launchWallMs in 0..WINDOW_S * 1000L
        else -> false
    }

    /** The session header's `epoch <s>` (oneos_switch.sh: `=== OneOS session <date> <time> epoch <s> ...`). */
    private val HEADER_EPOCH = Regex("""^=== OneOS session \S+ \S+ epoch (\d{1,12})\b""")

    /** The last session block's header line of [autoReturn], or null. */
    private fun header(autoReturn: String): String? =
        ReturnOutcomes.lastBlock(autoReturn, "=== OneOS session ").firstOrNull()?.takeIf { it.startsWith("=== OneOS session ") }

    /**
     * Seconds from the last session's header in auto_return.log to its return line, by the lines' own clock (phone
     * time on both, so no time zone): the session's real length, which the watcher's "after Ns" is not once a soft
     * restart reset it. Null when there is no header or no return line.
     */
    fun sessionSeconds(autoReturn: String?): Int? {
        val (start, end) = autoReturn?.let(LogTrim::startAndReturn) ?: return null
        val s = java.time.Duration.between(start, end ?: return null).seconds
        return if (s in 0..Int.MAX_VALUE.toLong()) s.toInt() else null
    }

    /** The return's wall time in epoch seconds: the header's epoch plus [sessionSeconds]; null when either is missing. */
    fun returnEpoch(autoReturn: String?): Long? {
        val text = autoReturn ?: return null
        val epoch = header(text)?.let(HEADER_EPOCH::find)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        return sessionSeconds(text)?.let { epoch + it }
    }

    /** The watcher ran a soft restart of the other system (`guest requested a soft reboot`) in the last session. */
    fun softRestarted(autoReturn: String?): Boolean =
        autoReturn != null && ReturnOutcomes.lastBlock(autoReturn, "=== OneOS session ").any { it.contains("guest requested a soft reboot") }

    /** The watcher's line when guest_softreboot.sh failed (oneos_switch.sh), in the last session of [autoReturn]. */
    fun softRebootFailed(autoReturn: String?): Boolean =
        autoReturn != null && ReturnOutcomes.lastBlock(autoReturn, "=== OneOS session ").any { it.contains("soft reboot failed") }

    // ---------------------------------------------------------------- fixes applied while the system ran

    /** The ends that can be a live fix's fault (spec 3.5): PREPARE_FAILED cannot (it was before the system ran). */
    val LIVE_FAILED: Set<OutcomeKind> = setOf(
        OutcomeKind.BOOT_TIMEOUT, OutcomeKind.BLACK_SCREEN, OutcomeKind.GUEST_DEAD, OutcomeKind.HARD_RESET,
    )

    /**
     * One serial's apply as `$STAGE/live/journal` tells it (guest_agent.sh, docs/guest-live-spec.md 3.5). [restartAt]:
     * epoch seconds of its last `R` (null: it never restarted anything, or the line had no time); [restartScope]: that
     * `R`'s scope; [watchOpen]: a `W` with no `C` or `U` after it; [restarted]: there is an `R` at all; [open]: a `B`
     * with no `C` or `U` after it (the agent was killed in the middle of the apply, so what it had put in place stayed
     * for the rest of the session, unchecked).
     */
    data class LiveRun(
        val serial: Long,
        val restarted: Boolean,
        val restartAt: Long?,
        val restartScope: String?,
        val watchOpen: Boolean,
        val open: Boolean = false,
    )

    private val DIGITS = Regex("^\\d{1,16}$")

    /**
     * The journal's runs by serial. Lines are `<kind> <serial> ...` with kind B (begin: `B <serial> <epoch> <plan sha>`),
     * S (a step), R (restart: `R <serial> <epoch> <scope>`, the epoch optional), W (watch begins), C (committed), U
     * (undone). W, C and U may leave the serial out: they belong to the last B. Lines that do not read are skipped.
     */
    fun liveRuns(journal: String?): Map<Long, LiveRun> {
        val out = LinkedHashMap<Long, LiveRun>()
        val beganAt = HashMap<Long, Long>()
        var current: Long? = null
        for (raw in journal.orEmpty().lineSequence().take(10_000)) {
            val f = raw.trim().split(Regex("\\s+"))
            if (f.isEmpty() || f[0].length != 1) continue
            val withSerial = f.size > 1 && DIGITS.matches(f[1])
            val serial = (if (withSerial) f[1].toLongOrNull() else current) ?: continue
            val rest = if (withSerial) f.drop(2) else f.drop(1)
            val run = out[serial] ?: LiveRun(serial, false, null, null, false)
            when (f[0]) {
                "B" -> {
                    current = serial
                    rest.firstOrNull()?.takeIf(DIGITS::matches)?.toLongOrNull()?.let { beganAt[serial] = it }
                    out[serial] = run.copy(open = true)
                }
                "R" -> {
                    val at = rest.firstOrNull()?.takeIf(DIGITS::matches)?.toLongOrNull()
                    val scope = (if (at != null) rest.drop(1) else rest).firstOrNull()
                    out[serial] = run.copy(restarted = true, restartAt = at ?: beganAt[serial], restartScope = scope)
                }
                "W" -> out[serial] = run.copy(watchOpen = true)
                "C", "U" -> out[serial] = run.copy(watchOpen = false, open = false)
                "S" -> out[serial] = run
            }
        }
        return out
    }

    /**
     * The live fixes to turn off after a session (spec 3.5, the live window), never the staged one ([stagedSerial]):
     * a serial whose restart (`R`) came within [WINDOW_S] of an end in [LIVE_FAILED] ([endEpoch]: the return's or,
     * for HARD_RESET, the phone's boot time, epoch seconds), whose health watch was still open when the session ended,
     * or a soft-restart fix when the watcher logged "soft reboot failed" ([softRebootFailed]). An apply the agent never
     * finished (killed with no rollback: [LiveRun.open], with or without a restart) counts when the session ended in
     * [LIVE_FAILED], whenever: its half stayed in place for the rest of the session.
     */
    fun decideLive(journal: String?, kind: OutcomeKind, endEpoch: Long?, softRebootFailed: Boolean, stagedSerial: Long?): List<Decision> =
        liveRuns(journal).values.filter { (it.restarted || it.open) && it.serial != stagedSerial }.mapNotNull { r ->
            val reason = when {
                r.watchOpen -> "applied live; the session ended while its check ran"
                r.open && !r.restarted -> if (kind in LIVE_FAILED) "applied live; the apply was cut off and the session ended ${kind.name}" else null
                softRebootFailed && r.restartScope == "soft" -> "applied live; the soft restart for it failed"
                kind in LIVE_FAILED && endEpoch != null && r.restartAt != null && endEpoch - r.restartAt in 0..WINDOW_S.toLong() ->
                    "applied live; ${kind.name} ${endEpoch - r.restartAt}s after its restart"
                else -> null
            }
            reason?.let { Decision(r.serial, it) }
        }
}
