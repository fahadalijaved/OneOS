package com.fahadali.oneos.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.root.OnemacosSteps
import com.fahadali.oneos.core.root.OneiosFlow
import com.fahadali.oneos.core.root.OneiosStatus
import com.fahadali.oneos.core.root.OneiosSteps
import com.fahadali.oneos.session.OneiosConfJob
import com.fahadali.oneos.session.OneiosGunyahPrefs
import com.fahadali.oneos.session.OneiosJob
import com.fahadali.oneos.session.OneiosToolJob
import dev.oneuiproject.oneui.layout.ToolbarLayout

/**
 * macOS 27's page, OneMacOS (docs/oneios.md, "OneMacOS"). It is the iOS 27 page's screen (activity_oneios_screen,
 * its cards, its checklist rows and its one primary button) with the macOS steps of [OnemacosSteps]: Get the runtime,
 * Use iKernel, Set up macOS on this phone (root's `prepare-macos`: the download from Apple and the macOS root are made
 * here, with no computer) and Use macOS for the next switch. Every action is a job the iOS 27 page already runs
 * ([OneiosJob], [OneiosConfJob]); the switch is the same confirm, with the way back to One UI.
 */
class OnemacosActivity : EdgeToEdgeActivity() {
    private lateinit var picker: OneiosPicker
    private lateinit var toolbar: ToolbarLayout
    private lateinit var primaryColors: ColorStateList
    private var unsubscribe: (() -> Unit)? = null
    private var started = false
    private var shape: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picker = OneiosPicker(this, savedInstanceState)
        setContentView(R.layout.activity_oneios_screen)
        toolbar = findViewById(R.id.oneios_toolbar)
        OneiosScreens.setUp(this, toolbar, getString(R.string.onemacos_short))
        applyEdgeToEdgeInsets(toolbar)
        primaryColors = findViewById<Button>(R.id.oneios_primary).textColors
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        picker.save(outState)
    }

    override fun onStart() {
        super.onStart()
        started = true
        shape = null
        val a = OneiosJob.observe { render() }
        val b = OneiosToolJob.observe { render() }
        val c = OneiosConfJob.observeBy({ listOf(it.busy, it.writing, it.lastOp, it.problem) }) { render() }
        unsubscribe = { a(); b(); c() }
    }

    override fun onResume() {
        super.onResume()
        if (!OneiosJob.state.busy) OneiosJob.refreshIfStale(this)
    }

    override fun onStop() {
        started = false
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    private fun input(): OnemacosSteps.Input {
        val s = OneiosJob.state
        val st = s.status
        return OnemacosSteps.Input(
            status = st,
            engine = st?.let { OneiosGunyahPrefs.engine(this, it) },
            running = s.job,
            last = s.last,
            failure = s.failure,
            message = s.message,
            done = s.done,
            total = s.total,
            amount = s.progressLine,
            runtimeLine = s.flow.runtimeLine,
            confWriting = OneiosConfJob.state.writing,
        )
    }

    private fun render() {
        if (isDestroyed) return
        val s = OneiosJob.state
        val t = OneiosToolJob.state
        val steps = OnemacosSteps.of(input())
        if (s.copying || s.job == OneiosFlow.Job.PREPARE_MACOS) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        toolbar.setTitle(getString(R.string.onemacos_short))
        toolbar.expandedSubtitle = subtitle(s, steps)
        // Rebuilt only when the page's shape changes, so a byte count never rebuilds a row under the finger.
        val newShape = listOf(
            steps.steps.map { listOf(it.state, it.line, it.reason, it.progress?.phase, it.progress?.percent) },
            s.status, s.job, s.busy, s.flow.next, s.flow.problem, t.busy,
            OneiosConfJob.state.busy, OneiosConfJob.state.lastOp, OneiosConfJob.state.problem,
        )
        if (newShape != shape) {
            shape = newShape
            build(s, steps)
            invalidateOptionsMenu()
        }
        bindPrimary(s, t, steps)
    }

    private fun subtitle(s: OneiosJob.State, steps: OnemacosSteps.View): String = steps.running?.let { r ->
        r.progress?.percent?.let { getString(R.string.oneios_page_sub_running, r.id.title, it) } ?: r.id.title
    } ?: when {
        s.status?.sessionReturning == true -> getString(R.string.oneios_page_sub_returning)
        s.status?.sessionOpen == true -> getString(R.string.oneios_page_sub_open)
        steps.done && s.flow.ready -> getString(R.string.oneios_page_sub_ready)
        steps.todo == 1 -> getString(R.string.oneios_page_sub_todo_one)
        steps.todo > 1 -> getString(R.string.oneios_page_sub_todo, steps.todo)
        else -> ""
    }

    private fun build(s: OneiosJob.State, steps: OnemacosSteps.View) {
        val column = findViewById<LinearLayout>(R.id.oneios_column)
        column.removeAllViews()
        val st = s.status
        val idle = !s.busy && !OneiosToolJob.state.busy

        // On this phone: what the phone holds for macOS, and what stops the switch.
        val state = PrebootCards.section(column, getString(R.string.oneios_page_state))
        if (!supported()) PrebootCards.row(state, getString(R.string.oneios_not_this_phone_title), getString(R.string.onemacos_not_this_phone))
        val job = s.job
        if (s.busy && job != null && job != OneiosFlow.Job.PREPARE_MACOS && steps.running == null) {
            PrebootCards.row(state, OneiosActions.runningTitle(this, job), s.message)
        }
        OneiosConfJob.state.takeIf { !it.busy && it.problem != null && it.lastOp in setOf("engine", "set", "unset") }?.problem?.let {
            PrebootCards.row(state, getString(R.string.onemacos_conf_failed), it)
        }
        if (idle && steps.done && st?.ready == false && st.notReady != null) {
            PrebootCards.row(state, getString(R.string.onemacos_not_ready), st.notReady)
        } else if (idle && steps.done && s.flow.ready) {
            PrebootCards.row(state, getString(R.string.oneios_ready), getString(R.string.onemacos_ready_line))
        }
        PrebootCards.row(state, getString(R.string.oneios_page_runtime), s.flow.runtimeLine ?: getString(R.string.oneios_page_none))
        PrebootCards.row(
            state, getString(R.string.onemacos_root_title),
            getString(if (st?.macosRootReady == true) R.string.onemacos_root_ready else R.string.onemacos_root_missing),
        )
        val macosNext = st?.guestOs == OneiosStatus.GUEST_OS_MACOS
        PrebootCards.row(
            state, getString(R.string.onemacos_next_switch),
            getString(if (macosNext) R.string.onemacos_next_switch_macos else R.string.onemacos_next_switch_ios),
        )
        if (st?.macosRootReady == true || macosNext) {
            PrebootCards.row(
                state, getString(R.string.oneios_hardware_options), getString(R.string.oneios_hardware_options_line), chevron = true,
            ) { startActivity(OneiosSwitchesActivity.intent(this)) }
        }
        if (st?.staged == true) {
            val stopped = !st.sessionOpen && !st.sessionReturning
            PrebootCards.row(
                state, getString(R.string.oneios_storage_title),
                getString(if (stopped) R.string.onemacos_storage_summary else R.string.oneios_storage_stopped),
                chevron = true, enabled = stopped && idle && !OneiosConfJob.state.busy,
            ) { OneiosUsageDialog().show(supportFragmentManager, "oneios-usage") }
        }
        PrebootCards.row(state, getString(R.string.oneios_logs), getString(R.string.onemacos_logs_line), chevron = true) {
            startActivity(OneiosLogsActivity.intent(this))
        }

        // Steps: the macOS checklist.
        val card = PrebootCards.section(column, getString(R.string.oneios_page_steps))
        for (step in steps.steps) {
            val tap = if (idle && step.state != OneiosSteps.State.WAITING && step.state != OneiosSteps.State.RUNNING && step.state != OneiosSteps.State.DONE) {
                action(step.id)
            } else {
                null
            }
            OneiosStepRow.addParts(card, step.state, step.id.title, step.line, step.progress, step.reason, onTap = tap)
        }
    }

    private fun supported(): Boolean = OnemacosSystem.supportedHere()

    /** What a step does when pressed; null when it cannot run now. */
    private fun action(id: OnemacosSteps.Id): (() -> Unit)? {
        val st = OneiosJob.state.status
        if (!supported() || st?.sessionOpen == true || st?.sessionReturning == true) return null
        return when (id) {
            OnemacosSteps.Id.RUNTIME -> { { OneiosActions.askRuntime(this, picker) } }
            OnemacosSteps.Id.IKERNEL -> when {
                st?.ikernelReady != true -> { { OneiosActions.download(this, null) } }
                !OneiosConfJob.canWrite() -> null
                else -> { {
                    OneiosGunyahPrefs.pickConfEngine(this)
                    OneiosConfJob.setEngine(this, OneiosEngine.IKERNEL)
                } }
            }
            OnemacosSteps.Id.MACOS -> if (OneiosJob.canStart()) { { OneiosActions.confirmPrepareMacos(this) } } else null
            OnemacosSteps.Id.SELECT -> if (OneiosConfJob.canWrite()) { { OneiosConfJob.setGuestOs(this, macos = true) } } else null
        }
    }

    /** The one primary button: the next step, the switch to macOS once every step is done, or the flow's fix. */
    private fun bindPrimary(s: OneiosJob.State, t: OneiosToolJob.State, steps: OnemacosSteps.View) {
        val b = findViewById<Button>(R.id.oneios_primary)
        val spinner = findViewById<View>(R.id.oneios_primary_spinner)
        val next = steps.next
        val flowNext = s.flow.next
        var spin = false
        when {
            !supported() -> set(b, getString(R.string.catalog_not_available), enabled = false)
            t.busy -> set(b, getString(R.string.oneios_page_show_details)) { startActivity(OneiosToolActivity.intent(this)) }
            s.busy || OneiosConfJob.state.writing -> {
                spin = true
                set(b, s.job?.let { OneiosActions.runningTitle(this, it) } ?: getString(R.string.oneios_page_working), enabled = false)
            }
            next != null -> {
                val act = action(next)
                set(b, next.title, enabled = act != null) { act?.invoke() }
            }
            steps.done && flowNext == OneiosFlow.Next.SWITCH -> set(b, getString(R.string.oneios_switch_macos)) { OneiosSwitchConfirm.show(this) }
            else -> {
                val go = if (OneiosActions.label(this, flowNext) == null) OneiosFlow.Next.CHECK_AGAIN else flowNext
                set(b, OneiosActions.label(this, go).orEmpty()) { OneiosActions.run(this, go, picker) }
            }
        }
        spinner.visibility = if (spin) View.VISIBLE else View.GONE
        b.setTextColor(if (spin) ColorStateList.valueOf(android.graphics.Color.TRANSPARENT) else primaryColors)
    }

    private fun set(b: Button, text: CharSequence, enabled: Boolean = true, onClick: (() -> Unit)? = null) {
        b.text = text
        b.contentDescription = text
        b.isEnabled = enabled && onClick != null
        b.setOnClickListener { onClick?.invoke() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val idle = !OneiosJob.state.busy && !OneiosToolJob.state.busy
        menu.add(Menu.NONE, M_CHECK, Menu.NONE, R.string.oneios_menu_check_again).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isEnabled = idle
        }
        menu.add(Menu.NONE, M_IOS, Menu.NONE, R.string.onemacos_menu_ios).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_CHECK -> OneiosJob.refresh(this)
            M_IOS -> startActivity(OneiosActivity.intent(this))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    companion object {
        private const val M_CHECK = 1
        private const val M_IOS = 2

        fun intent(ctx: android.content.Context): Intent = Intent(ctx, OnemacosActivity::class.java)
    }
}

/** Where OneMacOS is offered: the Galaxy S24 Ultra (SM-S928*), the phone OneiOS's macOS port targets. */
internal object OnemacosSystem {
    fun supported(model: String?): Boolean = model?.trim()?.uppercase(java.util.Locale.ROOT)?.startsWith("SM-S928") == true

    fun supportedHere(): Boolean = supported(Build.MODEL)
}
