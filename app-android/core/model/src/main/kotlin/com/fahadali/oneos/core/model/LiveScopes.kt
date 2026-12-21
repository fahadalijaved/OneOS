package com.fahadali.oneos.core.model

/**
 * Fixes while the other system runs (docs/guest-live-spec.md 3.1, 12-20). Every changed file of a OneOS fix gets a
 * restart scope, in this order: nothing restarts, one app, SystemUI (with the home screen), the other system's own
 * soft restart (about 40 s, open apps close), or only the next start from One UI. The effective scope is the higher
 * of the phone's floor for that file (this table: what has to restart before the new bytes are read) and the scope
 * the signed payload asks for; a file the payload does not name is "next", so live is opt-in per file.
 */
data class LiveScope(val level: Level, val pkgs: List<String> = emptyList()) {
    enum class Level(val token: String) { NONE("none"), APP("app"), SYSTEMUI("systemui"), SOFT("soft"), NEXT("next") }

    /** As the payload, the plan and agent.info write it: `none`, `app:<pkg>,<pkg>`, `systemui`, `soft`, `next`. */
    val token: String get() = if (level == Level.APP) "app:" + pkgs.joinToString(",") else level.token

    override fun toString(): String = token
}

object LiveScopes {
    val NONE = LiveScope(LiveScope.Level.NONE)
    val SYSTEMUI = LiveScope(LiveScope.Level.SYSTEMUI)
    val SOFT = LiveScope(LiveScope.Level.SOFT)
    val NEXT = LiveScope(LiveScope.Level.NEXT)

    /** The in-guest OneOS app (guest_manager.apk, copied as the guest's /oem/app/OneOSGuest). */
    const val GUEST_APP_PKG = "com.fahadali.oneos.guest"

    /** At most this many packages in one app scope (a fix restarts a few apps, never a whole list). */
    const val MAX_PKGS = 8

    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun app(pkgs: List<String>): LiveScope = LiveScope(LiveScope.Level.APP, pkgs.distinct().sorted())

    fun validPackage(p: String): Boolean = p.length <= 128 && PKG.matches(p)

    /** [s] as a scope, or null when it is not one (a bad package, an empty or too long app list, an unknown word). */
    fun parse(s: String?): LiveScope? {
        if (s == null || s.length > 1200) return null
        LiveScope.Level.entries.firstOrNull { it != LiveScope.Level.APP && it.token == s }?.let { return LiveScope(it) }
        if (!s.startsWith("app:")) return null
        val pkgs = s.removePrefix("app:").split(',')
        if (pkgs.isEmpty() || pkgs.size > MAX_PKGS || !pkgs.all(::validPackage)) return null
        return app(pkgs)
    }

    /** Unknown or invalid scope strings mean [NEXT] (spec 3.1): never live by mistake. */
    fun parseOrNext(s: String?): LiveScope = parse(s) ?: NEXT

    /** The higher of the two; two app scopes restart the packages of both. */
    fun max(a: LiveScope, b: LiveScope): LiveScope = when {
        a.level == LiveScope.Level.APP && b.level == LiveScope.Level.APP -> app(a.pkgs + b.pkgs).let { if (it.pkgs.size > MAX_PKGS) SOFT else it }
        a.level >= b.level -> a
        else -> b
    }

    /**
     * Names that never change while the other system runs (spec 3.1). The switch's watcher and UI activator are
     * already in memory; prepare, props and the return script are the way in and the way back; the agent runs the
     * change itself; the helpers below run on the host side or only at the start. Whatever [Hotfixes.forbidden]
     * refuses (the root script, the installd tables) is here too.
     */
    val NEVER_LIVE: Set<String> = setOf(
        "oneos_switch.sh", "guest_prepare.sh", "guest_props.sh", "return_to_oneui.sh", "guest_agent.sh",
        "bridges.sh", "libsec-ril-patch.sh", "check_host_apex.sh", "guest_google.sh",
        "oneos_btaudio", "oneos_essential_key", "oneos_bpf_ringbuf",
        // guards.txt on its own: oneos_switch.sh reads it before anything is bound, so only a start sees it.
        Hotfixes.GUARDS,
    )

    fun neverLive(name: String): Boolean =
        name in NEVER_LIVE || Hotfixes.forbidden(name) || name.endsWith(".dex") ||
            (name.startsWith("fold8_") && name.endsWith(".sh"))

    /**
     * The copies table (spec 3.3): staged names the switch or prepare copies rather than binds, and where the copy
     * is in the stage. Each is copied again at every launch, so a live change never reaches the next session.
     */
    val COPIES: Map<String, String> = linkedMapOf(
        "guest_start.sh" to "data/guest_start.sh",
        "zygote_exec" to "data/zygote_exec",
        "guest_runtime.sh" to "data/oneos_runtime.sh",
        "boot_status.sh" to "data/oneos_bootui/boot_status.sh",
        "guest_manager.apk" to "oem/app/OneOSGuest/OneOSGuest.apk",
    )

    /** Copies that exist only in some sessions (guest_runtime.sh only when a module runtime was set up). */
    val COPIES_IF_PRESENT: Set<String> = setOf("guest_runtime.sh")

    /** The copies a new guest boot reads again: its start script, zygote's wrapper, the runtime and the boot screen. */
    private val SOFT_COPIES = setOf("guest_start.sh", "zygote_exec", "guest_runtime.sh", "boot_status.sh")

    /** SystemUI's or a launcher's APK: their restart brings back the status bar and the home screen together. */
    private val SYSTEMUI_TARGET = Regex("(?i)systemui|launcher|quickstep|miuihome|lawnchair|trebuchet")

    private fun underApps(target: String) = target.contains("/app/") || target.contains("/priv-app/")

    /**
     * The phone's floor for [name] (spec 3.1). [target]: the path it is bound over, as the guest sees it (the
     * init-namespace mountpoint with `$ROOTFS` taken off), or null when it has no OneOS bind and is not a copy.
     * [guarded]: a guard file (PackageFile.GUARDED); [guardsMatch]: the same block carries a guards.txt that pins
     * the new bytes. [payload]: the scope the fix asks for (its packages make an app floor; without them an app's
     * file needs the soft restart).
     */
    fun floor(name: String, target: String?, guarded: Boolean, guardsMatch: Boolean, payload: LiveScope?): LiveScope {
        if (neverLive(name)) return NEXT
        if (name == "guest_manager.apk") return app(listOf(GUEST_APP_PKG))
        if (name in SOFT_COPIES) return SOFT
        val t = target ?: return NEXT
        if (guarded) return if (guardsMatch) SOFT else NEXT
        val payloadApp = payload?.takeIf { it.level == LiveScope.Level.APP && it.pkgs.isNotEmpty() }
        return when {
            t.contains("/framework/") || t.endsWith(".jar") -> SOFT
            t.contains("surfaceflinger") -> SOFT
            t.contains("/overlay/") -> SOFT
            t.contains("framework-res") -> SOFT
            t.endsWith(".so") && !underApps(t) -> SOFT
            (t.endsWith(".apk") || t.endsWith(".so")) && underApps(t) && SYSTEMUI_TARGET.containsMatchIn(t) -> SYSTEMUI
            (t.endsWith(".apk") || t.endsWith(".so")) && underApps(t) -> payloadApp ?: SOFT
            // Anything else bound into the system (a binary, a config file) is read by a process the soft restart starts again.
            else -> SOFT
        }
    }

    /** max(floor, payload); no payload scope at all is [NEXT]. */
    fun effective(floor: LiveScope, payload: LiveScope?): LiveScope = if (payload == null) NEXT else max(floor, payload)

    /**
     * The APK rule (spec 3.1): PackageManager parsed the old manifest at boot, so an APK whose AndroidManifest.xml
     * changed needs the soft restart even when its app alone would restart. [manifestSame] null: not known (soft too).
     */
    fun raiseForApk(scope: LiveScope, target: String?, manifestSame: Boolean?): LiveScope {
        val apk = target?.endsWith(".apk") == true
        val low = scope.level == LiveScope.Level.APP || scope.level == LiveScope.Level.SYSTEMUI
        return if (apk && low && manifestSame != true) SOFT else scope
    }

    /**
     * The id the guest app picks its words by (strings `live_scope_<id>`): `none`, `app`, `systemui`, `soft`, `next`.
     * Kept short and stable: the app may be older or newer than the host that planned.
     */
    fun labelId(scope: LiveScope): String = scope.level.token
}

/**
 * One declared change besides files (spec 3.2), validated here; values only from fixed grammars, and no shell is
 * ever built from payload text. Parsed in this release; executed later (L3). Until then the plan lists them as
 * "at next start", because the same change ships in guest_prepare.sh.
 */
data class LiveOp(
    /** prop, settings, overlay or pm. */
    val op: String,
    /** The scope that applies it ([LiveScope.token]). */
    val restart: String,
    /** The op's named values in a fixed order (prop: name, value; settings: ns, key, value; pm: action, pkg). */
    val fields: Map<String, String>,
    /** overlay: the `cmd overlay` arguments. */
    val args: List<String> = emptyList(),
)

/**
 * The payload's `live` part (spec 3.2). [files]: list id ("scripts" or a set id) -> name -> scope token; only names
 * of the same block's files, with a scope that reads. [problems]: what was ignored and why (logs, hotfix.py verify).
 */
data class HotfixLive(
    val files: Map<String, Map<String, String>>,
    val ops: List<LiveOp>,
    val problems: List<String>,
) {
    /** The payload's scope for [name] in list [id], or null (not named: the next start). */
    fun scope(id: String, name: String): LiveScope? = files[id]?.get(name)?.let(LiveScopes::parse)
}

/** The lenient reader of the `live` part: anything wrong becomes a problem, never a refused fix. */
object HotfixLives {
    const val VERSION = 1L
    const val MAX_OPS = 32

    private val PROP_NAME = Regex("^(persist|debug|sys|vendor)\\.[A-Za-z0-9._-]{1,90}$")
    private val RO_PROP = Regex("^ro\\.[A-Za-z0-9._-]{1,90}$")
    private val SETTINGS_KEY = Regex("^[A-Za-z0-9_.:-]{1,80}$")
    private val SETTINGS_NS = setOf("system", "secure", "global")
    private val PM_ACTIONS = setOf("enable", "disable")

    /** gxo's forms (oneos_switch.sh, the UI activator): only OneOS's own shell overlays. */
    private val OVERLAY_NAME = Regex("^OneOS[A-Za-z0-9_]{1,60}$")
    private val OVERLAY_RES = Regex("^[A-Za-z][A-Za-z0-9_.]*:[a-z]+/[A-Za-z0-9_.]{1,100}$")
    private val HEX = Regex("^0x[0-9a-fA-F]{1,8}$")

    /** An overlay's target: a package, or the framework itself ("android", which has no dot). */
    private val OVERLAY_TARGET = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*$")

    /** Printable text of at most [max] UTF-8 bytes (no control characters, no newline). */
    private fun printable(s: String, max: Int) = s.toByteArray(Charsets.UTF_8).size <= max && s.none { it < ' ' || it == '\u007f' }

    fun parse(v: Any?, scripts: HotfixBlock?, sets: Map<String, HotfixBlock>): HotfixLive {
        val problems = mutableListOf<String>()
        return try {
            parseOrThrow(v, scripts, sets, problems)
        } catch (e: Exception) {
            // Never the fix's fault as a whole: the staged path ignores this part.
            HotfixLive(emptyMap(), emptyList(), problems + "live: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun parseOrThrow(v: Any?, scripts: HotfixBlock?, sets: Map<String, HotfixBlock>, problems: MutableList<String>): HotfixLive {
        val o = MiniJson.obj(v, "live")
        val known = setOf("v", "scripts", "sets", "ops")
        (o.keys - known).forEach { problems += "live: unknown key ${it.take(40)} ignored" }
        val version = o["v"] as? Long
        if (version != VERSION) {
            problems += "live: version ${o["v"]?.toString()?.take(20) ?: "missing"} is not supported, nothing in it applies live"
            return HotfixLive(emptyMap(), emptyList(), problems)
        }
        val files = LinkedHashMap<String, Map<String, String>>()
        o["scripts"]?.let { s -> names(s, Hotfixes.SCRIPTS, scripts, problems).takeIf { it.isNotEmpty() }?.let { files[Hotfixes.SCRIPTS] = it } }
        o["sets"]?.let { s ->
            val m = s as? Map<*, *>
            if (m == null) {
                problems += "live: sets is not an object"
            } else {
                for ((id, block) in m) {
                    val sid = id as? String ?: continue
                    if (sid == Hotfixes.SCRIPTS) {
                        problems += "live: sets names the scripts list"
                        continue
                    }
                    names(block, sid, sets[sid], problems).takeIf { it.isNotEmpty() }?.let { files[sid] = it }
                }
            }
        }
        val ops = mutableListOf<LiveOp>()
        o["ops"]?.let { raw ->
            val list = raw as? List<*>
            if (list == null) {
                problems += "live: ops is not a list"
            } else {
                list.forEachIndexed { i, op ->
                    if (ops.size >= MAX_OPS) {
                        problems += "live: more than $MAX_OPS ops, the rest ignored"
                        return@let
                    }
                    try {
                        ops += op(op)
                    } catch (e: IllegalArgumentException) {
                        problems += "live: op ${i + 1}: ${e.message}"
                    }
                }
            }
        }
        return HotfixLive(files, ops, problems)
    }

    /** One block's name -> scope; only names in [block]'s files with a scope that reads. */
    private fun names(v: Any?, id: String, block: HotfixBlock?, problems: MutableList<String>): Map<String, String> {
        val m = v as? Map<*, *>
        if (m == null) {
            problems += "live: $id is not an object"
            return emptyMap()
        }
        val out = LinkedHashMap<String, String>()
        for ((k, s) in m) {
            val name = k as? String ?: continue
            val scope = LiveScopes.parse(s as? String)
            when {
                block == null || name !in block.files -> problems += "live: $id ${name.take(60)} is not a file this fix changes"
                scope == null -> problems += "live: $id ${name.take(60)} has no valid scope"
                else -> out[name] = scope.token
            }
        }
        return out
    }

    /** One op checked against its grammar; throws IllegalArgumentException with the reason. */
    fun op(v: Any?): LiveOp {
        val o = v as? Map<*, *> ?: throw IllegalArgumentException("not an object")
        fun str(k: String): String = o[k] as? String ?: throw IllegalArgumentException(if (k in o) "$k is not a string" else "no $k")
        val kind = str("op")
        val restart = LiveScopes.parse(str("restart")) ?: throw IllegalArgumentException("restart is not a scope")
        fun only(vararg keys: String) {
            val extra = o.keys.map { it.toString() } - setOf("op", "restart", *keys)
            require(extra.isEmpty()) { "unknown keys ${extra.joinToString { it.take(20) }}" }
        }
        return when (kind) {
            "prop" -> {
                only("name", "value")
                val name = str("name")
                val value = str("value")
                // ro.* is read once at boot: only a soft restart (or the next start) sees a change.
                val ro = RO_PROP.matches(name)
                require(PROP_NAME.matches(name) || ro) { "prop name ${name.take(40)} is not allowed" }
                require(!ro || restart.level >= LiveScope.Level.SOFT) { "ro.* props need restart soft" }
                require(printable(value, 91)) { "prop value is not printable or longer than 91 bytes" }
                LiveOp(kind, restart.token, linkedMapOf("name" to name, "value" to value))
            }
            "settings" -> {
                only("ns", "key", "value")
                val ns = str("ns")
                val key = str("key")
                val value = str("value")
                require(ns in SETTINGS_NS) { "settings namespace ${ns.take(20)} is not system, secure or global" }
                require(SETTINGS_KEY.matches(key)) { "settings key ${key.take(40)} is not allowed" }
                require(printable(value, 256)) { "settings value is not printable or longer than 256 bytes" }
                LiveOp(kind, restart.token, linkedMapOf("ns" to ns, "key" to key, "value" to value))
            }
            "overlay" -> {
                only("args")
                val args = (o["args"] as? List<*>)?.map { it as? String ?: throw IllegalArgumentException("args has a non-string") }
                    ?: throw IllegalArgumentException("no args")
                require(overlayArgs(args)) { "overlay args are not gxo's fabricate, enable or disable form" }
                LiveOp(kind, restart.token, emptyMap(), args)
            }
            "pm" -> {
                only("action", "pkg")
                val action = str("action")
                val pkg = str("pkg")
                require(action in PM_ACTIONS) { "pm action ${action.take(20)} is not enable or disable" }
                require(LiveScopes.validPackage(pkg)) { "pm package ${pkg.take(60)} is malformed" }
                LiveOp(kind, restart.token, linkedMapOf("action" to action, "pkg" to pkg))
            }
            else -> throw IllegalArgumentException("op ${kind.take(20)} is unknown")
        }
    }

    /**
     * The overlay forms the UI activator's gxo runs: `fabricate --target <pkg> --name OneOS<Name> <pkg:type/name>
     * <0xTYPE> <0xVALUE>`, and `enable|disable --user 0 com.android.shell:OneOS<Name>`.
     */
    fun overlayArgs(a: List<String>): Boolean = when (a.firstOrNull()) {
        "fabricate" -> a.size == 8 && a[1] == "--target" && a[2].length <= 128 && OVERLAY_TARGET.matches(a[2]) && a[3] == "--name" &&
            OVERLAY_NAME.matches(a[4]) && OVERLAY_RES.matches(a[5]) && HEX.matches(a[6]) && HEX.matches(a[7])
        "enable", "disable" -> a.size == 4 && a[1] == "--user" && a[2] == "0" &&
            a[3].startsWith("com.android.shell:") && OVERLAY_NAME.matches(a[3].removePrefix("com.android.shell:"))
        else -> false
    }
}
