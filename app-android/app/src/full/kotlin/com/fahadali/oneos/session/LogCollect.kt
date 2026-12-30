package com.fahadali.oneos.session

import com.fahadali.oneos.core.model.AppInfo
import com.fahadali.oneos.core.model.ProbeStatus
import com.fahadali.oneos.core.model.Redactor
import com.fahadali.oneos.core.root.LogBundle
import com.fahadali.oneos.core.root.LogBundleInput
import com.fahadali.oneos.core.root.LogRules
import com.fahadali.oneos.core.root.LogStats
import com.fahadali.oneos.core.root.RedactingOutputStream
import com.fahadali.oneos.core.root.ReturnOutcome
import com.fahadali.oneos.core.root.ReturnOutcomes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * The log collection itself, without a Context (12-20, docs/guest-live-spec.md 2.1): the read-only list
 * (assets/logs/collect.list) run as root by the probe runner, every line redacted as it arrives (LogRules' drop tags,
 * Redactor's masks, the saved Wi-Fi and Bluetooth names learned first and kept in memory only), then the bundle
 * `oneos-logs-*.zip` beside [folder]. LogJob runs it after a return (su -c); the host CLI OneOSLive runs it while the
 * other system runs (already root, `/system/bin/sh -c`). Nothing here may touch LogJob or any BackgroundJob: their
 * main-thread Handler does not exist in the CLI's app_process.
 */
object LogCollect {
    /** What the bundle records besides the files ([LogBundleInput]). */
    data class Meta(
        val app: AppInfo,
        val sessionId: String,
        val profileId: String?,
        val imageId: String?,
        val dryRun: Boolean,
        /** Shared while the session runs ([LogBundleInput.live]). */
        val live: Boolean = false,
    )

    class Result(
        val zip: File,
        val outcome: ReturnOutcome,
        /** Personal values removed, and log lines dropped whole (personal tags): Last session's line. */
        val redactions: Int,
        val droppedLines: Long,
    )

    /**
     * [f] and everything under it, best effort, without following a link: a link is removed itself, never what it
     * points to. File.deleteRecursively walks with isDirectory, which follows a linked folder; as root in init's
     * namespace (OneOSLive) that would delete One UI's own files through a link put in a work folder.
     */
    fun deleteTree(f: File) {
        val p = f.toPath()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return
        runCatching {
            // Without FOLLOW_LINKS the walk lists a link as a file and never enters it.
            Files.walkFileTree(
                p,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        runCatching { Files.deleteIfExists(file) }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        runCatching { Files.deleteIfExists(file) }
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        runCatching { Files.deleteIfExists(dir) }
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }

    /** A collected file of [folder] whose relative path starts with [prefix] and ends with [suffix]. */
    fun text(folder: File, prefix: String, suffix: String): String? = folder.walkTopDown()
        .firstOrNull { it.isFile && it.relativeTo(folder).invariantSeparatorsPath.let { p -> p.startsWith(prefix) && p.endsWith(suffix) } }
        ?.readText()

    /** How the session ended, from the collected return logs (boot reason, the session record, the watcher's log). */
    fun returnOutcome(folder: File): ReturnOutcome {
        val bootReason = ReturnOutcomes.currentBootReason(text(folder, "boot/", "reason.txt"), text(folder, "stage/", "current.json"))
        return ReturnOutcomes.parse(text(folder, "stage/", "_auto_return.log"), text(folder, "stage/", "_takeover_app.log"), bootReason)
    }

    /**
     * Collects into [folder] (emptied first) and builds its zip; null when [cancelled] said stop (the folder may hold
     * part of a collection then: the caller removes it). [workDir]: where the list and the runner are copied for the
     * run. [shell]: `su -c` or `/system/bin/sh -c` ([com.fahadali.oneos.core.root.RootProbeRunner]). [onProgress]:
     * the entry starting, (number, of, id). [outcome]: how the session ended, read from the collected files
     * (default [returnOutcome]). [extra]: files of the caller's own written through the same redacting [sink]
     * before the bundle is made (hotfix.txt, the live logcat); it returns entries that did not finish.
     */
    fun run(
        listText: String,
        runnerText: String,
        workDir: File,
        folder: File,
        meta: Meta,
        shell: List<String>,
        onProgress: (done: Int, total: Int, id: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
        runner: ReadOnlyRun = ReadOnlyRun(ReadOnlyRun.COLLECT_LIST, "log-lists"),
        outcome: (File) -> ReturnOutcome = { returnOutcome(it) },
        extra: (sink: (String) -> OutputStream, outcome: ReturnOutcome) -> List<String> = { _, _ -> emptyList() },
    ): Result? {
        deleteTree(folder)
        folder.mkdirs()
        val redactor = Redactor.forBundle()
        val stats = LogStats()
        val salt = RedactingOutputStream.newFileSalt()
        val base = folder.canonicalPath + File.separator
        var learned = 0
        val sink: (String) -> OutputStream = { path ->
            when {
                // The names to remove: learned when the entry ends, before any log
                // is read, and never written anywhere.
                path.startsWith("memory/") -> object : ByteArrayOutputStream() {
                    override fun close() {
                        val t = toString(Charsets.UTF_8.name())
                        reset()
                        when (path) {
                            "memory/ssids.txt" -> learned = LogBundle.learn(redactor, t, null)
                            "memory/input_devices.txt" -> LogBundle.learn(redactor, null, t)
                        }
                    }
                }
                // Never kept, whatever a list prints (recordings, screenshots).
                LogRules.neverCollected(path) -> object : OutputStream() {
                    override fun write(b: Int) = Unit

                    override fun write(b: ByteArray, off: Int, len: Int) = Unit
                }
                else -> {
                    val f = File(folder, path)
                    check(f.canonicalPath.startsWith(base)) { "output outside the folder: $path" }
                    f.parentFile?.mkdirs()
                    RedactingOutputStream(f.outputStream().buffered(1 shl 16), path, redactor, stats, salt)
                }
            }
        }
        val b = runner.bundled(listText, runnerText)
        var done = 0
        // Stopped while root was checked or the old bundle removed: there is no run to stop yet,
        // and before 0.4.76 the whole list then ran to its end (the tap looked dead for minutes).
        if (cancelled()) return null
        val out = runner.run(
            b, workDir, sink, shell,
            onStarted = { id -> onProgress(done + 1, b.commands.size, id) },
            onFinished = { done++ },
            cancelled = cancelled,
        )
        if (cancelled()) return null
        val ended = outcome(folder)
        val more = runCatching { extra(sink, ended) }.getOrElse { listOf("extra files: ${it.message ?: it.javaClass.simpleName}") }
        val incomplete = out.stream.results.filter { it.status != ProbeStatus.OK && it.status != ProbeStatus.NOT_PRESENT }.map { "${it.id} ${it.status.label}" }
        val zip = LogBundle.build(
            LogBundleInput(
                app = meta.app,
                sessionId = meta.sessionId,
                generatedAt = OffsetDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")),
                profileId = meta.profileId,
                imageId = meta.imageId,
                tableSha256 = text(folder, "stage/", "current.json")?.let { Regex("\"table\": \"([0-9a-f]{64})\"").find(it)?.groupValues?.get(1) },
                dryRun = meta.dryRun,
                outcome = ended,
                listSha256 = b.listSha256,
                runnerSha256 = b.runnerSha256,
                incomplete = incomplete + more + listOfNotNull(if (out.stopped) "the collection stopped early" else null),
                learnedNames = learned,
                live = meta.live,
            ),
            folder, redactor, stats,
        )
        return Result(zip, ended, redactor.log.total, stats.droppedLines)
    }
}
