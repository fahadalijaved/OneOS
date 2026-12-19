package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.OneiosToolSession
import com.fahadali.oneos.core.root.RootReply
import com.fahadali.oneos.core.root.RootShell
import java.io.IOException

/**
 * Shared runner for `oneios_root.sh` verbs ([OneiosRoot.launcher]) and `oneios-tool serve`
 * sessions ([OneiosToolSession]) across OneiOS's session jobs.
 */
internal object OneiosRootRunner {
    class Answer(
        val reply: RootReply,
        val lines: List<String>,
        val end: RootShell.End,
        val answered: Boolean = true,
    ) {
        val ok: Boolean get() = end.exitCode == 0 && reply.ok != null && end.error == null
        val problem: String
            get() = when {
                // A refusal can close the pipe while the app is still writing. Preserve the cause.
                reply.refused != null || reply.failed != null ->
                    reply.problem(end.exitCode)?.takeIf { it.isNotBlank() } ?: "root refused the request without a reason"
                end.error != null -> end.error!!
                end.cancelled -> "stopped"
                // Root answered and then went silent: the access is fine, the work is not.
                end.killed && answered -> "the step stopped reporting progress"
                end.killed && reply.refused == null -> "root did not answer in time"
                else -> reply.problem(end.exitCode) ?: "no answer from root"
            }
    }

    /** The root script, verified against BuildConfig's pinned length and SHA-256. */
    fun rootScript(app: Context): ByteArray {
        val b = app.assets.open(OneiosRoot.ASSET).use { it.readBytes() }
        if (b.size.toLong() != BuildConfig.ONEIOS_ROOT_BYTES || Hashes.sha256(b) != BuildConfig.ONEIOS_ROOT_SHA256) {
            throw IOException("the OneiOS root script in the app is not the pinned one")
        }
        return b
    }

    fun run(
        app: Context,
        verb: OneiosRoot.Verb,
        args: List<String> = emptyList(),
        limitMs: Long = 120_000L,
        totalMs: Long = limitMs,
        firstLineMs: Long? = null,
        stdin: RootShell.Feed? = null,
        onLine: ((String, RootReply, Int) -> Unit)? = null,
        maxLines: Int = 0,
        maxLine: Int = 4000,
        keepProtocolLines: Boolean = false,
        trackShell: ((RootShell?) -> Unit)? = null,
    ): Answer {
        val command = OneiosRoot.launcher(verb, args, BuildConfig.ONEIOS_ROOT_SHA256, BuildConfig.ONEIOS_ROOT_BYTES)
        val input = when (verb.stdin) {
            OneiosRoot.Stdin.SCRIPT -> rootScript(app).let { script -> RootShell.Feed { it.write(script) } }
            OneiosRoot.Stdin.DATA -> requireNotNull(stdin) { "${verb.word} needs its data" }
            OneiosRoot.Stdin.NONE -> null
        }
        val sh = RootShell(command)
        trackShell?.invoke(sh)
        val reply = RootReply()
        val lines = if (maxLines > 0) ArrayList<String>() else null
        var answered = false
        val end = try {
            sh.run(
                input,
                { line ->
                    answered = true
                    reply.accept(line)
                    if (lines != null && (keepProtocolLines || !line.startsWith("@@")) && lines.size < maxLines) {
                        lines += if (line.length > maxLine) line.substring(0, maxLine) else line
                    }
                    onLine?.invoke(line, reply, lines?.size ?: 0)
                },
                { if (!answered && firstLineMs != null) firstLineMs else limitMs },
                totalMs,
            )
        } finally {
            trackShell?.invoke(null)
        }
        return Answer(reply, lines ?: emptyList(), end, answered)
    }

    /**
     * Runs [verb]; if the launcher refuses with `"not in the stage"` (older build's root script
     * or no stage yet), installs this build's root script via `status` and retries once.
     * Returns null when `status` succeeds and reports that no stage exists on this phone.
     */
    fun runWithStageRefresh(
        app: Context,
        verb: OneiosRoot.Verb,
        args: List<String> = emptyList(),
        limitMs: Long,
        stdin: RootShell.Feed? = null,
        onLine: ((String, RootReply, Int) -> Unit)? = null,
        maxLines: Int = 0,
        maxLine: Int = 4000,
        keepProtocolLines: Boolean = false,
        trackShell: ((RootShell?) -> Unit)? = null,
    ): Answer? {
        val first = run(
            app = app, verb = verb, args = args, limitMs = limitMs, stdin = stdin,
            onLine = onLine, maxLines = maxLines, maxLine = maxLine,
            keepProtocolLines = keepProtocolLines, trackShell = trackShell,
        )
        if (first.ok || first.reply.refused?.contains("not in the stage") != true) return first
        val st = run(app = app, verb = OneiosRoot.Verb.STATUS, limitMs = STATUS_REFRESH_LIMIT_MS, trackShell = trackShell)
        if (!st.ok) return st
        if (!OneiosStatus.parse(st.reply.results).staged) return null
        return run(
            app = app, verb = verb, args = args, limitMs = limitMs, stdin = stdin,
            onLine = onLine, maxLines = maxLines, maxLine = maxLine,
            keepProtocolLines = keepProtocolLines, trackShell = trackShell,
        )
    }

    /** Opens a read-only `oneios-tool serve` session (`tool read`). */
    fun openReadToolSession(
        silenceMs: Long = 120_000,
        helloMs: Long = 60_000,
        closeWaitMs: Long = 10_000,
    ): OneiosToolSession = openToolSession("read", silenceMs = silenceMs, helloMs = helloMs, closeWaitMs = closeWaitMs)

    /** Opens a `oneios-tool serve` session for [mode] (`"work"` or `"read"`). */
    fun openToolSession(
        mode: String,
        backstop: (() -> Unit)? = null,
        silenceMs: Long = 120_000,
        helloMs: Long = 60_000,
        closeWaitMs: Long = 10_000,
    ): OneiosToolSession = OneiosToolSession(
        OneiosRoot.launcher(OneiosRoot.Verb.TOOL, listOf(mode), BuildConfig.ONEIOS_ROOT_SHA256, BuildConfig.ONEIOS_ROOT_BYTES),
        backstop = backstop,
        silenceMs = silenceMs,
        helloMs = helloMs,
        closeWaitMs = closeWaitMs,
    )

    private const val STATUS_REFRESH_LIMIT_MS = 180_000L
}
