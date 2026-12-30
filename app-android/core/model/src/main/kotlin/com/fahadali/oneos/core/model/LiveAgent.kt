package com.fahadali.oneos.core.model

import java.util.Base64

/**
 * The live-fix contract between the guest's OneOS app and the session's agent (switcher/assets/guest_agent.sh,
 * docs/guest-live-spec.md 3.3-3.6 and section 6). Pure: the guest app reads the agent's files and passes the text in.
 *
 * Requests: the app's folder [REQUEST_DIR] (the guest's /data/oneos_guest_agent, the app's own once agent.info is
 * there). Downloads first, then one word in [FIX_REQUEST], each written to a temporary name and renamed:
 * - [ENVELOPE_IN]: the signed envelope (`hotfix-<vc>-<channel>.json`, as fetched; at most [Hotfixes.MAX_ENVELOPE]);
 * - `in-<sha256>` ([fileIn]): the bytes of each file whose payload scope is not `next` (the agent checks the hash);
 * - [Request.PLAN]: check the fix against this session and say what applies now and what at the next start;
 * - [Request.APPLY]: apply the last checked fix now (it is checked again first);
 * - [Request.UNDO]: take the fix applied in this session off again.
 *
 * Answers, in root's folder [STATE_DIR] (the guest's /data/oneos_bootui/agent, world-readable, never the app's):
 * - [FIX_STATUS]: one line, see [parseStatus];
 * - [FIX_PLAN]: the last checked fix, see [parsePlan];
 * - [FIX_LIVE]: the fix applied live in this session, see [parseLive]; no file when none.
 * - agent.info's `fix=on` (fixes are on for this phone), `apply=1` (this agent applies them live), `live=<serial>`
 *   (0: none) and `soft=1` (this session can restart the system in place, so soft-scope fixes can apply).
 */
object LiveAgent {
    const val REQUEST_DIR = "/data/oneos_guest_agent"
    const val STATE_DIR = "/data/oneos_bootui/agent"
    const val FIX_REQUEST = "fix.req"
    const val FIX_STATUS = "fix.status"
    const val FIX_PLAN = "fix.plan"
    const val FIX_LIVE = "fix.live"
    const val ENVELOPE_IN = "in-envelope"

    /** The health watch after a SystemUI restart (spec 3.5): the seconds `watching` counts down from. */
    const val WATCH_SYSTEMUI_S = 45
    const val WATCH_APP_S = 60

    private val SHA = Regex("^[0-9a-f]{64}$")

    fun fileIn(sha256: String): String {
        require(SHA.matches(sha256)) { "not a sha256" }
        return "in-$sha256"
    }

    enum class Request(val word: String) { PLAN("plan"), APPLY("apply"), UNDO("undo") }

    /** One line of [FIX_STATUS]. */
    sealed class FixStatus {
        /** Copying the downloads and checking the fix (`checking`). */
        object Checking : FixStatus()

        /** Checked: [live] files apply now with one [scope] restart, [next] at the next start (`planned <serial> <live> <next> <scope>`). */
        data class Planned(val serial: Long, val live: Int, val next: Int, val scope: LiveScope) : FixStatus()

        /** Putting the checked bytes in place (`staging`). */
        object Staging : FixStatus()

        /** `applying <done>/<total>`. */
        data class Applying(val done: Int, val total: Int) : FixStatus()

        /** `restarting <scope>`. */
        data class Restarting(val scope: LiveScope) : FixStatus()

        /** `watching <seconds left> <scope>`: the health check after the restart; the fix comes off by itself if it fails. */
        data class Watching(val secondsLeft: Int, val scope: LiveScope) : FixStatus()

        /** `done <serial> <scope>`: applied and healthy. */
        data class Done(val serial: Long, val scope: LiveScope) : FixStatus()

        /** `undone: <reason>`: taken off again (the health check failed, or the user's Undo). */
        data class Undone(val reason: String) : FixStatus()

        /** `failed: <reason>`: refused or not applied; nothing changed (or what changed was put back). */
        data class Failed(val reason: String) : FixStatus()

        /** A line this app does not know (a newer agent): still working. */
        object Working : FixStatus()

        /** Nothing runs any more: a new request may be written. */
        val finished: Boolean get() = this is Planned || this is Done || this is Undone || this is Failed
    }

    private fun scopeOr(s: String?): LiveScope = LiveScopes.parse(s) ?: LiveScopes.NEXT

    private fun reason(s: String): String = s.trim().ifEmpty { "no reason given" }.take(200)

    /** [line] blank: null (no answer yet). */
    fun parseStatus(line: String?): FixStatus? {
        val l = line?.trim().orEmpty()
        if (l.isEmpty()) return null
        val w = l.split(' ')
        val word = w[0]
        return when {
            l.startsWith("failed") -> FixStatus.Failed(reason(l.removePrefix("failed").removePrefix(":")))
            l.startsWith("undone") -> FixStatus.Undone(reason(l.removePrefix("undone").removePrefix(":")))
            word == "checking" -> FixStatus.Checking
            word == "staging" -> FixStatus.Staging
            word == "planned" && w.size >= 5 -> {
                val serial = w[1].toLongOrNull()
                val live = w[2].toIntOrNull()
                val next = w[3].toIntOrNull()
                if (serial == null || live == null || next == null) FixStatus.Working else FixStatus.Planned(serial, live, next, scopeOr(w[4]))
            }
            word == "applying" && w.size >= 2 -> {
                val n = w[1].substringBefore('/').toIntOrNull()
                val m = w[1].substringAfter('/', "").toIntOrNull()
                if (n != null && m != null && m > 0 && n in 0..m) FixStatus.Applying(n, m) else FixStatus.Working
            }
            word == "restarting" && w.size >= 2 -> FixStatus.Restarting(scopeOr(w[1]))
            word == "watching" && w.size >= 3 -> w[1].toIntOrNull()?.let { FixStatus.Watching(it.coerceAtLeast(0), scopeOr(w[2])) } ?: FixStatus.Working
            word == "done" && w.size >= 3 -> w[1].toLongOrNull()?.let { FixStatus.Done(it, scopeOr(w[2])) } ?: FixStatus.Working
            else -> FixStatus.Working
        }
    }

    /** The checked fix as the agent wrote [FIX_PLAN] (no paths, no hashes). */
    data class PlanSummary(
        val serial: Long,
        val channel: String,
        val notes: String,
        /** The one restart applying it now needs. */
        val scope: LiveScope,
        val files: List<File>,
        val next: List<Next>,
        val ops: List<Op>,
    ) {
        /** A file that applies now; [list] is `scripts` or the set id. */
        data class File(val list: String, val name: String, val scope: LiveScope)

        /** A file that applies at the next start from One UI, and why it cannot now. */
        data class Next(val name: String, val reason: String)

        /** A declared change (prop, settings, overlay, pm): at the next start in this version. */
        data class Op(val op: String, val restart: LiveScope)
    }

    /**
     * [FIX_PLAN]: the CLI's plan lines without hashes and paths:
     * `S <serial> <channel> <notes base64>`, `A <scope> <live> <next>`, `F <list> <name> <scope>`,
     * `N <name> next <reason words>`, `O <op> <restart>`. Null when there is no `S` line or no `A` line. F lines are
     * files: repeats of a list and name (a file bound in several places) are one file, the first line's.
     */
    fun parsePlan(text: String?): PlanSummary? {
        if (text == null || text.length > 64 * 1024) return null
        var serial: Long? = null
        var channel = ""
        var notes = ""
        var scope: LiveScope? = null
        val files = mutableListOf<PlanSummary.File>()
        val next = mutableListOf<PlanSummary.Next>()
        val ops = mutableListOf<PlanSummary.Op>()
        for (raw in text.lineSequence().take(512)) {
            val w = raw.trim().split(' ')
            when (w[0]) {
                "S" -> if (w.size >= 3) {
                    serial = w[1].toLongOrNull()
                    channel = w[2]
                    notes = w.getOrNull(3)?.let { runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull() }.orEmpty().take(300)
                }
                "A" -> if (w.size >= 2) scope = LiveScopes.parse(w[1])
                // A file bound in several places may come as one line per place: it is one file to the app.
                "F" -> if (w.size >= 4 && files.none { it.list == w[1] && it.name == w[2] }) files += PlanSummary.File(w[1], w[2], scopeOr(w[3]))
                "N" -> if (w.size >= 2) next += PlanSummary.Next(w[1], w.drop(3).joinToString(" ").take(200))
                "O" -> if (w.size >= 3) ops += PlanSummary.Op(w[1], scopeOr(w[2]))
            }
        }
        return PlanSummary(serial ?: return null, channel, notes, scope ?: return null, files, next, ops)
    }

    /** The fix applied live now ([FIX_LIVE]): `serial=<n> scope=<scope> at=<epoch s> state=watching|ok`. */
    data class Live(val serial: Long, val scope: LiveScope, val at: Long, val healthy: Boolean)

    fun parseLive(text: String?): Live? {
        if (text == null || text.length > 4096) return null
        val kv = text.split(Regex("\\s+")).mapNotNull { w -> w.indexOf('=').takeIf { it > 0 }?.let { w.substring(0, it) to w.substring(it + 1) } }.toMap()
        val serial = kv["serial"]?.toLongOrNull()?.takeIf { it in 1 until Hotfixes.MAX_SERIAL } ?: return null
        return Live(serial, scopeOr(kv["scope"]), kv["at"]?.toLongOrNull() ?: 0L, kv["state"] == "ok")
    }
}
