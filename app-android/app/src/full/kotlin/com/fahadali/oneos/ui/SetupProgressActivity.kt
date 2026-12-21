package com.fahadali.oneos.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.SetupPreviewTimeline
import com.fahadali.oneos.core.model.FixAction
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.OverallProgress
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.session.OldStagesJob
import com.fahadali.oneos.session.LaunchJob
import com.fahadali.oneos.session.PrepareJob
import com.fahadali.oneos.session.SessionPrefs
import com.fahadali.oneos.session.StageCheck

/** The Figma setup screen, driven by the original PrepareJob or an isolated debug timeline. */

/** Steps that report their own bytes (PrepareJob.State.stepFraction): the hash, the downloads, the image, the files. */
private val MEASURED_STEPS = setOf(PrepareJob.Step.FETCH, PrepareJob.Step.HASH, PrepareJob.Step.DOWNLOAD, PrepareJob.Step.IMAGE, PrepareJob.Step.FILES)

class SetupProgressActivity : EdgeToEdgeActivity() {
    var previewImage: ImageRef? = null
        private set
    companion object {
        const val EXTRA_PREVIEW_IMAGE = "oneos.debug.preview_image"
        const val EXTRA_UPDATE = "oneos.setup.update"
        const val EXTRA_REUSE_IMAGE = "oneos.setup.reuse_image"
        const val EXTRA_IMAGE = "oneos.setup.image"
        const val EXTRA_RETURN_TO_CHECKS = "oneos.setup.return_to_checks"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        previewImage = if (DebugPreview.enabled(this)) intent.getStringExtra(EXTRA_PREVIEW_IMAGE)?.let(Images::byId) else null
        super.onCreate(savedInstanceState)
        ArtworkTransitions.prepare(this)
        setContentView(R.layout.activity_setup_progress)
        // The setup notification (PrepareService, 0.4.41) needs this on Android 13+; asked once
        // here, where setup starts. Setup runs either way, without the notification if refused.
        if (savedInstanceState == null && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
        }
        findViewById<View>(R.id.setup_window).setOnApplyWindowInsetsListener { root, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<androidx.appcompat.widget.Toolbar>(R.id.setup_toolbar).apply {
            setNavigationIcon(dev.oneuiproject.oneui.R.drawable.ic_oui_back)
            setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
            setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        if (savedInstanceState == null) supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, SetupProgressFragment()).commit()
    }

    private var unsubscribe: (() -> Unit)? = null

    fun setBarTitle(text: CharSequence) {
        findViewById<androidx.appcompat.widget.Toolbar>(R.id.setup_toolbar).title = text
    }

    fun setExpandedSubtitle(text: CharSequence) {
        findViewById<androidx.appcompat.widget.Toolbar>(R.id.setup_toolbar).subtitle = text
    }

    override fun onStart() {
        super.onStart()
        if (previewImage != null) return
        unsubscribe = PrepareJob.observe { s ->
            if (s.busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onStop() {
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }
}

class SetupProgressFragment : Fragment() {
    private val previewImage: ImageRef? get() = (activity as? SetupProgressActivity)?.previewImage
    private val previewTimeline = SetupPreviewTimeline(PrepareJob.Step.entries.size, stepDurationMs = 3000)
    private val previewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var previewElapsedMs = 0L
    private var previewResumedAt = 0L
    private var previewCancelledAt: Long? = null
    private fun elapsedPreview(): Long = previewElapsedMs + if (previewResumedAt == 0L) 0 else android.os.SystemClock.uptimeMillis() - previewResumedAt
    private fun displayedState(): PrepareJob.State {
        val image = previewImage ?: return PrepareJob.state
        val snap = previewTimeline.at(elapsedPreview(), previewCancelledAt)
        return PrepareJob.State(
            phase = when (snap.phase) {
                SetupPreviewTimeline.Phase.RUNNING -> PrepareJob.Phase.RUNNING
                SetupPreviewTimeline.Phase.DONE -> PrepareJob.Phase.DONE
                SetupPreviewTimeline.Phase.CANCELLED -> PrepareJob.Phase.STOPPED
            },
            step = snap.currentStep?.let { PrepareJob.Step.entries[it] },
            done = PrepareJob.Step.entries.take(snap.completedSteps).toSet(),
            image = image, bytesDone = snap.percent.toLong(), bytesTotal = 100,
            detail = getString(R.string.setup_preview_simulated),
            etaSeconds = ((previewTimeline.durationMs - elapsedPreview()).coerceAtLeast(0) / 1000).toInt(),
        )
    }
    private val previewTick = object : Runnable {
        override fun run() {
            if (!isAdded || view == null || previewImage == null) return
            val state = displayedState()
            bind(state)
            if (state.busy) previewHandler.postDelayed(this, 160)
        }
    }


    private var unsubscribe: (() -> Unit)? = null
    private var stopping = false
    private var routed = false
    private var lastChecklistState: Any? = null
    private var stepRows: List<dev.oneuiproject.oneui.widget.CardItemView> = emptyList()
    /** Interface style New look (wr3cckl3ss): read once when the screen opens. */
    private var newLook = false
    /** New look: the steps as a timeline (finished ones fold into a deck, the running one is a card). */
    private var timeline: SetupTimeline? = null
    /** The set-aside copy the old copies were listed for (once per screen). */
    private var listedFor: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        newLook = SessionPrefs.newLook(inflater.context)
        return inflater.inflate(if (newLook) R.layout.setup_progress_screen_new else R.layout.setup_progress_screen, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        previewElapsedMs = savedInstanceState?.getLong("preview_elapsed") ?: 0L
        previewCancelledAt = savedInstanceState?.getLong("preview_cancelled", -1)?.takeIf { it >= 0 }
        view.findViewById<androidx.core.widget.NestedScrollView>(R.id.setup_scroll).apply {
            isNestedScrollingEnabled = false
            clipToPadding = false
            seslSetFadingEdgeEnabled(true)
            seslSetFadingEdgeColor(requireContext().getColor(R.color.oneos_page_background))
            seslSetFadingEdgeWindowBottomAlignment(false)
            seslSetAllowTopFadingEdgeWithoutEdgeToEdge(true)
        }
        ArtworkTransitions.bindTarget(requireActivity(), view.findViewById(R.id.setup_artwork))
        lastChecklistState = null
        val steps = view.findViewById<LinearLayout>(R.id.setup_steps)
        Cards.round(steps)
        if (newLook) {
            shownStats = null; shownPercent = -1; shownStep = null
            timeline = SetupTimeline(steps)
            // New look: the steps fill the rest of the screen (rows grow) instead of leaving it empty.
            val scroll = view.findViewById<androidx.core.widget.NestedScrollView>(R.id.setup_scroll)
            val column = view.findViewById<LinearLayout>(R.id.setup_column)
            scroll.viewTreeObserver.addOnGlobalLayoutListener {
                if (!isAdded || timeline == null || scroll.height == 0) return@addOnGlobalLayoutListener
                val lp = steps.layoutParams as ViewGroup.MarginLayoutParams
                timeline?.fitTo(scroll.height - steps.top - column.paddingBottom - lp.bottomMargin)
            }
        } else stepRows = checklist.map { (title, _) ->
            (Cards.row(steps, R.drawable.ic_oneos_step_pending, title) as dev.oneuiproject.oneui.widget.CardItemView).apply {
                isClickable = false
                isFocusable = false
            }
        }
        if (previewImage != null) (activity as? SetupProgressActivity)?.setExpandedSubtitle(getString(R.string.setup_preview_badge))
    }

    override fun onStart() {
        super.onStart()
        if (previewImage != null) {
            previewResumedAt = android.os.SystemClock.uptimeMillis()
            previewHandler.post(previewTick)
            return
        }
        val prepare = PrepareJob.observe { bind(it); tickHandler.removeCallbacks(ticker); tickHandler.postDelayed(ticker, 1000) }
        // Delete the old copy (0.4.11) runs in OldStagesJob.
        val old = OldStagesJob.observe { bind(displayedState()) }
        unsubscribe = { prepare(); old() }
    }

    override fun onStop() {
        if (previewImage != null) {
            previewElapsedMs = elapsedPreview(); previewResumedAt = 0L
            previewHandler.removeCallbacks(previewTick)
        }
        tickHandler.removeCallbacks(ticker)
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    override fun onDestroyView() {
        percentAnimator?.cancel(); percentAnimator = null
        barAnimator?.cancel(); barAnimator = null
        timeline = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (previewImage != null) {
            outState.putLong("preview_elapsed", elapsedPreview())
            outState.putLong("preview_cancelled", previewCancelledAt ?: -1)
        }
    }

    private fun bind(s: PrepareJob.State) {
        val root = view ?: return
        val ctx = root.context
        val phase = s.phase
        // A start's fix step (12-20, PrepareJob.runForStart) is the start's: its own screen shows it, with Cancel before
        // `begin` only. This screen's Stop (at any step) and its end (the system's page over the start) are not for it.
        if (previewImage == null && s.forStart) {
            if (!routed) {
                routed = true
                val a = activity ?: return
                (LaunchJob.state.image ?: s.image)?.let { startActivity(BootProgressActivity.intent(a, it)) }
                a.finish()
            }
            return
        }
        if (phase == PrepareJob.Phase.DONE && !routed && s.image != null) {
            routed = true
            val a = activity ?: return
            val simulated = previewImage != null
            EnvironmentNavigation.remember(a, s.image, simulated)
            if (!simulated && a.intent.getBooleanExtra(SetupProgressActivity.EXTRA_RETURN_TO_CHECKS, false)) {
                // Return through the same shared element to the checks page underneath.
                // Its normal observers refresh the gates; no duplicate checks page is pushed.
                a.finishAfterTransition()
                return
            }
            ArtworkTransitions.start(a, EnvironmentNavigation.intent(a, s.image, simulated),
                root.findViewById(R.id.setup_artwork), finishSource = true)
            return
        }
        if (phase != PrepareJob.Phase.RUNNING) stopping = false

        // The system: the job's, else (its first seconds) the picked download's.
        val profile = StageCheck.state.result?.facts?.let { Profiles.resolve(it).profile }
        val image = s.image ?: activity?.intent?.getStringExtra(SetupProgressActivity.EXTRA_IMAGE)?.let(Images::byId)
            ?: FixActions.pickedImage(ctx, profile)
        val updating = activity?.intent?.getBooleanExtra(SetupProgressActivity.EXTRA_UPDATE, false) == true ||
            s.plan?.kind in setOf(com.fahadali.oneos.core.root.SetupPlan.Kind.UPDATE, com.fahadali.oneos.core.root.SetupPlan.Kind.REPAIR)
        val reuseImage = if (s.source != null) s.source == SessionPrefs.Source.ON_PHONE else
            activity?.intent?.getBooleanExtra(SetupProgressActivity.EXTRA_REUSE_IMAGE, false) == true
        val system = image?.let { Images.systemName(it, profile) }

        renderCurrent(s, image, system, updating, reuseImage)
        // The title and its line (the result's plain message once it stops).
        val title: String
        val subtitle: String
        when (phase) {
            PrepareJob.Phase.IDLE -> {
                title = getString(R.string.setup_idle_title)
                subtitle = getString(R.string.setup_idle_subtitle)
            }
            PrepareJob.Phase.RUNNING -> {
                title = system?.let { getString(if (updating) R.string.setup_update_title else R.string.setup_mock_title, it) } ?: getString(R.string.setup_label)
                subtitle = ""
            }
            PrepareJob.Phase.DONE -> {
                title = system?.let { getString(R.string.setup_done_title, it) } ?: getString(R.string.setup_ring_done)
                subtitle = getString(R.string.setup_done_subtitle)
            }
            PrepareJob.Phase.STOPPED, PrepareJob.Phase.FAILED -> {
                title = s.plain?.title ?: getString(R.string.setup_failed_title)
                subtitle = s.plain?.line.orEmpty()
            }
        }
        val titleView = root.findViewById<TextView>(R.id.setup_title)
        // Set only on a change: it is a polite live region.
        if (titleView.text.toString() != title) titleView.text = title
        (activity as? SetupProgressActivity)?.setBarTitle(title)
        val subtitleView = root.findViewById<TextView>(R.id.setup_subtitle)
        subtitleView.text = subtitle
        subtitleView.visibility = if (subtitle.isEmpty()) View.GONE else View.VISIBLE

        val measured = s.step in MEASURED_STEPS
        val checklistState = listOf(s.fetching, updating, reuseImage, s.phase, s.step, s.done, if (measured) s.detail else null,
            if (measured) s.stepFraction?.let { (it * 100).toInt() } else null, s.plain?.line, s.message,
            if (newLook) rowTookMs.toMap() else null)
        if (checklistState != lastChecklistState && newLook) {
            lastChecklistState = checklistState
            renderTimeline(s, updating, reuseImage, measured)
        } else if (checklistState != lastChecklistState) {
            lastChecklistState = checklistState
            stepRows.zip(checklist).forEach { (row, item) ->
                val (defaultLabel, stages) = item
                val label = when {
                    reuseImage && PrepareJob.Step.IMAGE in stages -> getString(R.string.setup_verify_existing_image)
                    updating && PrepareJob.Step.CHECK in stages -> getString(R.string.setup_check_update)
                    else -> defaultLabel
                }
                // No downloaded-file hash is performed when reusing the installed image.
                // BEGIN completes the grouped local-files row when HASH was already cached.
                val completed = rowCompleted(s, stages, reuseImage)
                val current = s.step in stages
                val failed = current && phase in setOf(PrepareJob.Phase.FAILED, PrepareJob.Phase.STOPPED)
                row.title = label
                // The running step's numbers are in the card above; the list shows state only (0.5.57).
                row.alpha = if (!completed && !(current && s.busy) && !failed) 0.55f else 1f
                // "Download the system" shows only when this run downloads the image in the app (0.5.57).
                row.visibility = if (PrepareJob.Step.FETCH in stages && !s.fetching) View.GONE else View.VISIBLE
                row.summary = when {
                    // 0.5.56: the reason itself under the plain line (it was only in a card below the steps).
                    failed -> listOfNotNull(s.plain?.line, s.message?.takeIf { it.isNotBlank() }).distinct().joinToString("\n")
                    else -> null
                }
                val drawable = when {
                    completed -> R.drawable.ic_setup_complete
                    failed -> R.drawable.oneos_badge_warn
                    current && s.busy -> R.drawable.ic_oneos_step_current
                    else -> R.drawable.ic_oneos_step_pending
                }
                row.icon = if (current && s.busy && !completed && !failed) StepRingDrawable(ctx, if (measured) s.stepFraction else null)
                    else androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, drawable)
                row.contentDescription = "$label, " + getString(when {
                    completed -> R.string.setup_state_done
                    failed -> R.string.setup_state_failed
                    current && s.busy -> R.string.setup_state_current
                    else -> R.string.setup_state_pending
                }) + row.summary?.let { ", $it" }.orEmpty()
            }
        }
        // Failure diagnostics stay available without duplicating every step in a second card.
        val slot = root.findViewById<LinearLayout>(R.id.setup_details_slot)
        slot.removeAllViews()
        slot.visibility = if (phase == PrepareJob.Phase.FAILED) View.VISIBLE else View.GONE
        if (phase == PrepareJob.Phase.FAILED) {
            // The slot is emptied above, so the card's own gap rule saw no card before it (glued to the steps, 11-14).
            val card = Cards.section(slot, null, rows = true, gapAbove = true)
            s.finding?.let { CardRows.finding(card, it) }
            s.message?.let { Cards.row(card, 0, getString(R.string.setup_details_result), it) }
        }
        bindFooter(s)
        if (previewImage != null) {
            subtitleView.visibility = View.GONE
            (activity as? SetupProgressActivity)?.setExpandedSubtitle(getString(when (phase) {
                PrepareJob.Phase.RUNNING -> R.string.setup_preview_badge
                PrepareJob.Phase.STOPPED -> R.string.setup_preview_cancelled
                else -> R.string.setup_preview_finished
            }))
            if (phase == PrepareJob.Phase.STOPPED) {
                titleView.setText(R.string.setup_preview_cancelled_title)
                if (newLook) (activity as? SetupProgressActivity)?.setBarTitle(titleView.text)
            }
        }
    }

    /** Whether a checklist row is done: its steps are, or they were skipped and a later step runs. */
    private fun rowCompleted(s: PrepareJob.State, stages: Set<PrepareJob.Step>, reuseImage: Boolean): Boolean {
        if (s.phase == PrepareJob.Phase.DONE) return true
        val now = s.step?.ordinal ?: -1
        return stages.all {
            it in s.done || when (it) {
                // No hash when the image on the phone is reused; skipped, done once a later step runs.
                PrepareJob.Step.FETCH -> now > PrepareJob.Step.FETCH.ordinal
                PrepareJob.Step.HASH -> reuseImage || now > PrepareJob.Step.HASH.ordinal
                PrepareJob.Step.DOWNLOAD -> now > PrepareJob.Step.DOWNLOAD.ordinal
                else -> false
            }
        }
    }

    private fun reuseImageFor(s: PrepareJob.State): Boolean =
        if (s.source != null) s.source == SessionPrefs.Source.ON_PHONE
        else activity?.intent?.getBooleanExtra(SetupProgressActivity.EXTRA_REUSE_IMAGE, false) == true

    /** How much of the whole setup each row is (the download most of the time; the small steps still move the bar). */
    private fun weight(stages: Set<PrepareJob.Step>): Double = when {
        PrepareJob.Step.FETCH in stages -> 50.0
        PrepareJob.Step.IMAGE in stages -> 25.0
        PrepareJob.Step.DOWNLOAD in stages -> 6.0
        PrepareJob.Step.FILES in stages -> 8.0
        PrepareJob.Step.HASH in stages -> 4.0
        PrepareJob.Step.FINISH in stages || PrepareJob.Step.VERIFY in stages -> 2.0
        else -> 1.0
    }

    private fun visibleRows(s: PrepareJob.State) = checklist.filter { (_, stages) -> s.fetching || PrepareJob.Step.FETCH !in stages }

    /** The whole setup's percent: weighted by row, never going back within a run. */
    private fun overallPercent(s: PrepareJob.State, reuseImage: Boolean): Int {
        if (s.phase == PrepareJob.Phase.DONE) return floor.hold(100)
        if (s.step == PrepareJob.Step.CHECK && s.done.isEmpty()) floor.reset()
        val parts = visibleRows(s).map { (_, stages) ->
            weight(stages) to when {
                rowCompleted(s, stages, reuseImage) -> 1.0
                s.step in stages && s.step in MEASURED_STEPS -> (s.stepFraction ?: 0f).toDouble()
                else -> 0.0
            }
        }
        return floor.hold(Math.round(OverallProgress.fraction(parts) * 100).toInt())
    }

    private val floor = OverallProgress.Floor()
    private var shownStep: PrepareJob.Step? = null
    private var stepStartedMs = 0L

    private fun rowLabel(default: String, stages: Set<PrepareJob.Step>, updating: Boolean, reuseImage: Boolean): String = when {
        reuseImage && PrepareJob.Step.IMAGE in stages -> getString(R.string.setup_verify_existing_image)
        updating && PrepareJob.Step.CHECK in stages -> getString(R.string.setup_check_update)
        else -> default
    }

    /** New look: the checklist rows as a timeline (finished steps in a deck, the running one, the steps to come). */
    private fun renderTimeline(s: PrepareJob.State, updating: Boolean, reuseImage: Boolean, measured: Boolean) {
        val phase = s.phase
        val items = checklist.mapIndexed { index, item ->
            val (defaultLabel, stages) = item
            val label = when {
                reuseImage && PrepareJob.Step.IMAGE in stages -> getString(R.string.setup_verify_existing_image)
                updating && PrepareJob.Step.CHECK in stages -> getString(R.string.setup_check_update)
                else -> defaultLabel
            }
            // No downloaded-file hash is performed when reusing the installed image.
            // BEGIN completes the grouped local-files row when HASH was already cached.
            val completed = rowCompleted(s, stages, reuseImage)
            val current = s.step in stages
            val failed = current && phase in setOf(PrepareJob.Phase.FAILED, PrepareJob.Phase.STOPPED)
            val state = when {
                completed -> SetupTimeline.State.DONE
                failed -> SetupTimeline.State.FAILED
                current && s.busy -> SetupTimeline.State.CURRENT
                else -> SetupTimeline.State.PENDING
            }
            val fraction = if (state == SetupTimeline.State.CURRENT && measured) s.stepFraction else null
            val took = rowTookMs[index]
            val detail = when (state) {
                // 0.5.56: the reason itself under the plain line (it was only in a card below the steps).
                SetupTimeline.State.FAILED -> listOfNotNull(s.plain?.line, s.message?.takeIf { it.isNotBlank() }).distinct().joinToString("\n")
                SetupTimeline.State.CURRENT -> listOfNotNull(getString(R.string.setup_row_running),
                    fraction?.let { getString(R.string.setup_percent, (it * 100).toInt()) }).joinToString(" · ")
                else -> null
            }
            val tookText = took?.let { OverallProgress.elapsedText(it / 1000) }
            SetupTimeline.Item(
                title = label,
                state = state,
                // "Download the system" shows only when this run downloads the image in the app (0.5.57).
                visible = !(PrepareJob.Step.FETCH in stages && !s.fetching),
                detail = detail,
                fraction = fraction,
                took = tookText,
                tookMs = took,
                description = "$label, " + getString(when (state) {
                    SetupTimeline.State.DONE -> R.string.setup_state_done
                    SetupTimeline.State.FAILED -> R.string.setup_state_failed
                    SetupTimeline.State.CURRENT -> R.string.setup_state_current
                    SetupTimeline.State.PENDING -> R.string.setup_state_pending
                }) + listOfNotNull(detail?.takeIf { state != SetupTimeline.State.CURRENT },
                    tookText?.let { getString(R.string.setup_row_took, it) }).joinToString("") { ", $it" },
            )
        }
        timeline?.update(items)
    }

    /** When this run started (for the time so far under the ring), and the percent the ring shows. */
    private var runStartedMs = 0L
    private var shownPercent = -1
    private var percentAnimator: android.animation.ValueAnimator? = null
    /** Per checklist row: when it started and how long it took (0.5.58: "Took 12 s" under finished rows). */
    private val rowStartedMs = mutableMapOf<Int, Long>()
    private val rowTookMs = mutableMapOf<Int, Long>()
    private var timedRow = -1
    private var shownStats: List<String>? = null
    private var barAnimator: android.animation.ObjectAnimator? = null

    /**
     * 0.5.78 (owner: "it should show the actual file name being downloaded"): " · OneOS_OneUI9.5b3_S26Ultra.img.gz"
     * after the system's name, so two builds of one system (a new beta, a ColorOS update) differ on screen without a
     * hand-kept label: the name comes from the image entry the download really uses.
     */
    private fun buildTag(image: com.fahadali.oneos.core.model.ImageRef?): String =
        image?.let { " · " + it.gzName } ?: ""

    /**
     * New look (wr3cckl3ss): the card of the step running now (0.5.57, refreshed 0.5.58): spinner, its name and a "Step 3 of 9" label,
     * the system being set up, a rounded bar with this step's percent, its live numbers as small labels (with the
     * step's elapsed time), and the space the setup takes out of what is free. Above it, the whole setup's percent
     * in a ring that glides to each new value, and the time the run has taken so far.
     */
    private fun renderCurrentNew(s: PrepareJob.State, image: com.fahadali.oneos.core.model.ImageRef?, system: String?, updating: Boolean, reuseImage: Boolean) {
        val root = view ?: return
        val ctx = root.context
        val now = android.os.SystemClock.elapsedRealtime()
        val running = s.phase == PrepareJob.Phase.RUNNING
        if (running && (runStartedMs == 0L || (s.step == PrepareJob.Step.CHECK && s.done.isEmpty() && shownStep != s.step))) {
            runStartedMs = now
            rowStartedMs.clear(); rowTookMs.clear(); timedRow = -1
        }
        val stepChanged = s.step != shownStep
        if (stepChanged) {
            shownStep = s.step
            stepStartedMs = now
            keepRunningRowInView(s)
        }
        // Time each checklist row (a row can hold more than one step).
        val row = checklist.indexOfFirst { s.step in it.second }
        if (row != timedRow) {
            if (timedRow >= 0) rowStartedMs[timedRow]?.let { rowTookMs[timedRow] = now - it }
            if (row >= 0 && running) rowStartedMs[row] = now
            timedRow = row
        }
        if (s.phase == PrepareJob.Phase.DONE && timedRow >= 0) {
            rowStartedMs[timedRow]?.let { rowTookMs.getOrPut(timedRow) { now - it } }
        }

        val rows = visibleRows(s)
        val idx = rows.indexOfFirst { s.step in it.second }.takeIf { it >= 0 }
            ?: if (s.phase == PrepareJob.Phase.DONE) rows.lastIndex else 0
        val label = rows.getOrNull(idx)?.let { (d, st) -> rowLabel(d, st, updating, reuseImage) }.orEmpty()

        // The ring and its percent, counting up rather than jumping.
        val percent = overallPercent(s, reuseImage)
        val percentView = root.findViewById<TextView>(R.id.setup_percent)
        val ring = root.findViewById<OverallRingView>(R.id.setup_ring)
        if (percent != shownPercent) {
            val from = shownPercent.coerceAtLeast(0)
            val first = shownPercent < 0
            shownPercent = percent
            ring.setFraction(percent / 100f, animate = !first)
            percentAnimator?.cancel()
            if (first) percentView.text = getString(R.string.setup_percent, percent)
            else percentAnimator = android.animation.ValueAnimator.ofInt(from, percent).apply {
                duration = 650L
                interpolator = android.view.animation.DecelerateInterpolator(1.5f)
                addUpdateListener { if (isAdded) percentView.text = getString(R.string.setup_percent, it.animatedValue as Int) }
                start()
            }
        }
        root.findViewById<TextView>(R.id.setup_elapsed).apply {
            val total = if (runStartedMs > 0L) OverallProgress.elapsedText((now - runStartedMs) / 1000) else null
            // Inside the ring (0.5.58): just the time, short enough to fit under the percent.
            text = if (total != null && (running || s.phase == PrepareJob.Phase.DONE)) total else ""
            contentDescription = when {
                total == null -> null
                running -> getString(R.string.setup_elapsed_total, total)
                s.phase == PrepareJob.Phase.DONE -> getString(R.string.setup_finished_in, total)
                else -> null
            }
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        root.findViewById<View>(R.id.setup_ring_box).contentDescription =
            listOfNotNull(getString(R.string.setup_percent, percent), root.findViewById<TextView>(R.id.setup_elapsed).contentDescription).joinToString(", ")
        val titleView = root.findViewById<TextView>(R.id.setup_now_title)
        val title = if (s.phase == PrepareJob.Phase.DONE) getString(R.string.setup_ring_done) else label
        if (titleView.text.toString() != title) {
            titleView.text = title
            // A new step slides in.
            if (stepChanged && titleView.isLaidOut) {
                titleView.alpha = 0f
                titleView.translationY = 8f * resources.displayMetrics.density
                titleView.animate().alpha(1f).translationY(0f).setDuration(260L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
        }
        root.findViewById<TextView>(R.id.setup_now_step).apply {
            text = getString(R.string.setup_step_of, idx + 1, rows.size)
            visibility = if (s.phase == PrepareJob.Phase.DONE || s.phase == PrepareJob.Phase.IDLE) View.GONE else View.VISIBLE
        }
        root.findViewById<TextView>(R.id.setup_now_sub).text = getString(
            if (updating) R.string.setup_now_system_update else R.string.setup_now_system, system ?: getString(R.string.setup_label),
        ) + buildTag(image)

        val bar = root.findViewById<androidx.appcompat.widget.SeslProgressBar>(R.id.setup_now_bar)
        val fraction = if (s.phase == PrepareJob.Phase.DONE) 1f else s.stepFraction.takeIf { s.step in MEASURED_STEPS }
        bar.isIndeterminate = running && fraction == null
        val target = fraction?.let { (it * 1000).toInt().coerceIn(0, 1000) }
        barAnimator?.cancel()
        when {
            target == null -> if (stepChanged) bar.progress = 0
            // The bar glides to each new value (a new step starts from empty).
            stepChanged || target < bar.progress -> bar.progress = target
            else -> barAnimator = android.animation.ObjectAnimator.ofInt(bar, "progress", bar.progress, target).apply {
                duration = 600L
                interpolator = android.view.animation.DecelerateInterpolator()
                start()
            }
        }
        root.findViewById<TextView>(R.id.setup_now_step_percent).apply {
            text = fraction?.let { getString(R.string.setup_percent, (it * 100).toInt()) }.orEmpty()
            visibility = if (fraction == null) View.GONE else View.VISIBLE
        }

        // The live numbers ("0 of 44 files · 0 B of 762 MB · …") as small labels, with the step's time last.
        val elapsed = if (running) OverallProgress.elapsedText((now - stepStartedMs) / 1000) else null
        val stats = when {
            running -> s.detail?.split(" · ")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty() +
                listOfNotNull(elapsed?.let { getString(R.string.setup_stat_elapsed, it) })
            s.phase == PrepareJob.Phase.DONE -> listOf(getString(R.string.setup_done_subtitle))
            else -> listOfNotNull(s.plain?.line?.takeIf { it.isNotBlank() })
        }
        renderStats(root.findViewById(R.id.setup_now_stats), stats, plain = !running)

        val space = root.findViewById<View>(R.id.setup_space_block)
        if (image != null && !reuseImage) {
            val set = StageCheck.state.result?.facts?.let { Profiles.resolve(it).profile }?.choice(image.id)?.packageSetId?.let { com.fahadali.oneos.core.model.PackageSets.byId(it) }
            val need = com.fahadali.oneos.core.model.SpaceRule.toStage(image, set, s.plan?.keepsData == true) + if (s.fetching) image.gzBytes else 0L
            val free = ctx.filesDir.usableSpace
            root.findViewById<TextView>(R.id.setup_space_value).text = getString(R.string.setup_space_value, Units.bytes(need), Units.bytes(free))
            root.findViewById<android.widget.ProgressBar>(R.id.setup_space_bar).apply {
                progress = if (free <= 0L) 1000 else ((need.toDouble() / free) * 1000).toInt().coerceIn(0, 1000)
                progressTintList = if (need > free) android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.oneos_warn)) else null
                contentDescription = if (need > free) getString(R.string.setup_space_short) else null
            }
            space.visibility = View.VISIBLE
        } else space.visibility = View.GONE
    }

    /** The live numbers as rounded labels; rebuilt only when their text changes. [plain]: one line of text, no labels. */
    private fun renderStats(flow: ChipFlowLayout, stats: List<String>, plain: Boolean) {
        val key = stats + if (plain) "plain" else "chips"
        if (key == shownStats) return
        val ctx = flow.context
        val density = resources.displayMetrics.density
        flow.contentDescription = stats.joinToString(", ")
        if (shownStats?.size == stats.size && !plain && flow.childCount == stats.size) {
            // Same labels, new numbers: change the text in place so nothing jumps.
            stats.forEachIndexed { i, t -> (flow.getChildAt(i) as TextView).text = t }
            shownStats = key
            return
        }
        shownStats = key
        flow.removeAllViews()
        flow.gap = (8 * density).toInt()
        stats.forEach { t ->
            flow.addView(androidx.appcompat.widget.AppCompatTextView(ctx).apply {
                text = t
                textSize = 13f
                fontFeatureSettings = "tnum"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (plain) {
                    setTextColor(ctx.getColor(R.color.oneos_text_secondary))
                } else {
                    val a = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
                    a.getColorStateList(0)?.let { setTextColor(it) }
                    a.recycle()
                    setBackgroundResource(R.drawable.setup_pill)
                    setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                }
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * The card of the step running now (0.5.57, like the Make iOS screen): spinner, its name, "Setting up X · Step 3
     * of 9 · name", a thin bar, the live numbers with this step's elapsed time, and the space the setup needs.
     */
    private fun renderCurrent(s: PrepareJob.State, image: com.fahadali.oneos.core.model.ImageRef?, system: String?, updating: Boolean, reuseImage: Boolean) {
        if (newLook) { renderCurrentNew(s, image, system, updating, reuseImage); return }
        val root = view ?: return
        val ctx = root.context
        val now = android.os.SystemClock.elapsedRealtime()
        if (s.step != shownStep) {
            shownStep = s.step
            stepStartedMs = now
            keepRunningRowInView(s)
        }
        val rows = visibleRows(s)
        val idx = rows.indexOfFirst { s.step in it.second }.takeIf { it >= 0 }
            ?: if (s.phase == PrepareJob.Phase.DONE) rows.lastIndex else 0
        val label = rows.getOrNull(idx)?.let { (d, st) -> rowLabel(d, st, updating, reuseImage) }.orEmpty()
        root.findViewById<TextView>(R.id.setup_percent).text = getString(R.string.setup_percent, overallPercent(s, reuseImage))

        val spinner = root.findViewById<View>(R.id.setup_now_spinner)
        val icon = root.findViewById<android.widget.ImageView>(R.id.setup_now_icon)
        val running = s.phase == PrepareJob.Phase.RUNNING
        spinner.visibility = if (running) View.VISIBLE else View.GONE
        icon.visibility = if (running) View.GONE else View.VISIBLE
        icon.setImageResource(when (s.phase) {
            PrepareJob.Phase.DONE -> R.drawable.ic_setup_complete
            PrepareJob.Phase.IDLE -> R.drawable.ic_oneos_step_pending
            else -> R.drawable.oneos_badge_warn
        })
        root.findViewById<TextView>(R.id.setup_now_title).text = if (s.phase == PrepareJob.Phase.DONE) getString(R.string.setup_ring_done) else label
        root.findViewById<TextView>(R.id.setup_now_sub).text = getString(
            if (updating) R.string.setup_now_sub_update else R.string.setup_now_sub, system ?: getString(R.string.setup_label), idx + 1, rows.size, label,
        ) + buildTag(image)
        val bar = root.findViewById<androidx.appcompat.widget.SeslProgressBar>(R.id.setup_now_bar)
        val fraction = if (s.phase == PrepareJob.Phase.DONE) 1f else s.stepFraction.takeIf { s.step in MEASURED_STEPS }
        bar.isIndeterminate = running && fraction == null
        if (fraction != null) bar.progress = (fraction * 1000).toInt().coerceIn(0, 1000)
        val elapsed = if (running) OverallProgress.elapsedText((now - stepStartedMs) / 1000) else null
        root.findViewById<TextView>(R.id.setup_now_numbers).text = when {
            running -> listOfNotNull(s.detail?.takeIf { it.isNotBlank() }, elapsed).joinToString(" · ")
            s.phase == PrepareJob.Phase.DONE -> getString(R.string.setup_done_subtitle)
            else -> s.plain?.line.orEmpty()
        }
        val space = root.findViewById<View>(R.id.setup_space_block)
        if (image != null && !reuseImage) {
            val set = StageCheck.state.result?.facts?.let { Profiles.resolve(it).profile }?.choice(image.id)?.packageSetId?.let { com.fahadali.oneos.core.model.PackageSets.byId(it) }
            val need = com.fahadali.oneos.core.model.SpaceRule.toStage(image, set, s.plan?.keepsData == true) + if (s.fetching) image.gzBytes else 0L
            root.findViewById<TextView>(R.id.setup_space_value).text = getString(R.string.setup_space_value, Units.bytes(need), Units.bytes(ctx.filesDir.usableSpace))
            space.visibility = View.VISIBLE
        } else space.visibility = View.GONE
    }

    /** The running row stays visible in the page as the steps go by. */
    private fun keepRunningRowInView(s: PrepareJob.State) {
        val root = view ?: return
        val scroll = root.findViewById<androidx.core.widget.NestedScrollView>(R.id.setup_scroll)
        val steps = root.findViewById<LinearLayout>(R.id.setup_steps)
        val list = checklist
        val i = list.indexOfFirst { s.step in it.second }.takeIf { it >= 0 } ?: return
        if (newLook) {
            scroll.post {
                val row = timeline?.rowView(i) ?: return@post
                val content = scroll.getChildAt(0) as? ViewGroup ?: return@post
                if (!row.isLaidOut || row.visibility != View.VISIBLE) return@post
                val rect = android.graphics.Rect()
                row.getDrawingRect(rect)
                content.offsetDescendantRectToMyCoords(row, rect)
                val top = rect.top
                val bottom = rect.bottom
                if (bottom > scroll.scrollY + scroll.height || top < scroll.scrollY) scroll.smoothScrollTo(0, (bottom - scroll.height + 48 * resources.displayMetrics.density).toInt().coerceAtLeast(0))
            }
            return
        }
        val row = stepRows.getOrNull(i) ?: return
        scroll.post {
            val top = steps.top + row.top
            val bottom = steps.top + row.bottom
            if (bottom > scroll.scrollY + scroll.height || top < scroll.scrollY) scroll.smoothScrollTo(0, (bottom - scroll.height + 48 * resources.displayMetrics.density).toInt().coerceAtLeast(0))
        }
    }

    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** The elapsed time of the step keeps counting between the job's updates. */
    private val ticker = object : Runnable {
        override fun run() {
            if (!isAdded || view == null) return
            if (PrepareJob.state.busy) { bind(PrepareJob.state); tickHandler.postDelayed(this, 1000) }
        }
    }

    /** Group backend stages into the rows shown in the design (0.4.41: nine, with the download); no job semantics change. */
    private val checklist: List<Pair<String, Set<PrepareJob.Step>>> get() = listOf(
        getString(R.string.setup_check_phone) to setOf(PrepareJob.Step.CHECK),
        getString(R.string.setup_download_system) to setOf(PrepareJob.Step.FETCH),
        getString(R.string.setup_check_files) to setOf(PrepareJob.Step.HASH),
        getString(R.string.setup_download_files) to setOf(PrepareJob.Step.DOWNLOAD),
        // The stage folder (BEGIN) comes after the downloads (0.4.41): with the image, not the local files.
        getString(R.string.setup_image) to setOf(PrepareJob.Step.BEGIN, PrepareJob.Step.IMAGE),
        getString(R.string.setup_files_patches) to setOf(PrepareJob.Step.FILES),
        getString(R.string.setup_table) to setOf(PrepareJob.Step.TABLE),
        getString(R.string.setup_session) to setOf(PrepareJob.Step.ENV),
        getString(R.string.setup_cleanup) to setOf(PrepareJob.Step.FINISH),
        getString(R.string.setup_step_finish) to setOf(PrepareJob.Step.VERIFY),
    )

    /** Stop while it runs; then Done, or the plain message's fix and Close. */
    private fun bindFooter(s: PrepareJob.State) {
        if (previewImage != null) { bindPreviewFooter(s); return }

        val a = activity as? SetupProgressActivity ?: return
        val primary = a.findViewById<Button>(R.id.setup_primary) ?: return
        val secondary = a.findViewById<Button>(R.id.setup_secondary) ?: return

        fun show(b: Button, text: CharSequence?, enabled: Boolean = true, onClick: () -> Unit = {}) {
            if (text == null) {
                b.visibility = View.GONE
                b.setOnClickListener(null)
                return
            }
            b.visibility = View.VISIBLE
            b.text = text
            b.isEnabled = enabled
            b.setOnClickListener { onClick() }
        }

        when (s.phase) {
            PrepareJob.Phase.RUNNING -> {
                show(primary, null)
                show(secondary, getString(if (stopping) R.string.setup_stopping else R.string.setup_stop_setup), enabled = !stopping) {
                    // Asked first (0.4.43, UX audit): one tap ended a 15-minute setup. Nothing is lost either way.
                    val name = s.image?.name ?: getString(R.string.setup_label)
                    androidx.appcompat.app.AlertDialog.Builder(a)
                        .setTitle(getString(R.string.setup_stop_title, name))
                        .setMessage(R.string.prepare_stop_summary)
                        .setPositiveButton(R.string.setup_stop) { _, _ ->
                            stopping = true
                            // A start's fix step stops only through the start (before `begin`).
                            if (PrepareJob.state.forStart) LaunchJob.cancel() else PrepareJob.cancel()
                            bind(displayedState())
                        }
                        .setNegativeButton(R.string.setup_keep_going, null)
                        .show()
                }
            }
            PrepareJob.Phase.DONE -> {
                show(primary, getString(R.string.setup_done_button)) { SystemsNav.home(a) }
                // 0.4.11: a fresh setup kept the system before as an old copy; delete it from here.
                val aside = asideCopy(s)
                val old = OldStagesJob.state
                // Its size for the question: list the old copies once (read only).
                if (aside != null && listedFor != aside && !old.busy && old.stages?.none { it.name == aside } != false) {
                    listedFor = aside
                    OldStagesJob.refresh(a)
                }
                when {
                    aside == null -> show(secondary, null)
                    old.deletedNames?.contains(aside) == true ->
                        show(secondary, getString(R.string.setup_old_deleted, Units.bytes((old.freedKib ?: 0) * 1024)), enabled = false)
                    old.phase == OldStagesJob.Phase.DELETING -> show(secondary, getString(R.string.setup_old_deleting), enabled = false)
                    old.deletedNames != null && old.deleteFailed -> show(secondary, getString(R.string.setup_old_not_deleted), enabled = false)
                    else -> show(secondary, getString(R.string.setup_delete_old), enabled = !old.busy) { confirmDeleteOld(aside) }
                }
            }
            PrepareJob.Phase.STOPPED, PrepareJob.Phase.FAILED -> {
                val fix = s.plain?.takeIf { it.action != FixAction.NONE && it.action != FixAction.ACKNOWLEDGE && it.actionLabel != null }
                // A session that ended with a force restart blocks every update until One UI's
                // settings are restored: "Restore now", never "Retry update", which only met
                // the same block again (owner's F8U and user reports, 11-08).
                // 0.5.45: nor for a damaged download: Retry update read the same broken file again and failed the
                // same way; Download again (then the new file) keeps the data too (SetupPlan.decide reads the stage).
                if (s.plan?.keepsData == true && fix?.action != FixAction.RESTORE &&
                    fix?.action != FixAction.DOWNLOAD_AGAIN && fix?.action != FixAction.CHOOSE_FILE
                ) {
                    show(primary, getString(R.string.retry_update)) { FixActions.run(a, FixAction.UPDATE, s.image) }
                } else if (fix?.action == FixAction.RESTORE) {
                    // 0.5.59: put One UI's settings back, then the same update again, in one tap.
                    show(primary, fix.actionLabel) {
                        primary.isEnabled = false
                        Toast.makeText(a, R.string.restore_running, Toast.LENGTH_SHORT).show()
                        com.fahadali.oneos.session.LogJob.recover(a) { ok ->
                            primary.isEnabled = true
                            if (ok) FixActions.run(a, FixAction.UPDATE, s.image)
                            else Toast.makeText(a, com.fahadali.oneos.session.LogJob.state.message ?: getString(R.string.restore_failed), Toast.LENGTH_LONG).show()
                        }
                    }
                } else show(primary, fix?.actionLabel) { if (fix != null) FixActions.run(a, fix.action, s.image) }
                show(secondary, getString(R.string.setup_close)) { SystemsNav.home(a) }
            }
            PrepareJob.Phase.IDLE -> {
                show(primary, null)
                show(secondary, getString(R.string.setup_close)) { SystemsNav.home(a) }
            }
        }
        val lp = secondary.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val top = if (primary.visibility == View.VISIBLE) (8 * resources.displayMetrics.density).toInt() else 0
        if (lp.topMargin != top) {
            lp.topMargin = top
            secondary.layoutParams = lp
        }
    }

    /** Deliberately independent of PrepareJob.cancel/start, LaunchJob and old-stage operations. */
    private fun bindPreviewFooter(state: PrepareJob.State) {
        val a = activity as? SetupProgressActivity ?: return
        val primary = a.findViewById<Button>(R.id.setup_primary)
        val secondary = a.findViewById<Button>(R.id.setup_secondary)
        primary.visibility = if (state.phase == PrepareJob.Phase.DONE) View.VISIBLE else View.GONE
        primary.setText(R.string.setup_preview_boot)
        primary.setOnClickListener {
            AlertDialog.Builder(a).setTitle(getString(R.string.setup_preview_boot_title, state.image?.name.orEmpty()))
                .setMessage(R.string.setup_preview_boot_message)
                .setPositiveButton(R.string.setup_preview_finish) { _, _ ->
                    startActivity(android.content.Intent(a, GapSplashActivity::class.java)
                        .putExtra(SetupProgressActivity.EXTRA_PREVIEW_IMAGE, state.image?.id))
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        secondary.visibility = View.VISIBLE
        secondary.isEnabled = true
        secondary.setText(if (state.busy) android.R.string.cancel else R.string.setup_close)
        secondary.setOnClickListener {
            if (state.busy) {
                previewCancelledAt = elapsedPreview()
                previewHandler.removeCallbacks(previewTick)
                bind(displayedState())
            } else a.finish()
        }
    }

    /** The copy this setup set aside (root's "aside <path>" result), as Free up space names it. */
    private fun asideCopy(s: PrepareJob.State): String? =
        s.infos.lastOrNull { it.startsWith("aside ") }?.substringAfter("aside ")?.trim()?.substringAfterLast('/')
            ?.takeIf { it.startsWith("oneos.old-") }

    private fun confirmDeleteOld(name: String) {
        val ctx = requireContext()
        // The size, when Free up space has listed it.
        val size = OldStagesJob.state.stages?.firstOrNull { it.name == name }?.let { Units.bytes(it.kib * 1024) }
            ?: getString(R.string.setup_old_size_unknown)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.setup_delete_old_title)
            .setMessage(getString(R.string.setup_delete_old_message, size))
            .setPositiveButton(R.string.space_delete_run) { _, _ -> OldStagesJob.deleteAll(ctx, setOf(name)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

}
