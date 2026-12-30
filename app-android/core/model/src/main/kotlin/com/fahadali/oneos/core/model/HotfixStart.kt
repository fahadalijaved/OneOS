package com.fahadali.oneos.core.model

/**
 * A OneOS fix is added when the user starts the system (owner 12-20: "each time the user has to go check if there
 * are fixes"; no Home "Update" button any more). When the only thing between the stage and Start is the fix-ready
 * gate ([SwitchGates.R_IMAGE_FIX_READY]), LaunchJob runs the same verified update a tap on Update ran (fresh check,
 * hash-checked downloads, guards, root's sha256 on every file, files.sha256), then reads the stage again and judges
 * every gate strictly before it launches. Pure, so the start's decisions are unit-tested.
 */
object HotfixStart {
    enum class Path {
        /** Nothing about a fix: the stage starts as it is. */
        LAUNCH,

        /** A newer fix over a stage that still starts (the gate's WARN): add it first; if that fails before anything was written, start as before. */
        STAGE_THEN_LAUNCH,

        /** The staged fix was turned off, withdrawn, or "built-in files only" is on (the gate's BLOCK): the files must be put back first. */
        STAGE_REQUIRED,

        /** Another gate blocks: no start, whatever the fix. */
        BLOCKED,
    }

    fun isFixGate(g: Gate): Boolean = g.id == SwitchGates.ID_IMAGE && g.finding.reason == SwitchGates.R_IMAGE_FIX_READY

    /** The first BLOCK that is not the fix-ready gate (the start's own step handles that one). */
    fun otherBlock(r: GateReport): Gate? = r.gates.firstOrNull { it.level == Level.BLOCK && !isFixGate(it) }

    fun path(r: GateReport): Path {
        if (otherBlock(r) != null) return Path.BLOCKED
        val fix = r.gates.firstOrNull(::isFixGate) ?: return Path.LAUNCH
        return when (fix.level) {
            Level.BLOCK -> Path.STAGE_REQUIRED
            Level.WARN -> Path.STAGE_THEN_LAUNCH
            else -> Path.LAUNCH
        }
    }

    /** True when the start needs the fix step first. */
    fun stages(path: Path): Boolean = path == Path.STAGE_THEN_LAUNCH || path == Path.STAGE_REQUIRED

    /**
     * After the fix step: true = go on to launch with the stage as it is now (the gates are then judged again,
     * strictly). [done]: the update finished. [stopped]: the user cancelled it. [stageTouched]: root's `begin` ran,
     * so the stage is no longer the one that worked before. Only an optional fix whose update failed before it
     * wrote anything starts with the files set up before; anything else that did not finish stops the start.
     */
    fun launchAfterStage(path: Path, done: Boolean, stopped: Boolean, stageTouched: Boolean): Boolean =
        done || (!stopped && path == Path.STAGE_THEN_LAUNCH && !stageTouched)

    /**
     * How long the fix step of a start may spend downloading an optional fix's own files (review 12-20: offline, a
     * captive portal or hosts that dropped the files held every start for minutes). Past it the start goes on with the
     * files set up before; the connections are closed so a blocked read ends at once.
     */
    const val FIX_DOWNLOAD_BUDGET_MS = 60_000L

    /** After an optional fix's files could not be downloaded, starts within this window skip its fix step. */
    const val FIX_DOWNLOAD_RETRY_MS = 10 * 60_000L

    /**
     * True when this start skips the fix step and starts with the stage as it is: only an optional fix ([path]
     * STAGE_THEN_LAUNCH) whose files could not be downloaded [failedAtMs] (elapsed realtime, null = never), less than
     * [FIX_DOWNLOAD_RETRY_MS] before [nowMs]. A required step (files to put back) is never skipped.
     */
    fun skipFixStep(path: Path, failedAtMs: Long?, nowMs: Long): Boolean =
        path == Path.STAGE_THEN_LAUNCH && failedAtMs != null && nowMs >= failedAtMs && nowMs - failedAtMs < FIX_DOWNLOAD_RETRY_MS
}

/**
 * One OneOS fix on a system's page (EnvironmentActivity's "OneOS fixes" section), from [HotfixCards.forSystem]. The
 * section lists every fix that concerns this system on this phone; owner 12-20: it opens and closes, since there
 * will be more than one fix per system and phone.
 */
data class HotfixCard(
    val serial: Long,
    /** The fix's notes made readable ([Hotfixes.displayNotes]); null = the app's own fallback line. */
    val notes: String?,
    val state: State,
    /** The serials Try again turns back on (a promoted copy is turned off under the serial it first had). */
    val retrySerials: List<Long> = emptyList(),
    /** A fix from the testing channel ("Get testing fixes early"), shown as such. */
    val testing: Boolean = false,
    /**
     * TURNED_OFF only: it was turned off because it failed this phone's own check before anything was written (its
     * guards), not after a failed start. Trying it again would fail the same check, so the page offers no Try again.
     */
    val checkFailed: Boolean = false,
    /** The day it was issued ([Hotfixes.issuedDay] of [Hotfix.issued]); null when the manifest's date is unreadable. */
    val issued: java.time.LocalDate? = null,
    /** What it changes for this system: the start scripts (every system's) and/or this system's own files. */
    val touches: Set<Touch> = emptySet(),
) {
    enum class State {
        /** The system comes with this fix (it is staged, or will be when the system is set up). */
        INCLUDED,

        /** The system is set up and its next start adds this fix. */
        AT_NEXT_START,

        /** A newer fix for this system was turned off here (after a failed start, or [checkFailed]). */
        TURNED_OFF,
    }

    enum class Touch {
        /** The session scripts, shared by every system. */
        SCRIPTS,

        /** This system's set (its own files). */
        SYSTEM,
    }

    /** Try again is offered: a fix turned off after a failed start (a failed check would only fail again). */
    val canRetry: Boolean get() = state == State.TURNED_OFF && !checkFailed
}

/** The one line of the collapsed "OneOS fixes" header: what needs attention first, else how many are included. */
data class HotfixSummary(val kind: Kind, val count: Int) {
    enum class Kind {
        /** A fix was turned off after a failed start (Try again inside). */
        TURNED_OFF,

        /** A fix was turned off because it failed its check on this phone. */
        CHECK_FAILED,

        /** The next start adds a fix. */
        AT_NEXT_START,

        /** Every fix shown is included. */
        INCLUDED,
    }
}

object HotfixCards {
    /** The reason PrepareJob gives [HotfixSnapshot.bad] when a fix fails its guards check before anything is written. */
    const val GUARDS_REASON = "guards: "

    private fun testing(h: Hotfix) = h.channel == "testing"

    /** What a fix touches on [setId]'s page: only the scripts list and that set's own list count (never another set's). */
    private fun touches(byList: Map<String, Set<String>>, setId: String): Set<HotfixCard.Touch> = buildSet {
        if (byList[Hotfixes.SCRIPTS].orEmpty().isNotEmpty()) add(HotfixCard.Touch.SCRIPTS)
        if (setId != Hotfixes.SCRIPTS && byList[setId].orEmpty().isNotEmpty()) add(HotfixCard.Touch.SYSTEM)
    }

    /**
     * The fixes one system's page lists (empty = no section), attention first. [cached]: the verified manifests of
     * the channels in use, highest serial first (HotfixStore). [setId]: this system's set. [changes]: the staged names
     * [Hotfix] changes per list ([Hotfixes.SCRIPTS] or a set's id); only the scripts list and [setId]'s count, so a
     * block for another set never shows here (both empty = nothing here, so a set-only fix of another system or one
     * built for another build shows nowhere else). [off]: "built-in files only" or no keys in the
     * app. [pending]: this system is set up and its stage differs only by the fix, so the next start adds it.
     *
     * Today a phone uses at most one fix (the newest that applies is whole), so the list holds a newer fix turned off
     * here (with Try again unless it failed its check) and the fix in use instead, each when it changes something
     * here. Several fixes per system (community packs) are new entries of the same list.
     */
    fun forSystem(
        cached: List<Hotfix>,
        snap: HotfixSnapshot,
        profile: String?,
        setId: String,
        off: Boolean,
        pending: Boolean,
        changes: (Hotfix) -> Map<String, Set<String>>,
    ): List<HotfixCard> {
        if (off) return emptyList()
        val out = ArrayList<HotfixCard>(2)
        val current = cached.firstOrNull { Hotfixes.skipReason(snap, it, profile) == null }
        // A newer fix turned off here that would otherwise apply (rollout, profile, build): Try again.
        val clean = snap.copy(bad = emptyMap(), badKeys = emptyMap())
        val turnedOff = cached.firstNotNullOfOrNull { h ->
            if (h.serial > (current?.serial ?: 0L) && Hotfixes.turnedOff(snap, h) && Hotfixes.skipReason(clean, h, profile) == null) {
                touches(changes(h), setId).takeIf { it.isNotEmpty() }?.let { h to it }
            } else null
        }
        if (turnedOff != null) {
            val (h, touched) = turnedOff
            val retry = Hotfixes.retrySerials(snap, h)
            // Every serial it is turned off under failed the check (a session failure under any of them is a real start).
            val checkFailed = retry.isNotEmpty() && retry.all { snap.bad[it].orEmpty().startsWith(GUARDS_REASON) }
            out += HotfixCard(
                h.serial, Hotfixes.displayNotes(h.notes), HotfixCard.State.TURNED_OFF, retry,
                testing = testing(h), checkFailed = checkFailed, issued = Hotfixes.issuedDay(h.issued), touches = touched,
            )
        }
        val fix = current?.takeIf { !it.empty }
        val touched = fix?.let { touches(changes(it), setId) }.orEmpty()
        if (fix != null && touched.isNotEmpty()) {
            out += HotfixCard(
                fix.serial, Hotfixes.displayNotes(fix.notes), if (pending) HotfixCard.State.AT_NEXT_START else HotfixCard.State.INCLUDED,
                testing = testing(fix), issued = Hotfixes.issuedDay(fix.issued), touches = touched,
            )
        }
        return out
    }

    /**
     * The collapsed header's line for [cards] ([forSystem]), or null for none: a fix turned off after a failed start
     * first (it has Try again), then one that failed its check, then one the next start adds; else how many are
     * included. [HotfixSummary.count] is how many cards are of that kind.
     */
    fun summary(cards: List<HotfixCard>): HotfixSummary? {
        if (cards.isEmpty()) return null
        fun kind(c: HotfixCard) = when (c.state) {
            HotfixCard.State.TURNED_OFF -> if (c.checkFailed) HotfixSummary.Kind.CHECK_FAILED else HotfixSummary.Kind.TURNED_OFF
            HotfixCard.State.AT_NEXT_START -> HotfixSummary.Kind.AT_NEXT_START
            HotfixCard.State.INCLUDED -> HotfixSummary.Kind.INCLUDED
        }
        val kinds = cards.map(::kind)
        val top = kinds.minOf { it }
        return HotfixSummary(top, kinds.count { it == top })
    }
}
