package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.R
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosUsage

/** Measures what iOS uses on the phone, when the storage page asks. Read only. */
internal object OneiosUsageJob : BackgroundJob<OneiosUsageJob.State>(State(), "oneos-ios-usage") {
    data class State(val busy: Boolean = false, val usage: OneiosUsage? = null, val problem: String? = null)

    fun load(ctx: Context) {
        if (state.busy) return
        val app = ctx.applicationContext
        update(State(busy = true))
        executor.execute {
            val result = try {
                // Hundreds of thousands of small files: the first measurement after a restart takes a while.
                val answer = OneiosRootRunner.runWithStageRefresh(app, OneiosRoot.Verb.STORAGE, listOf("show"), limitMs = 5 * 60_000L)
                val usage = answer?.takeIf { it.ok }?.let { OneiosUsage.parse(it.reply.results) }
                State(usage = usage, problem = if (usage == null) answer?.problem ?: app.getString(R.string.oneios_usage_failed) else null)
            } catch (e: Exception) {
                State(problem = e.message ?: app.getString(R.string.oneios_usage_failed))
            }
            update(result)
        }
    }
}
