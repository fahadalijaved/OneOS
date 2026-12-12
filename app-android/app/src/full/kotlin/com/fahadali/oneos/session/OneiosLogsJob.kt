package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.model.OneiosBugReport
import com.fahadali.oneos.core.model.OneiosLogFile
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.model.OneiosTool
import com.fahadali.oneos.core.model.OneiosTrackerReport
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosToolSession
import com.fahadali.oneos.core.root.RootShell
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The session logs of the iOS 27 (OneiOS) system (docs/oneios.md, "Session
 * logs"): what xnuhost, the switch, the return and the helpers left in the
 * stage, read as root with `oneios_root.sh logs` and `logfile`. Both verbs
 * only read; root writes nothing.
 *
 * A log is read from its end: the last 256 KiB first, then earlier chunks of
 * 1 MiB (each a root command with a time limit of its own) up to 4 MiB by
 * itself, and further on request. Share writes a log, or all of them as one
 * zip, under files/logs/oneios-session, which the app's file provider serves.
 * These files are the logs as they are: Collect logs is the redacted way.
 */
object OneiosLogsJob : BackgroundJob<OneiosLogsJob.State>(State(), "oneos-oneios-logs") {
    /** The log on screen. */
    data class Open(
        val id: String,
        val size: Long = 0,
        /** Byte offset of the first line read; 0 = the whole log is here; -1 = nothing read yet. */
        val start: Long = -1,
        val lines: List<String> = emptyList(),
        val loading: Boolean = false,
        val problem: String? = null,
        /** For an xnuhost log; of what has been read so far. */
        val summary: OneiosLogs.Summary? = null,
    ) {
        val complete: Boolean get() = start == 0L
    }

    /** A redacted log bundle produced by `oneios-tool serve log-bundle`, ready for tracker upload. */
    data class RedactedBundle(
        val file: File,
        val bytes: Long,
        val sha256: String,
        val redactions: Map<String, Int>,
        val fileCount: Int,
        val metricsJson: String? = null,
        val attestationJson: String? = null,
        val reductions: List<String> = emptyList(),
    )

    /** Result of `oneios-tool serve report-attest` for text-only reports without a bundle. */
    data class ReportAttest(
        val metricsJson: String? = null,
        val attestationJson: String? = null,
        val fingerprint: String? = null,
    )

    private fun toJsonText(v: Any?): String? = when (v) {
        is String -> v.takeIf { it.isNotBlank() }
        is Map<*, *> -> org.json.JSONObject(v).toString()
        else -> null
    }

    /**
     * Collects, redacts, and packs the stage's logs in one root call via `oneios-tool serve log-bundle`,
     * extracting FPS/temperature/battery/fault telemetry and solving the tracker's PoW challenge on device.
     */
    fun collectRedactedBundle(
        ctx: Context,
        reportDraft: String?,
        challenge: com.fahadali.oneos.core.model.OneiosTrackerReport.Challenge? = null,
        selection: OneiosTool.LogSelection? = null,
    ): Result<RedactedBundle> = runCatching {
        check(!OneiosToolJob.state.busy) { "Wait for the current OneiOS task to finish before collecting logs." }
        val app = ctx.applicationContext
        val dir = File(app.filesDir, "logs/oneios-redacted").apply { mkdirs() }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(java.time.LocalDateTime.now())
        val out = File.createTempFile("oneios-report-$stamp-", ".zip", dir)
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 90_000, helloMs = 15_000, closeWaitMs = 5_000)
        try {
            val start = session.start()
            val ready = start as? OneiosToolSession.Start.Ready
                ?: throw IllegalStateException("Could not start oneios-tool on this phone.")
            if (OneiosTool.Cmd.LOG_BUNDLE !in ready.hello.cmds) {
                throw IllegalStateException("Update the OneiOS runtime to collect redacted log bundles.")
            }
            val (cmd, keys) = OneiosTool.logBundleRequest(
                report = reportDraft, redact = true, challenge = challenge, selection = selection,
            )
            var okEvent: OneiosTool.Event.Ok? = null
            var errorText: String? = null
            val decoder = Base64.getDecoder()
            val digest = MessageDigest.getInstance("SHA-256")
            var streamFailure: Exception? = null
            var received = 0L
            out.outputStream().buffered(64 * 1024).use { stream ->
                session.call(cmd, keys) { e ->
                    when (e) {
                        is OneiosTool.Event.Row -> if (e.kind == "b64") {
                            val b64 = e.raw["text"] as? String
                            if (streamFailure == null) try {
                                val bytes = decoder.decode(requireNotNull(b64))
                                received += bytes.size
                                check(challenge == null || received <= OneiosTrackerReport.MAX_BUNDLE_BYTES) {
                                    "The compressed log ZIP must be at most 100 MB."
                                }
                                stream.write(bytes)
                                digest.update(bytes)
                            } catch (ex: Exception) {
                                streamFailure = ex
                                e.id?.let(session::cancel)
                            }
                        }
                        is OneiosTool.Event.Ok -> okEvent = e
                        is OneiosTool.Event.Refused -> errorText = e.plainLine ?: e.text
                        is OneiosTool.Event.Failed -> errorText = e.plainLine ?: e.text
                        is OneiosTool.Event.Error -> errorText = e.text
                        else -> Unit
                    }
                }
            }
            streamFailure?.let { throw it }
            if (errorText != null) {
                out.delete()
                val detail = errorText.orEmpty()
                if (selection != null &&
                    listOf("history_scope", "include_metrics").any { detail.contains("has no key \"$it\"") }
                ) {
                    error("Update the OneiOS runtime to use the latest session sharing and redaction.")
                }
                throw IllegalStateException(detail)
            }
            val ok = okEvent ?: run {
                out.delete()
                throw IllegalStateException("oneios-tool log-bundle ended without a result.")
            }
            val expectedBytes = (ok.raw["bytes"] as? Number)?.toLong() ?: out.length()
            if (out.length() == 0L || out.length() != expectedBytes) {
                out.delete()
                throw IllegalStateException("Log bundle size mismatch (${out.length()} vs $expectedBytes bytes).")
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            check(sha256 == ok.raw["sha256"]) { "The log ZIP checksum did not match." }
            val redactions = (ok.raw["redactions"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val key = k as? String ?: return@mapNotNull null
                    val count = (v as? Number)?.toInt() ?: return@mapNotNull null
                    key to count
                }?.toMap().orEmpty()
            val fileCount = (ok.raw["files"] as? List<*>)?.size ?: 0
            val reductions = (ok.raw["reductions"] as? List<*>)?.filterIsInstance<String>().orEmpty()
            if (selection != null) {
                // An older runtime omits a log it takes for binary (the NUL-padded sensor names in every S24 Ultra session
                // log) and then had nothing to share: say why, not that there is no log.
                check(fileCount > 0 || reductions.none { it.contains("omitted") }) {
                    "The OneiOS runtime on this phone could not redact this session's log. Update the OneiOS runtime and try again."
                }
                check(fileCount > 0) { "There are no redacted logs to share for that selection." }
                // Earlier runtime versions can copy a binary member unchanged even with redact=true.
                // Refuse such a ZIP before the chooser or tracker can receive it.
                ZipFile(out).use { zip ->
                    val manifest = zip.getEntry("redaction-manifest.txt")
                    check(manifest != null && manifest.size in 1..(128 * 1024L)) { "Missing or invalid redaction manifest." }
                    val text = zip.getInputStream(manifest).use { it.readNBytes(128 * 1024 + 1).toString(Charsets.UTF_8) }
                    check(": kept as is (" !in text) { "A log could not be redacted. Update OneiOS before sharing." }
                }
            }
            val metricsJson = (ok.raw["metrics_json"] as? String)?.takeIf { it.isNotBlank() } ?: toJsonText(ok.raw["metrics"])
            val attestationJson = toJsonText(ok.raw["attestation"])
            if (challenge != null && reductions.isNotEmpty()) {
                error("Update the OneiOS runtime to upload complete logs. No excerpts were sent.")
            }
            RedactedBundle(out, expectedBytes, sha256, redactions, fileCount, metricsJson, attestationJson, reductions)
        } catch (t: Throwable) {
            out.delete()
            throw t
        } finally {
            runCatching { session.close() }
        }
    }

    /** Lists only the available session-log metadata; this does not read or upload log content. */
    fun retainedSessions(): Result<List<OneiosLogFile>> = runCatching {
        check(!OneiosToolJob.state.busy) { "Wait for the current OneiOS task to finish before listing sessions." }
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 30_000, helloMs = 10_000, closeWaitMs = 3_000)
        try {
            val ready = session.start() as? OneiosToolSession.Start.Ready
                ?: error("Could not start oneios-tool on this phone.")
            check(OneiosTool.Cmd.LOG_LIST in ready.hello.cmds) { "This runtime cannot list sessions." }
            val files = mutableListOf<OneiosLogFile>()
            var complete = false
            var errorText: String? = null
            session.call(OneiosTool.Cmd.LOG_LIST, emptyMap()) { event ->
                when (event) {
                    is OneiosTool.Event.Row -> if (event.kind == "log" && event.raw["missing"] != true) {
                        val path = event.raw["path"] as? String
                        val id = when {
                            path == "session/xnuhost.log" -> OneiosLogs.SESSION
                            path?.startsWith("logs/xnuhost-") == true && path.endsWith(".log") ->
                                path.removePrefix("logs/").removeSuffix(".log").takeIf(OneiosLogs::validId)
                            else -> null
                        }
                        if (id != null) files += OneiosLogFile(
                            id, (event.raw["bytes"] as? Number)?.toLong() ?: 0,
                            (event.raw["changed"] as? Number)?.toLong() ?: 0,
                        )
                    }
                    is OneiosTool.Event.Ok -> complete = true
                    is OneiosTool.Event.Refused -> errorText = event.plainLine ?: event.text
                    is OneiosTool.Event.Failed -> errorText = event.plainLine ?: event.text
                    is OneiosTool.Event.Error -> errorText = event.text
                    else -> Unit
                }
            }
            check(complete) { errorText ?: "Session listing did not complete." }
            files.distinctBy { it.id }
                .sortedWith(compareByDescending<OneiosLogFile> { it.id == OneiosLogs.SESSION }.thenByDescending { it.modified })
        } finally {
            runCatching { session.close() }
        }
    }

    /** Null means the staged tool cannot list finished sessions right now. */
    fun performanceSessions(): List<OneiosTool.TelemetrySession>? {
        if (OneiosToolJob.state.busy) return null
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 30_000, helloMs = 10_000, closeWaitMs = 3_000)
        return try {
            val ready = session.start() as? OneiosToolSession.Start.Ready ?: return null
            if (OneiosTool.Cmd.TELEMETRY_SESSIONS !in ready.hello.cmds) return null
            var ok: OneiosTool.Event.Ok? = null
            session.call(OneiosTool.Cmd.TELEMETRY_SESSIONS, emptyMap()) { e -> if (e is OneiosTool.Event.Ok) ok = e }
            ok?.raw?.let { OneiosTool.telemetrySessions(it) }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { session.close() }
        }
    }

    /** A challenge over the latest text-only report, or over a selected session's performance metrics only. */
    fun attestTextReport(
        challenge: com.fahadali.oneos.core.model.OneiosTrackerReport.Challenge,
        performanceSession: OneiosTool.TelemetrySession? = null,
        includeMetrics: Boolean? = null,
    ): ReportAttest? {
        if (OneiosToolJob.state.busy) return null
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 30_000, helloMs = 10_000, closeWaitMs = 3_000)
        return try {
            val ready = session.start() as? OneiosToolSession.Start.Ready ?: return null
            if (OneiosTool.Cmd.REPORT_ATTEST !in ready.hello.cmds) return null
            val (cmd, keys) = OneiosTool.reportAttestRequest(challenge, performanceSession?.id, performanceSession?.fingerprint, includeMetrics)
            var ok: OneiosTool.Event.Ok? = null
            session.call(cmd, keys) { e -> if (e is OneiosTool.Event.Ok) ok = e }
            val raw = ok?.raw ?: return null
            val metricsJson = (raw["metrics_json"] as? String)?.takeIf { it.isNotBlank() } ?: toJsonText(raw["metrics"])
            val attestationJson = toJsonText(raw["attestation"])
            ReportAttest(metricsJson, attestationJson, raw["fingerprint"] as? String)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { session.close() }
        }
    }

    /** A file made for Share, to be handed to the chooser once. */
    data class Shared(val file: File, val mime: String, val subject: String, val text: String)

    data class State(
        val listing: Boolean = false,
        /** What root listed; null until the first read. */
        val list: OneiosLogs.Listing? = null,
        /** No stage on this phone: OneiOS was never set up here. */
        val noStage: Boolean = false,
        val problem: String? = null,
        val open: Open? = null,
        /** What a Share is doing now. */
        val exporting: String? = null,
        val shared: Shared? = null,
        val shareProblem: String? = null,
    ) {
        val busy: Boolean get() = listing || exporting != null || open?.loading == true
    }

    @Volatile private var shell: RootShell? = null

    @Volatile private var stopExport = false

    private fun logVerb(app: Context, verb: OneiosRoot.Verb, args: List<String>): OneiosRootRunner.Answer? =
        OneiosRootRunner.runWithStageRefresh(
            app = app, verb = verb, args = args, limitMs = READ_LIMIT_MS,
            maxLines = MAX_LINES, maxLine = MAX_LINE, trackShell = { shell = it },
        )

    private fun chunk(app: Context, id: String, end: Long, bytes: Int, export: Boolean = false): Pair<OneiosLogs.Chunk?, String?> = try {
        val args = listOf(id, end.toString(), bytes.toString())
        val a = if (export) {
            OneiosRootRunner.runWithStageRefresh(
                app = app, verb = OneiosRoot.Verb.LOGFILE, args = args, limitMs = READ_LIMIT_MS,
                maxLines = bytes + 1, maxLine = bytes + 2, trackShell = { shell = it },
            )
        } else {
            logVerb(app, OneiosRoot.Verb.LOGFILE, args)
        }
        when {
            a == null -> null to "OneiOS is not set up on this phone."
            !a.ok -> null to a.problem
            else -> OneiosLogs.parseChunk(id, a.reply.results, a.lines)?.let { it to null } ?: (null to "root's answer could not be read")
        }
    } catch (e: Exception) {
        null to (e.message ?: e.javaClass.simpleName)
    }

    /** Read only: which logs are in the stage, their sizes, times and last lines. */
    fun refresh(ctx: Context) {
        if (state.listing || state.exporting != null) return
        val app = ctx.applicationContext
        update(state.copy(listing = true, problem = null))
        executor.execute {
            try {
                val a = logVerb(app, OneiosRoot.Verb.LOGS, emptyList())
                update(
                    when {
                        a == null -> state.copy(listing = false, list = OneiosLogs.Listing(false, emptyList()), noStage = true)
                        a.ok -> state.copy(listing = false, list = OneiosLogs.parseList(a.reply.results, a.lines), noStage = false)
                        else -> state.copy(listing = false, problem = a.problem)
                    },
                )
            } catch (e: Exception) {
                update(state.copy(listing = false, problem = e.message ?: e.javaClass.simpleName))
            }
        }
    }

    /** Opens [id]: its end at once, then earlier chunks until 4 MiB are here or the log is whole. */
    fun open(ctx: Context, id: String) {
        if (!OneiosLogs.validId(id)) return
        val app = ctx.applicationContext
        update(state.copy(open = Open(id, loading = true)))
        executor.execute { load(app, id, first = true) }
    }

    /** Reads up to 4 MiB more of the open log, before what is here. */
    fun more(ctx: Context) {
        val o = state.open ?: return
        if (o.loading || o.complete || o.start < 0) return
        val app = ctx.applicationContext
        update(state.copy(open = o.copy(loading = true, problem = null)))
        executor.execute { load(app, o.id, first = false) }
    }

    /** The viewer was left: what was read is dropped. */
    fun close(id: String) {
        executor.execute { if (state.open?.id == id) update(state.copy(open = null)) }
    }

    private fun load(app: Context, id: String, first: Boolean) {
        fun mine(): Open? = state.open?.takeIf { it.id == id }
        var returned: OneiosLogs.ReturnNote? = mine()?.summary?.returned
        val file = state.list?.files?.firstOrNull { it.id == id }
        val session = id == OneiosLogs.SESSION || id.startsWith("xnuhost-")
        if (first && session && file != null) returned = returnNote(app, file)
        val toolSummary = if (first && session) toolLogSummary(id, returned) else null
        var read = 0L
        while (true) {
            val o = mine() ?: return
            if (o.complete || read >= AUTO_BYTES) break
            val (c, problem) = chunk(app, id, if (o.start < 0) 0 else o.start, if (o.start < 0) OneiosLogs.FIRST_CHUNK else OneiosLogs.CHUNK_MAX)
            val now = mine() ?: return
            if (c == null) {
                update(state.copy(open = now.copy(loading = false, problem = problem)))
                return
            }
            read += c.end - c.start
            val lines = if (now.lines.isEmpty()) c.lines else c.lines + now.lines
            // A chunk that brought nothing and is not the start would ask for the same bytes again.
            val start = if (c.end == c.start && !c.first) 0 else c.start
            update(
                state.copy(
                    open = now.copy(
                        size = c.size, start = start, lines = lines, problem = null,
                        summary = if (session) (toolSummary ?: OneiosLogs.summarize(lines, complete = start == 0L, returned = returned)) else null,
                    ),
                ),
            )
            if (lines.size >= MAX_SHOWN_LINES) break
        }
        mine()?.let { update(state.copy(open = it.copy(loading = false))) }
    }

    /** What return.log says of the return that ended [file]'s session; its end is enough (the last returns). */
    private fun returnNote(app: Context, file: OneiosLogFile): OneiosLogs.ReturnNote? {
        val list = state.list ?: return null
        if (list.files.none { it.id == "return" }) return null
        val (c, _) = chunk(app, "return", 0, OneiosLogs.FIRST_CHUNK)
        val notes = OneiosLogs.returns(c?.lines ?: return null)
        val at = Instant.ofEpochSecond(file.modified).atZone(ZoneId.systemDefault())
        return OneiosLogs.returnFor(
            notes, at.toLocalDate().toString(), at.toLocalTime().toSecondOfDay(),
            newest = file.id == OneiosLogs.SESSION && !list.sessionOpen,
        )
    }

    // --- Share --------------------------------------------------------------------------

    private fun shareDir(app: Context) = File(File(app.filesDir, "logs"), "oneios-session")

    /** The share was handed to the chooser (or dropped). */
    fun taken() {
        executor.execute { update(state.copy(shared = null, shareProblem = null)) }
    }

    /** Stops a Share that is still reading. */
    fun stopShare() {
        stopExport = true
        shell?.cancel()
    }

    /** One log as a file: the whole log, read again from root, as it is on the phone. */
    fun shareOne(ctx: Context, id: String, header: List<String>) {
        if (state.exporting != null || !OneiosLogs.validId(id)) return
        val app = ctx.applicationContext
        stopExport = false
        update(state.copy(exporting = "Reading ${OneiosLogs.fileName(id)}…", shared = null, shareProblem = null))
        executor.execute {
            val out = runCatching {
                val dir = shareDir(app).apply { deleteRecursively(); mkdirs() }
                val name = if (id == OneiosLogs.SESSION) "xnuhost-session.log" else OneiosLogs.fileName(id)
                val f = File(dir, name)
                whole(app, id, f)
                val text = buildList {
                    addAll(header)
                    add("${OneiosLogs.path(id)}, ${f.length()} bytes")
                    if (id == OneiosLogs.SESSION || id.startsWith("xnuhost-")) {
                        add("")
                        addAll(OneiosLogs.summaryLines(summaryOf(app, id, f)))
                    }
                }.joinToString("\n")
                Shared(f, "text/plain", name, text)
            }
            update(state.copy(exporting = null, shared = out.getOrNull(), shareProblem = out.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }))
        }
    }

    private data class ZipBundle(
        val zip: File,
        val lastSummary: OneiosLogs.Summary?,
        val lastLogName: String?,
        val iosLogIncluded: Boolean,
    )

    private fun writeLogsZip(
        app: Context,
        files: List<OneiosLogFile>,
        zipPrefix: String,
        summaryPreamble: List<String>,
        includeIosLog: Boolean,
        reportDraft: String? = null,
    ): ZipBundle {
        val dir = shareDir(app).apply { deleteRecursively(); mkdirs() }
        val work = File(dir, "work").apply { mkdirs() }
        val summary = StringBuilder()
        summaryPreamble.forEach { summary.append(it).append('\n') }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(java.time.LocalDateTime.now())
        val zip = File(dir, "$zipPrefix$stamp.zip")
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        var lastSummary: OneiosLogs.Summary? = null
        var lastLogName: String? = null
        var iosLogIncluded = false
        ZipOutputStream(zip.outputStream().buffered(1 shl 16)).use { z ->
            for ((i, file) in files.withIndex()) {
                check(!stopExport) { "Stopped." }
                val path = OneiosLogs.path(file.id)
                update(state.copy(exporting = "Reading ${i + 1} of ${files.size}: $path"))
                val f = File(work, "log")
                whole(app, file.id, f)
                summary.append("\n== $path: ${f.length()} bytes, last written ")
                    .append(time.format(Instant.ofEpochSecond(file.modified).atZone(ZoneId.systemDefault())))
                summary.append('\n')
                if (file.session) {
                    val s = summaryOf(app, file.id, f)
                    if (lastSummary == null) {
                        lastSummary = s
                        lastLogName = path
                    }
                    OneiosLogs.summaryLines(s).forEach { summary.append(it).append('\n') }
                }
                z.putNextEntry(ZipEntry(path))
                f.inputStream().use { it.copyTo(z, 1 shl 16) }
                z.closeEntry()
                f.delete()
            }
            if (includeIosLog && !stopExport && !OneiosToolJob.state.busy) {
                update(state.copy(exporting = "Reading iOS's last-boot log (ioslog)…"))
                val iosLog = File(work, "ioslog-last-boot.txt")
                val lines = pullIosLastBootLog(iosLog)
                if (lines > 0 && iosLog.length() > 0) {
                    iosLogIncluded = true
                    summary.append("\n== ioslog-last-boot.txt: ${iosLog.length()} bytes ($lines lines)\n")
                    z.putNextEntry(ZipEntry("ioslog-last-boot.txt"))
                    iosLog.inputStream().use { it.copyTo(z, 1 shl 16) }
                    z.closeEntry()
                }
                iosLog.delete()
            }
            check(!stopExport) { "Stopped." }
            if (reportDraft != null) {
                z.putNextEntry(ZipEntry("report.md"))
                z.write(reportDraft.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry("summary.txt"))
            z.write(summary.toString().toByteArray())
            z.closeEntry()
        }
        work.deleteRecursively()
        return ZipBundle(zip, lastSummary, lastLogName, iosLogIncluded)
    }

    /**
     * One-tap bug-report zip: lists the stage's logs if not read yet, bundles xnuhost/switch/return/helper logs,
     * best-effort pulls iOS's last-boot unified log via `oneios-tool serve ioslog-show`, and writes versions + session
     * summaries into `summary.txt` and the preview into `report.md`. These raw logs can contain sensitive
     * information. Call only after the user requests and confirms a private diagnostic ZIP.
     */
    fun shareBugReport(ctx: Context, header: List<String>, versions: OneiosBugReport.Versions, reportDraft: String) {
        if (state.exporting != null) return
        val app = ctx.applicationContext
        stopExport = false
        update(state.copy(exporting = "Collecting session logs…", shared = null, shareProblem = null))
        executor.execute {
            val out = runCatching {
                val listed = state.list ?: run {
                    val a = logVerb(app, OneiosRoot.Verb.LOGS, emptyList())
                        ?: throw IllegalStateException("OneiOS is not set up on this phone.")
                    check(a.ok) { a.problem }
                    OneiosLogs.parseList(a.reply.results, a.lines).also { update(state.copy(list = it, noStage = false)) }
                }
                val files = listed.files
                check(files.isNotEmpty()) { "No iOS session logs are on this phone yet." }
                val bundle = writeLogsZip(
                    app = app,
                    files = files,
                    zipPrefix = "oneios-bug-report-",
                    summaryPreamble = header + "" + OneiosBugReport.versionLines(versions),
                    includeIosLog = true,
                    reportDraft = reportDraft,
                )
                Shared(bundle.zip, "application/zip", bundle.zip.name, reportDraft)
            }
            update(state.copy(exporting = null, shared = out.getOrNull(), shareProblem = out.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }))
        }
    }

    /** Builds ready-to-paste GitHub issue text (versions + last session summary) off the main thread. */
    fun buildIssueText(ctx: Context, versions: OneiosBugReport.Versions, onDone: (Result<String>) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        executor.execute {
            val res = runCatching {
                val listed = state.list ?: logVerb(app, OneiosRoot.Verb.LOGS, emptyList())?.takeIf { it.ok }
                    ?.let { OneiosLogs.parseList(it.reply.results, it.lines) }
                val latest = listed?.sessions?.firstOrNull()
                var summary: OneiosLogs.Summary? = null
                var logName: String? = null
                if (latest != null) {
                    logName = OneiosLogs.path(latest.id)
                    val (c, _) = chunk(app, latest.id, 0, OneiosLogs.FIRST_CHUNK)
                    if (c != null) {
                        val returned = runCatching { returnNote(app, latest) }.getOrNull()
                        summary = toolLogSummary(latest.id, returned) ?: OneiosLogs.summarize(c.lines, complete = c.first, returned = returned)
                    }
                }
                OneiosBugReport.issueMarkdown(versions, summary, logName, iosLogIncluded = false)
            }
            main.post { onDone(res) }
        }
    }

    /**
     * Best-effort read of iOS's last-boot unified log through `oneios-tool serve` (`ioslog-show`, read-only mode),
     * streamed to disk. Returns lines written (0 on any skip/failure).
     */
    private fun pullIosLastBootLog(out: File): Long {
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 45_000, helloMs = 15_000, closeWaitMs = 5_000)
        return try {
            val start = session.start() as? OneiosToolSession.Start.Ready ?: return 0
            if (OneiosTool.Cmd.IOSLOG_SHOW !in start.hello.cmds) return 0
            var count = 0L
            var writeFailure: Exception? = null
            var cancelSent = false
            out.bufferedWriter(Charsets.UTF_8).use { w ->
                val result = session.call(
                    OneiosTool.Cmd.IOSLOG_SHOW,
                    mapOf("source" to "${OneiosSystem.STAGE}/data/data.img", "boot" to "last", "format" to "text"),
                ) { e ->
                    if (stopExport) {
                        if (!cancelSent) cancelSent = e.id?.let(session::cancel) == true
                        return@call
                    }
                    if (e is OneiosTool.Event.Line && e.stream != "err" && writeFailure == null) try {
                        val line = e.raw["text"] as? String ?: e.text
                        w.write(line)
                        w.newLine()
                        count++
                    } catch (ex: Exception) {
                        writeFailure = ex
                        e.id?.let(session::cancel)
                    }
                }
                if (result !is OneiosTool.Event.Ok || writeFailure != null || stopExport) return 0
            }
            count
        } catch (_: Exception) {
            0
        } finally {
            runCatching { session.close() }
        }
    }

    /** Every listed log in one zip, with a summary.txt that has each session's summary. */
    fun shareAll(ctx: Context, header: List<String>) {
        if (state.exporting != null) return
        val files = state.list?.files.orEmpty()
        if (files.isEmpty()) return
        val app = ctx.applicationContext
        stopExport = false
        update(state.copy(exporting = "Reading the logs…", shared = null, shareProblem = null))
        executor.execute {
            val out = runCatching {
                val bundle = writeLogsZip(
                    app = app,
                    files = files,
                    zipPrefix = "oneios-session-logs-",
                    summaryPreamble = header,
                    includeIosLog = false,
                )
                Shared(bundle.zip, "application/zip", bundle.zip.name, header.joinToString("\n"))
            }
            update(state.copy(exporting = null, shared = out.getOrNull(), shareProblem = out.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }))
        }
    }

    /**
     * Best-effort whole-log summary via `oneios-tool serve log-summary` (read-only mode), falling back to null when
     * no runtime is staged or the staged tool is older than `log-summary`.
     */
    private fun toolLogSummary(id: String, returned: OneiosLogs.ReturnNote?): OneiosLogs.Summary? {
        if (OneiosToolJob.state.busy) return null
        val session = OneiosRootRunner.openReadToolSession(silenceMs = 15_000, helloMs = 10_000, closeWaitMs = 3_000)
        return try {
            val start = session.start() as? OneiosToolSession.Start.Ready ?: return null
            if (OneiosTool.Cmd.LOG_SUMMARY !in start.hello.cmds) return null
            var result: OneiosLogs.Summary? = null
            session.call(OneiosTool.Cmd.LOG_SUMMARY, mapOf("file" to id, "complete" to true)) { e ->
                if (e is OneiosTool.Event.Ok) {
                    val map = e.raw["summary"] as? Map<*, *>
                    if (map != null) result = OneiosLogs.parseSummaryJson(map, returned)
                }
            }
            result
        } catch (_: Exception) {
            null
        } finally {
            runCatching { session.close() }
        }
    }

    private fun summaryOf(app: Context, id: String, f: File): OneiosLogs.Summary {
        val returned = state.list?.files?.firstOrNull { it.id == id }?.let { runCatching { returnNote(app, it) }.getOrNull() }
        toolLogSummary(id, returned)?.let { return it }
        return f.bufferedReader().useLines { OneiosLogs.summarize(it.asIterable(), complete = true, returned = returned) }
    }

    /**
     * Reads the whole of [id] into [out]: chunks from the end, each to a part
     * file, then put together in order.
     */
    private fun whole(app: Context, id: String, out: File) {
        val parts = ArrayList<File>()
        var end = 0L
        try {
            while (true) {
                check(!stopExport) { "Stopped." }
                val (c, problem) = chunk(app, id, end, OneiosLogs.CHUNK_MAX, export = true)
                checkNotNull(c) { "${OneiosLogs.path(id)}: $problem" }
                val part = File(out.parentFile, "${out.name}.part${parts.size}")
                parts += part
                part.bufferedWriter().use { w -> c.lines.forEach { w.write(it); w.write("\n") } }
                if (c.first) break
                check(c.start < c.end) { "Could not read the rest of ${OneiosLogs.path(id)}." }
                end = c.start
            }
            out.outputStream().buffered(1 shl 16).use { o -> parts.asReversed().forEach { p -> p.inputStream().use { it.copyTo(o, 1 shl 16) } } }
        } finally {
            parts.forEach { it.delete() }
        }
    }

    private const val READ_LIMIT_MS = 45_000L

    /** Read by itself when a log is opened, and by each Load earlier. */
    private const val AUTO_BYTES = 4L * 1024 * 1024

    /** The viewer holds this many lines at most; the whole log is in Share. */
    const val MAX_SHOWN_LINES = 250_000

    // 1 MiB of short lines.
    private const val MAX_LINES = 600_000
    private const val MAX_LINE = 4000
}
