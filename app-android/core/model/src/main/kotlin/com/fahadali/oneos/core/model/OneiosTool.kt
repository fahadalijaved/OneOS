package com.fahadali.oneos.core.model

/**
 * The lines of `oneios-tool serve` (OneiOS's tools/oneios-tool/README.md, "serve: one process for the app (the
 * protocol)"; this fork's docs/oneios.md, "oneios-tool in the app"): one JSON object a line each way, protocol 1.
 * The app writes requests (`{"id":"7","cmd":"sums","dir":"..."}`, the command's keys at the top level) and
 * `{"cmd":"cancel","id":"7"}`; the tool writes events, each beginning `{"ev":`. This file only reads and writes
 * those lines; every check, hash and step decision is the tool's, and the screens show what it sent
 * ([OneiosToolFlow]). Keys the app does not use are kept in [Event.raw].
 */
object OneiosTool {
    const val PROTOCOL = 1

    /** The commands the app sends (the tool's README has their keys and results). */
    object Cmd {
        const val CANCEL = "cancel"
        const val PING = "ping"
        const val MAKE_IMAGE = "make-image"
        const val PRELINK = "prelink"
        const val TWEAKS = "tweaks"
        const val FETCH = "fetch"
        const val IM4P = "im4p"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val SUMS = "sums"
        const val CPU = "cpu"
        const val LOG = "log"
        const val LOG_LIST = "log-list"
        const val LOG_SUMMARY = "log-summary"
        const val LOG_BUNDLE = "log-bundle"
        const val REPORT_ATTEST = "report-attest"
        const val TELEMETRY_SESSIONS = "telemetry-sessions"
        const val IOSLOG_BOOTS = "ioslog-boots"
        const val IOSLOG_SHOW = "ioslog-show"
    }

    /** Scope is chosen for this submission only. Exact older sessions never pull in current logs. */
    sealed interface LogSelection {
        val hasArchived: Boolean get() = this != Latest

        /** Preserve the exact set chosen in the picker. Never fall back to all or latest. */
        class Picked(ids: List<String>) : LogSelection {
            val ids = ids.toList()
            init {
                require(ids.size >= 2 && ids.distinct().size == ids.size)
                require(ids.all { it == OneiosLogs.SESSION || (it.startsWith("xnuhost-") && OneiosLogs.validId(it)) })
            }

            val members get() = ids.map { if (it == OneiosLogs.SESSION) "xnuhost-session.log" else OneiosLogs.fileName(it) }
        }

        data object Latest : LogSelection
        data object All : LogSelection
        data class Earlier(val id: String) : LogSelection {
            init {
                require(id.startsWith("xnuhost-") && OneiosLogs.validId(id))
            }
        }
    }

    /** Request for `oneios-tool serve log-bundle`: redacted zip streamed as base64 `b64` rows, with optional PoW challenge. */
    fun logBundleRequest(
        report: String? = null,
        redact: Boolean = true,
        maxBytes: Long? = null,
        challenge: OneiosTrackerReport.Challenge? = null,
        selection: LogSelection? = null,
    ): Pair<String, Map<String, Any?>> = Cmd.LOG_BUNDLE to buildMap {
        if (!report.isNullOrBlank()) put("report", report)
        put("redact", redact)
        // Older tools interpret this as a raw input limit for local exports.
        put("max_bytes", maxBytes ?: if (challenge == null) Long.MAX_VALUE else OneiosTrackerReport.MAX_BUNDLE_BYTES)
        if (selection != null) put("include_metrics", false)
        when (selection) {
            LogSelection.Latest -> if (challenge != null) {
                put("history_scope", "latest")
            } else {
                put("include", listOf("xnuhost"))
            }
            LogSelection.All -> {
                require(challenge != null) { "All-session tracker bundles require a challenge." }
                put("history_scope", "all")
            }
            is LogSelection.Earlier -> put("include", listOf(OneiosLogs.path(selection.id)))
            is LogSelection.Picked -> put("include", selection.ids.map {
                if (it == OneiosLogs.SESSION) "xnuhost" else OneiosLogs.path(it)
            })
            null -> Unit
        }
        if (challenge != null) {
            put("challenge_nonce", challenge.nonce)
            put("challenge_sig", challenge.sig)
            put("challenge_expires", challenge.expiresAt)
            put("challenge_difficulty", challenge.difficulty)
        }
    }

    /** Request for `oneios-tool serve report-attest`: PoW attestation + session telemetry for text-only reports. */
    fun reportAttestRequest(
        challenge: OneiosTrackerReport.Challenge,
        performanceSession: String? = null,
        fingerprint: String? = null,
        includeMetrics: Boolean? = null,
    ): Pair<String, Map<String, Any?>> = Cmd.REPORT_ATTEST to buildMap {
        put("challenge_nonce", challenge.nonce)
        put("challenge_sig", challenge.sig)
        put("challenge_expires", challenge.expiresAt)
        put("challenge_difficulty", challenge.difficulty)
        if (includeMetrics != null) put("include_metrics", includeMetrics)
        if (performanceSession != null) {
            put("session_id", performanceSession)
            put("performance_only", true)
            if (fingerprint != null) put("session_fingerprint", fingerprint)
        }
    }

    data class TelemetrySession(val id: String, val runtimeVersion: String?, val fingerprint: String?, val runtimeEngine: String? = null)

    fun telemetryFingerprint(value: Any?): String? = (value as? String)?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }

    /** Accept only the runtime's own assigned slot names, never arbitrary paths. */
    fun telemetrySessions(raw: Map<String, Any?>): List<TelemetrySession>? {
        val sessions = raw["sessions"] as? List<*> ?: return null
        return sessions.take(32).mapNotNull { entry ->
            val row = entry as? Map<*, *> ?: return@mapNotNull null
            val id = (row["id"] as? String)?.takeIf { it == "session" || it.matches(Regex("""logs/xnuhost-[0-9]{1,20}\.log""")) }
                ?: return@mapNotNull null
            val version = OneiosTelemetryCharts.validVersion(row["runtime_version"])
            val fingerprint = telemetryFingerprint(row["fingerprint"])
            // Large logs can have an explicit null in the bounded preview. Keep the
            // session in order so report-attest can read the engine from the full log.
            val engine = row["runtime_engine"]?.let { OneiosTelemetryCharts.validEngine(it) ?: return@mapNotNull null }
            TelemetrySession(id, version, fingerprint, engine)
        }.distinctBy { it.id }
    }

    /**
     * The IPSW profile the staged runtime carries (OneiOS's `profiles/ios-27.0.1-iPhone18,2.toml`, packed as
     * `lib/profiles/` with the comma as a dash): the members' names, sizes and hashes the tool's `fetch` checks.
     * Relative to the stage.
     */
    const val IPSW_PROFILE = "runtime/lib/profiles/ios-27.0.1-iPhone18-2.toml"

    /**
     * iOS 27.2.1 (24B156)'s IPSW profile, beside [IPSW_PROFILE] in the runtime's `lib/profiles/` (OneiOS's
     * `profiles/ios-27.2.1-iPhone18,2.toml`; a runtime packs every profile of OneiOS's `profiles/`). Relative to the stage.
     */
    const val IPSW_PROFILE_27_2 = "runtime/lib/profiles/ios-27.2.1-iPhone18-2.toml"

    /**
     * iOS 27.3 (24C69)'s IPSW profile, beside [IPSW_PROFILE_27_2] in the runtime's `lib/profiles/` (OneiOS's
     * `profiles/ios-27.3-iPhone18,2.toml`). Relative to the stage.
     */
    const val IPSW_PROFILE_27_3 = "runtime/lib/profiles/ios-27.3-iPhone18-2.toml"

    /**
     * The pairing files' folder of the 24A446 kexts (stage-relative; the app's `assets/kb/`): the tool's defaults for
     * `kb`. Another Apple build's are in `kb-<BUILD>` ([OneiosImageChoice.kbDirOf]: `kb-24B156`).
     */
    const val KB = "kb"

    /** The kernel update's work folder (stage-relative): the fetched IM4P, its decode, the build's `out`. */
    const val KERNEL_WORK = "make-kernel"

    /** The profile's kernelcache member: its role (`fetch`'s `only`) and its file name in `indir`. */
    const val KERNELCACHE_ROLE = "kernelcache"
    const val KERNELCACHE_MEMBER = "kernelcache.release.v54"

    /**
     * The kernel update's download (docs/oneios.md, "Kernel updates"): only Apple's kernelcache member of the
     * IPSW, from Apple's server by range requests (about 23 MB; the profile pins its size, CRC-32 and SHA-384,
     * and the tool refuses another file with `mismatch`), into `make-kernel/inputs`. `resume`: a pause, a lost
     * network or an ended app leaves the parts, and the next run goes on from them. [profile]: the IPSW profile of
     * the staged set's kernel build ([OneiosImageChoice.ipswProfileOf]; 24A446's by default).
     */
    fun kernelcacheFetchRequest(stage: String, profile: String = IPSW_PROFILE): Pair<String, Map<String, Any?>> = Cmd.FETCH to mapOf(
        "profile" to "$stage/$profile",
        "indir" to "$stage/$KERNEL_WORK/inputs",
        "only" to listOf(KERNELCACHE_ROLE),
        "resume" to true,
    )

    /**
     * The fetched IM4P decoded by the tool's own decoder (`im4p`: `in`, `out`; its `ok` has `kind`, `bytes` and
     * `sha256`), into the work folder: root's `kbcache` moves it into `kb/` (or `kb-<BUILD>/`) once its SHA-256 is
     * the pin of the app's `kb.json` of that build.
     */
    fun kernelcacheDecodeRequest(stage: String): Pair<String, Map<String, Any?>> = Cmd.IM4P to mapOf(
        "in" to "$stage/$KERNEL_WORK/inputs/$KERNELCACHE_MEMBER",
        "out" to "$stage/$KERNEL_WORK/kernelcache.macho",
    )

    /**
     * The `prelink` request that builds the phone's kernel (docs/oneios.md, "Kernel updates"): for the staged
     * runtime's kernel at [xnuPath] (its runtime.json's `kernel.path`, or the `kernels[]` entry's of the staged set's
     * build), with Apple's decoded kernelcache in [kb] (`kb`, or `kb-24B156` for iOS 27.2.1) and the pairing files
     * bundled inside the staged runtime at [runtimeKbPath] (`lib/kb/24A446`, `lib/kb/24B156`). Every path stays under
     * [stage]. No `reference` (the phone has none), no `keep_work`, no record commits.
     */
    fun prelinkRequest(
        xnuPath: String,
        stage: String,
        kb: String = KB,
        runtimeKbPath: String = "lib/kb/${if (kb.startsWith("kb-")) kb.removePrefix("kb-") else OneiosImageChoice.IOS_27.build}",
    ): Pair<String, Map<String, Any?>> {
        val rt = "$stage/runtime/$runtimeKbPath"
        return Cmd.PRELINK to mapOf(
            "kernel" to "$stage/runtime/$xnuPath",
            "kernelcache" to "$stage/$kb/kernelcache.macho",
            "profile" to "$rt/profile.toml",
            "reviewed" to "$rt/reviewed.json",
            "more_reviewed" to listOf("$rt/lead.json", "$rt/user.json"),
            "pairs" to "$rt/pairs.json",
            "stubs" to "$rt/stubs.json",
            "xnuprelink" to "$rt/match",
            "out" to "$stage/make-kernel/out",
        )
    }

    /**
     * Make iOS image's work folder (stage-relative; the tool's `make-image` `work`): `make/inputs/` holds the fetched
     * IPSW members and `inputs.json` (kept: a later run goes on from them, and the set's images are hard links to
     * them), `make/build/` the build's own files (removed by the tool at the end, on a stop and on a failure).
     */
    const val MAKE_WORK = "make"

    /**
     * Make iOS image's one request (docs/oneios.md, "Make iOS image"; OneiOS's tools/oneios-tool/README.md, "serve"
     * `make-image` and "image build"): the whole image set on this phone, into `image.new` (made empty by root's
     * `begin image`), the stage's two lists for it written whole (`image.new.sha256`, `image.new.ids`: the lines
     * root's `receive` writes, so root's `finish image` takes them as an import's). The tool fetches the profile's
     * members from Apple itself (by range requests, resumable), decrypts the AEA images (the key from Apple's key
     * service), copies `/private/var` with its own APFS reader, runs the root tweaks, packs the seed, decodes Apple's
     * kernelcache and prelinks the staged runtime's `kernel/xnu.macho` with the pairing files in `kb/`. `profile`: the
     * runtime's [IPSW_PROFILE] by default, as the kernel update's `fetch` sends it; the Galaxy A56's
     * [OneiosImageChoice.IOS_16_5_A56] and iOS 27.2.1's [OneiosImageChoice.IOS_27_2] name their own. A released runtime
     * packs every profile of OneiOS's `profiles/` (v0.1.16: five, two of them host profiles), and a tool up to v0.1.16
     * refuses a request without `profile` there (`usage`, "holds 5 profiles: give \"profile\"", OneiOS issue 75: every
     * Make iOS image stopped with "OneOS and the runtime don't agree"). The keys it takes from the stage when not sent:
     * `xnu` (`runtime.json`'s `kernel.path`), `kb` (`<stage>/kb`), `tweaks` (true): iOS 27.0.1 and the A56 send none
     * of them, as before; iOS 27.2.1 sends [xnu] (the runtime's `kernels[]` path of 24B156, stage-relative under
     * `runtime/`) and [kb] (`kb-24B156`). `resume`: a stop, a lost network or an ended app keep the fetch's parts for
     * the next run (the tool's default too; sent so that it does not depend on one).
     */
    fun makeImageRequest(stage: String, profile: String = IPSW_PROFILE, xnu: String? = null, kb: String? = null): Pair<String, Map<String, Any?>> =
        Cmd.MAKE_IMAGE to (
            mapOf(
                "profile" to "$stage/$profile",
                "indir" to "$stage/$MAKE_WORK/inputs",
                "out" to "$stage/image.new",
                "sums_list" to "$stage/image.new.sha256",
                "ids_list" to "$stage/image.new.ids",
                "work" to "$stage/$MAKE_WORK",
                "resume" to true,
            ) + listOfNotNull(xnu?.let { "xnu" to "$stage/runtime/$it" }, kb?.let { "kb" to "$stage/$it" })
        )

    /**
     * What Make iOS image downloads from Apple for iOS 27.0.1 (24A446), iPhone18,2: the members the runtime's profile
     * pins (`ios-27.0.1-iPhone18-2.toml`, the sum of its 13 members' `size`). For the screen before it starts; the
     * tool itself fetches only what is not there yet.
     */
    const val MAKE_IMAGE_DOWNLOAD_BYTES = 11_382_548_957L

    /**
     * About the free room Make iOS image needs at its peak, for the screen before it starts: the profile's
     * `need_gib` (30 GiB: the members and their decrypted images side by side) and the set's own new files beside it
     * (the seed's copied tree and its tar, about 2.5 GB, the kernel's work and kernel.kc, under 1 GB). The tool's
     * `check` step asks the exact room once, before it fetches or writes anything (its `space` event), and refuses
     * `space` when it is short; a later run that goes on from fetched parts needs less.
     */
    const val MAKE_IMAGE_ROOM_BYTES = 34L shl 30

    /** A step's mark, as the tool's README defines it from the `start` list and the `step` events. */
    enum class StepState { PENDING, NEXT, RUNNING, DONE, FAILED, REFUSED, CANCELLED }

    sealed class Event {
        abstract val raw: Map<String, Any?>
        open val id: String? get() = null

        /** The first line: protocol, tool version, worker threads, nice, idle time, the commands it knows. */
        data class Hello(val protocol: Int, val tool: String?, val pid: Long?, val jobs: Long?, val nice: Long?, val cmds: List<String>, override val raw: Map<String, Any?>) : Event() {
            /** The pairing files' format the tool reads ([OneiosKb.FORMAT]; a tool without `kb` reads 1). */
            val kb: Int get() = (raw["kb"] as? Number)?.toInt() ?: 1
        }

        /** A line the tool could not take as a request. */
        /** A line the tool could not take, or a pause or resume it cannot do (`code` `not-pausable`, `not-paused`, ...; with the request's `id`). */
        data class Error(override val id: String?, val code: String?, val text: String, override val raw: Map<String, Any?>) : Event()

        /** The last line: why (`eof`, `idle`, `sigterm`, `requests`, `stdout`), and the threads and children left. */
        data class Bye(val why: String?, val threads: Long?, val children: Long?, override val raw: Map<String, Any?>) : Event()

        data class Queued(override val id: String, val ahead: Long?, override val raw: Map<String, Any?>) : Event()

        data class Start(override val id: String, val cmd: String?, val jobs: Long?, val steps: List<Pair<String, String?>>, override val raw: Map<String, Any?>) : Event()

        data class Space(override val id: String, val path: String?, val need: Long?, val free: Long?, val reserve: Long?, override val raw: Map<String, Any?>) : Event()

        data class Step(override val id: String, val step: String, val n: Long?, val of: Long?, val text: String?, override val raw: Map<String, Any?>) : Event()

        data class Progress(
            override val id: String, val step: String?, val done: Long?, val total: Long?, val unit: String?, val percent: Double?,
            val rate: Long?, val eta: Long?, val itemsDone: Long?, val itemsTotal: Long?, override val raw: Map<String, Any?>,
        ) : Event()

        data class Row(override val id: String, val kind: String?, override val raw: Map<String, Any?>) : Event()

        data class Line(override val id: String, val stream: String?, val text: String, override val raw: Map<String, Any?>) : Event()

        /** The work paused or went on for heat or the battery. */
        data class Heat(override val id: String, val state: String?, val why: String?, val text: String?, override val raw: Map<String, Any?>) : Event()

        /** The request stopped for a `pause` and kept what it has (`paused`), or goes on after a `resume` (`resumed`). */
        data class Paused(override val id: String, val paused: Boolean, val by: String?, val text: String?, override val raw: Map<String, Any?>) : Event()

        /** The network went away and the tool waits and retries (`waiting`, with the seconds to the next try), or it is back (`resumed`). */
        data class Net(override val id: String, val state: String?, val retryIn: Long?, val text: String?, override val raw: Map<String, Any?>) : Event()

        data class Ok(override val id: String, val cmd: String?, val seconds: Double?, val text: String?, override val raw: Map<String, Any?>) : Event()

        data class Refused(override val id: String, val cmd: String?, val code: String?, val text: String, override val raw: Map<String, Any?>, val plainTitle: String? = null, val plainLine: String? = null) : Event()

        data class Failed(override val id: String, val cmd: String?, val code: String?, val text: String, override val raw: Map<String, Any?>, val plainTitle: String? = null, val plainLine: String? = null) : Event()

        data class Cancelled(override val id: String, val cmd: String?, val by: String?, val removed: Long?, val text: String?, override val raw: Map<String, Any?>) : Event()

        /** An event this app does not know (the tool may add some). */
        data class Other(val ev: String?, override val raw: Map<String, Any?>) : Event()

        /** One of the four last events of a request: nothing with its id comes after it. */
        val ends: Boolean get() = this is Ok || this is Refused || this is Failed || this is Cancelled
    }

    /** One request line (with its newline): [keys] are the command's own, at the top level. */
    fun request(id: String, cmd: String, keys: Map<String, Any?> = emptyMap()): String {
        require(ID.matches(id)) { "'$id' is not a request id" }
        require(CMD.matches(cmd)) { "'$cmd' is not a command" }
        require("id" !in keys && "cmd" !in keys) { "id and cmd are not keys of a command" }
        val sb = StringBuilder()
        compact(sb, linkedMapOf<String, Any?>("id" to id, "cmd" to cmd) + keys)
        return sb.append('\n').toString()
    }

    /** Stops request [id] (answered at once, also while it runs). */
    fun cancel(id: String): String = request(id, Cmd.CANCEL)

    /** Holds request [id] where it is (a download keeps its parts); answered at once with `paused`. */
    fun pause(id: String): String = request(id, Cmd.PAUSE)

    /** Lets request [id] go on after a pause; answered with `resumed`. */
    fun resume(id: String): String = request(id, Cmd.RESUME)

    /**
     * One line of the tool's standard output: null when it is not one of the tool's (it does not begin with
     * `{"ev":`, as the root script's own `@@` lines before the tool starts, or a banner of su). Those are the
     * caller's.
     */
    fun parse(line: String): Event? {
        val t = line.trim()
        if (!t.startsWith("{\"ev\":")) return null
        val m = runCatching { JsonRead.parse(t) }.getOrNull() as? Map<*, *> ?: return null
        @Suppress("UNCHECKED_CAST")
        val raw = m as Map<String, Any?>
        val ev = raw["ev"] as? String
        val s = { k: String -> (raw[k] as? String)?.take(MAX_TEXT) }
        val n = { k: String -> raw[k] as? Long }
        when (ev) {
            "hello" -> return Event.Hello(n("proto")?.toInt() ?: 0, s("tool"), n("pid"), n("jobs"), n("nice"), (raw["cmds"] as? List<*>)?.filterIsInstance<String>().orEmpty(), raw)
            "error" -> return Event.Error(s("id")?.takeIf(ID::matches), s("code"), s("text") ?: "", raw)
            "bye" -> return Event.Bye(s("why"), n("threads"), n("children"), raw)
        }
        val id = s("id")?.takeIf(ID::matches) ?: return Event.Other(ev, raw)
        return when (ev) {
            "queued" -> Event.Queued(id, n("ahead"), raw)
            "start" -> Event.Start(
                id, s("cmd"), n("jobs"),
                (raw["steps"] as? List<*>)?.mapNotNull { st -> (st as? Map<*, *>)?.let { (it["step"] as? String)?.let { name -> name to (it["text"] as? String) } } }.orEmpty(),
                raw,
            )
            "space" -> Event.Space(id, s("path"), n("need"), n("free"), n("reserve"), raw)
            "step" -> Event.Step(id, s("step") ?: return Event.Other(ev, raw), n("n"), n("of"), s("text"), raw)
            "progress" -> Event.Progress(
                id, s("step"), n("done"), n("total"), s("unit"), (raw["percent"] as? Number)?.toDouble(), n("rate"), n("eta"),
                n("items_done"), n("items_total"), raw,
            )
            "row" -> Event.Row(id, s("kind"), raw)
            "line" -> Event.Line(id, s("stream"), s("text").orEmpty(), raw)
            "heat" -> Event.Heat(id, s("state"), s("why"), s("text"), raw)
            "paused" -> Event.Paused(id, true, s("by"), s("text"), raw)
            "resumed" -> Event.Paused(id, false, s("by"), s("text"), raw)
            "net" -> Event.Net(id, s("state"), (raw["next"] as? Number)?.let { Math.round(it.toDouble()) } ?: n("retry_in"), s("text"), raw)
            "ok" -> Event.Ok(id, s("cmd"), (raw["seconds"] as? Number)?.toDouble(), s("text"), raw)
            "refused" -> Event.Refused(id, s("cmd"), s("code"), s("text") ?: "refused (${s("code") ?: "no reason"})", raw, s("plain_title"), s("plain_line"))
            "failed" -> Event.Failed(id, s("cmd"), s("code"), s("text") ?: "failed (${s("code") ?: "no reason"})", raw, s("plain_title"), s("plain_line"))
            "cancelled" -> Event.Cancelled(id, s("cmd"), s("by"), n("removed"), s("text"), raw)
            else -> Event.Other(ev, raw)
        }
    }

    private val ID = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val CMD = Regex("^[a-z][a-z0-9-]{0,39}$")
    const val MAX_TEXT = 4000

    /** JSON on one line (Json.write pretty-prints over several, which a line protocol cannot take). */
    private fun compact(out: StringBuilder, v: Any?) {
        when (v) {
            null -> out.append("null")
            is String -> str(out, v)
            is Boolean, is Int, is Long, is Short, is Byte -> out.append(v.toString())
            is Double -> out.append(if (v.isFinite()) v.toString() else "null")
            is Float -> out.append(if (v.isFinite()) v.toString() else "null")
            is Number -> out.append(v.toString())
            is Map<*, *> -> {
                out.append('{')
                v.entries.forEachIndexed { i, e ->
                    if (i > 0) out.append(',')
                    str(out, e.key.toString())
                    out.append(':')
                    compact(out, e.value)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                v.forEachIndexed { i, x -> if (i > 0) out.append(','); compact(out, x) }
                out.append(']')
            }
            else -> str(out, v.toString())
        }
    }

    private fun str(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' || c == ' ' || c == ' ' -> out.append(String.format("\\u%04x", c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }
}

/**
 * Which iOS image a phone makes with Make iOS image (docs/oneios.md, "Make iOS image" and "Galaxy A56"): the runtime's
 * IPSW profile ([profile], stage-relative, as [OneiosTool.makeImageRequest] sends it), the iOS [version] and [build]
 * it gives, what it downloads from Apple ([downloadBytes], the sum of the profile's members) and about the free room
 * it needs at its peak ([roomBytes]), for the screen before it starts. A phone offers one or more ([choicesOf]): the
 * user's pick is what make-image builds.
 */
data class OneiosImageChoice(
    val profile: String,
    val version: String,
    val build: String,
    val downloadBytes: Long,
    val roomBytes: Long,
) {
    /** The Apple build whose kexts this set's kernel.kc is prelinked with ([kernelBuildOf]): 24A446 for the A56's 20F66. */
    val kernelBuild: String get() = kernelBuildOf(build)

    /**
     * The profile has no kernelcache member (the A56's iOS 16.5 one): the set's kernel.kc is OneiOS's XNU prelinked
     * with the iPhone18,2 24A446 kexts, so `make-image` needs Apple's 24A446 kernelcache in `kb/kernelcache.macho`
     * first (it refuses `usage`, "no kernelcache member to decode, and no kernelcache given", without it). That is
     * the one Update the kernel fetches ([OneiosTool.kernelcacheFetchRequest] with [OneiosTool.IPSW_PROFILE]). iOS
     * 27.0.1 and 27.2.1 have their own member: make-image decodes it.
     */
    val needsKernelcache: Boolean get() = kernelBuild != build

    /** The stage's pairing-files folder for this set's kernel ([kbDirOf]): `kb`, or `kb-24B156` for iOS 27.2.1. */
    val kb: String get() = kbDirOf(kernelBuild)

    /**
     * The tool's own defaults make this set (`xnu` = `runtime.json`'s `kernel.path`, `kb` = `<stage>/kb`): iOS 27.0.1
     * and the A56's 16.5 (both the 24A446 kexts). iOS 27.2.1 names its kernel and its `kb-24B156` in the request.
     */
    val usesDefaultKernel: Boolean get() = kernelBuild == IOS_27.build

    /** "iOS 27.2.1 (24B156)". */
    val title: String get() = "iOS $version ($build)"

    /** The list's line: [title] and what is known of it, "iOS 27.2.1 (24B156), recommended" first. */
    val label: String get() = NOTES[build]?.let { "$title, $it" } ?: title

    companion object {
        /** iOS 27.0.1 (24A446), iPhone18,2: older iOS 27 build (kept as secondary fallback; [OneiosTool.IPSW_PROFILE]). */
        val IOS_27 = OneiosImageChoice(
            OneiosTool.IPSW_PROFILE, "27.0.1", "24A446", OneiosTool.MAKE_IMAGE_DOWNLOAD_BYTES, OneiosTool.MAKE_IMAGE_ROOM_BYTES,
        )

        /**
         * iOS 27.2.1 (24B156), iPhone18,2, the latest iOS 27 build (OneiOS's `profiles/ios-27.2.1-iPhone18,2.toml`,
         * in the runtime as `lib/profiles/ios-27.2.1-iPhone18-2.toml`): its 13 members are 11,718,249,424 bytes (10.91
         * GiB), its `need_gib` is 32 (both AEA files beside their decrypted images); with the seed's tree and tar, the
         * kernel's work and kernel.kc beside it, as for [IOS_27] (30 + 4 GiB), about 36 GiB. Its kernel.kc is the
         * runtime's 24B156 kernel (`runtime.json`'s `kernels[]`) with the runtime's `lib/kb/24B156` pairing files.
         * Offered first and recommended on every supported iOS 27 phone.
         */
        val IOS_27_2 = OneiosImageChoice(
            OneiosTool.IPSW_PROFILE_27_2, "27.2.1", "24B156", 11_718_249_424L, 36L shl 30,
        )

        /**
         * iOS 27.3 (24C69), iPhone18,2 (OneiOS's `profiles/ios-27.3-iPhone18,2.toml`, in the runtime as
         * `lib/profiles/ios-27.3-iPhone18-2.toml`): the latest iOS 27 build, usable by both Hosted XNU
         * (`kernel/24C69/xnu.macho` + `lib/kb/24C69`) and iKernel (`prepare-v54`). Offered first and recommended.
         */
        val IOS_27_3 = OneiosImageChoice(
            OneiosTool.IPSW_PROFILE_27_3, "27.3", "24C69", 11_921_783_934L, 36L shl 30,
        )

        /**
         * iOS 16.5 (20F66) from Apple's iPhone X IPSW, for the Galaxy A56 (OneiOS issue 73; the runtime's
         * `lib/profiles/ios-16.5-a56.toml`): its 11 members are 5,825,842,914 bytes, its `need_gib` is 20 (the
         * members and the OS image's raw APFS image), and with the seed's tree and tar, kernel.kc and the hash lists
         * the peak is about 24 GiB. Untested on an A56.
         */
        val IOS_16_5_A56 = OneiosImageChoice(
            "runtime/lib/profiles/ios-16.5-a56.toml", "16.5", "20F66", 5_825_842_914L, 24L shl 30,
        )

        /**
         * The iOS 27 builds not booted on a phone yet: empty now that both 27.2.1 (24B156) and 27.0.1 (24A446) have
         * booted on hardware.
         */
        val NOT_BOOTED: Set<String> = emptySet()

        /** What the list says of each build beside its name ([label]): latest iOS 27.3 (24C69) is recommended. */
        val NOTES: Map<String, String> = mapOf(
            IOS_27_3.build to "recommended",
            IOS_27_2.build to "older",
            IOS_27.build to "older",
        )

        /** The iOS 27 builds of iPhone18,2 a set can be made of, the latest recommended build first. */
        val IOS_27_BUILDS: List<OneiosImageChoice> = listOf(IOS_27_3, IOS_27_2, IOS_27)

        /**
         * What Make iOS image offers on a phone, the recommended one first: the supported Galaxy A35, A55 and A56 only iOS 16.5; every other
         * phone (or none known) iOS 27.3 (24C69), recommended, then iOS 27.2.1 (24B156), older, then iOS 27.0.1 (24A446), older.
         */
        fun choicesOf(profile: PhoneProfile?): List<OneiosImageChoice> =
            when (profile?.id) {
                Profiles.ID_A55, Profiles.ID_A56, Profiles.ID_A35 -> listOf(IOS_16_5_A56)
                else -> IOS_27_BUILDS
            }

        /** The phone's recommended choice ([choicesOf]'s first): iOS 16.5 on the supported A35, A55 and A56, iOS 27.3 everywhere else. */
        fun of(profile: PhoneProfile?): OneiosImageChoice = choicesOf(profile).first()

        /** The phone's choice of [build] (the user's pick); the recommended one when it offers no such build. */
        fun of(profile: PhoneProfile?, build: String?): OneiosImageChoice =
            choicesOf(profile).firstOrNull { it.build == build } ?: of(profile)

        /**
         * The Apple build whose kexts a staged image set's kernel.kc is prelinked with: the image's own build, except
         * the A56's iOS 16.5 (20F66), whose kernel.kc is OneiOS's XNU with the iPhone18,2 24A446 kexts
         * (`ios-16.5-a56.toml`; [needsKernelcache]). Update the kernel compares this, not the image's build, with the
         * prelink inputs' build: on the A56 it refused "the staged image set is 20F66" (OneiOS issue 73, 2026-11-24).
         */
        fun kernelBuildOf(imageBuild: String): String = if (imageBuild == IOS_16_5_A56.build) IOS_27.build else imageBuild

        private val BUILD = Regex("^[0-9A-Z]{3,20}$")

        /**
         * The stage's pairing-files folder of a kernel build, and the app's assets folder of the same name: `kb` for
         * 24A446 (as always), `kb-<BUILD>` for another one (`kb-24B156`; root's `kbinput`, `kbcache` and `finish
         * kernel` take it as their last word). A word that is not a build is refused (IllegalArgumentException).
         */
        fun kbDirOf(kernelBuild: String): String =
            if (kernelBuild == IOS_27.build) OneiosTool.KB else { require(BUILD.matches(kernelBuild)) { "'$kernelBuild' is not a build" }; "kb-$kernelBuild" }

        /** All iPhone18,2 iOS 27 builds recognized for kernel updates and staged image metadata. */
        private val KNOWN_IOS_27_BUILDS: List<OneiosImageChoice> = listOf(IOS_27_3, IOS_27_2, IOS_27)

        /** The stage-relative IPSW profile whose kernelcache member a kernel build's Update the kernel fetches; null when the app knows none. */
        fun ipswProfileOf(kernelBuild: String): String? = KNOWN_IOS_27_BUILDS.firstOrNull { it.build == kernelBuild }?.profile

        /** The choice that makes [build] ("iOS 27.2.1 (24B156)" for 24B156); null for a build the app does not know. */
        fun ofBuild(build: String?): OneiosImageChoice? = (KNOWN_IOS_27_BUILDS + IOS_16_5_A56).firstOrNull { it.build == build }
    }
}

/**
 * What a screen shows of one request, folded from the tool's lines in order: its steps with their marks, what
 * runs now with its progress and the time left, the space it needs and has, a heat pause, the output lines and
 * rows, and how it ended. The marks follow the tool's own rule (its README): a step is done when the next one's
 * `step` event comes or the request's last event does; the steps after the running one are next. Every number
 * and word is the last one the tool sent.
 */
data class OneiosToolFlow(
    val cmd: String? = null,
    /** The steps of the `start` event, in order: (step, text). */
    val plan: List<Pair<String, String?>> = emptyList(),
    /** The step of the last `step` event; null before the first one. */
    val current: String? = null,
    val queuedAhead: Long? = null,
    val done: Long? = null,
    val total: Long? = null,
    val unit: String? = null,
    val percent: Double? = null,
    val rate: Long? = null,
    val eta: Long? = null,
    val itemsDone: Long? = null,
    val itemsTotal: Long? = null,
    val spaceNeed: Long? = null,
    val spaceFree: Long? = null,
    val spacePath: String? = null,
    /** The tool's words while the work waits for heat or the battery; null when it runs. */
    val paused: String? = null,
    /** The request is held by a `pause` (the tool said `paused`), until its `resumed`. */
    val held: Boolean = false,
    /** The tool waits for the network: its words, and the seconds to its next try. */
    val netWaiting: String? = null,
    val netRetryIn: Long? = null,
    /** The tool's last `error` about this request (a pause it cannot do): its code and words. */
    val note: String? = null,
    val lines: List<String> = emptyList(),
    val rows: List<Map<String, Any?>> = emptyList(),
    val end: End? = null,
    /** The last event's text: the result line, the refusal's or failure's reason, what a cancel removed. */
    val text: String? = null,
    /** A refusal's or failure's code (`space`, `session`, `heat`, `mismatch`, `not-ported`, ...). */
    val code: String? = null,
    /** Plain-English title/line supplied by `oneios-tool serve` on `refused`/`failed` events, if present. */
    val plainTitle: String? = null,
    val plainLine: String? = null,
    val result: Map<String, Any?>? = null,
) {
    enum class End { OK, REFUSED, FAILED, CANCELLED, LOST }

    data class Step(val id: String, val text: String?, val state: OneiosTool.StepState)

    val running: Boolean get() = end == null

    val steps: List<Step>
        get() {
            val at = plan.indexOfFirst { it.first == current }
            return plan.mapIndexed { i, (id, text) ->
                val state = when {
                    end == End.OK -> OneiosTool.StepState.DONE
                    at < 0 -> if (i == 0 && end == null) OneiosTool.StepState.NEXT else OneiosTool.StepState.PENDING
                    i < at -> OneiosTool.StepState.DONE
                    i == at -> when (end) {
                        null -> OneiosTool.StepState.RUNNING
                        End.REFUSED -> OneiosTool.StepState.REFUSED
                        End.CANCELLED -> OneiosTool.StepState.CANCELLED
                        else -> OneiosTool.StepState.FAILED
                    }
                    i == at + 1 && end == null -> OneiosTool.StepState.NEXT
                    else -> OneiosTool.StepState.PENDING
                }
                Step(id, text, state)
            }
        }

    /** The step after the running one. */
    val next: Step? get() = steps.firstOrNull { it.state == OneiosTool.StepState.NEXT }

    /** "3.2 GB of 17.9 GB (18%) · 310 of 2315 files · 168 MB/s · about 2 min left"; null before any progress. */
    val progressLine: String?
        get() {
            val d = done ?: return null
            val t = total ?: 0
            val bytes = unit == null || unit == "bytes"
            val amount = when {
                t > 0 && bytes -> "${Units.bytes(d)} of ${Units.bytes(t)} (${percent?.let { "%.0f".format(java.util.Locale.ROOT, it) } ?: (d * 100 / t)}%)"
                t > 0 -> "$d of $t $unit"
                bytes -> Units.bytes(d)
                else -> "$d $unit"
            }
            val items = if (itemsDone != null && itemsTotal != null) "$itemsDone of $itemsTotal files" else null
            val speed = rate?.takeIf { bytes }?.let { TransferMeter.speed(it) }
            val left = eta?.let { TransferMeter.left(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            return listOfNotNull(amount, items, speed, left).joinToString(" · ")
        }

    fun with(e: OneiosTool.Event): OneiosToolFlow = when (e) {
        is OneiosTool.Event.Queued -> copy(queuedAhead = e.ahead)
        is OneiosTool.Event.Start -> copy(cmd = e.cmd ?: cmd, plan = e.steps, queuedAhead = null)
        is OneiosTool.Event.Step -> copy(
            current = e.step, done = null, total = null, percent = null, rate = null, eta = null, itemsDone = null, itemsTotal = null,
            plan = if (plan.any { it.first == e.step }) plan else plan + (e.step to e.text),
        )
        is OneiosTool.Event.Progress -> copy(
            current = e.step ?: current, done = e.done, total = e.total, unit = e.unit, percent = e.percent, rate = e.rate, eta = e.eta,
            itemsDone = e.itemsDone, itemsTotal = e.itemsTotal,
        )
        is OneiosTool.Event.Space -> copy(spaceNeed = e.need, spaceFree = e.free, spacePath = e.path)
        is OneiosTool.Event.Heat -> copy(paused = if (e.state == "paused") (e.text ?: e.why ?: "paused") else null)
        is OneiosTool.Event.Paused -> copy(held = e.paused)
        is OneiosTool.Event.Error -> copy(note = listOfNotNull(e.code, e.text.ifEmpty { null }).joinToString(": "))
        is OneiosTool.Event.Net -> if (e.state == "waiting") copy(netWaiting = e.text ?: "waiting for the network", netRetryIn = e.retryIn) else copy(netWaiting = null, netRetryIn = null)
        is OneiosTool.Event.Line -> copy(lines = (lines + e.text).takeLast(MAX_LINES))
        is OneiosTool.Event.Row -> copy(rows = (rows + e.raw).takeLast(MAX_ROWS))
        is OneiosTool.Event.Ok -> copy(end = End.OK, text = e.text, result = e.raw, eta = null, paused = null, held = false, netWaiting = null, netRetryIn = null)
        is OneiosTool.Event.Refused -> copy(end = End.REFUSED, text = e.text, code = e.code, plainTitle = e.plainTitle, plainLine = e.plainLine, eta = null, paused = null, held = false, netWaiting = null, netRetryIn = null)
        is OneiosTool.Event.Failed -> copy(end = End.FAILED, text = e.text, code = e.code, plainTitle = e.plainTitle, plainLine = e.plainLine, eta = null, paused = null, held = false, netWaiting = null, netRetryIn = null)
        is OneiosTool.Event.Cancelled -> copy(end = End.CANCELLED, text = e.text, code = e.by, eta = null, paused = null, held = false, netWaiting = null, netRetryIn = null)
        else -> this
    }

    /** The tool went away before the request ended (it died, root ended it, the pipe broke): [why] in the app's words. */
    fun lost(why: String): OneiosToolFlow = if (end != null) this else copy(end = End.LOST, text = why, eta = null)

    companion object {
        const val MAX_LINES = 5000
        const val MAX_ROWS = 2000
    }
}
