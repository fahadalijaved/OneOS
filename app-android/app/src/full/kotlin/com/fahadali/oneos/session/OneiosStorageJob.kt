package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.root.OneiosRoot
import com.fahadali.oneos.core.root.OneiosStorage

/** Measure only when requested. A save always remeasures in the tool before committing the limit. */
internal object OneiosStorageJob : BackgroundJob<OneiosStorageJob.State>(State(), "oneos-ios-storage") {
    data class State(
        val busy: Boolean = false,
        val saving: Boolean = false,
        val saved: Boolean = false,
        val report: OneiosStorage? = null,
        val problem: String? = null,
    )

    fun load(ctx: Context) = run(ctx, "show")

    fun save(ctx: Context, automatic: Boolean, input: String) {
        val change = state.report?.change(automatic, input) ?: return
        run(ctx, change)
    }

    private fun run(ctx: Context, operation: String) {
        if (state.busy) return
        val status = OneiosJob.state.status
        if (status?.engine != OneiosEngine.IKERNEL || status.sessionOpen || status.sessionReturning ||
            !OneiosJob.canStart() || OneiosConfJob.state.busy) {
            update(State(problem = ctx.getString(R.string.oneios_storage_busy)))
            return
        }
        val app = ctx.applicationContext
        val saving = operation != "show"
        update(State(busy = true, saving = saving))
        executor.execute {
            val result = try {
                val answer = OneiosRootRunner.runWithStageRefresh(
                    app, OneiosRoot.Verb.IKERNEL_STORAGE, listOf(operation), limitMs = 120_000L,
                )
                val report = answer?.takeIf { it.ok }?.let { OneiosStorage.parse(it.reply.results) }
                when {
                    answer != null && !answer.ok -> State(problem = answer.problem)
                    report == null -> State(problem = app.getString(R.string.oneios_storage_update))
                    report.live -> State(problem = app.getString(R.string.oneios_storage_stopped))
                    else -> State(report = report, saved = saving)
                }
            } catch (e: Exception) {
                State(problem = e.message ?: app.getString(R.string.oneios_storage_update))
            }
            update(result)
        }
    }
}
