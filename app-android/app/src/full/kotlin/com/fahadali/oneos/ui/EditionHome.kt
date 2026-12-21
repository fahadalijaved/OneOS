package com.fahadali.oneos.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SeslProgressBar
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceFragmentCompat
import android.os.Build
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.report.UsageCheckIn
import com.fahadali.oneos.R
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.AndroidRelease
import com.fahadali.oneos.core.model.DeviceFacts
import com.fahadali.oneos.core.model.Finding
import com.fahadali.oneos.core.model.FixAction
import com.fahadali.oneos.core.model.GatePhase
import com.fahadali.oneos.core.model.GateReport
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.PackageSets
import com.fahadali.oneos.core.model.Plain
import com.fahadali.oneos.core.model.PlainMessage
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.RootKind
import com.fahadali.oneos.core.model.ScreenLockRule
import com.fahadali.oneos.core.model.Sentence
import com.fahadali.oneos.core.model.SpaceRule
import com.fahadali.oneos.core.model.SwitchGates
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.HomeCheck
import com.fahadali.oneos.core.root.HomeInput
import com.fahadali.oneos.core.root.HomeJob
import com.fahadali.oneos.core.root.HomeState
import com.fahadali.oneos.core.root.LastSession
import com.fahadali.oneos.core.root.OldStage
import com.fahadali.oneos.core.root.OutcomeKind
import com.fahadali.oneos.session.AppUpdater
import com.fahadali.oneos.session.HotfixNotice
import com.fahadali.oneos.session.LaunchJob
import com.fahadali.oneos.session.LogJob
import com.fahadali.oneos.session.OldStagesJob
import com.fahadali.oneos.session.PrepareJob
import com.fahadali.oneos.session.QuickSwitch
import com.fahadali.oneos.session.Readiness
import com.fahadali.oneos.session.SessionPrefs
import com.fahadali.oneos.session.StageCheck
import dev.oneuiproject.oneui.layout.ToolbarLayout
import java.util.Date
import dev.oneuiproject.oneui.R as OuiIcons

/**
 * The full edition's Home (the redesign, docs/app/redesign-2.md; the spec is
 * Main.dc.html and HomeInner.dc.html): where you are and the one thing to do
 * next, as One UI cards. The state is decided by [HomeState] from the
 * automatic check ([Readiness]), the running job and the last session; the
 * one button runs [FixActions]. About and How OneOS works are in the menu.
 * The probe edition has its own object with the old rows.
 */
internal object EditionHome {
    fun onboarding(a: MainActivity) = android.content.Intent(a, OnboardingActivity::class.java)

    fun redirect(a: MainActivity): android.content.Intent? {
        if (a.intent.getBooleanExtra("system_detail", false)) return null
        // The app opens on the system carousel (pull request #3's redesign). Only One UI's settings to
        // restore open the status Home, whose hero has the Restore button. 0.4.43 also opened it after a
        // session until Welcome back was seen, but Welcome back is marked seen only when it is the hero:
        // with root off or an update on offer above it, every launch stayed on the status Home and the
        // carousel looked gone (owner, 0.4.45). Welcome back stays on the status Home (Last session).
        if (SessionPrefs.homeSnapshot(a)?.kind == HomeState.Kind.RESTORE) return null
        return Intent(a, LauncherActivity::class.java)
    }

    val layoutRes: Int get() = R.layout.activity_home

    fun createFragment(): Fragment = StatusHomeFragment()

    /**
     * Every start of the launch activity (also when it redirects on): the anonymous daily usage count.
     * The profile and the systems come from what the app already keeps (no root): the matched profile,
     * the system on Home's last check and the last launch's.
     */
    fun started(a: MainActivity) {
        UsageCheckIn.maybeSend(
            a,
            profile = { Profiles.resolve(Build.MODEL, Build.DEVICE, Build.SOC_MODEL).profile?.id },
            systems = { listOf(SessionPrefs.homeSnapshot(a)?.imageId, SessionPrefs.lastLaunch(a)?.imageId?.takeIf { it.isNotEmpty() }) },
        )
    }

    /** On the cover the hero under the bar says "OneOS", so the bar has no title; the inner screen's bar has it. */
    fun created(a: MainActivity) {
        a.findViewById<ToolbarLayout>(R.id.toolbar_layout)?.setTitle(a.intent.getStringExtra("system_name") ?: a.getString(R.string.app_name))
    }

    fun createMenu(a: MainActivity, menu: Menu): Boolean {
        a.menuInflater.inflate(R.menu.home, menu)
        return true
    }

    fun menuItem(a: MainActivity, item: MenuItem): Boolean = when (item.itemId) {
        R.id.menu_how -> {
            a.startActivity(Intent(a, BeforeYouStartActivity::class.java))
            true
        }
        R.id.menu_about -> {
            a.startActivity(Intent(a, AboutActivity::class.java))
            true
        }
        else -> false
    }

    /** The shared HomeFragment is OneOS Probe's only. */
    fun bind(f: PreferenceFragmentCompat) = Unit

    fun resume(f: PreferenceFragmentCompat) = Unit
}

/**
 * Home's screen: the hero (the picture, the system or the state, one line),
 * the cards (the check tiles, the setup progress or Welcome back's session,
 * and the rows) and the one main button with the line under it. On the
 * cover it is one scrolling column with the button pinned in the footer
 * (activity_home); on the inner screen two panes, the button in the hero
 * card (layout-w600dp-h480dp). Every [HomeState.Kind] maps to the same
 * pieces, each text said once: the problem's title is the hero's line (or
 * its headline when no system is set up), its line is under the button, and
 * the technical finding is behind Details.
 */
class StatusHomeFragment : Fragment(R.layout.home_content) {
    private val subs = mutableListOf<() -> Unit>()

    /** The launch refusal last shown as a dialog (shown once). */
    private var shownRefusal: LaunchJob.State? = null

    /** A good "Welcome back" shown now: once Home is left it becomes the "Last time" row (a bad one stays until Done). */
    private var welcomeShownFor: String? = null

    // The cards, made once (onViewCreated), shown and filled by redraw.
    private var checksCard: LinearLayout? = null
    private var checksGrid: LinearLayout? = null
    private var checksLoader: View? = null
    private var progressCard: LinearLayout? = null
    private var welcomeCard: LinearLayout? = null
    private var timeTile: View? = null
    private var howTile: View? = null
    private var rowsCard: LinearLayout? = null

    private val twoPane: Boolean get() = resources.getBoolean(R.bool.home_two_pane)

    /** Interface style New look (wr3cckl3ss), read when the cards are made; a change recreates Home on its return. */
    private var newLook = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val cards = view.findViewById<LinearLayout>(R.id.home_cards)
        val inflater = LayoutInflater.from(view.context)

        newLook = SessionPrefs.newLook(view.context)
        // "Your phone is ready … 4 of 4 checks": root, space, battery, screen lock.
        val checks = Cards.section(cards, null, gapAbove = true)
        if (newLook) {
            // New look (wr3cckl3ss): in the look of a system's page, a summary (with its status node) above the
            // four checks in a row; the main button full width on the cover.
            checks.findViewById<View>(R.id.oneos_section_header)?.visibility = View.GONE
            checksGrid = LinearLayout(checks.context).apply { orientation = LinearLayout.VERTICAL }
                .also { checks.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            if (!twoPane) find<View>(R.id.home_primary)?.let { b -> b.layoutParams = b.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT } }
        } else {
            checksGrid = Cards.tileGrid(checks, emptyList())
            val header = checks.findViewById<LinearLayout>(R.id.oneos_section_header)
            checksLoader = inflater.inflate(R.layout.home_header_loader, header, false).also { header.addView(it, 1) }
        }
        checksCard = checks

        // Setting up: the bar, the time left.
        val progress = Cards.section(cards, null, gapAbove = true)
        progress.addView(inflater.inflate(R.layout.home_progress, progress, false))
        progressCard = progress

        // Welcome back: "Your time in …", two tiles, the logs line.
        val welcome = Cards.section(cards, null, gapAbove = true)
        val stats = LinearLayout(welcome.context).apply { orientation = LinearLayout.HORIZONTAL }
        welcome.addView(stats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        timeTile = inflater.inflate(R.layout.home_stat_tile, stats, false).also {
            stats.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        howTile = inflater.inflate(R.layout.home_stat_tile, stats, false).also {
            stats.addView(
                it,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = resources.getDimension(R.dimen.oneos_tile_gap).toInt()
                },
            )
        }
        welcome.addView(inflater.inflate(R.layout.home_welcome_logs, welcome, false))
        welcomeCard = welcome

        // Last time, Systems, Advanced (or Welcome back's Session details).
        rowsCard = Cards.section(cards, null, rows = true, gapAbove = true)
    }

    override fun onDestroyView() {
        checksCard = null
        checksGrid = null
        checksLoader = null
        progressCard = null
        welcomeCard = null
        timeTile = null
        howTile = null
        rowsCard = null
        super.onDestroyView()
    }

    /** One redraw for a burst of job updates (0.4.41): setup's byte counts arrive several times a second. */
    private var redrawPending = false
    private val coalescedRedraw = Runnable {
        redrawPending = false
        if (isAdded) {
            redraw()
            Readiness.tick(requireContext())
        }
    }

    override fun onStart() {
        super.onStart()
        val onChange: (Any) -> Unit = {
            val v = view
            if (isAdded && v != null) {
                // While a job runs, at most every 500 ms (the 0.4.41 download froze Home and its
                // buttons redrawing for every chunk); a job's start and end redraw at once.
                if (PrepareJob.state.busy) {
                    // A throttle, not a debounce: updates every 250 ms must not keep pushing it back.
                    if (!redrawPending) { redrawPending = true; v.postDelayed(coalescedRedraw, 500) }
                } else {
                    v.removeCallbacks(coalescedRedraw)
                    coalescedRedraw.run()
                }
            }
        }
        subs += StageCheck.observe(onChange)
        subs += PrepareJob.observe(onChange)
        subs += LaunchJob.observe(onChange)
        // The log save reports each of its 135 steps; Home shows only that it runs (0.4.76: a row
        // rebuilt under the finger lost its tap, and "Skip saving logs" showed nothing for half a second).
        subs += LogJob.observeBy({ Triple(it.phase, it.recovering, it.stopping) }, onChange)
        subs += OldStagesJob.observe(onChange)
        subs += AppUpdater.observe(onChange)
        // Plugging in lifts the low-battery block at once, without leaving Home.
        val power = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, i: android.content.Intent?) { if (isAdded) redraw() }
        }
        val ctx = requireContext()
        androidx.core.content.ContextCompat.registerReceiver(ctx, power, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_POWER_CONNECTED)
            addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        subs += { runCatching { ctx.unregisterReceiver(power) } }
    }

    override fun onResume() {
        super.onResume()
        // Interface style changed in Settings: Home is made again in the chosen style.
        if (view != null && SessionPrefs.newLook(requireContext()) != newLook) { requireActivity().recreate(); return }
        // Back from Settings (screen lock removed?), from the root app, or a new open: read again.
        Readiness.onResume(requireContext())
        AppUpdater.check(requireContext())
        // OneOS fixes (12-20): checked again when the last check is older than 30 min; a new fix redraws Home, and
        // a redraw evaluates the gates again (decide: StageCheck.gates with the fix now cached), so "A OneOS fix is
        // ready" shows without leaving it. The stage itself did not change, so no root check is needed.
        com.fahadali.oneos.session.HotfixStore.refreshIfStale(requireContext()) { view?.post { if (isAdded) redraw() } }
        redraw()
    }

    override fun onStop() {
        view?.removeCallbacks(coalescedRedraw)
        redrawPending = false
        subs.forEach { it() }
        subs.clear()
        welcomeShownFor?.let { SessionPrefs.setWelcomeSeen(requireContext(), it) }
        welcomeShownFor = null
        super.onStop()
    }

    private fun lastSession(ctx: Context): LastSession? {
        val l = SessionPrefs.lastLaunch(ctx) ?: return null
        return LastSession(
            sessionId = l.sessionId,
            imageId = l.imageId,
            dryRun = l.dryRun,
            wallMs = l.wallMs,
            over = l.endedSince(),
            outcome = l.outcome?.let { o -> OutcomeKind.entries.firstOrNull { it.name == o } },
            afterSeconds = l.afterSeconds,
            seen = SessionPrefs.welcomeSeenFor(ctx, l.sessionId),
        )
    }

    /** What Home shows now, and the check it was decided from (null: none yet, or the kept Home). */
    private class Now(val state: HomeState, val report: GateReport?, val facts: DeviceFacts?)

    /** What Home shows now, from the jobs' states (no root call here). */
    private fun decide(ctx: Context): Now {
        val check = StageCheck.state
        val r = check.result?.takeIf { it.installd != null }
        val facts = r?.let { FactProbe(ctx).refresh(it.facts) }
        val report = if (r != null && facts != null) StageCheck.gates(ctx, r, GatePhase.SWITCH, screenLock = facts.screenLockSet, facts = facts) else null
        val prep = PrepareJob.state
        val launch = LaunchJob.state
        val logs = LogJob.state
        // The start first (12-20): it may add a OneOS fix through the setup's own steps, and Home then says Switching.
        val job = when {
            launch.busy || launch.phase == LaunchJob.Phase.LAUNCHED -> HomeJob(HomeJob.Kind.SWITCH, launch.image ?: report?.image)
            prep.busy -> HomeJob(HomeJob.Kind.SETUP, prep.image, prep.percent)
            logs.busy && logs.recovering -> HomeJob(HomeJob.Kind.RESTORE)
            else -> null
        }
        val state = HomeState.decide(
            HomeInput(
                report = report,
                status = check.result?.status,
                checking = check.busy || (logs.busy && !logs.recovering) || OldStagesJob.state.busy,
                checkFailure = if (r == null && !check.busy) check.failure else null,
                job = job,
                last = lastSession(ctx),
                facts = facts,
                appVersionCode = BuildConfig.VERSION_CODE,
                picked = FixActions.pickedImage(ctx, report?.profile),
                // A cold start: the last known Home, read-only, until this start's first check ends.
                cached = Readiness.coldStartHome(ctx),
                appUpdate = appUpdateOffer(report?.image ?: check.result?.status?.marker?.imageId?.let(Images::byId), report?.profile),
                appUpdateBusy = AppUpdater.state.phase == AppUpdater.Phase.DOWNLOADING || AppUpdater.state.phase == AppUpdater.Phase.INSTALLING,
            ),
        )
        return Now(state, report, facts)
    }

    private fun redraw() {
        val root = view ?: return
        if (!isAdded) return
        val ctx = requireContext()
        val activity = activity as? MainActivity ?: return
        val now = decide(ctx)
        val s = now.state
        welcomeShownFor = s.last?.takeIf { s.kind == HomeState.Kind.WELCOME_BACK && it.outcome?.good == true }?.sessionId

        val tiles = tiles(ctx, now)
        // A Home decided from a finished check is kept for the next cold start (HomeState says which).
        if (tiles != null) s.snapshot(tiles.map { it.check }, System.currentTimeMillis())?.let { Readiness.keepHome(ctx, it) }
        val showChecks = tiles != null && s.kind in SHOWS_CHECKS

        hero(root, s, showChecks)
        checks(activity, s, tiles?.takeIf { showChecks })
        progress(s)
        welcome(s)
        rows(activity, s)
        footer(activity, s)
        spaceCards(root)
        refusalDialog(activity)
        // 12-20: a OneOS fix turned off after a failed start, said once (the log save after the return decides it).
        HotfixNotice.show(activity)
        quickSwitch(activity, s)
    }

    // Hero ===================================================================

    private fun hero(root: View, s: HomeState, showChecks: Boolean) {
        val outcome = s.last?.outcome?.takeIf { s.kind == HomeState.Kind.WELCOME_BACK }
        // No system in play (checking, nothing set up, no root, an unsupported phone): the OneOS mark, not
        // another system's artwork (the fallback was ColorOS's, with its name painted on; 0.4.43, UX audit).
        val noSystem = s.image == null && outcome == null
        root.findViewById<OsArtworkView>(R.id.home_hero_art).apply {
            if (!noSystem) bind(s.image)
            visibility = if (outcome == null && !noSystem) View.VISIBLE else View.GONE
        }
        root.findViewById<ImageView>(R.id.home_hero_badge).apply {
            visibility = if (outcome != null || noSystem) View.VISIBLE else View.GONE
            when {
                outcome != null -> setImageResource(if (outcome.good) R.drawable.home_welcome_ok else R.drawable.home_welcome_warn)
                noSystem -> setImageResource(R.drawable.ic_oneos_mark)
            }
        }
        val (title, line) = heroText(s)
        root.findViewById<TextView>(R.id.home_hero_title).text = title
        root.findViewById<TextView>(R.id.home_hero_line).apply {
            text = line
            visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        // Working, or checking with no tiles to show it on.
        val checking = s.checking || s.cached != null
        val busy = s.kind in WORKING || (checking && !showChecks && s.kind != HomeState.Kind.WELCOME_BACK)
        root.findViewById<View>(R.id.home_hero_loader).visibility = if (busy && !line.isNullOrEmpty()) View.VISIBLE else View.GONE
        root.findViewById<TextView>(R.id.home_hero_extra).apply {
            val extra = if (twoPane && s.kind == HomeState.Kind.READY) getString(R.string.home_line_kept) else null
            text = extra
            visibility = if (extra != null) View.VISIBLE else View.GONE
        }
    }

    /** The headline and the line under it: the system and its state, or the problem when no system is in play. */
    private fun heroText(s: HomeState): Pair<String, String?> {
        val system = Sentence.start(Images.systemName(s.image))
        val p = s.problem
        return when (s.kind) {
            HomeState.Kind.CHECKING -> (if (s.image != null) system else getString(R.string.home_subtitle)) to getString(R.string.home_checking)
            HomeState.Kind.RESTORING -> getString(R.string.home_restoring) to getString(R.string.home_line_moment)
            HomeState.Kind.SETTING_UP ->
                system to (s.percent?.let { getString(R.string.home_line_setting_up, it) } ?: getString(R.string.home_line_setting_up_start))
            HomeState.Kind.SWITCHING ->
                system to getString(if (LaunchJob.state.phase == LaunchJob.Phase.LAUNCHED) R.string.home_closing else R.string.home_line_switching)
            HomeState.Kind.NOTHING_SET_UP ->
                if (s.primary == FixAction.SET_UP && s.image != null) {
                    system to getString(R.string.home_line_picked)
                } else {
                    getString(R.string.home_subtitle) to getString(R.string.home_line_setup_time)
                }
            HomeState.Kind.FIX -> system to p?.title
            HomeState.Kind.WELCOME_BACK -> getString(R.string.home_welcome) to welcomeLine(s.last)
            HomeState.Kind.READY -> system to s.image?.let { getString(R.string.home_line_ready, AndroidRelease.name(it.sdk)) }
            // Restore, root, a check that failed, an unsupported phone, the old switcher, a restart, an update.
            else -> (p?.title ?: system) to p?.line
        }
    }

    private fun welcomeLine(last: LastSession?): String? {
        if (last == null) return null
        val outcome = last.outcome ?: return null
        return if (outcome.good && outcome != OutcomeKind.DRY_RUN && !last.dryRun) {
            getString(R.string.home_welcome_good)
        } else {
            sentence(outcome.title(Images.systemName(last.image)))
        }
    }

    // Check tiles ============================================================

    /** One check tile: what Home keeps ([HomeCheck]) and, from a fresh check, what a tap opens. */
    private class Tile(val check: HomeCheck, val finding: Finding?, val plain: PlainMessage?)

    /** The four tiles from the check, or as kept; null when there is neither. */
    private fun tiles(ctx: Context, now: Now): List<Tile>? {
        val s = now.state
        s.cached?.let { c -> return c.checks.filter { it.id in TILE_GATES }.takeIf { it.isNotEmpty() }?.map { Tile(it, null, null) } }
        val r = now.report ?: return null
        // Before a setup, the space the chosen system needs (a hint only: Prepare's own check decides).
        val setupNeed = s.image?.takeIf { s.kind == HomeState.Kind.NOTHING_SET_UP && s.primary == FixAction.SET_UP }?.let { image ->
            SpaceRule.toStage(image, r.profile?.choice(image.id)?.packageSetId?.let { PackageSets.byId(it) })
        }
        return TILE_GATES.map { id -> tile(ctx, id, r, now.facts, setupNeed) }
    }

    private fun tile(ctx: Context, id: String, r: GateReport, facts: DeviceFacts?, setupNeed: Long?): Tile {
        val f = r.find(id)?.finding
        var level = f?.level ?: Level.INFO
        val unknown = ctx.getString(R.string.home_value_unknown)
        val value = when (id) {
            SwitchGates.ID_ROOT -> when {
                f == null -> unknown
                f.level == Level.OK ->
                    facts?.rootKind?.takeIf { it != RootKind.NONE && it != RootKind.OTHER }?.let { ctx.getString(R.string.home_value_root_app, it.label) }
                        ?: ctx.getString(R.string.home_value_root_ok)
                f.reason == SwitchGates.R_ROOT_NO_SU && (facts == null || facts.rootKind == RootKind.NONE) -> ctx.getString(R.string.home_value_root_missing)
                else -> ctx.getString(R.string.home_value_root_denied)
            }
            SwitchGates.ID_SPACE -> {
                val free = facts?.storage?.freeBytes
                when {
                    f == null || free == null || f.reason == SwitchGates.R_SPACE_UNKNOWN -> unknown
                    f.level == Level.BLOCK -> ctx.getString(R.string.home_value_space_short, Units.bytes((r.launchBytes - free).coerceAtLeast(0)))
                    setupNeed != null && free < setupNeed -> {
                        if (level == Level.OK) level = Level.WARN
                        ctx.getString(R.string.home_value_space_setup, Units.bytes(free), Units.bytes(setupNeed))
                    }
                    // 0.4.11: the old copies setup kept, which the tile then opens (Free up space).
                    oldCopies() > 0 -> ctx.getString(
                        R.string.home_value_space_old, Units.bytes(free),
                        ctx.resources.getQuantityString(R.plurals.home_space_old_copies, oldCopies(), oldCopies()),
                    )
                    else -> ctx.getString(R.string.home_value_space_free, Units.bytes(free))
                }
            }
            SwitchGates.ID_BATTERY -> facts?.battery?.let { b ->
                b.temperatureC?.let { t -> ctx.getString(R.string.home_value_battery, b.levelPercent, t.toInt()) }
                    ?: ctx.getString(R.string.home_value_battery_no_temp, b.levelPercent)
            } ?: unknown
            else -> when {
                f == null || f.reason == ScreenLockRule.R_UNKNOWN -> unknown
                f.level == Level.OK -> ctx.getString(R.string.home_value_lock_off)
                else -> ctx.getString(R.string.home_value_lock_on)
            }
        }
        val plain = f?.takeIf { it.level == Level.BLOCK || it.level == Level.WARN }?.let { Plain.of(it, r, facts) }
        return Tile(HomeCheck(id, level, value), f, plain)
    }

    private fun checks(activity: MainActivity, s: HomeState, tiles: List<Tile>?) {
        if (newLook) { checksNew(activity, s, tiles); return }
        val card = checksCard ?: return
        val grid = checksGrid ?: return
        if (tiles == null) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val levels = tiles.map { it.check.level }
        val allOk = levels.none { it == Level.WARN || it == Level.BLOCK }
        // While a check runs (or the kept Home is shown): "Checking…" with the One UI loader, not the count.
        val checking = s.checking || s.cached != null
        Cards.bindSection(
            card,
            getString(if (allOk) R.string.home_checks_ready else R.string.home_checks_fix),
            if (checking) getString(R.string.home_checks_checking) else getString(R.string.home_checks_count, levels.count { it == Level.OK }, tiles.size),
            if (checking) Level.INFO else Cards.worst(levels),
        )
        checksLoader?.visibility = if (checking) View.VISIBLE else View.GONE
        card.findViewById<TextView>(R.id.oneos_section_trailing)?.let { t ->
            (t.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = ((if (checking) 6 else 12) * resources.displayMetrics.density).toInt()
                t.layoutParams = lp
            }
        }
        Cards.setTiles(
            grid,
            tiles.map { t ->
                val c = t.check
                Cards.Tile(TILE_ICONS.getValue(c.id), getString(TILE_TITLES.getValue(c.id)), c.value, c.level)
            },
        )
        // A tile from the check opens its fix, else what was checked; the kept ones are only shown.
        val views = (0 until grid.childCount).flatMap { i ->
            val line = grid.getChildAt(i) as ViewGroup
            (0 until line.childCount).map { line.getChildAt(it) }
        }
        for ((t, v) in tiles.zip(views)) {
            val action = t.plain?.action?.takeIf { it != FixAction.NONE && it != FixAction.ACKNOWLEDGE }
                ?: FixAction.FREE_UP_SPACE.takeIf { t.check.id == SwitchGates.ID_SPACE && oldCopies() > 0 }
            val finding = t.finding
            if (s.cached != null || (action == null && finding == null)) continue
            v.foreground = selectableBackground(v.context)
            v.clipToOutline = true
            v.setOnClickListener {
                if (action != null) FixActions.run(activity, action, s.image) else if (finding != null) details(finding)
            }
        }
    }

    /** New look (wr3cckl3ss): the summary of a system's page above the four checks in a row. */
    private fun checksNew(activity: MainActivity, s: HomeState, tiles: List<Tile>?) {
        val card = checksCard ?: return
        val body = checksGrid ?: return
        if (tiles == null) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        card.findViewById<View>(R.id.oneos_section_header)?.visibility = View.GONE
        body.removeAllViews()
        val ctx = body.context
        val levels = tiles.map { it.check.level }
        val passed = levels.count { it == Level.OK }
        // While a check runs (or the kept Home is shown): "Checking…", not the count.
        val checking = s.checking || s.cached != null
        // A tile from the check opens its fix, else what was checked; the kept ones are only shown.
        fun tap(t: Tile): (() -> Unit)? {
            if (s.cached != null) return null
            val action = t.plain?.action?.takeIf { it != FixAction.NONE && it != FixAction.ACKNOWLEDGE }
                ?: FixAction.FREE_UP_SPACE.takeIf { t.check.id == SwitchGates.ID_SPACE && oldCopies() > 0 }
            val finding = t.finding
            return when {
                action != null -> { { FixActions.run(activity, action, s.image) } }
                finding != null -> { { details(finding) } }
                else -> null
            }
        }
        val problem = tiles.firstOrNull { it.check.level == Level.BLOCK } ?: tiles.firstOrNull { it.check.level == Level.WARN }
        val status = when {
            checking -> SystemPage.Status.CHECKING
            levels.any { it == Level.BLOCK } -> SystemPage.Status.BLOCKED
            levels.any { it == Level.WARN } -> SystemPage.Status.ATTENTION
            else -> SystemPage.Status.READY
        }
        SystemPage.status(body, status,
            title = when (status) {
                SystemPage.Status.READY -> getString(R.string.home_checks_ready)
                SystemPage.Status.CHECKING -> getString(R.string.system_page_checking)
                else -> problem?.plain?.title ?: getString(R.string.home_checks_fix)
            },
            line = when (status) {
                SystemPage.Status.READY -> getString(R.string.system_page_ready_line, passed, tiles.size)
                SystemPage.Status.CHECKING -> getString(R.string.system_page_checking_line)
                else -> problem?.plain?.line ?: problem?.let { "${getString(TILE_TITLES.getValue(it.check.id))}: ${it.check.value}" }
            },
            passed = passed, total = tiles.size,
            onClick = problem?.let { tap(it) })
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (8 * resources.displayMetrics.density).toInt()
        })
        tiles.forEachIndexed { index, t ->
            val c = t.check
            row.addView(SystemPage.check(ctx, TILE_ICONS.getValue(c.id), getString(TILE_TITLES.getValue(c.id)), c.value,
                if (checking) Level.INFO else c.level, tap(t)),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (index > 0) marginStart = (6 * resources.displayMetrics.density).toInt()
                })
        }
    }

    /** Old copies the stage check saw (stage.old: kept copies and unfinished deletes). */
    private fun oldCopies(): Int = StageCheck.state.result?.status?.oldStages?.size ?: 0

    // The whole tile when pressed (SESL's selectableItemBackground is a small centred circle).
    private fun selectableBackground(ctx: Context) = ctx.getDrawable(R.drawable.oneos_tile_ripple)

    // Setting up, Welcome back =================================================

    private fun progress(s: HomeState) {
        val card = progressCard ?: return
        if (s.kind != HomeState.Kind.SETTING_UP) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        card.findViewById<SeslProgressBar>(R.id.home_progress_bar).apply {
            setMax(100)
            setProgress(s.percent ?: 0)
            setProgressTintList(ColorStateList.valueOf(card.context.getColor(R.color.oneos_primary_text)))
        }
        card.findViewById<TextView>(R.id.home_progress_eta).text =
            PrepareJob.state.etaSeconds?.let { getString(R.string.home_eta, (it + 59) / 60) } ?: getString(R.string.home_eta_wait)
    }

    private fun welcome(s: HomeState) {
        val card = welcomeCard ?: return
        val last = s.last?.takeIf { s.kind == HomeState.Kind.WELCOME_BACK }
        val outcome = last?.outcome
        if (last == null || outcome == null) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val system = Images.systemName(last.image)
        val test = last.dryRun || outcome == OutcomeKind.DRY_RUN
        Cards.bindSection(card, if (test) getString(R.string.home_welcome_card_test) else getString(R.string.home_welcome_card, system), null)
        val minutes = last.afterSeconds?.takeIf { it > 0 && !test }?.let { (it + 59) / 60 }
        timeTile?.let { t ->
            t.visibility = if (minutes != null) View.VISIBLE else View.GONE
            if (minutes != null) stat(t, getString(R.string.home_minutes, minutes), getString(R.string.home_welcome_in, system))
        }
        howTile?.let { t ->
            t.visibility = if (test) View.GONE else View.VISIBLE
            (t.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = if (minutes != null) resources.getDimension(R.dimen.oneos_tile_gap).toInt() else 0
                t.layoutParams = lp
            }
            stat(t, getString(howCameBack(outcome)), getString(R.string.home_welcome_how))
        }
    }

    private fun stat(tile: View, value: String, label: String) {
        tile.findViewById<TextView>(R.id.home_stat_value).text = value
        tile.findViewById<TextView>(R.id.home_stat_label).text = label
    }

    private fun howCameBack(o: OutcomeKind): Int = when (o) {
        OutcomeKind.USER_RETURN -> R.string.home_how_keys
        OutcomeKind.APP_RETURN -> R.string.home_how_app
        OutcomeKind.GUEST_REBOOT, OutcomeKind.GUEST_DEAD, OutcomeKind.BLACK_SCREEN, OutcomeKind.SESSION_LIMIT, OutcomeKind.BOOT_TIMEOUT ->
            R.string.home_how_auto
        OutcomeKind.HARD_RESET -> R.string.home_how_restart
        OutcomeKind.GUEST_SHUTDOWN -> R.string.home_how_off
        OutcomeKind.PREPARE_FAILED, OutcomeKind.REFUSED -> R.string.home_how_none
        OutcomeKind.DRY_RUN -> R.string.home_how_test
        // Never a session's end (a share from inside the running system); kept for the when to stay exhaustive.
        OutcomeKind.UNKNOWN, OutcomeKind.LIVE -> R.string.home_how_other
    }

    // Rows ===================================================================

    private fun rows(activity: MainActivity, s: HomeState) {
        val card = rowsCard ?: return
        // Child 0 is the card's (hidden) header; the rows follow it.
        while (card.childCount > 1) card.removeViewAt(card.childCount - 1)
        val ctx = card.context
        if (s.kind == HomeState.Kind.WELCOME_BACK) {
            // After a session that went wrong, the report first (personal info removed).
            if (s.last?.outcome?.good == false) {
                Cards.row(card, OuiIcons.drawable.ic_oui_share, getString(R.string.home_send_report), getString(R.string.home_send_report_summary)) {
                    val zip = LogJob.latestZip(ctx)
                    if (zip != null) {
                        startActivity(Intent(ctx, FindingsActivity::class.java).putExtra(FindingsActivity.EXTRA_ZIP, zip.path))
                    } else {
                        startActivity(Intent(ctx, LastSessionActivity::class.java))
                    }
                }
            }
            Cards.row(card, R.drawable.ic_home_row_session, getString(R.string.home_row_session), getString(R.string.home_row_session_summary)) {
                startActivity(Intent(ctx, LastSessionActivity::class.java))
            }
            return
        }
        // Setup that did not finish (it stopped, or a check refused it): its plain message.
        val prep = PrepareJob.state
        if (!prep.busy && (prep.phase == PrepareJob.Phase.FAILED || prep.phase == PrepareJob.Phase.STOPPED)) {
            prep.plain?.let { p ->
                val row = Cards.row(card, R.drawable.ic_oneos_row_systems, p.title, p.line) { startActivity(Intent(ctx, SetupProgressActivity::class.java)) }
                Cards.setRowEnd(row, Cards.badge(p.level))
            }
        }
        lastRow(card, s)
        otherSystems(activity, card, s)
        // Another system or a downloaded file; not while checking or working, nor when the main button does the same.
        val choosing = s.kind == HomeState.Kind.NOTHING_SET_UP && s.primary == FixAction.CHOOSE_SYSTEM
        if (s.kind != HomeState.Kind.CHECKING && s.kind !in BUSY && !choosing) {
            Cards.row(card, R.drawable.ic_oneos_row_systems, getString(R.string.home_row_systems), getString(R.string.home_row_systems_summary)) {
                FixActions.run(activity, FixAction.CHOOSE_SYSTEM, s.image)
            }
        }
        Cards.row(card, R.drawable.ic_oneos_row_advanced, getString(R.string.home_advanced), getString(R.string.home_row_advanced_summary)) {
            startActivity(Intent(ctx, AdvancedActivity::class.java))
        }
        if (newLook) badgeRows(card)
    }

    /** New look (wr3cckl3ss): the rows' icons in round tinted badges, as on a system's page. */
    private fun badgeRows(card: LinearLayout) {
        val color = card.context.getColor(R.color.oneos_primary_text)
        for (i in 0 until card.childCount) {
            val row = card.getChildAt(i) as? dev.oneuiproject.oneui.widget.CardItemView ?: continue
            val icon = row.icon ?: continue
            if (icon is android.graphics.drawable.LayerDrawable) continue
            row.icon = SystemPage.badge(card.context, icon, color)
        }
    }

    /**
     * A newer OneOS (0.4.42, [AppUpdater]) as Home's hero: "Update for ColorOS 17" when the release
     * changes the files of the system set up here, else "OneOS 0.4.43 is available"; its progress
     * and a failure in the same place. Null when there is none.
     */
    private fun appUpdateOffer(image: ImageRef?, profile: com.fahadali.oneos.core.model.PhoneProfile?): PlainMessage? {
        val u = AppUpdater.state
        val next = u.update ?: return null
        if (!next.newerThan(BuildConfig.VERSION_CODE)) return null
        val forSystem = image != null && next.changes(image.id)
        val phone = profile?.label?.let { getString(R.string.home_app_update_your_phone, it) }.orEmpty()
        val title = if (forSystem) getString(R.string.home_app_update_for_system, image!!.name)
            else getString(R.string.home_app_update_title, next.versionName)
        val line = when (u.phase) {
            AppUpdater.Phase.FAILED, AppUpdater.Phase.CONFIRM -> u.message
            else -> next.notes?.let { getString(R.string.home_app_update_line_notes, next.versionName, it) }
                ?: if (forSystem) getString(R.string.home_app_update_line_system, next.versionName, image!!.name, phone)
                else getString(R.string.home_app_update_line)
        }.orEmpty().take(PlainMessage.MAX_LINE)
        val label = when (u.phase) {
            AppUpdater.Phase.DOWNLOADING -> getString(R.string.home_update_downloading, u.percent)
            AppUpdater.Phase.INSTALLING -> getString(R.string.home_app_update_installing)
            AppUpdater.Phase.FAILED -> Plain.defaultLabel(FixAction.TRY_AGAIN)
            AppUpdater.Phase.CONFIRM -> getString(R.string.home_app_update_confirm)
            else -> Plain.defaultLabel(FixAction.APP_UPDATE)
        }
        return PlainMessage(title.take(PlainMessage.MAX_TITLE), line, FixAction.APP_UPDATE, label, Level.INFO)
    }

    // Quick switch (0.4.30) =====================================================

    /**
     * One row per other system set up earlier on this phone: each copy OneOS
     * moved aside that holds a system this phone takes (the stage check reads
     * which, stage.old_images), newest first. A tap offers Switch to it
     * ([QuickSwitch]) or Delete it; the copy being put back shows as working.
     */
    private fun otherSystems(activity: MainActivity, card: LinearLayout, s: HomeState) {
        val ctx = card.context
        val r = StageCheck.state.result ?: return
        val status = r.status
        val profile = Profiles.resolve(r.facts).profile ?: return
        val pending = QuickSwitch.pending
        val copies = status.oldStages.map { it.substringAfterLast('/') }.distinct().mapNotNull { name ->
            status.oldImages[name]?.let { Images.byId(it) }?.takeIf { profile.choice(it.id) != null }?.let { name to it }
        }.sortedByDescending { setAside(it.first) ?: 0 }
        val working = s.kind == HomeState.Kind.CHECKING || s.kind in BUSY || OldStagesJob.state.busy || pending != null
        for ((name, image) in copies) {
            val since = setAside(name)?.let { getString(R.string.home_other_since, DateFormat.getMediumDateFormat(ctx).format(Date(it * 1000))) }
            if (pending?.copy == name) {
                CardRows.tint(
                    Cards.row(card, R.drawable.ic_oneos_row_systems, getString(R.string.home_other_getting_ready, image.name), getString(R.string.home_other_getting_ready_line)),
                    Level.INFO,
                )
                continue
            }
            CardRows.row(
                card, R.drawable.ic_oneos_row_systems, getString(R.string.home_other_switch, image.name),
                listOfNotNull(since, getString(R.string.home_other_kept)).joinToString(" · "),
                enabled = !working,
            ) { chooseOther(activity, name, image, since) }
        }
    }

    /** When the copy was set aside: the seconds in its name (oneos.old-<time>[-<pid>]). */
    private fun setAside(name: String): Long? = name.removePrefix("oneos.old-").substringBefore('-').toLongOrNull()

    private fun chooseOther(activity: MainActivity, name: String, image: ImageRef, since: String?) {
        val items = arrayOf(getString(R.string.home_other_switch, image.name), getString(R.string.space_choose_delete))
        AlertDialog.Builder(activity)
            .setTitle(listOfNotNull(image.name, since).joinToString(", "))
            .setItems(items) { _, i -> if (i == 0) confirmQuickSwitch(activity, name, image) else confirmDeleteOther(activity, name, image, since) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmQuickSwitch(activity: MainActivity, name: String, image: ImageRef) {
        val now = StageCheck.state.result?.status?.marker?.imageId?.let { Images.byId(it) }?.name ?: getString(R.string.home_other_current_unknown)
        AlertDialog.Builder(activity)
            .setTitle(getString(R.string.home_other_confirm_title, image.name))
            .setMessage(getString(R.string.home_other_confirm_message, image.name, now))
            .setPositiveButton(R.string.home_other_confirm_go) { _, _ ->
                QuickSwitch.start(activity, name, image.id)
                redraw()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteOther(activity: MainActivity, name: String, image: ImageRef, since: String?) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.space_delete_title)
            .setMessage(getString(R.string.space_delete_message, getString(R.string.space_delete_what_of, image.name), since ?: name))
            .setPositiveButton(R.string.space_delete_run) { _, _ -> OldStagesJob.delete(activity, OldStage(name, 0, image.id, hasData = true, busy = false)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Quick switch's next step, from Home's redraw: once root has put the copy
     * back and a stage check that ended after it read that system, Update when
     * Home asks for it (once), else the Switch confirm; anything else (a check
     * to fix first) ends it, and Home shows the problem as usual.
     */
    private fun quickSwitch(activity: MainActivity, s: HomeState) {
        val p = QuickSwitch.pending ?: return
        val old = OldStagesJob.state
        if (old.phase == OldStagesJob.Phase.RESTORING) return
        if (old.restoreFailed) {
            QuickSwitch.cancel()
            AlertDialog.Builder(activity)
                .setTitle(R.string.home_other_failed)
                .setMessage(old.message ?: getString(R.string.space_not_restored_line))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (!old.restored) return
        val check = StageCheck.state
        // Only a stage check that ended after the copy came back; one that failed, or read
        // another system, ends it (Home shows what it found).
        if (check.busy || PrepareJob.state.busy || check.endedAt <= old.restoredAt) return
        if (check.phase == StageCheck.Phase.FAILED || check.result?.status?.marker?.imageId != p.imageId) {
            QuickSwitch.cancel()
            return
        }
        when (s.primary) {
            FixAction.UPDATE -> if (!p.updateStarted) {
                p.updateStarted = true
                FixActions.run(activity, FixAction.UPDATE, s.image)
            } else {
                QuickSwitch.cancel()
            }
            FixAction.SWITCH -> {
                QuickSwitch.cancel()
                FixActions.run(activity, FixAction.SWITCH, s.image)
            }
            else -> QuickSwitch.cancel()
        }
    }

    /** "Last time": how long and how the last session ended (read by itself after a return), or that it is being read. */
    private fun lastRow(card: LinearLayout, s: HomeState) {
        val ctx = card.context
        val last = s.last ?: return
        val system = Images.systemName(last.image)
        val logs = LogJob.state
        val outcome = last.outcome
        val summary = when {
            logs.busy && logs.stopping -> getString(R.string.logs_stopping)
            logs.busy && !logs.recovering -> getString(R.string.home_row_last_reading)
            outcome != null -> listOfNotNull(
                last.afterSeconds?.takeIf { it > 0 && !last.dryRun }?.let {
                    getString(R.string.home_row_last_time, getString(R.string.home_minutes, (it + 59) / 60), system)
                },
                sentence(outcome.title(system)).trimEnd('.'),
            ).joinToString(" · ")
            last.over -> getString(R.string.home_row_last_unread, DateFormat.getMediumDateFormat(ctx).format(Date(last.wallMs)))
            else -> null
        } ?: return
        Cards.row(card, R.drawable.ic_oneos_row_last_time, getString(R.string.home_row_last), summary) {
            // While its logs are being saved: offer to skip that (owner, 11-08), Boot and Update wait for it.
            if (logs.busy && logs.stopping) Unit
            else if (logs.busy && !logs.recovering) {
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(R.string.logs_skip)
                    .setMessage(R.string.logs_skip_summary)
                    .setPositiveButton(R.string.logs_skip) { _, _ -> LogJob.skip() }
                    .setNegativeButton(R.string.logs_keep, null)
                    .show()
            } else startActivity(Intent(ctx, LastSessionActivity::class.java))
        }
    }

    /** The cards stand 12dp apart; on the inner screen the first one is level with the hero card. */
    private fun spaceCards(root: View) {
        val cards = root.findViewById<LinearLayout>(R.id.home_cards) ?: return
        val gap = resources.getDimension(R.dimen.oneos_card_gap).toInt()
        var first = true
        for (i in 0 until cards.childCount) {
            val c = cards.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            val lp = c.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            val top = if (first && twoPane) 0 else gap
            if (lp.topMargin != top) {
                lp.topMargin = top
                c.layoutParams = lp
            }
            first = false
        }
    }

    // The main button ==========================================================

    private fun <T : View> find(id: Int): T? = view?.findViewById<T>(id) ?: activity?.findViewById<T>(id)

    private fun footer(activity: MainActivity, s: HomeState) {
        val primary = find<Button>(R.id.home_primary) ?: return
        val action = s.primary
        if (action == null) {
            primary.visibility = View.GONE
        } else {
            primary.visibility = View.VISIBLE
            val again = s.kind == HomeState.Kind.WELCOME_BACK && s.last?.dryRun == false
            primary.text = if (again) getString(R.string.home_switch_again) else s.primaryLabel ?: Plain.defaultLabel(action)
            // Off while a check or a job runs, and always on the kept Home (HomeState).
            primary.isEnabled = s.primaryEnabled
            primary.setOnClickListener { FixActions.run(activity, action, s.image) }
        }
        find<TextView>(R.id.home_caption)?.let { c ->
            val text = when (s.kind) {
                // 12-20: a OneOS fix waits for this system; the start adds it (a little longer, said here).
                HomeState.Kind.READY -> when {
                    s.finding?.reason != SwitchGates.R_IMAGE_FIX_READY -> getString(R.string.home_caption_switch)
                    // The staged fix was turned off or withdrawn: the start puts back the files that worked before.
                    s.finding?.level == Level.BLOCK -> getString(R.string.hotfix_start_note_restore)
                    else -> getString(R.string.hotfix_home_caption)
                }
                HomeState.Kind.FIX -> s.problem?.line
                HomeState.Kind.NOTHING_SET_UP -> if (s.primary == FixAction.SET_UP) getString(R.string.home_caption_setup) else null
                else -> null
            }
            c.text = text
            c.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val secondary = find<Button>(R.id.home_secondary) ?: return
        val last = s.last
        val finding = s.finding?.takeIf { s.problem != null }
        when {
            s.kind == HomeState.Kind.WELCOME_BACK && last != null -> {
                secondary.visibility = View.VISIBLE
                secondary.isEnabled = true
                secondary.setText(R.string.home_done)
                secondary.setOnClickListener {
                    SessionPrefs.setWelcomeSeen(activity, last.sessionId)
                    redraw()
                }
            }
            finding != null -> {
                secondary.visibility = View.VISIBLE
                secondary.isEnabled = true
                secondary.setText(R.string.home_details)
                secondary.setOnClickListener { details(finding) }
            }
            else -> {
                secondary.visibility = View.GONE
                secondary.setOnClickListener(null)
            }
        }
    }

    /** Root (or a gate) refused the switch: once, as a dialog with the fix (the redesign, section 2.5). */
    private fun refusalDialog(activity: MainActivity) {
        val st = LaunchJob.state
        if (st.phase != LaunchJob.Phase.FAILED || st === shownRefusal) return
        shownRefusal = st
        val plain = st.plain ?: PlainMessage(getString(R.string.switch_not_started), st.message.orEmpty().take(PlainMessage.MAX_LINE), FixAction.NONE, null)
        val b = AlertDialog.Builder(activity)
            .setTitle(plain.title)
            .setMessage(plain.line + "\n\n" + getString(R.string.confirm_refused_tail))
            .setOnDismissListener { LaunchJob.clear() }
        val label = plain.actionLabel
        if (label != null && plain.action != FixAction.NONE && plain.action != FixAction.ACKNOWLEDGE) {
            b.setPositiveButton(label) { _, _ -> FixActions.run(activity, plain.action, st.image) }
            b.setNegativeButton(android.R.string.cancel, null)
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        st.finding?.let { f -> b.setNeutralButton(R.string.home_details) { _, _ -> details(f) } }
        b.show()
    }

    /** Details: the technical finding, and All checks (All checks and Test run, SwitchActivity). */
    private fun details(f: Finding) {
        val ctx = requireContext()
        val shown = com.fahadali.oneos.ModelText.finding(ctx, f)
        AlertDialog.Builder(ctx)
            .setTitle(shown.title)
            .setMessage(shown.detail.ifEmpty { shown.title })
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.home_details_all) { _, _ -> startActivity(Intent(ctx, SwitchActivity::class.java)) }
            .show()
    }

    private fun sentence(t: String): String = if (t.endsWith('.')) t else "$t."

    private companion object {
        val BUSY = setOf(HomeState.Kind.SETTING_UP, HomeState.Kind.SWITCHING, HomeState.Kind.RESTORING)

        /** The hero's line has the loader. */
        val WORKING = setOf(HomeState.Kind.CHECKING, HomeState.Kind.SWITCHING, HomeState.Kind.RESTORING)

        /** The states with the check tiles (owner, 2026-10-24: before a setup too, so a problem shows before the 15 minutes). */
        val SHOWS_CHECKS = setOf(HomeState.Kind.READY, HomeState.Kind.FIX, HomeState.Kind.UPDATE, HomeState.Kind.NOTHING_SET_UP, HomeState.Kind.APP_UPDATE)

        /** Root, space, battery, screen lock: the tiles, in the mockup's order. */
        val TILE_GATES = listOf(SwitchGates.ID_ROOT, SwitchGates.ID_SPACE, SwitchGates.ID_BATTERY, SwitchGates.ID_SCREEN_LOCK)

        val TILE_ICONS = mapOf(
            SwitchGates.ID_ROOT to R.drawable.ic_oneos_check_root,
            SwitchGates.ID_SPACE to R.drawable.ic_oneos_check_space,
            SwitchGates.ID_BATTERY to R.drawable.ic_oneos_check_battery,
            SwitchGates.ID_SCREEN_LOCK to R.drawable.ic_oneos_check_lock,
        )

        val TILE_TITLES = mapOf(
            SwitchGates.ID_ROOT to R.string.home_tile_root,
            SwitchGates.ID_SPACE to R.string.home_tile_space,
            SwitchGates.ID_BATTERY to R.string.home_tile_battery,
            SwitchGates.ID_SCREEN_LOCK to R.string.home_tile_lock,
        )
    }
}
