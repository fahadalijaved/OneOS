package com.fahadali.oneos.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.widget.NestedScrollView
import com.fahadali.oneos.session.GuestFeatures
import com.fahadali.oneos.session.GuestRuntimeStore
import com.fahadali.oneos.session.HotfixStore
import com.fahadali.oneos.session.PatchChannels
import com.fahadali.oneos.R
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.DeviceFacts
import com.fahadali.oneos.core.model.FixAction
import com.fahadali.oneos.core.model.GatePhase
import com.fahadali.oneos.core.model.HotfixCard
import com.fahadali.oneos.core.model.HotfixCards
import com.fahadali.oneos.core.model.HotfixStart
import com.fahadali.oneos.core.model.HotfixSummary
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.Plain
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.session.LaunchJob
import com.fahadali.oneos.session.PrepareJob
import com.fahadali.oneos.session.Readiness
import com.fahadali.oneos.session.StageCheck
import dev.oneuiproject.oneui.widget.CardItemView
import dev.oneuiproject.oneui.widget.RoundedLinearLayout
import dev.oneuiproject.oneui.R as Icons

/** Read-only environment checks. Boot still goes through SwitchConfirm and LaunchJob's fresh gates. */
class EnvironmentActivity : EdgeToEdgeActivity() {
    private lateinit var image: ImageRef
    private var lastToolMessage: String? = null
    private var preview = false
    /** Interface style New look (wr3cckl3ss): the summary card and the settings grid. Read when the page opens. */
    private var newLook = false
    private lateinit var actionTextColors: ColorStateList
    private var facts: DeviceFacts? = null
    private val subscriptions = mutableListOf<() -> Unit>()
    private var patchBusy = false
    private var patchDiscoveryKey: String? = null
    /** The OneOS fixes of this system (12-20) and the key they were worked out for (off the main thread, [fixCards]). */
    private var fixList: List<HotfixCard> = emptyList()
    private var fixCardKey: String? = null
    private var rootBusy = false
    private var rootState: GuestRuntimeStore.State? = null
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    // A check is good for Readiness.CHECK_AGE_MS: when it runs out on this screen, check again by itself.
    private val recheck = Runnable { if (!isDestroyed && !preview) { Readiness.tick(this); render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ArtworkTransitions.prepare(this)
        val selected = intent.getStringExtra("image")?.let(Images::byId) ?: EnvironmentNavigation.image(this)
        if (selected == null) { catalogue(); return }
        image = selected
        preview = DebugPreview.enabled(this) && intent.getBooleanExtra("preview", false)
        setContentView(R.layout.activity_environment)
        newLook = com.fahadali.oneos.session.SessionPrefs.newLook(this)
        if (newLook) newLookLayout()
        actionTextColors = findViewById<Button>(R.id.environment_boot).textColors
        val nativeToolbar = findViewById<dev.oneuiproject.oneui.layout.ToolbarLayout>(R.id.environment_toolbar_layout)
        if (nativeToolbar != null) {
            // Same fixed-height ToolbarLayout and native SESL floating bridge as Twidget.
            applyEdgeToEdgeInsets(nativeToolbar, onNavigationBarInset = {})
            findViewById<View>(R.id.environment_window).setOnApplyWindowInsetsListener { _, insets ->
                val bottom = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).bottom
                findViewById<View>(R.id.environment_footer).updateBottomMarginForNavigationBar(0, bottom)
                insets
            }
            nativeToolbar.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
            nativeToolbar.setEdgeInsetHorizontal(0f)
            nativeToolbar.findViewById<dev.oneuiproject.oneui.widget.RoundedFrameLayout>(dev.oneuiproject.oneui.design.R.id.tbl_main_content).apply {
                roundedCorners = 0
                fillHorizontalPadding = false
            }
            nativeToolbar.findViewById<View>(dev.oneuiproject.oneui.design.R.id.tbl_bottom_corners).visibility = View.GONE
        } else findViewById<View>(R.id.environment_window).setOnApplyWindowInsetsListener { root, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        environmentToolbar().apply {
            setNavigationIcon(Icons.drawable.ic_oui_back)
            setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
            setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
            if (preview) subtitle = getString(R.string.environment_preview)
        }
        findViewById<NestedScrollView>(R.id.environment_scroll).apply {
            isNestedScrollingEnabled = !resources.getBoolean(R.bool.home_two_pane)
            seslSetFadingEdgeEnabled(true)
            seslSetFadingEdgeColor(getColor(R.color.preboot_page))
            seslSetFadingEdgeWindowBottomAlignment(nativeToolbar != null)
            seslSetAllowTopFadingEdgeWithoutEdgeToEdge(true)
        }
        val scroll = findViewById<NestedScrollView>(R.id.environment_scroll)
        findViewById<View>(R.id.environment_footer).addOnLayoutChangeListener { footer, _, _, _, _, _, _, _, _ ->
            // The native fade belongs to the scrolling content behind the fixed action.
            // Bottom padding lets the final row scroll fully clear of the button.
            val navigation = if (nativeToolbar != null) (footer.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0 else 0
            val clearance = footer.height + navigation + dp(16)
            val fadeHeight = footer.height + navigation + dp(24)
            // Keep the fixed action backed by the native fade even with short or
            // temporarily incomplete checking content, not just when scrollable.
            scroll.seslForceBottomFadingEdgeClamped(fadeHeight)
            scroll.invalidate()
            if (scroll.paddingBottom != clearance) {
                scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, clearance)
                scroll.seslSetFadingEdgeEnabled(true, dp(24), fadeHeight)
            }
        }
        if (newLook) {
            // New look (no empty space under the tiles, and less of the artwork cropped):
            // the banner takes whatever height the page leaves free, between a short banner and the old poster height.
            val banner = findViewById<View>(R.id.environment_artwork).parent as View
            scroll.viewTreeObserver.addOnGlobalLayoutListener {
                val content = scroll.getChildAt(0) ?: return@addOnGlobalLayoutListener
                if (scroll.height == 0 || banner.height == 0 || isDestroyed) return@addOnGlobalLayoutListener
                val free = scroll.height - scroll.paddingTop - scroll.paddingBottom - content.height
                val target = (banner.height + free).coerceIn(dp(200), maxOf(dp(200), minOf(dp(380), (scroll.height * .46f).toInt())))
                if (kotlin.math.abs(target - banner.height) > dp(2)) {
                    banner.layoutParams = banner.layoutParams.apply { height = target }
                }
            }
        }
        render()
        ArtworkTransitions.bindTarget(this, findViewById(R.id.environment_artwork))
        if (!preview) io.execute {
            val collected = runCatching { FactProbe(applicationContext).collect(RootProbe(applicationContext).signals()) }.getOrNull()
            runOnUiThread { if (!isDestroyed && !isFinishing) { facts = collected; render() } }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::image.isInitialized || preview) return
        subscriptions += StageCheck.observe { if (!it.busy) Readiness.tick(this); render() }
        subscriptions += PrepareJob.observe { render() }
        subscriptions += LaunchJob.observe { render() }
        // Only what this page shows of the log save (11-10): it rebuilt every row for each of the 135
        // "Collecting N of M" lines, and "Skip saving logs" rebuilt under the finger lost its tap.
        subscriptions += com.fahadali.oneos.session.LogJob.observeBy({ Triple(it.busy, it.recovering, it.stopping) }) { render() }
        subscriptions += com.fahadali.oneos.session.OldStagesJob.observe { if (!it.busy) Readiness.tick(this); render() }
        // Start fresh / Remove (0.5.09): say how it ended; a removed system has no screen left, so go back to the systems.
        subscriptions += com.fahadali.oneos.session.RemoveJob.observe { removed(); render() }
        // Root's record is the truth (the phone may have restarted before the app saw the answer).
        if (!preview) com.fahadali.oneos.session.ToolApps.refresh(this)
        // Turned-off kernel tool apps (0.5.10): say how it went once, then show the list again.
        subscriptions += com.fahadali.oneos.session.ToolApps.observe { st ->
            if (!st.busy && st.message != null && st.message != lastToolMessage) {
                lastToolMessage = st.message
                android.widget.Toast.makeText(applicationContext, st.message, android.widget.Toast.LENGTH_LONG).show()
            }
            render()
        }
    }
    override fun onResume() {
        super.onResume()
        // Interface style changed in Settings: the page is made again in the chosen style.
        if (::image.isInitialized && com.fahadali.oneos.session.SessionPrefs.newLook(this) != newLook) { recreate(); return }
        if (::image.isInitialized && !preview) {
            patchDiscoveryKey = null
            fixCardKey = null
            Readiness.onResume(this); render()
            // OneOS fixes (12-20): checked again when the last check is older than 30 min; a new one redraws the page.
            HotfixStore.refreshIfStale(this) { runOnUiThread { if (!isDestroyed) { fixCardKey = null; render() } } }
            if (!rootBusy) {
                rootBusy = true
                GuestRuntimeStore.refresh(this, image.id) { next ->
                    if (!isDestroyed) { rootBusy = false; rootState = next; render() }
                }
            }
        }
    }
    override fun onStop() {
        window.decorView.removeCallbacks(recheck)
        subscriptions.forEach { it() }; subscriptions.clear(); super.onStop()
    }
    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun removed() {
        val r = SystemManage.takeResult() ?: return
        when {
            r.systemRemoved -> {
                if (r.message.isNotEmpty()) android.widget.Toast.makeText(applicationContext, r.message, android.widget.Toast.LENGTH_LONG).show()
                catalogue()
            }
            r.failed -> AlertDialog.Builder(this).setTitle(R.string.environment_manage_failed).setMessage(r.message)
                .setPositiveButton(android.R.string.ok, null).show()
            else -> if (r.message.isNotEmpty()) android.widget.Toast.makeText(applicationContext, r.message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun catalogue() {
        startActivity(Intent(this, LauncherActivity::class.java).putExtra("browse_systems", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun render() {
        if (!::image.isInitialized || isDestroyed) return
        val result = StageCheck.state.result
        val currentFacts = if (!preview) result?.facts?.let { FactProbe(this).refresh(it) } ?: facts else null
        val report = if (!preview && result?.installd != null && currentFacts != null)
            StageCheck.gates(this, result, GatePhase.SWITCH, screenLock = currentFacts.screenLockSet, facts = currentFacts) else null
        if (!preview && result?.status?.ours == true) result.status.marker?.imageId?.let(Images::byId)?.let {
            if (it.id == image.id) EnvironmentNavigation.remember(this, it, false)
        }
        val maintenance = if (!preview) ImageMaintenance.message(this, image, result, report) else null
        findViewById<OsArtworkView>(R.id.environment_artwork).bind(image)
        findViewById<TextView>(R.id.environment_title).text = image.name
        val wide = resources.getBoolean(R.bool.home_two_pane)
        if (!wide) findViewById<dev.oneuiproject.oneui.layout.ToolbarLayout>(R.id.environment_toolbar_layout).setTitle(image.name)
        val column = findViewById<LinearLayout>(R.id.environment_cards)
        column.removeAllViews()
        // 0.4.38: say what is running, so a waiting button is never a silent one (top: the fixed action covers the bottom).
        if (!preview && !StageCheck.state.busy && (Readiness.anyBusy() || com.fahadali.oneos.session.RemoveJob.state.busy)) {
            val logs = com.fahadali.oneos.session.LogJob.state
            val why = when {
                logs.busy && logs.stopping -> R.string.environment_busy_logs_stopping
                logs.busy -> R.string.environment_busy_logs
                else -> R.string.environment_busy_other
            }
            val busyCard = PrebootCards.section(column)
            // A card of rows has no padding of its own: without the row's the round corners clipped the text (11-10).
            CardRows.text(busyCard, getString(why), R.style.OneOS_Text_Caption, inList = true).apply {
                setPaddingRelative(paddingStart, dp(12), paddingEnd, dp(12))
            }
            // Skip the log save (owner, 11-08): Boot and Update no longer wait minutes for it.
            // Once tapped the row goes and the text above says "Stopping" (11-10: nothing changed until the save had ended).
            if (logs.busy && !logs.recovering && !logs.stopping) Cards.row(busyCard, R.drawable.ic_oneos_row_last_time, getString(R.string.logs_skip), getString(R.string.logs_skip_summary)) {
                com.fahadali.oneos.session.LogJob.skip()
            }
        }
        val patchProfile = currentFacts?.let { com.fahadali.oneos.core.model.Profiles.resolve(it).profile }
        val features = GuestFeatures.forSystem(patchProfile, image.id)
        if (newLook) {
            bindAction(result, report, maintenance, renderSystemPage(column, result, currentFacts, report, maintenance, patchProfile, features))
            return
        }
        if (features.isNotEmpty()) {
            PrebootCards.row(PrebootCards.section(column), getString(R.string.system_features), chevron = true) {
                showGuestFeatureFlags(this, image.id, features)
            }
        }
        // The 20dp card gap below the busy card above (it sat glued to this one, 11-14).
        val checks = PrebootCards.section(column)
        checks.setPadding(dp(10), dp(10), dp(10), dp(10))
        val rootValue = if (preview) "KernelSU active" else currentFacts?.rootKind?.takeUnless { it == com.fahadali.oneos.core.model.RootKind.NONE }?.label?.let { getString(R.string.environment_active, it) }
            ?: getString(R.string.environment_no_root)
        val storageValue = if (preview) "51.2 GB free" else currentFacts?.storage?.let { getString(R.string.environment_free, Units.bytes(it.freeBytes)) } ?: getString(R.string.environment_unknown)
        val batteryValue = if (preview) "98% Charging · 28°C" else currentFacts?.battery?.let {
            "${it.levelPercent}%" + (if (it.charging) getString(R.string.env_battery_charging) else "") + (it.temperatureC?.let { t -> " · ${t.toInt()}°C" } ?: "")
        } ?: getString(R.string.environment_unknown)
        val lockValue = if (preview) getString(R.string.environment_lock_off) else getString(when (currentFacts?.screenLockSet) {
            false -> R.string.environment_lock_off
            true -> R.string.environment_lock_on
            null -> R.string.environment_unknown
        })
        val tileReport = report ?: if (!preview && result != null && currentFacts != null)
            StageCheck.gates(this, result, GatePhase.SWITCH, screenLock = currentFacts.screenLockSet, facts = currentFacts) else null
        fun tileLevel(id: String): Level = when {
            preview -> Level.OK
            StageCheck.state.busy -> Level.INFO
            StageCheck.state.failure?.id == id -> StageCheck.state.failure!!.level
            StageCheck.state.phase == StageCheck.Phase.DONE -> tileReport?.find(id)?.level ?: Level.INFO
            else -> Level.INFO
        }
        val tileGates = listOf(
            com.fahadali.oneos.core.model.SwitchGates.ID_ROOT,
            com.fahadali.oneos.core.model.SwitchGates.ID_SPACE,
            com.fahadali.oneos.core.model.SwitchGates.ID_BATTERY,
            com.fahadali.oneos.core.model.SwitchGates.ID_SCREEN_LOCK,
        )
        val tiles = listOf(
            Triple(Icons.drawable.ic_oui_security, getString(R.string.environment_root), rootValue),
            Triple(Icons.drawable.ic_oui_manage_storage, getString(R.string.environment_storage), storageValue),
            Triple(Icons.drawable.ic_oui_battery_filled, getString(R.string.environment_battery), batteryValue),
            Triple(Icons.drawable.ic_oui_page_lock, getString(R.string.environment_lock), lockValue),
        )
        tiles.chunked(2).forEachIndexed { rowIndex, values ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            checks.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (rowIndex > 0) topMargin = dp(10) })
            values.forEachIndexed { index, tile ->
                val surface = RoundedLinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    val level = tileLevel(tileGates[rowIndex * 2 + index])
                    val neutral = getColor(R.color.oneos_check_surface)
                    setBackgroundColor(if (level != Level.WARN && level != Level.BLOCK) neutral else
                        androidx.core.graphics.ColorUtils.blendARGB(neutral, Cards.levelColor(this@EnvironmentActivity, level), .16f))
                    roundedCorners = androidx.appcompat.util.SeslRoundedCorner.ROUNDED_CORNER_NONE
                    fillHorizontalPadding = false
                    val innerRadius = (resources.getDimension(androidx.appcompat.R.dimen.sesl_rounded_corner_radius) - dp(10)).coerceAtLeast(0f)
                    // Use SESL's own smooth-corner geometry at the inset radius, under the One UI theme.
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setPath(androidx.appcompat.util.SeslRoundedCorner.getSmoothCornerRectPath(
                                innerRadius, 0f, 0f, view.width.toFloat(), view.height.toFloat()))
                        }
                    }
                    clipToOutline = true
                }
                row.addView(surface, LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(10) })
                val content = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = dp(85)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    contentDescription = "${tile.second}: ${tile.third}"
                }
                content.addView(android.widget.ImageView(this).apply {
                    setImageResource(tile.first)
                    imageTintList = ColorStateList.valueOf(getColor(R.color.oneos_icon))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(14) })
                val labels = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
                labels.addView(TextView(this).apply {
                    text = tile.second; textSize = 18f; includeFontPadding = false
                })
                labels.addView(TextView(this).apply {
                    text = tile.third; textSize = 14f; includeFontPadding = false
                    setTextColor(getColor(R.color.preboot_secondary))
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
                content.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                surface.addView(content, LinearLayout.LayoutParams(-1, -2))
            }
        }
        // The OneOS fixes for this system (12-20, owner: fixes belong with the system; collapsible, one entry per fix).
        fixesSection(column, fixCards(patchProfile, report), systemPage = false)
        if (!preview && patchProfile != null) {
            val key = "${patchProfile.id}:${image.id}"
            if (patchDiscoveryKey != key) {
                patchDiscoveryKey = key
                val selectedImage = image.id
                io.execute {
                    PatchChannels.discover(this, patchProfile.id, selectedImage)
                    runOnUiThread { if (!isDestroyed && image.id == selectedImage) render() }
                }
            }
        }
        val patchSources = patchProfile?.let { PatchChannels.sources(this, it.id, image.id) }.orEmpty()
        if (!preview && patchProfile != null && patchSources.isNotEmpty()) {
            val heading = getString(R.string.patch_channel_title, patchProfile.label.removePrefix("Galaxy "))
            val patches = PrebootCards.section(column, getString(R.string.env_patches))
            val source = PatchChannels.selected(this, patchProfile.id, image.id)
            val idle = !patchBusy && !Readiness.anyBusy() && !StageCheck.state.busy
            fun label(choice: com.fahadali.oneos.core.model.PatchSource) = if (choice.stable) getString(R.string.patch_channel_stable) else choice.label
            PrebootCards.row(patches, "${label(source)} · ${patchProfile.label.removePrefix("Galaxy ")}",
                getString(if (patchBusy) R.string.patch_channel_checking else R.string.patch_channel_summary), chevron = true, enabled = idle) {
                AlertDialog.Builder(this).setTitle(heading)
                    .setSingleChoiceItems(patchSources.map { label(it) }.toTypedArray(), patchSources.indexOfFirst { it.id == source.id }) { dialog, which ->
                        dialog.dismiss(); choosePatches(patchSources[which].id)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            PrebootCards.row(patches, getString(R.string.patch_channel_refresh),
                PatchChannels.setFor(patchProfile.id, image.id)?.let { set ->
                    if (!source.stable) runCatching { PatchChannels.snapshot(this, set, patchProfile.id)?.revision }.getOrNull()
                    else getString(R.string.patch_channel_stable_version, PatchChannels.stableVersion(this))
                }, chevron = true, enabled = idle) { checkPatches() }
        }
        if (maintenance != null) {
            PrebootCards.row(PrebootCards.section(column), maintenance.title, maintenance.line)
        }
        val root = PrebootCards.section(column, getString(R.string.env_root_section))
        val guest = rootState ?: GuestRuntimeStore.State(image.id)
        val rootIdle = !preview && !rootBusy && !Readiness.anyBusy() && !StageCheck.state.busy
        CardRows.toggle(root, getString(R.string.env_enable_guest_runtime), when {
            rootBusy -> getString(R.string.env_reading_guest_root)
            guest.error != null -> guest.error
            !guest.ready -> getString(R.string.env_update_for_root)
            else -> null
        }, guest.enabled, enabled = rootIdle && guest.ready) { enabled ->
            changeRoot { done -> GuestRuntimeStore.setEnabled(this, image.id, enabled, done) }
        }.apply {
            minimumHeight = dp(52)
            (this as dev.oneuiproject.oneui.widget.SwitchItemView).separateSwitch = true
        }
        PrebootCards.row(root, getString(R.string.guest_root_shared_kernel_title),
            getString(R.string.guest_root_shared_kernel_summary))
        PrebootCards.row(root, getString(R.string.env_xposed_framework), guest.providerName(), chevron = true, enabled = rootIdle && guest.ready) {
            val providers = listOf("zygisk_vector") + guest.modules.filter { it.framework != null }.map { it.id }.filter { it != "zygisk_vector" }
            val names = providers.map { guest.providerName(it) } + getString(R.string.env_import_framework)
            AlertDialog.Builder(this).setTitle(getString(R.string.env_xposed_framework))
                .setSingleChoiceItems(names.toTypedArray(), providers.indexOf(guest.selected)) { dialog, which ->
                    dialog.dismiss()
                    if (which == providers.size) startActivity(Intent(this, GuestRuntimeActivity::class.java)
                        .putExtra("image", image.id).putExtra("import_framework", true))
                    else changeRoot { done -> GuestRuntimeStore.select(this, image.id, providers[which], done) }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        PrebootCards.row(root, getString(R.string.guest_modules_manage), chevron = true, enabled = !rootBusy) {
            startActivity(Intent(this, GuestRuntimeActivity::class.java).putExtra("image", image.id))
        }
        // Bring apps lives on each system's page, like Root (owner, 11-10); its screen says so when another system is set up now.
        val apps = PrebootCards.section(column, getString(R.string.environment_apps))
        PrebootCards.row(apps, getString(R.string.bring_title),
            getString(R.string.environment_bring_summary), chevron = true, enabled = !preview) {
            startActivity(BringAppsActivity.intent(this, image))
        }
        // Debloat (0.5.32): the apps this system starts without; only systems the research lists cover.
        if (com.fahadali.oneos.session.Debloater.apps(this, image.id).isNotEmpty()) {
            val left = com.fahadali.oneos.session.Debloater.hidden(this, image.id).size
            PrebootCards.row(apps, getString(R.string.debloat_title),
                if (left > 0) resources.getQuantityString(R.plurals.environment_debloat_summary_n, left, left)
                else getString(R.string.environment_debloat_summary), chevron = true, enabled = !preview) {
                startActivity(DebloatActivity.intent(this, image))
            }
        }
        PrebootCards.row(PrebootCards.section(column), getString(R.string.environment_report), chevron = true) {
            if (preview) AlertDialog.Builder(this).setTitle(R.string.environment_report).setMessage(R.string.environment_preview).setPositiveButton(android.R.string.ok, null).show()
            else FixActions.run(this, FixAction.SEND_REPORT, image)
        }
        // Apps OneOS turned off because their kernel tool stopped a switch (0.5.10): turn each back on here.
        val toolApps = if (preview) emptyList() else com.fahadali.oneos.session.ToolApps.turnedOff(this)
        if (toolApps.isNotEmpty()) {
            val tools = PrebootCards.section(column, getString(R.string.tool_app_section))
            for (pkg in toolApps) {
                PrebootCards.row(tools, getString(R.string.tool_app_on_title, pkg), getString(R.string.tool_app_on_summary),
                    chevron = true, enabled = !com.fahadali.oneos.session.ToolApps.state.busy) {
                    AlertDialog.Builder(this).setMessage(getString(R.string.tool_app_on_confirm, pkg))
                        .setPositiveButton(R.string.tool_app_on_run) { _, _ -> com.fahadali.oneos.session.ToolApps.turnOn(this, pkg) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        }
        // Manage (0.5.09): Start fresh and Remove, for the system set up now.
        val ours = result?.status?.takeIf { it.ours }?.marker?.imageId == image.id
        if (!preview && (ours || maintenance != null)) {
            val manage = PrebootCards.section(column, getString(R.string.manage_section, image.name))
            val canManage = SystemManage.canRun() && !patchBusy && !rootBusy
            PrebootCards.row(manage, getString(R.string.manage_start_fresh), getString(R.string.manage_start_fresh_summary), chevron = true, enabled = canManage) {
                SystemManage.confirmStartFresh(this, image)
            }
            PrebootCards.row(manage, getString(R.string.manage_remove, image.name), getString(R.string.manage_remove_summary), chevron = true, enabled = canManage) {
                SystemManage.confirmRemove(this, image) { if (it.systemRemoved) catalogue() }
            }
        }
        // A OneOS fix waiting for this system is no block (12-20): Boot adds it (LaunchJob, HotfixStart).
        val blocked = report?.let(HotfixStart::otherBlock)
        // What stops the switch, in plain words: the button below offers its fix instead of a Boot that only
        // re-ran the check (0.4.43, UX audit).
        var blockPlain: com.fahadali.oneos.core.model.PlainMessage? = null
        if (!preview && report != null && blocked != null && currentFacts != null &&
            (maintenance == null || blocked.finding.reason != report.find(com.fahadali.oneos.core.model.SwitchGates.ID_IMAGE)?.finding?.reason)) {
            val plain = Plain.of(blocked.finding, report, currentFacts)
            // An update in progress keeps its own button, except for the restore after a force
            // restart: that gate blocks the update too, so its button is "Restore now" (11-08).
            if (maintenance == null || plain.action == FixAction.RESTORE) blockPlain = plain
            PrebootCards.row(PrebootCards.section(column), plain.title, plain.line, chevron = true) {
                FixActions.run(this, plain.action, image)
            }
        } else if (!preview && !StageCheck.state.busy && StageCheck.state.failure != null) {
            val message = Plain.of(StageCheck.state.failure!!, image, null).line
            CardRows.text(PrebootCards.section(column), message, R.style.OneOS_Text_Caption, inList = true).apply {
                setPaddingRelative(paddingStart, dp(12), paddingEnd, dp(12))
            }
        }
        bindAction(result, report, maintenance, blockPlain)
    }

    /** The fixed action under the page: Boot, Update, the blocking check's fix, or the spinner while a job runs. */
    private fun bindAction(result: StageCheck.Result?, report: com.fahadali.oneos.core.model.GateReport?,
        maintenance: com.fahadali.oneos.core.model.PlainMessage?, blockPlain: com.fahadali.oneos.core.model.PlainMessage?) {
        // Any job (0.4.38: the log collection after a return can run for minutes) shows the spinner,
        // not a button whose tap readyToBoot() then ignores.
        val checking = !preview && (patchBusy || StageCheck.state.busy || StageCheck.state.phase == StageCheck.Phase.IDLE ||
            (StageCheck.state.phase != StageCheck.Phase.FAILED && report == null) ||
            Readiness.anyBusy() || com.fahadali.oneos.session.RemoveJob.state.busy)
        findViewById<View>(R.id.environment_action_spinner).visibility = if (checking) View.VISIBLE else View.GONE
        fun readyToBoot(): Boolean = preview || (!patchBusy && StageCheck.state.phase == StageCheck.Phase.DONE &&
            StageCheck.state.result === result && result != null && result.ageMs <= Readiness.CHECK_AGE_MS &&
            report != null && (report.image?.id == image.id || (maintenance != null && ImageMaintenance.identifiedImage(result)?.id == image.id)) &&
            (maintenance != null || HotfixStart.path(report) != HotfixStart.Path.BLOCKED) && !Readiness.anyBusy() &&
            !com.fahadali.oneos.session.RemoveJob.state.busy)
        window.decorView.removeCallbacks(recheck)
        if (!preview && !checking && result != null && StageCheck.state.phase == StageCheck.Phase.DONE)
            window.decorView.postDelayed(recheck, (Readiness.CHECK_AGE_MS - result.ageMs).coerceAtLeast(0L) + 500L)
        findViewById<Button>(R.id.environment_boot).apply {
            val fix = blockPlain?.takeIf { !checking }
            // The restore after a force restart comes before an interrupted update's retry,
            // which the same restore gate would only block again (11-08 reports).
            val restoreFirst = fix?.action == FixAction.RESTORE
            text = if (result?.status?.pendingUpdate != null && maintenance != null && !restoreFirst) getString(R.string.retry_update)
                else if (fix != null) fix.actionLabel ?: getString(R.string.environment_what_stops)
                else getString(if (maintenance != null) R.string.environment_update else R.string.environment_boot, image.name)
            // Tappable whenever no check runs: a tap on a check that ran out starts a fresh one (below).
            // Disabled, an expired check left the button dead until the screen was left (0.4.38, F8U).
            isEnabled = !checking
            // Preserve the native button's text measurement while replacing its label
            // visually with the centred SESL spinner during the read-only check.
            setTextColor(if (checking) ColorStateList.valueOf(Color.TRANSPARENT) else actionTextColors)
            contentDescription = if (checking) getString(R.string.environment_checking) else text
            setOnClickListener {
                if (fix != null) {
                    if (fix.actionLabel == null || fix.action == com.fahadali.oneos.core.model.FixAction.NONE ||
                        fix.action == com.fahadali.oneos.core.model.FixAction.ACKNOWLEDGE
                    ) {
                        androidx.appcompat.app.AlertDialog.Builder(this@EnvironmentActivity).setTitle(fix.title).setMessage(fix.line)
                            .setPositiveButton(android.R.string.ok, null).show()
                    } else {
                        FixActions.run(this@EnvironmentActivity, fix.action, image)
                    }
                    return@setOnClickListener
                }
                if (!readyToBoot()) {
                    Readiness.tick(this@EnvironmentActivity)
                    render()
                    return@setOnClickListener
                }
                if (maintenance != null) {
                    FixActions.run(this@EnvironmentActivity, maintenance.action, image)
                    return@setOnClickListener
                }
                if (preview) ArtworkTransitions.start(this@EnvironmentActivity,
                    BootProgressActivity.intent(this@EnvironmentActivity, image, true), findViewById(R.id.environment_artwork))
                else SwitchConfirm.show(this@EnvironmentActivity)
            }
        }
    }
    /**
     * New look (wr3cckl3ss): one card with a readiness summary and the four checks in a row, then every setting as
     * a tile in a three-column grid. Same actions as the classic page; guest root asks before it turns on.
     * Returns the blocking check's plain message for the fixed action, as the classic page does.
     */
    private fun renderSystemPage(column: LinearLayout, result: StageCheck.Result?, currentFacts: DeviceFacts?,
        report: com.fahadali.oneos.core.model.GateReport?, maintenance: com.fahadali.oneos.core.model.PlainMessage?,
        patchProfile: com.fahadali.oneos.core.model.PhoneProfile?, features: List<GuestFeatures.Flag>): com.fahadali.oneos.core.model.PlainMessage? {
        val rootValue = if (preview) "KernelSU active" else currentFacts?.rootKind?.takeUnless { it == com.fahadali.oneos.core.model.RootKind.NONE }?.label?.let { getString(R.string.environment_active, it) }
            ?: getString(R.string.environment_no_root)
        val storageValue = if (preview) "51.2 GB free" else currentFacts?.storage?.let { getString(R.string.environment_free, Units.bytes(it.freeBytes)) } ?: getString(R.string.environment_unknown)
        val batteryValue = if (preview) "98% · Charging · 28°C" else currentFacts?.battery?.let {
            "${it.levelPercent}%" + (if (it.charging) getString(R.string.env_battery_charging) else "") + (it.temperatureC?.let { t -> " · ${t.toInt()}°C" } ?: "")
        } ?: getString(R.string.environment_unknown)
        val lockValue = if (preview) getString(R.string.environment_lock_off) else getString(when (currentFacts?.screenLockSet) {
            false -> R.string.environment_lock_off
            true -> R.string.environment_lock_on
            null -> R.string.environment_unknown
        })
        val tileReport = report ?: if (!preview && result != null && currentFacts != null)
            StageCheck.gates(this, result, GatePhase.SWITCH, screenLock = currentFacts.screenLockSet, facts = currentFacts) else null
        fun tileLevel(id: String): Level = when {
            preview -> Level.OK
            StageCheck.state.busy -> Level.INFO
            StageCheck.state.failure?.id == id -> StageCheck.state.failure!!.level
            StageCheck.state.phase == StageCheck.Phase.DONE -> tileReport?.find(id)?.level ?: Level.INFO
            else -> Level.INFO
        }
        val tileGates = listOf(
            com.fahadali.oneos.core.model.SwitchGates.ID_ROOT,
            com.fahadali.oneos.core.model.SwitchGates.ID_SPACE,
            com.fahadali.oneos.core.model.SwitchGates.ID_BATTERY,
            com.fahadali.oneos.core.model.SwitchGates.ID_SCREEN_LOCK,
        )
        val tiles = listOf(
            Triple(Icons.drawable.ic_oui_security, getString(R.string.environment_root), rootValue),
            Triple(Icons.drawable.ic_oui_manage_storage, getString(R.string.environment_storage), storageValue),
            Triple(Icons.drawable.ic_oui_battery_filled, getString(R.string.environment_battery), batteryValue),
            Triple(Icons.drawable.ic_oui_page_lock, getString(R.string.environment_lock), lockValue),
        )
        val levels = tileGates.map(::tileLevel)
        val passed = levels.count { it == Level.OK }
        val blocked = report?.let(HotfixStart::otherBlock)
        // What stops the switch, in plain words: the button below offers its fix instead of a Boot that only
        // re-ran the check (0.4.43, UX audit). 0.5.58: it is the summary's line, and a tap on the summary runs it.
        var blockPlain: com.fahadali.oneos.core.model.PlainMessage? = null
        var blockedRow: com.fahadali.oneos.core.model.PlainMessage? = null
        if (!preview && report != null && blocked != null && currentFacts != null &&
            (maintenance == null || blocked.finding.reason != report.find(com.fahadali.oneos.core.model.SwitchGates.ID_IMAGE)?.finding?.reason)) {
            val plain = Plain.of(blocked.finding, report, currentFacts)
            // An update in progress keeps its own button, except for the restore after a force
            // restart: that gate blocks the update too, so its button is "Restore now" (11-08).
            if (maintenance == null || plain.action == FixAction.RESTORE) blockPlain = plain
            blockedRow = plain
        }
        val failureLine = if (!preview && blockedRow == null && !StageCheck.state.busy && StageCheck.state.failure != null)
            Plain.of(StageCheck.state.failure!!, image, null).line else null
        val checkingNow = !preview && (patchBusy || StageCheck.state.busy || StageCheck.state.phase == StageCheck.Phase.IDLE ||
            (StageCheck.state.phase != StageCheck.Phase.FAILED && report == null) ||
            Readiness.anyBusy() || com.fahadali.oneos.session.RemoveJob.state.busy)
        val status = when {
            preview -> SystemPage.Status.READY
            checkingNow -> SystemPage.Status.CHECKING
            maintenance != null -> SystemPage.Status.UPDATE
            blockedRow != null || StageCheck.state.failure?.level == Level.BLOCK -> SystemPage.Status.BLOCKED
            levels.any { it == Level.WARN } || failureLine != null -> SystemPage.Status.ATTENTION
            else -> SystemPage.Status.READY
        }

        // 0.5.58 (owner: no scrolling, everything in front of you): one card with the summary and the four checks
        // in a row, then every setting as a tile in a grid.
        // A check with a problem opens its fix, as the summary does (0.5.58: the Screen lock tile did nothing).
        fun fixFor(index: Int): (() -> Unit)? {
            if (preview || levels[index] != Level.WARN && levels[index] != Level.BLOCK) return null
            val gates = tileReport ?: return null
            val gate = gates.find(tileGates[index]) ?: return null
            val facts = currentFacts ?: return null
            val plain = Plain.of(gate.finding, gates, facts)
            return {
                if (plain.actionLabel == null || plain.action == FixAction.NONE || plain.action == FixAction.ACKNOWLEDGE)
                    AlertDialog.Builder(this).setTitle(plain.title).setMessage(plain.line).setPositiveButton(android.R.string.ok, null).show()
                else FixActions.run(this, plain.action, image)
            }
        }
        val firstFix = levels.indices.firstNotNullOfOrNull { fixFor(it) }
        val checks = PrebootCards.section(column)
        checks.setPadding(dp(10), dp(10), dp(10), dp(10))
        SystemPage.status(checks, status,
            title = when (status) {
                SystemPage.Status.READY -> getString(R.string.system_page_ready)
                SystemPage.Status.CHECKING -> getString(R.string.system_page_checking)
                SystemPage.Status.UPDATE -> maintenance?.title ?: getString(R.string.system_page_update)
                SystemPage.Status.BLOCKED -> blockedRow?.title ?: getString(R.string.system_page_blocked)
                SystemPage.Status.ATTENTION -> getString(R.string.system_page_attention)
            },
            line = when (status) {
                SystemPage.Status.READY -> getString(R.string.system_page_ready_line, passed, tileGates.size)
                SystemPage.Status.CHECKING -> getString(R.string.system_page_checking_line)
                SystemPage.Status.UPDATE -> maintenance?.line
                else -> blockedRow?.line ?: failureLine
                    ?: tiles.withIndex().firstOrNull { levels[it.index] == Level.WARN || levels[it.index] == Level.BLOCK }?.value?.let { "${it.second}: ${it.third}" }
            },
            passed = passed, total = tileGates.size,
            onClick = blockedRow?.let { plain -> { FixActions.run(this, plain.action, image); Unit } } ?: firstFix)
        val checkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        checks.addView(checkRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        tiles.forEachIndexed { index, tile ->
            checkRow.addView(SystemPage.check(this, tile.first, tile.second, tile.third, levels[index], fixFor(index)),
                LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(6) })
        }
        // The OneOS fixes for this system (12-20): collapsed to one line; open, a note per fix with Try again when one was turned off.
        fixesSection(column, fixCards(patchProfile, report), systemPage = true)

        if (!preview && patchProfile != null) {
            val key = "${patchProfile.id}:${image.id}"
            if (patchDiscoveryKey != key) {
                patchDiscoveryKey = key
                val selectedImage = image.id
                io.execute {
                    PatchChannels.discover(this, patchProfile.id, selectedImage)
                    runOnUiThread { if (!isDestroyed && image.id == selectedImage) render() }
                }
            }
        }
        val grid = SystemPage.Grid(column)
        val system = getColor(R.color.oneos_primary_text)
        val rootColor = getColor(R.color.oneos_purple_text)
        val appsColor = getColor(R.color.oneos_ok)
        val danger = getColor(R.color.oneos_block)
        val patchSources = patchProfile?.let { PatchChannels.sources(this, it.id, image.id) }.orEmpty()
        if (!preview && patchProfile != null && patchSources.isNotEmpty()) {
            val heading = getString(R.string.patch_channel_title, patchProfile.label.removePrefix("Galaxy "))
            val source = PatchChannels.selected(this, patchProfile.id, image.id)
            val idle = !patchBusy && !Readiness.anyBusy() && !StageCheck.state.busy
            fun label(choice: com.fahadali.oneos.core.model.PatchSource) = if (choice.stable) getString(R.string.patch_channel_stable) else choice.label
            grid.add(Icons.drawable.ic_oui_tool_outline, system, getString(R.string.system_page_patches),
                if (patchBusy) getString(R.string.patch_channel_checking) else label(source), enabled = idle) {
                AlertDialog.Builder(this).setTitle(heading)
                    .setSingleChoiceItems(patchSources.map { label(it) }.toTypedArray(), patchSources.indexOfFirst { it.id == source.id }) { dialog, which ->
                        dialog.dismiss(); choosePatches(patchSources[which].id)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            grid.add(Icons.drawable.ic_oui_refresh, system, getString(R.string.system_page_patch_updates),
                PatchChannels.setFor(patchProfile.id, image.id)?.let { set ->
                    if (!source.stable) runCatching { PatchChannels.snapshot(this, set, patchProfile.id)?.revision }.getOrNull()
                    else getString(R.string.patch_channel_stable_version, PatchChannels.stableVersion(this))
                }, enabled = idle) { checkPatches() }
        }
        if (features.isNotEmpty()) {
            grid.add(Icons.drawable.ic_oui_labs_outline, system, getString(R.string.system_features), null) {
                showGuestFeatureFlags(this, image.id, features)
            }
        }
        val guest = rootState ?: GuestRuntimeStore.State(image.id)
        val rootIdle = !preview && !rootBusy && !Readiness.anyBusy() && !StageCheck.state.busy
        // Guest root as a tile: a tap turns it on (after saying what it means, which was a note on the page) or off.
        grid.add(Icons.drawable.ic_oui_privacy, rootColor, getString(R.string.system_page_guest_root), when {
            rootBusy -> getString(R.string.system_page_reading)
            guest.error != null -> guest.error
            !guest.ready -> getString(R.string.system_page_needs_update)
            guest.enabled -> getString(R.string.system_page_on)
            else -> getString(R.string.system_page_off)
        }, enabled = rootIdle && guest.ready, active = guest.enabled) {
            if (guest.enabled) changeRoot { done -> GuestRuntimeStore.setEnabled(this, image.id, false, done) }
            else AlertDialog.Builder(this).setTitle(R.string.guest_root_shared_kernel_title)
                .setMessage(R.string.guest_root_shared_kernel_summary)
                .setPositiveButton(R.string.system_page_turn_on) { _, _ -> changeRoot { done -> GuestRuntimeStore.setEnabled(this, image.id, true, done) } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        grid.add(Icons.drawable.ic_oui_security_outline, rootColor, getString(R.string.env_xposed), guest.providerName(), enabled = rootIdle && guest.ready) {
            val providers = listOf("zygisk_vector") + guest.modules.filter { it.framework != null }.map { it.id }.filter { it != "zygisk_vector" }
            val names = providers.map { guest.providerName(it) } + getString(R.string.env_import_framework)
            AlertDialog.Builder(this).setTitle(getString(R.string.env_xposed_framework))
                .setSingleChoiceItems(names.toTypedArray(), providers.indexOf(guest.selected)) { dialog, which ->
                    dialog.dismiss()
                    if (which == providers.size) startActivity(Intent(this, GuestRuntimeActivity::class.java)
                        .putExtra("image", image.id).putExtra("import_framework", true))
                    else changeRoot { done -> GuestRuntimeStore.select(this, image.id, providers[which], done) }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        grid.add(Icons.drawable.ic_oui_folder_outline, rootColor, getString(R.string.system_page_modules), null, enabled = !rootBusy) {
            startActivity(Intent(this, GuestRuntimeActivity::class.java).putExtra("image", image.id))
        }
        // Bring apps lives on each system's page, like Root (owner, 11-10); its screen says so when another system is set up now.
        grid.add(Icons.drawable.ic_oui_phone_outline, appsColor, getString(R.string.bring_title), getString(R.string.system_page_bring_line), enabled = !preview) {
            startActivity(BringAppsActivity.intent(this, image))
        }
        // Debloat (0.5.32): the apps this system starts without; only systems the research lists cover.
        if (com.fahadali.oneos.session.Debloater.apps(this, image.id).isNotEmpty()) {
            val left = com.fahadali.oneos.session.Debloater.hidden(this, image.id).size
            grid.add(Icons.drawable.ic_oui_delete_outline, appsColor, getString(R.string.debloat_title),
                if (left > 0) resources.getQuantityString(R.plurals.environment_debloat_summary_n, left, left) else null, enabled = !preview) {
                startActivity(DebloatActivity.intent(this, image))
            }
        }
        // Apps OneOS turned off because their kernel tool stopped a switch (0.5.10): turn each back on here.
        val toolApps = if (preview) emptyList() else com.fahadali.oneos.session.ToolApps.turnedOff(this)
        for (pkg in toolApps) {
            grid.add(Icons.drawable.ic_oui_power, getColor(R.color.oneos_warn), getString(R.string.tool_app_on_title, pkg), null,
                enabled = !com.fahadali.oneos.session.ToolApps.state.busy) {
                AlertDialog.Builder(this).setMessage(getString(R.string.tool_app_on_confirm, pkg))
                    .setPositiveButton(R.string.tool_app_on_run) { _, _ -> com.fahadali.oneos.session.ToolApps.turnOn(this, pkg) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }
        grid.add(Icons.drawable.ic_oui_report, system, getString(R.string.system_page_report), null) {
            if (preview) AlertDialog.Builder(this).setTitle(R.string.environment_report).setMessage(R.string.environment_preview).setPositiveButton(android.R.string.ok, null).show()
            else FixActions.run(this, FixAction.SEND_REPORT, image)
        }
        // Manage (0.5.09): Start fresh and Remove, for the system set up now; Remove in red.
        val ours = result?.status?.takeIf { it.ours }?.marker?.imageId == image.id
        if (!preview && (ours || maintenance != null)) {
            val canManage = SystemManage.canRun() && !patchBusy && !rootBusy
            grid.add(Icons.drawable.ic_oui_restart, getColor(R.color.oneos_warn), getString(R.string.manage_start_fresh), null, enabled = canManage) {
                SystemManage.confirmStartFresh(this, image)
            }
            grid.add(Icons.drawable.ic_oui_delete_outline, danger, getString(R.string.system_page_remove), null, enabled = canManage, danger = true) {
                SystemManage.confirmRemove(this, image) { if (it.systemRemoved) catalogue() }
            }
        }
        grid.finish()
        return blockPlain
    }

    /** New look: a banner, not a poster, so the whole page fits; the fixed action full width like Stop setup. */
    private fun newLookLayout() {
        (findViewById<View>(R.id.environment_artwork).parent as View).let { it.layoutParams = it.layoutParams.apply { height = dp(168) } }
        findViewById<View>(R.id.environment_cards).let { v ->
            v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply { topMargin = dp(10) }
        }
        findViewById<Button>(R.id.environment_boot).apply {
            (parent as View).let { it.layoutParams = it.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT } }
            layoutParams = layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }

    private fun changeRoot(action: ((GuestRuntimeStore.State) -> Unit) -> Unit) {
        if (rootBusy) return
        rootBusy = true; render()
        action { next ->
            if (!isDestroyed) {
                rootBusy = false
                if (next.error == null) rootState = next
                else AlertDialog.Builder(this).setTitle(getString(R.string.env_guest_root_title)).setMessage(next.error).setPositiveButton(android.R.string.ok, null).show()
                render()
            }
        }
    }
    /**
     * The fixes for this system, worked out off the main thread (HotfixStore.cardsFor hashes asset lists) and kept
     * until something they depend on changes: the phone, the system, whether its start adds a fix, or the fixes.
     */
    private fun fixCards(profile: com.fahadali.oneos.core.model.PhoneProfile?, report: com.fahadali.oneos.core.model.GateReport?): List<HotfixCard> {
        if (preview || profile == null) return emptyList()
        val set = profile.choice(image.id)?.packageSetId?.let(com.fahadali.oneos.core.model.PackageSets::byId) ?: return emptyList()
        val pending = report != null && report.image?.id == image.id &&
            report.find(com.fahadali.oneos.core.model.SwitchGates.ID_IMAGE)?.finding?.reason == com.fahadali.oneos.core.model.SwitchGates.R_IMAGE_FIX_READY
        val key = "${profile.id}:${image.id}:$pending:${HotfixStore.cardKey(this)}"
        if (key != fixCardKey) {
            fixCardKey = key
            val selected = image.id
            val app = applicationContext
            io.execute {
                val cards = HotfixStore.cardsFor(app, profile.id, set, pending)
                runOnUiThread {
                    if (!isDestroyed && image.id == selected && fixCardKey == key && cards != fixList) { fixList = cards; render() }
                }
            }
        }
        return fixList
    }

    /**
     * The "OneOS fixes" section (owner 12-20: it opens and closes, since a system will have more than one fix): a
     * header row with what needs attention (or how many are included) and a chevron, collapsed at first; open, one
     * entry per fix. [systemPage]: the new look's tinted notes; else the classic look's rows. Open or closed is kept
     * per system while the app runs ([openFixes]).
     */
    private fun fixesSection(column: LinearLayout, cards: List<HotfixCard>, systemPage: Boolean) {
        val summary = HotfixCards.summary(cards) ?: return
        val open = image.id in openFixes
        val card = PrebootCards.section(column)
        val (icon, color) = when (summary.kind) {
            HotfixSummary.Kind.TURNED_OFF, HotfixSummary.Kind.CHECK_FAILED ->
                Icons.drawable.ic_oui_info_outline to getColor(R.color.oneos_warn)
            HotfixSummary.Kind.AT_NEXT_START -> Icons.drawable.ic_oui_refresh to getColor(R.color.oneos_primary_text)
            HotfixSummary.Kind.INCLUDED -> Icons.drawable.ic_oui_tool_outline to getColor(R.color.oneos_ok)
        }
        val line = when (summary.kind) {
            HotfixSummary.Kind.TURNED_OFF -> getString(R.string.hotfix_os_summary_turned_off)
            HotfixSummary.Kind.CHECK_FAILED -> getString(R.string.hotfix_os_summary_check_failed)
            HotfixSummary.Kind.AT_NEXT_START -> getString(R.string.hotfix_os_summary_next_start)
            HotfixSummary.Kind.INCLUDED ->
                resources.getQuantityString(R.plurals.hotfix_os_summary_included, summary.count, summary.count)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
        }
        val header = PrebootCards.row(card, getString(R.string.hotfix_os_section), line,
            icon = if (systemPage) icon else 0, iconColor = color) { row -> toggleFixes(column, row, body) }
        // A fix turned off is said in the warning colour, so it shows while the list is closed.
        if (summary.kind == HotfixSummary.Kind.TURNED_OFF || summary.kind == HotfixSummary.Kind.CHECK_FAILED) {
            (header as CardItemView).getSummaryView().setTextColor(color)
        }
        // TalkBack: a button that opens and closes the list, with its state (CardRows.expandable).
        header.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        CardRows.expandable(header, open)
        card.addView(body, LinearLayout.LayoutParams(-1, -2))
        val busy = Readiness.anyBusy()
        cards.forEachIndexed { index, c ->
            val title = getString(if (c.testing) R.string.hotfix_os_entry_testing else R.string.hotfix_os_entry, c.serial)
            val text = fixEntryText(c)
            if (systemPage) {
                val (entryIcon, entryColor) = when (c.state) {
                    HotfixCard.State.INCLUDED -> Icons.drawable.ic_oui_tool_outline to getColor(R.color.oneos_ok)
                    HotfixCard.State.AT_NEXT_START -> Icons.drawable.ic_oui_refresh to getColor(R.color.oneos_primary_text)
                    HotfixCard.State.TURNED_OFF -> Icons.drawable.ic_oui_info_outline to getColor(R.color.oneos_warn)
                }
                SystemPage.note(body, entryIcon, title, text, entryColor,
                    action = if (c.canRetry) getString(R.string.hotfix_os_try_again) else null,
                    onAction = if (c.canRetry && !busy) { { tryFixAgain(c) } } else null)
            } else {
                val row = PrebootCards.row(body, title, text)
                // The first entry sits in the list under the header, so it gets the divider a row there would have.
                if (index == 0) (row as CardItemView).showTopDivider = true
                if (c.canRetry) {
                    PrebootCards.row(body, getString(R.string.hotfix_os_try_again), chevron = true, enabled = !busy) { tryFixAgain(c) }
                }
            }
        }
    }

    /** Opens or closes the fixes under [header] in place (a short animation), and keeps that for this system. */
    private fun toggleFixes(column: LinearLayout, header: View, body: View) {
        val open = body.visibility != View.VISIBLE
        if (open) openFixes += image.id else openFixes -= image.id
        if (column.isLaidOut) android.transition.TransitionManager.beginDelayedTransition(column, android.transition.AutoTransition().apply { duration = 200L })
        body.visibility = if (open) View.VISIBLE else View.GONE
        CardRows.expandable(header, open)
    }

    /**
     * An entry's lines: the fix's notes made readable (never hashes or file names), the day it was issued and what it
     * touches, then its state.
     */
    private fun fixEntryText(c: HotfixCard): String {
        val notes = c.notes ?: getString(R.string.hotfix_os_notes_fallback)
        val touches = when {
            c.touches.size > 1 -> getString(R.string.hotfix_os_touches_both)
            HotfixCard.Touch.SCRIPTS in c.touches -> getString(R.string.hotfix_os_touches_scripts)
            HotfixCard.Touch.SYSTEM in c.touches -> getString(R.string.hotfix_os_touches_system)
            else -> null
        }
        val meta = listOfNotNull(c.issued?.let { getString(R.string.hotfix_os_issued, fixDay(it)) }, touches).joinToString(" · ")
        val state = when (c.state) {
            HotfixCard.State.INCLUDED -> getString(R.string.hotfix_os_state_included)
            HotfixCard.State.AT_NEXT_START -> getString(R.string.hotfix_os_state_next_start)
            HotfixCard.State.TURNED_OFF -> getString(if (c.checkFailed) R.string.hotfix_os_check_failed_line else R.string.hotfix_os_turned_off_line)
        }
        return listOf(notes, meta, state).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** A short date in the phone's language ("Dec 20, 2026", "20 дек. 2026 г.", "2026年12月20日"). */
    private fun fixDay(day: java.time.LocalDate): String {
        val locale = resources.configuration.locales[0]
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMd")
        return runCatching { java.time.format.DateTimeFormatter.ofPattern(pattern, locale).format(day) }.getOrDefault(day.toString())
    }

    /** Try again: the turned-off fix is used again from the next start (the page then says it is added then). */
    private fun tryFixAgain(c: HotfixCard) {
        if (Readiness.anyBusy()) return
        HotfixStore.tryAgain(this, c.retrySerials)
        android.widget.Toast.makeText(this, getString(R.string.hotfix_os_try_again_done, c.serial), android.widget.Toast.LENGTH_LONG).show()
        fixCardKey = null
        render()
    }

    private fun channelProfile() = (StageCheck.state.result?.facts ?: facts)?.let {
        com.fahadali.oneos.core.model.Profiles.resolve(it).profile
    }

    private fun checkPatches() {
        val profile = channelProfile() ?: return
        val source = PatchChannels.selected(this, profile.id, image.id)
        if (!source.stable) { choosePatches(source.id, showResult = true); return }
        if (patchBusy || Readiness.anyBusy()) return
        patchBusy = true; render()
        io.execute {
            val result = runCatching {
                PatchChannels.discover(this, profile.id, image.id)
                PatchChannels.stableRelease()
            }
            runOnUiThread {
                patchBusy = false
                if (!isDestroyed) {
                    val release = result.getOrNull()
                    val message = release?.let {
                        getString(if (it.versionCode > PatchChannels.stableCode(this)) R.string.patch_channel_stable_newer
                            else R.string.patch_channel_stable_current, it.versionName)
                    } ?: result.exceptionOrNull()?.message
                    AlertDialog.Builder(this).setTitle(if (result.isSuccess) R.string.patch_channel_refresh else R.string.patch_channel_failed)
                        .setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                    render()
                }
            }
        }
    }

    private fun choosePatches(sourceId: String, showResult: Boolean = false) {
        if (patchBusy || Readiness.anyBusy()) return
        patchBusy = true; render()
        val selectedImage = image.id
        val profile = channelProfile() ?: run { patchBusy = false; render(); return }
        io.execute {
            val result = runCatching {
                val set = PatchChannels.setFor(profile.id, selectedImage)!!
                val source = PatchChannels.sources(this, profile.id, selectedImage).first { it.id == sourceId }
                if (!source.stable) PatchChannels.refresh(this, set, profile.id, source.id)
                PatchChannels.select(this, profile.id, selectedImage, source.id)
            }
            runOnUiThread {
                patchBusy = false
                if (!isDestroyed) {
                    result.exceptionOrNull()?.let { error ->
                        AlertDialog.Builder(this).setTitle(R.string.patch_channel_failed).setMessage(error.message)
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                    if (showResult && result.isSuccess) android.widget.Toast.makeText(this, R.string.patch_channel_checked, android.widget.Toast.LENGTH_LONG).show()
                    StageCheck.start(this, StageCheck.Mode.FULL)
                    render()
                }
            }
        }
    }

    private fun environmentToolbar(): Toolbar =
        findViewById<dev.oneuiproject.oneui.layout.ToolbarLayout>(R.id.environment_toolbar_layout)?.toolbar
            ?: findViewById(R.id.environment_toolbar)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        /** The systems whose "OneOS fixes" section is open, while the app runs (collapsed again after a restart). */
        val openFixes = HashSet<String>()
    }
}
