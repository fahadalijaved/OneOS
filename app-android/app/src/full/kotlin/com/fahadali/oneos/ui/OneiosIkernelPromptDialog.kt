package com.fahadali.oneos.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosIkernelPrompt
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosIkernelPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob

/**
 * One-time friendly, non-blocking discovery prompt introducing `iKernel (Alpha — Recommended)` to both:
 * - new users during initial OneiOS setup (no runtime/image staged yet), and
 * - existing Hosted XNU users upgrading to this version.
 *
 * Uses the exact `OneiosConfJob.setEngine(ctx, OneiosEngine.IKERNEL)` path added in commit `d5e6c9c9` (automatic
 * takeover + full CPU, GPU, and RAM allocation with no reserved RAM limit). Never force-switches silently.
 */
internal object OneiosIkernelPromptDialog {
    /** Shows the discovery prompt if eligible, or returns null when skipped/deferred. */
    fun offerIfEligible(a: EdgeToEdgeActivity): AlertDialog? {
        if (a.isFinishing || a.isDestroyed || OneiosJob.automaticProfile) return null
        val job = OneiosJob.state
        val st = job.status
        if (OneiosGunyahPrefs.engine(a, st) == OneiosEngine.GUNYAH) return null
        val ikernelRecommended = OneiosSystem.ikernelRecommendedOn(
            OneiosJob.resolvedProfile(),
            st?.image?.build,
            android.os.Build.MODEL,
        )
        val audience = OneiosIkernelPrompt.audienceToOffer(
            OneiosIkernelPrompt.Input(
                offered = job.offered == true,
                currentEngine = st?.engine ?: OneiosEngine.XNU,
                hasStagedRuntime = st?.runtime != null,
                hasStagedImage = st?.image != null,
                ikernelAvailable = st?.ikernelReady == true,
                savedChoice = OneiosIkernelPrefs.savedChoice(a),
                sessionBusy = job.busy || OneiosToolJob.state.busy || OneiosConfJob.state.busy ||
                    st?.sessionOpen == true || st?.sessionReturning == true,
                statusLoaded = st != null,
                ikernelRecommended = ikernelRecommended,
            ),
        ) ?: return null

        val dp = a.resources.displayMetrics.density
        val pad = (22 * dp).toInt()
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * dp).toInt(), pad, (4 * dp).toInt())
        }

        val badge = TextView(a).apply {
            setText(R.string.oneios_ikernel_prompt_badge)
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(a.getColor(R.color.oneos_primary_text))
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(a.getColor(R.color.oneos_tile_bg))
            }
        }
        root.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val intro = TextView(a).apply {
            setText(R.string.oneios_ikernel_prompt_intro)
            textSize = 14.5f
            setLineSpacing(0f, 1.25f)
        }
        root.addView(intro, lp((12 * dp).toInt()))

        val points = TextView(a).apply {
            setText(R.string.oneios_ikernel_prompt_points)
            textSize = 13.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(a.getColor(R.color.oneos_text_secondary))
        }
        root.addView(points, lp((10 * dp).toInt()))

        val ikernelReady = st?.runtime != null && st.ikernelReady
        if (!ikernelReady) {
            val note = TextView(a).apply {
                setText(
                    if (audience == OneiosIkernelPrompt.Audience.NEW_USER) R.string.oneios_ikernel_prompt_new_note
                    else R.string.oneios_ikernel_prompt_update_note,
                )
                textSize = 12.5f
                setTextColor(a.getColor(R.color.oneos_primary_text))
            }
            root.addView(note, lp((10 * dp).toInt()))
        }

        val negativeLabel = if (audience == OneiosIkernelPrompt.Audience.NEW_USER) {
            R.string.oneios_ikernel_prompt_use_xnu
        } else {
            R.string.oneios_ikernel_prompt_keep_xnu
        }

        return AlertDialog.Builder(a)
            .setTitle(R.string.oneios_ikernel_prompt_title)
            .setView(ScrollView(a).apply { addView(root) })
            .setPositiveButton(R.string.oneios_ikernel_prompt_try) { _, _ ->
                OneiosGunyahPrefs.pickConfEngine(a)
                if (ikernelReady && OneiosConfJob.canWrite()) {
                    OneiosIkernelPrefs.recordTryIkernel(a, appliedImmediately = true)
                    OneiosConfJob.setEngine(a, OneiosEngine.IKERNEL)
                } else {
                    OneiosIkernelPrefs.recordTryIkernel(a, appliedImmediately = false)
                    Toast.makeText(a, R.string.oneios_ikernel_prompt_queued_toast, Toast.LENGTH_LONG).show()
                    OneiosJob.nudge()
                }
            }
            .setNegativeButton(negativeLabel) { _, _ ->
                OneiosGunyahPrefs.pickConfEngine(a)
                OneiosIkernelPrefs.recordKeepXnu(a)
            }
            .setOnCancelListener {
                OneiosIkernelPrefs.recordKeepXnu(a)
            }
            .show()
    }

    /**
     * Automatically activates iKernel on iOS 27 phones when either:
     * - the user has not explicitly picked Hosted XNU or Gunyah (iKernel is the recommended default on most phones), or
     * - the user previously queued "Try iKernel" before a compatible runtime was staged.
     */
    fun applyPendingIfReady(a: EdgeToEdgeActivity) {
        val st = OneiosJob.state.status ?: return
        val gunyahSelected = OneiosGunyahPrefs.choice(a) == true
        if (gunyahSelected) return
        val ikernelRecommended = OneiosSystem.ikernelRecommendedOn(
            OneiosJob.resolvedProfile(),
            st.image?.build,
            android.os.Build.MODEL,
        )
        val shouldApplyPending = OneiosIkernelPrompt.shouldApplyPendingIkernel(
            pendingIkernel = OneiosIkernelPrefs.pendingIkernel(a),
            currentEngine = st.engine,
            hasStagedRuntime = st.runtime != null,
            ikernelAvailable = st.ikernelReady,
            canWrite = OneiosConfJob.canWrite(),
            sessionOpen = st.sessionOpen || st.sessionReturning,
        )
        val shouldAutoDefault = OneiosIkernelPrompt.shouldAutoSelectDefaultIkernel(
            ikernelRecommended = ikernelRecommended,
            savedChoice = OneiosIkernelPrefs.savedChoice(a),
            gunyahSelected = gunyahSelected,
            currentEngine = st.engine,
            hasStagedRuntime = st.runtime != null,
            ikernelAvailable = st.ikernelReady,
            canWrite = OneiosConfJob.canWrite(),
            sessionOpen = st.sessionOpen || st.sessionReturning,
        )
        if (!shouldApplyPending && !shouldAutoDefault) return
        OneiosIkernelPrefs.recordTryIkernel(a, appliedImmediately = true)
        OneiosGunyahPrefs.pickConfEngine(a)
        OneiosConfJob.setEngine(a, OneiosEngine.IKERNEL)
    }

    private fun lp(top: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
        }
}
