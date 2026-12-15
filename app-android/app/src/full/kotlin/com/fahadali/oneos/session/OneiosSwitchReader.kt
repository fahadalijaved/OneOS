package com.fahadali.oneos.session

import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.OneiosFailure
import com.fahadali.oneos.core.model.OneiosSwitchTrace
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.RootShell
import kotlin.concurrent.thread

/** A separate, read-only su connection. It never owns or cancels the actual switch. */
internal class OneiosSwitchReader(val attempt: OneiosSwitchTrace.Attempt) {
    private val shell = RootShell(OneiosRoot.launcher(
        OneiosRoot.Verb.SWITCHLOG, listOf(attempt.offset), BuildConfig.ONEIOS_ROOT_SHA256, BuildConfig.ONEIOS_ROOT_BYTES,
    ))
    @Volatile var snapshot = OneiosSwitchTrace.Snapshot()
        private set
    @Volatile var paused = false
        private set
    @Volatile var problem: String? = null
        private set

    fun start() {
        thread(name = "oneios-switch-log", isDaemon = true) {
            val trace = OneiosSwitchTrace(attempt, BuildConfig.ONEIOS_TRACKER_KEY)
            var streaming = false
            try {
                val end = shell.run(null, { line ->
                    if (streaming) {
                        trace.accept(line)?.let {
                            snapshot = it
                            if (it.ended) shell.cancel()
                        }
                    } else if (line == "@@OK switchlog") {
                        streaming = true
                    } else if (line.startsWith("@@REFUSED ") || line.startsWith("@@FAILED ")) {
                        problem = safe(line.substringAfter(' '))
                    }
                }, { if (streaming) 310_000L else 20_000L }, 315_000L)
                if (problem == null) problem = end.error?.let(::safe)
            } catch (e: Exception) {
                problem = safe(OneiosFailure.cause(e))
            } finally {
                paused = !snapshot.ended
            }
        }
    }

    fun stop() = shell.cancel()

    private fun safe(text: String) = OneiosFailure("", text, "").sanitized(BuildConfig.ONEIOS_TRACKER_KEY).reason
}
