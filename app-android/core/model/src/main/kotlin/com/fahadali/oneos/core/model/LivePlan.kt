package com.fahadali.oneos.core.model

import java.util.Base64

/**
 * The launch's fix state for the host CLI (docs/guest-live-spec.md 3.3): the app passes it as the root script's
 * 14th launch argument, and root writes it to `$STAGE/session/hotfix.env` (root 0600) after checking it against
 * [PATTERN]. One line: `1:<s|t>:<bucket>:<highest>:<staged serial|0>:<bad csv|->:<optout 0|1>`.
 *
 * [testing]: testing fixes are on (channel `t`); [bucket]: this install's rollout bucket; [highest]: the highest
 * serial this phone accepted for this APK in the channels it uses; [staged]: the fix the stage holds (0: built-in
 * files); [bad]: serials turned off on this phone; [optOut]: "Use built-in files only".
 */
data class LiveGate(
    val testing: Boolean,
    val bucket: Int,
    val highest: Long,
    val staged: Long,
    val bad: Set<Long>,
    val optOut: Boolean,
) {
    fun render(): String {
        val badCsv = bad.filter { it in 1 until Hotfixes.MAX_SERIAL }.sorted().takeLast(MAX_BAD).joinToString(",").ifEmpty { "-" }
        return "1:${if (testing) "t" else "s"}:${bucket.coerceIn(1, 100)}:${highest.coerceIn(0, Hotfixes.MAX_SERIAL - 1)}:" +
            "${staged.coerceIn(0, Hotfixes.MAX_SERIAL - 1)}:$badCsv:${if (optOut) 1 else 0}"
    }

    companion object {
        /** The most bad serials passed (the newest): the line stays short for root's argument check. */
        const val MAX_BAD = 64

        /**
         * What root accepts (RootScript.HOTFIX_TOKEN and oneos_root.sh check the same): decimal numbers without leading
         * zeros, serials 1..2^53 (16 digits at most), the bucket 1..100.
         */
        const val PATTERN = "^1:[st]:(100|[1-9][0-9]?):(0|[1-9][0-9]{0,15}):(0|[1-9][0-9]{0,15}):(-|[1-9][0-9]{0,15}(,[1-9][0-9]{0,15}){0,63}):[01]$"

        private val REGEX = Regex(PATTERN)

        /** The token back from hotfix.env; null when it is not one (no fix applies live then). */
        fun parse(line: String?): LiveGate? {
            val l = line?.trim() ?: return null
            if (!REGEX.matches(l)) return null
            val f = l.split(':')
            val bucket = f[2].toInt()
            if (bucket !in 1..100) return null
            return LiveGate(
                testing = f[1] == "t",
                bucket = bucket,
                highest = f[3].toLongOrNull() ?: return null,
                staged = f[4].toLongOrNull() ?: return null,
                bad = if (f[5] == "-") emptySet() else f[5].split(',').map { it.toLongOrNull() ?: return null }.toSet(),
                optOut = f[6] == "1",
            )
        }
    }
}

/**
 * `$STAGE/live/state.json`, host-only, written by guest_agent.sh during a session (spec 3.5) and imported by the app
 * after the return (HotfixStore.importLive):
 * `{"v": 1, "bad": [{"serial": 7, "reason": "..."}], "applied": [{"serial": 7, "at": <epoch s>, "scope": "systemui", "names": ["..."], "off": <epoch s>}]}`
 * ("off" only when the fix came off again in that session: undone, or replaced by a newer fix).
 * Read leniently: an entry that does not read is skipped, a file that does not read is empty. Only the bad serials and
 * what was applied come back to the app; "highest seen" never does (the guest can reach the file's neighbourhood).
 */
data class LiveState(val bad: Map<Long, String>, val applied: List<Applied>) {
    data class Applied(val serial: Long, val at: Long, val scope: String, val names: List<String>, val off: Long = 0)

    companion object {
        const val MAX_BYTES = 64 * 1024
        val EMPTY = LiveState(emptyMap(), emptyList())
        private val REASON = Regex("[^A-Za-z0-9 :.,()_%/+-]")
        private val NAME = Regex("^[A-Za-z0-9_][A-Za-z0-9._+-]{0,127}$")

        fun parse(text: String?): LiveState {
            if (text.isNullOrBlank() || text.length > MAX_BYTES) return EMPTY
            val o = runCatching { MiniJson.obj(MiniJson.parse(text), "live state") }.getOrNull() ?: return EMPTY
            if (o["v"] != 1L) return EMPTY
            val bad = LinkedHashMap<Long, String>()
            (o["bad"] as? List<*>)?.forEach { e ->
                val m = e as? Map<*, *> ?: return@forEach
                val s = (m["serial"] as? Long)?.takeIf { it in 1 until Hotfixes.MAX_SERIAL } ?: return@forEach
                bad[s] = (m["reason"] as? String).orEmpty().replace(REASON, " ").trim().take(200)
            }
            val applied = (o["applied"] as? List<*>)?.mapNotNull { e ->
                val m = e as? Map<*, *> ?: return@mapNotNull null
                val s = (m["serial"] as? Long)?.takeIf { it in 1 until Hotfixes.MAX_SERIAL } ?: return@mapNotNull null
                val scope = LiveScopes.parse(m["scope"] as? String)?.token ?: return@mapNotNull null
                val names = (m["names"] as? List<*>)?.mapNotNull { (it as? String)?.takeIf(NAME::matches) }.orEmpty().take(64)
                Applied(s, (m["at"] as? Long)?.takeIf { it >= 0 } ?: 0L, scope, names, (m["off"] as? Long)?.takeIf { it >= 0 } ?: 0L)
            }.orEmpty().take(32)
            return LiveState(bad, applied)
        }
    }
}

/** What the host CLI reads from `$STAGE/session/current.json` (the root script's launch record). */
data class SessionRecord(val session: String, val versionCode: Int, val profile: String, val image: String, val set: String) {
    companion object {
        private val SID = Regex("^[0-9a-f]{16}$")
        private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

        /** Null when the file does not read as one launch record. */
        fun parse(text: String?): SessionRecord? {
            if (text == null || text.length > 64 * 1024) return null
            val o = runCatching { MiniJson.obj(MiniJson.parse(text), "session") }.getOrNull() ?: return null
            val sid = (o["session"] as? String)?.takeIf(SID::matches) ?: return null
            val vc = (o["versionCode"] as? Long)?.takeIf { it in 1..Int.MAX_VALUE.toLong() } ?: return null
            fun id(k: String) = (o[k] as? String)?.takeIf(ID::matches)
            return SessionRecord(sid, vc.toInt(), id("profile") ?: return null, id("image") ?: return null, id("set") ?: return null)
        }
    }
}

/**
 * The host CLI's plan for a fix while the other system runs (spec 3.3, verb `plan`): the checks that decide whether
 * the fix may apply at all, then per changed file its scope and how it is replaced. Pure: the CLI reads the files and
 * passes them in, so the rules are unit-tested here. Nothing is applied by this; guest_agent.sh runs the plan.
 *
 * Output lines (one per line, fields split by single spaces):
 * - `S <serial> <channel> <notes base64>`
 * - `A <scope> <live files> <next files>`: the restart the live part needs ([Plan.scope]; `none` when nothing is live);
 *   the counts are files (names), not lines
 * - `F <list id> <name> <sha256> <scope> <bind|copy> <path in init's namespace>`: one line per place the file is used
 *   (a staged file bound at several mount points, e.g. /system_ext/... and /system/system_ext/..., has one F line per
 *   point, the same in every field but the path, next to each other); a copy has one
 * - `N <name> next <reason words>`: applies at the next start from One UI
 * - `O <op> <restart scope> next <fields base64>`: declared changes (executed in a later release; next start until then)
 */
object LivePlan {
    const val STAGE = "/data/local/tmp/oneos"

    enum class Kind(val token: String) { BIND("bind"), COPY("copy") }

    data class Mount(val root: String, val mountPoint: String)

    /**
     * Where a staged name is used now: [paths] in init's mount namespace, [guestPaths] as the guest sees them (the
     * same order). A copy has one; a bind has one per mount point of the staged file (at most [MAX_POINTS]).
     */
    data class Target(val kind: Kind, val paths: List<String>, val guestPaths: List<String>) {
        constructor(kind: Kind, path: String, guestPath: String) : this(kind, listOf(path), listOf(guestPath))

        init {
            require(paths.isNotEmpty() && paths.size == guestPaths.size) { "a target has one guest path per path" }
        }

        /** The first place (all places are the same staged file under the same name). */
        val path: String get() = paths[0]
        val guestPath: String get() = guestPaths[0]
    }

    data class PlanFile(val list: String, val name: String, val sha256: String, val scope: LiveScope, val target: Target)

    data class PlanNext(val name: String, val reason: String)

    data class Plan(val hotfix: Hotfix, val files: List<PlanFile>, val next: List<PlanNext>, val ops: List<LiveOp>) {
        /** The one restart the live part needs: the highest of its files' scopes ([LiveScopes.max]); none without files. */
        val scope: LiveScope get() = files.fold(LiveScopes.NONE) { acc, f -> LiveScopes.max(acc, f.scope) }

        fun lines(): List<String> = buildList {
            val b64 = Base64.getEncoder()
            add("S ${hotfix.serial} ${hotfix.channel} ${b64.encodeToString(hotfix.notes.toByteArray(Charsets.UTF_8))}")
            add("A ${scope.token} ${files.size} ${next.size}")
            files.forEach { f -> f.target.paths.forEach { p -> add("F ${f.list} ${f.name} ${f.sha256} ${f.scope.token} ${f.target.kind.token} $p") } }
            next.forEach { add("N ${it.name} next ${it.reason}") }
            ops.forEach { op ->
                val fields = (op.fields.map { (k, v) -> "$k=$v" } + op.args).joinToString("\u0000")
                add("O ${op.op} ${op.restart} next ${b64.encodeToString(fields.toByteArray(Charsets.UTF_8))}")
            }
        }
    }

    /** Everything the plan reads; the functions are the CLI's file reads (fakes in tests). */
    class Input(
        val envelope: Hotfix,
        /** This APK's BuildConfig.VERSION_CODE. */
        val versionCode: Int,
        val gate: LiveGate?,
        val session: SessionRecord?,
        val scriptsPin: String,
        val apkScripts: Map<String, String>,
        /** The pin and list of the session's set in this APK; null when the APK does not carry it. */
        val setPin: String?,
        val apkSet: Map<String, String>?,
        /** `$STAGE/files.sha256`, the list the switch verified at the launch. */
        val staged: Map<String, String>,
        /** Bad serials from `$STAGE/live/state.json` (this session's own undos). */
        val stateBad: Map<Long, String>,
        val mounts: List<Mount>,
        val stage: String = STAGE,
        /** True when an init-namespace path exists (a copy's target). */
        val exists: (String) -> Boolean,
        /** Null when the bytes of [sha256] are here, verified and sound for [target]; else why not. */
        val have: (name: String, sha256: String, bytes: Long, target: Target) -> String?,
        /** Whether the APK [name]'s AndroidManifest.xml is the same in the staged and the new bytes (null: not known). */
        val manifestSame: (name: String, sha256: String) -> Boolean?,
        /** The text of guards.txt with [sha256] when its bytes are here, else null. */
        val guardsText: (sha256: String) -> String?,
        /** A set's guarded names (PackageFile.GUARDED); the real sets by default. */
        val guarded: (String) -> Set<String> = { id ->
            PackageSets.byId(id)?.files?.filter { it.role in PackageFile.GUARDED }?.map { it.name }?.toSet().orEmpty()
        },
        val setNames: (String) -> Set<String>? = { id -> PackageSets.byId(id)?.names?.toSet() },
        val setById: (String) -> PackageSet? = { id -> PackageSets.byId(id) },
        /**
         * Whether the copy at [path] (init's namespace) holds exactly the staged bytes [sha256], i.e. it was made from
         * this name. A One UI 9.5 set stages its own OneOSGuest.apk, which prepare copies in guest_manager.apk's place.
         */
        val copyIs: (path: String, sha256: String) -> Boolean = { _, _ -> true },
    )

    /**
     * mountinfo's lines as (root, mountpoint): field 4 is the bound path inside its filesystem, field 5 where it is
     * mounted; the kernel writes space, tab, newline and backslash in them as octal escapes.
     */
    fun mounts(mountinfo: String): List<Mount> = mountinfo.lineSequence().mapNotNull { l ->
        val f = l.split(' ')
        if (f.size < 5) null else Mount(unescape(f[3]), unescape(f[4]))
    }.toList()

    private fun unescape(s: String): String {
        if (!s.contains('\\')) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 4 <= s.length && s.substring(i + 1, i + 4).all { it in '0'..'7' }) {
                out.append(s.substring(i + 1, i + 4).toInt(8).toChar())
                i += 4
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** The stage as mountinfo's root field shows it (a path inside /data's filesystem). */
    fun stageRoot(stage: String): String = stage.removePrefix("/data")

    /** A path the agent can pass on without quoting (no blanks, no control characters, no `..`). */
    private val SAFE_PATH = Regex("^/[A-Za-z0-9._/+@-]+$")

    private fun safe(p: String) = p.length <= 512 && SAFE_PATH.matches(p) && "/../" !in "$p/" && "/./" !in "$p/"

    /**
     * The most mount points one staged file is replaced at live. Seen: SystemUI bound at both
     * /system_ext/priv-app/SystemUI/SystemUI.apk and /system/system_ext/priv-app/SystemUI/SystemUI.apk (Hello UI 17).
     */
    const val MAX_POINTS = 4

    /**
     * Where [name] is used in the running session, or the reason it is not live: its OneOS binds under the guest's
     * root (every mount point whose root is the staged file, at most [MAX_POINTS], each a plain path, all under the
     * same file name), or its copy (spec 3.3's table) when that exists this session.
     */
    fun locate(name: String, stage: String, mounts: List<Mount>, exists: (String) -> Boolean): Pair<Target?, String?> {
        LiveScopes.COPIES[name]?.let { rel ->
            val path = "$stage/$rel"
            if (!exists(path)) return null to "its copy is not in this session"
            return Target(Kind.COPY, path, "/" + rel) to null
        }
        val rootfs = "$stage/rootfs"
        val root = "${stageRoot(stage)}/$name"
        val points = mounts.filter { it.root == root && it.mountPoint.startsWith("$rootfs/") }.map { it.mountPoint }.distinct()
        // What each place shows now (its last mountinfo line): the staged file, or a live layer of ours over it (the
        // fix applied now, which comes off first). Anything else mounted over a place is not ours to cover.
        val ours = listOf("${stageRoot(stage)}/live/files/", "${stageRoot(stage)}/data/oneos_live/")
        val covered = points.filter { p ->
            val top = mounts.lastOrNull { it.mountPoint == p }?.root
            top != root && ours.none { top?.startsWith(it) == true }
        }
        return when {
            points.isEmpty() -> null to "it is not bound in this session"
            points.size > MAX_POINTS -> null to "it is bound in ${points.size} places, more than $MAX_POINTS"
            points.any { !safe(it) } -> null to "its target path is unusual"
            points.map { it.substringAfterLast('/') }.distinct().size > 1 -> null to "it is bound under different file names"
            covered.isNotEmpty() -> null to "another file is mounted over it"
            else -> Target(Kind.BIND, points, points.map { it.removePrefix(rootfs) }) to null
        }
    }

    /** The plan, or IllegalArgumentException with a plain reason when the fix may not apply now. */
    fun plan(i: Input): Plan {
        val h = i.envelope
        val gate = i.gate ?: throw IllegalArgumentException("this session has no fix state (hotfix.env)")
        val session = i.session ?: throw IllegalArgumentException("this session has no launch record")
        require(!gate.optOut) { "OneOS fixes are off on this phone (built-in files only)" }
        require(session.versionCode == i.versionCode) { "the session was started by app build ${session.versionCode}, this is ${i.versionCode}" }
        val problems = Hotfixes.check(h, i.versionCode, i.apkScripts.keys, i.setNames, i.guarded)
        require(problems.isEmpty()) { problems.first() }
        require(h.channel == "stable" || (h.channel == "testing" && gate.testing)) { "testing fixes are not on for this phone" }
        require(h.serial > gate.staged) { "fix ${h.serial} is not newer than the staged fix ${gate.staged}" }
        require(h.serial >= gate.highest) { "fix ${h.serial} is older than the newest this phone has seen (${gate.highest})" }
        val bad = gate.bad.associateWith { "turned off on this phone" } + i.stateBad
        val builtFor: (Hotfix) -> Boolean = { f -> f.scripts?.base == i.scriptsPin || (i.setPin != null && f.sets[session.set]?.base == i.setPin) }
        Hotfixes.skipReason(HotfixSnapshot(bad, emptyMap(), gate.bucket, builtFor), h, session.profile)?.let { throw IllegalArgumentException(it) }
        h.scripts?.let { require(it.base == i.scriptsPin) { "the fix's scripts are for another build of this version" } }
        val setBlock = h.sets[session.set]
        if (setBlock != null) {
            require(i.setPin != null && i.apkSet != null) { "this app does not carry the ${session.set} list" }
            require(setBlock.base == i.setPin) { "the fix's ${session.set} files are for another build of this version" }
        }
        val files = mutableListOf<PlanFile>()
        val next = mutableListOf<PlanNext>()
        val lists = buildList {
            h.scripts?.let { add(Triple(Hotfixes.SCRIPTS, it, Hotfixes.effective(h, Hotfixes.SCRIPTS, i.scriptsPin, i.apkScripts) ?: i.apkScripts)) }
            if (setBlock != null && i.setPin != null && i.apkSet != null) {
                add(Triple(session.set, setBlock, Hotfixes.effective(h, session.set, i.setPin, i.apkSet) ?: i.apkSet))
            }
        }
        for ((id, block, effective) in lists) {
            val guarded = if (id == Hotfixes.SCRIPTS) emptySet() else i.guarded(id)
            val guardsMatch = id != Hotfixes.SCRIPTS && block.files[Hotfixes.GUARDS]?.let { g ->
                val set = i.setById(id) ?: return@let false
                val text = i.guardsText(g.sha256) ?: return@let false
                set.checkGuards(text, ShaList.render(effective)).isEmpty()
            } == true
            for ((name, f) in block.files) {
                val staged = i.staged[name]
                if (staged == null) {
                    next += PlanNext(name, "it is not staged in this session")
                    continue
                }
                // Already what the stage holds (a staged fix this one repeats): nothing to do.
                if (staged == f.sha256) continue
                val payload = h.live?.scope(id, name)
                if (LiveScopes.neverLive(name)) {
                    next += PlanNext(name, "it never changes while the system runs")
                    continue
                }
                if (payload == null) {
                    next += PlanNext(name, "the fix does not apply it live")
                    continue
                }
                val (target, why) = locate(name, i.stage, i.mounts, i.exists)
                if (target == null) {
                    next += PlanNext(name, why ?: "it is not used in this session")
                    continue
                }
                if (target.kind == Kind.COPY && !i.copyIs(target.path, staged)) {
                    next += PlanNext(name, "its copy in this session is another file")
                    continue
                }
                // Every place counts: the restart is the one the most demanding place needs.
                val floor = target.guestPaths.map { LiveScopes.floor(name, it, name in guarded, guardsMatch, payload) }.reduce(LiveScopes::max)
                var scope = LiveScopes.effective(floor, payload)
                if (scope.level == LiveScope.Level.NEXT) {
                    next += PlanNext(name, if (name in guarded && !guardsMatch) "a guarded file needs its guards.txt" else "it is only read at the start")
                    continue
                }
                val problem = i.have(name, f.sha256, f.bytes, target)
                if (problem != null) {
                    next += PlanNext(name, problem)
                    continue
                }
                target.guestPaths.firstOrNull { it.endsWith(".apk") }?.let { scope = LiveScopes.raiseForApk(scope, it, i.manifestSame(name, f.sha256)) }
                files += PlanFile(id, name, f.sha256, scope, target)
            }
        }
        // Ops run in a later release (L3); the same change ships in guest_prepare.sh, so they are the next start's.
        return Plan(h, files, next, h.live?.ops.orEmpty())
    }
}

/** The host CLI's arguments (`OneOSLive <verb> ...`, spec 2.1 and 3.3), checked before anything is read. */
sealed class LiveCommand {
    /** `logs <short|full> <k> <tmp dir>`: the k-th share of this session's logs, built in the root-only tmp folder. */
    data class Logs(val full: Boolean, val k: Int, val tmpDir: String) : LiveCommand()

    /** `ingest <agent dir> <out dir>`: the guest app's downloads copied into the host-only folder. */
    data class Ingest(val agentDir: String, val outDir: String) : LiveCommand()

    /** `plan <envelope> <in dir>`. */
    data class Plan(val envelope: String, val inDir: String) : LiveCommand()
}

object LiveCli {
    const val USAGE = "usage: OneOSLive logs <short|full> <k> <tmp dir> | ingest <agent dir> <out dir> | plan <envelope> <in dir>"
    const val MAX_K = 999

    private val SAFE_PATH = Regex("^/[A-Za-z0-9._/-]{1,255}$")

    /** An absolute path the CLI may be handed: plain characters, no `.` or `..` segment, not the root. */
    fun safePath(p: String): Boolean =
        SAFE_PATH.matches(p) && p != "/" && p.split('/').drop(1).none { it.isEmpty() || it == "." || it == ".." }

    fun parse(args: Array<String>): LiveCommand {
        fun path(s: String): String {
            require(safePath(s)) { "not a plain absolute path: ${s.take(80)}" }
            return s
        }
        require(args.isNotEmpty()) { USAGE }
        return when (args[0]) {
            "logs" -> {
                require(args.size == 4) { USAGE }
                val full = when (args[1]) {
                    "short" -> false
                    "full" -> true
                    else -> throw IllegalArgumentException("logs mode is short or full")
                }
                val k = args[2].takeIf { it.length <= 3 && it.all { c -> c in '0'..'9' } }?.toIntOrNull()
                require(k != null && k in 1..MAX_K) { "logs number is 1..$MAX_K" }
                LiveCommand.Logs(full, k, path(args[3]))
            }
            "ingest" -> {
                require(args.size == 3) { USAGE }
                LiveCommand.Ingest(path(args[1]), path(args[2]))
            }
            "plan" -> {
                require(args.size == 3) { USAGE }
                LiveCommand.Plan(path(args[1]), path(args[2]))
            }
            else -> throw IllegalArgumentException(USAGE)
        }
    }
}
