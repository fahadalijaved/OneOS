package com.fahadali.oneos.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import com.fahadali.oneos.R
import com.fahadali.oneos.core.device.FactProbe
import com.fahadali.oneos.core.model.AndroidRelease
import com.fahadali.oneos.core.model.FixAction
import com.fahadali.oneos.core.model.ImageIdentifier
import com.fahadali.oneos.core.model.ImageIdentity
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.Level
import com.fahadali.oneos.core.model.PhoneProfile
import com.fahadali.oneos.core.model.Plain
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.session.OneiosDevices
import com.fahadali.oneos.core.model.Units
import com.fahadali.oneos.core.root.RootProbe
import com.fahadali.oneos.session.GuestFeatures
import com.fahadali.oneos.session.ImageFetcher
import com.fahadali.oneos.session.LaunchJob
import com.fahadali.oneos.session.LogJob
import com.fahadali.oneos.session.OldStagesJob
import com.fahadali.oneos.session.QuickSwitch
import com.fahadali.oneos.session.Readiness
import com.fahadali.oneos.session.PrepareJob
import com.fahadali.oneos.session.SessionPrefs
import com.fahadali.oneos.session.StageCheck
import java.util.concurrent.Executors
import dev.oneuiproject.oneui.R as OuiIcons

/** Figma's height-adaptive catalogue. File identity, setup jobs and launch gates retain their existing paths. */
open class SystemsActivity : ToolbarActivity() {
    // The bar shows the title only once the hero has scrolled away (setBarTitle).
    override val screenTitle: CharSequence get() = getString(R.string.app_name)

    override val layoutRes: Int get() = R.layout.activity_systems

    override fun createFragment(): Fragment = SystemsFragment()

    private lateinit var pick: ActivityResultLauncher<Unit>

    /** The system whose "I have the file" opened the picker (kept across recreation). */
    private var pickFor: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        pick = registerForActivityResult(SystemsNav.OpenGz()) { uri -> if (uri != null) picked(uri) }
        pickFor = savedInstanceState?.getString(KEY_PICK_FOR)
        super.onCreate(savedInstanceState)
        ArtworkTransitions.prepare(this)
        toolbarLayout.setAdaptiveMarginProvider(dev.oneuiproject.oneui.widget.AdaptiveCoordinatorLayout.MARGIN_PROVIDER_ZERO)
        toolbarLayout.setEdgeInsetHorizontal(0f)
        findViewById<dev.oneuiproject.oneui.widget.RoundedFrameLayout>(dev.oneuiproject.oneui.design.R.id.tbl_main_content).apply {
            roundedCorners = 0
            fillHorizontalPadding = false
        }
        findViewById<View>(dev.oneuiproject.oneui.design.R.id.tbl_bottom_corners).visibility = View.GONE
    }

    override fun onActivityReenter(resultCode: Int, data: Intent?) {
        super.onActivityReenter(resultCode, data)
        postponeEnterTransition()
        val root = findViewById<View>(R.id.fragment_container)
        root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                startPostponedEnterTransition()
                return true
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pickFor?.let { outState.putString(KEY_PICK_FOR, it) }
    }

    fun setBarTitle(text: CharSequence) {
        toolbarLayout.setTitle(text)
    }

    /** "I have the file" of [imageId] (null: whichever system it is). */
    fun choose(imageId: String?) {
        pickFor = imageId
        try {
            pick.launch(Unit)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.fix_no_app, Toast.LENGTH_LONG).show()
        }
    }

    /** The same as the OS image page: a persistable read grant, the name and size, the source = this file. */
    private fun picked(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        var name: String? = null
        var size: Long? = null
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    size = if (c.isNull(1)) null else c.getLong(1)
                }
            }
        }
        SessionPrefs.setPicked(this, uri, name, size)
        SessionPrefs.setSource(this, SessionPrefs.Source.GZ)
        (supportFragmentManager.findFragmentById(R.id.fragment_container) as? SystemsFragment)?.afterPick(pickFor)
    }

    private companion object {
        const val KEY_PICK_FOR = "pick_for"
    }
}

/** Navigation shared by Choose a system and Setting up. */
internal object SystemsNav {
    /** Back to Home (the instance already open, else a new one), closing the screens above it. */
    fun home(a: Activity, image: ImageRef? = null) {
        a.startActivity(Intent(a, MainActivity::class.java).putExtra("system_detail", true).putExtra("system_name", image?.name).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        a.finish()
    }

    fun progress(a: Activity) {
        a.startActivity(Intent(a, SetupProgressActivity::class.java))
    }

    /**
     * "Download" (0.5.41, owner: "SourceForge for many users is slow but app only takes us there"; "We have gofile
     * too"): the user picks the mirror, SourceForge (the image's own file, resumable), the Google Drive folder or
     * the gofile folder; the last pick is offered first next time.
     */
    fun download(a: Activity, image: ImageRef) {
        val prefs = a.getSharedPreferences("download_mirror", Context.MODE_PRIVATE)
        // 0.5.57: "Download in OneOS" first (fastest server, resume, checked file, straight into setup); the
        // browser links stay under it for Drive and gofile, which only a browser can use.
        val browser = listOfNotNull(
            Triple("sourceforge", a.getString(R.string.systems_browser_sourceforge), image.mirrorUrl),
            image.downloadUrl?.let { Triple("drive", a.getString(R.string.systems_browser_drive), it) },
            Triple("gofile", a.getString(R.string.systems_browser_gofile), Images.GOFILE_FOLDER_URL),
        )
        val last = prefs.getString("last", "sourceforge")
        val items = browser.sortedBy { if (it.first == last) 0 else 1 }
        // New look (wr3cckl3ss): last, the file already downloaded, picked from this phone's storage.
        val pickOnPhone = com.fahadali.oneos.session.SessionPrefs.newLook(a)
        val labels = listOf(a.getString(R.string.systems_download_in_app)) + items.map { it.second } +
            listOfNotNull(a.getString(R.string.systems_pick_on_phone).takeIf { pickOnPhone })
        AlertDialog.Builder(a).setTitle(a.getString(R.string.systems_mirror_title, image.name))
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) { inApp(a, image); return@setItems }
                if (pickOnPhone && which == labels.lastIndex) {
                    // The systems page picks it for this card; elsewhere the OS image page does the picking.
                    if (a is SystemsActivity) a.choose(image.id) else a.startActivity(Intent(a, ImageActivity::class.java))
                    return@setItems
                }
                prefs.edit().putString("last", items[which - 1].first).apply()
                open(a, items[which - 1].third)
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /**
     * "Download in OneOS" (0.5.57): the file-to-be is registered as the picked image with the source DOWNLOAD and
     * the flow goes on exactly as after a picked file (Home's Set up, or the set-up confirmation); setup's first
     * step downloads it, so there is one screen and one step list.
     */
    private fun inApp(a: Activity, image: ImageRef) {
        ImageFetcher.register(a, image)
        val fragment = (a as? SystemsActivity)?.supportFragmentManager?.findFragmentById(R.id.fragment_container) as? SystemsFragment
        if (fragment != null) fragment.afterPick(image.id) else a.startActivity(Intent(a, SystemsActivity::class.java))
    }

    /** "Download": the shared link in the browser (no in-app download). */
    fun open(a: Activity, url: String) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(a, R.string.fix_no_app, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(a, R.string.fix_no_app, Toast.LENGTH_LONG).show()
        }
    }

    /** ACTION_OPEN_DOCUMENT for the .img.gz (any type: providers label .gz differently), as the OS image page. */
    class OpenGz : ActivityResultContract<Unit, Uri?>() {
        override fun createIntent(context: Context, input: Unit): Intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/gzip", "application/x-gzip", "application/octet-stream", "*/*"))

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

class SystemsFragment : Fragment() {
    private val io = Executors.newSingleThreadExecutor()
    private val subs = mutableListOf<() -> Unit>()
    private var profile: PhoneProfile? = null

    /** This phone's facts (the model and SoC the de-centralized device list matches on), beside [profile]. */
    private var facts: com.fahadali.oneos.core.model.DeviceFacts? = null
    private var profileRead = false
    private var lastKey: List<Any?>? = null
    private var snapHelper: androidx.recyclerview.widget.PagerSnapHelper? = null
    private var revealed = false
    private var initialDraw: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private var currentEntries: List<CatalogEntry> = emptyList()
    private var viewportKey: List<Int>? = null
    private var navigatingAway = false
    private var swiping = false
    private var swipeStart = androidx.recyclerview.widget.RecyclerView.NO_POSITION
    /** Interface style New look (wr3cckl3ss): the systems on a turning drum. Read when the view is made. */
    private var newLook = false
    /** New look: the card at the front of the drum, by adapter position (for the tick as cards pass under a swipe). */
    private var frontPosition = androidx.recyclerview.widget.RecyclerView.NO_POSITION
    /** New look: the systems drum's shape: places round it and its size on screen. */
    private val ring = CylinderCarousel.Ring()
    /** New look: the drum's slow turn while nobody touches it. */
    private var spin: CylinderCarousel.AutoSpin? = null
    /** New look: the card chosen and grown to fill the carousel; Back puts it back on the drum. */
    private var chooser: CylinderCarousel.Chooser? = null
    private var whatsNewDialog: AlertDialog? = null
    private val putBackOnBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { chooser?.collapse() }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.systems_screen, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val carousel = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel)
        navigatingAway = false
        carousel.alpha = 0f
        carousel.translationY = dp(6).toFloat()
        carousel.itemAnimator = null
        newLook = com.fahadali.oneos.session.SessionPrefs.newLook(view.context)
        if (newLook) {
            // The systems turn on a cylinder; the front card is drawn last and a tap on a side card turns to it.
            carousel.setChildDrawingOrderCallback(CylinderCarousel.drawOrder(carousel, ring))
            // It turns slowly from the start, a swipe drags it and a fling throws it; it never snaps or stops.
            // Its touch listener goes first so it sees the lift of a tap that turns the drum to a side card.
            spin = CylinderCarousel.AutoSpin(carousel, ring).also {
                carousel.addOnItemTouchListener(it.touch)
                carousel.onFlingListener = it.fling
            }
            // A tap on the front card chooses it: it grows to fill the screen; untouched for 10 s it goes back.
            val chosen = CylinderCarousel.Chooser(carousel, ring) { open -> putBackOnBack.isEnabled = open }
            chooser = chosen
            carousel.addOnItemTouchListener(CylinderCarousel.taps(carousel, ring, chosen, spin))
            requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, putBackOnBack)
        }
        lastKey = null
        viewportKey = null
        carousel.viewTreeObserver.addOnGlobalLayoutListener {
            // 0.5.55: a layout pass can still arrive after the fragment left its activity (Tab S9 FE e26bc3ba:
            // "Fragment SystemsFragment not attached to a context" from resources below).
            if (!isAdded) return@addOnGlobalLayoutListener
            // Fold/unfold can change ancestor clipping or insets without changing
            // RecyclerView's own bounds in the same frame.
            val key = listOf(carousel.width, carousel.height, visibleCardHeight(carousel),
                if (resources.getBoolean(R.bool.home_two_pane)) 1 else 0)
            if (key != viewportKey) {
                viewportKey = key
                carousel.post { resizeVisibleCards(carousel) }
            }
        }
        carousel.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            scaleCards(carousel)
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                carousel.post { resizeVisibleCards(carousel) }
            }
        }
        if (newLook) carousel.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                scaleCards(rv)
                val dragging = rv.scrollState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING
                if (dragging) spin?.dragged(dx)
                val layout = rv.layoutManager ?: return
                val front = snapHelper?.findSnapView(layout)?.let(layout::getPosition) ?: return
                if (front == frontPosition) return
                // A card passing the front under a swipe or a throw ticks and is remembered; the slow turn is quiet.
                val byHand = frontPosition != androidx.recyclerview.widget.RecyclerView.NO_POSITION && (dragging || spin?.thrown == true)
                frontPosition = front
                if (!byHand) return
                if (currentEntries.isNotEmpty()) currentEntries[front % currentEntries.size].image?.let { CarouselSelection.remember(rv.context, it) }
                val samsungTick = if (androidx.reflect.DeviceInfo.isOneUI())
                    androidx.reflect.view.SeslHapticFeedbackConstantsReflector.semGetVibrationIndex(41) else -1
                if (!(samsungTick >= 0 && rv.performHapticFeedback(samsungTick))) rv.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
        }) else carousel.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) = scaleCards(rv)
            override fun onScrollStateChanged(rv: androidx.recyclerview.widget.RecyclerView, state: Int) {
                val layout = rv.layoutManager ?: return
                if (state == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
                    swiping = true
                    swipeStart = snapHelper?.findSnapView(layout)?.let(layout::getPosition) ?: androidx.recyclerview.widget.RecyclerView.NO_POSITION
                }
                if (state == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE && swiping) rv.post {
                    if (rv.scrollState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE || !swiping) return@post
                    val selected = snapHelper?.findSnapView(layout)?.let(layout::getPosition)
                    if (selected != null && currentEntries.isNotEmpty()) currentEntries[selected % currentEntries.size].image?.let { CarouselSelection.remember(rv.context, it) }
                    if (selected != null && selected != swipeStart) {
                        val samsungTick = if (androidx.reflect.DeviceInfo.isOneUI())
                            androidx.reflect.view.SeslHapticFeedbackConstantsReflector.semGetVibrationIndex(41) else -1
                        val accepted = if (samsungTick >= 0 && rv.performHapticFeedback(samsungTick)) true
                            else rv.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        if (com.fahadali.oneos.BuildConfig.DEBUG) android.util.Log.d("OneOSCarousel", "Settled card tick: $selected accepted=$accepted samsung=$samsungTick")
                    }
                    swiping = false
                }
            }
        })

        // This phone: from the last check when there is one, else read now (no root), as the OS image page does.
        StageCheck.state.result?.facts?.let { f ->
            facts = f
            Profiles.resolve(f).profile
        }?.let {
            profile = it
            profileRead = true
        }
        if (!profileRead) {
            val app = requireContext().applicationContext
            io.execute {
                val f = runCatching { FactProbe(app).collect(RootProbe(app).signals()) }.getOrNull()
                val p = f?.let { Profiles.resolve(it).profile }
                activity?.runOnUiThread {
                    facts = f
                    profile = p
                    profileRead = true
                    redraw(force = true)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Interface style changed in Settings: this screen is made again in the chosen style.
        if (view != null && com.fahadali.oneos.session.SessionPrefs.newLook(requireContext()) != newLook) { requireActivity().recreate(); return }
        // New look: after a shared return the drum is frozen for a moment; it turns again once it is redrawn.
        if (newLook && !navigatingAway) { spin?.start(); chooser?.start() }
        Readiness.onResume(requireContext())
        com.fahadali.oneos.session.AppUpdater.check(requireContext())
        if (navigatingAway) {
            // Keep the mapped source attached until the 280 ms shared return finishes.
            view?.postDelayed({
                if (isResumed) {
                    navigatingAway = false
                    view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel)?.suppressLayout(false)
                    redraw(force = true)
                    // New look: back from going on with a chosen card, the drum turns again.
                    if (newLook) {
                        chooser?.collapse(animated = false)
                        chooser?.start()
                        spin?.start()
                    }
                }
            }, 500)
        } else redraw(force = true)
    }

    override fun onStart() {
        super.onStart()
        // A finished check also reads the last session's logs (Readiness.tick), as Home does.
        subs += StageCheck.observe { if (!it.busy) context?.let(Readiness::tick); redraw() }
        subs += com.fahadali.oneos.session.AppUpdater.observe { updateLine() }
        subs += com.fahadali.oneos.session.UpdateCheck.observe { updateLine() }
        // The fetched devices.json can offer this phone between two checks (OneiosDevices): redraw the iOS card.
        subs += OneiosDevices.observe { redraw() }
        subs += com.fahadali.oneos.session.OneiosJob.observe { updateLine() }
        subs += com.fahadali.oneos.session.OneiosToolJob.observe { updateLine() }
        subs += PrepareJob.observe { redraw() }
        subs += OldStagesJob.observe { redraw(); activity?.let { SystemManage.showResult(it) } }
        subs += com.fahadali.oneos.session.RemoveJob.observe { redraw(); activity?.let { SystemManage.showResult(it) } }
    }

    override fun onStop() {
        whatsNewDialog?.dismiss()
        whatsNewDialog = null
        subs.forEach { it() }
        subs.clear()
        super.onStop()
    }

    override fun onPause() {
        spin?.stop()
        chooser?.stop()
        super.onPause()
    }

    override fun onDestroyView() {
        spin?.stop(); spin = null
        chooser?.stop(); chooser = null
        ring.chosen = androidx.recyclerview.widget.RecyclerView.NO_POSITION; ring.grow = 0f
        putBackOnBack.isEnabled = false
        view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel)?.let { rv ->
            initialDraw?.let { rv.viewTreeObserver.removeOnPreDrawListener(it) }
            rv.animate().cancel()
        }
        initialDraw = null; revealed = false; currentEntries = emptyList()
        // New look: the helper was never attached (the drum never snaps).
        if (!newLook) snapHelper?.attachToRecyclerView(null)
        snapHelper = null; frontPosition = androidx.recyclerview.widget.RecyclerView.NO_POSITION
        super.onDestroyView()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    /** After the file picker: a good pick goes back to Home (nothing set up) or shows "Set up {system}" here; a bad one says why. */
    fun afterPick(cardId: String?) {
        val ctx = context ?: return
        val a = activity as? SystemsActivity ?: return
        val p = profile
        val file = SessionPrefs.picked(ctx)
        if (p == null || file == null) {
            redraw(force = true)
            return
        }
        val good = FixActions.pickedImage(ctx, p)
        if (good == null) {
            redraw(force = true)
            badPick(a, p, ImageIdentifier.identify(file.check, p), cardId)
            return
        }
        if (cardId != null && good.id != cardId) {
            Toast.makeText(ctx, getString(R.string.systems_pick_other, Images.systemName(good, p)), Toast.LENGTH_LONG).show()
        }
        // Home offers "Set up {system}" only while nothing is set up. With another system set up, the
        // file goes straight to the set-up confirmation (0.4.49, owner: "the hero card keeps saying Set up
        // over and over, like it doesn't accept the gz": the card only redrew and asked for the file again).
        val st = StageCheck.state.result?.status
        when {
            PrepareJob.state.busy -> redraw(force = true)
            st?.ours == true -> {
                redraw(force = true)
                FixActions.run(a, FixAction.SET_UP, good)
            }
            else -> SystemsNav.home(a)
        }
    }

    private fun badPick(a: SystemsActivity, p: PhoneProfile, id: ImageIdentity, cardId: String?) {
        val card = cardId?.let { cid -> p.images().firstOrNull { it.id == cid } }
        val b = AlertDialog.Builder(a)
        if (id.finding.reason == ImageIdentifier.R_SIZE_UNKNOWN) {
            // Only reading the whole file tells what it is: Check file on the file page.
            b.setTitle(R.string.systems_size_unknown_title)
                .setMessage(R.string.systems_size_unknown_line)
                .setPositiveButton(R.string.systems_open_file_page) { _, _ -> startActivity(Intent(a, ImageActivity::class.java)) }
        } else {
            val plain = Plain.of(id.finding, id.image ?: card, p)
            b.setTitle(plain.title).setMessage(plain.line)
            val label = plain.actionLabel
            if (label != null) {
                when (plain.action) {
                    FixAction.CHOOSE_FILE -> b.setPositiveButton(label) { _, _ -> a.choose(cardId) }
                    FixAction.DOWNLOAD_AGAIN -> (id.image ?: card)?.let { img ->
                        b.setPositiveButton(label) { _, _ -> SystemsNav.download(a, img) }
                    }
                    else -> Unit
                }
            }
        }
        b.setNegativeButton(R.string.systems_close, null).show()
    }

    /**
     * The line under the title (0.4.43, UX audit: the launch screen never showed a new OneOS, only the status
     * Home did): a newer OneOS with its progress, tap to update; else the no-phone line when this phone is
     * not supported; else hidden.
     */
    private fun oneiosOffer() = facts?.let { OneiosSystem.offer(it, OneiosDevices.state.devices) }
        ?: OneiosSystem.Offer.UNAVAILABLE

    private fun updateLine() {
        val root = view ?: return
        val ctx = context ?: return
        val line = root.findViewById<TextView>(R.id.systems_hero_subtitle)
        val banner = root.findViewById<View>(R.id.systems_update_banner)
        val u = com.fahadali.oneos.session.AppUpdater.state
        val next = u.update?.takeIf { it.newerThan(com.fahadali.oneos.BuildConfig.VERSION_CODE) }
        val iosStatus = com.fahadali.oneos.session.OneiosJob.state.status
        val iosInput = OneiosStepRow.input(ctx)
        val iosSteps = com.fahadali.oneos.core.root.OneiosSteps.of(iosInput)
        val kernelState = iosSteps.step(com.fahadali.oneos.core.root.OneiosSteps.Id.KERNEL).state
        val kernelDue = if (iosStatus?.image != null && iosStatus.runtime != null &&
            (kernelState == com.fahadali.oneos.core.root.OneiosSteps.State.TODO || kernelState == com.fahadali.oneos.core.root.OneiosSteps.State.FAILED)
        ) {
            iosInput.expectedKernel ?: com.fahadali.oneos.core.model.OneiosUpdates.KERNEL_NEXT
        } else null
        val avail = com.fahadali.oneos.core.model.OneiosUpdates.of(
            iosStatus?.runtime?.version,
            com.fahadali.oneos.session.UpdateCheck.latestRuntime(ctx),
            kernelDue,
            com.fahadali.oneos.BuildConfig.VERSION_CODE,
            com.fahadali.oneos.session.UpdateCheck.app,
        )
        val appActive = u.busy || u.phase == com.fahadali.oneos.session.AppUpdater.Phase.FAILED || u.phase == com.fahadali.oneos.session.AppUpdater.Phase.CONFIRM
        if (avail.needsPage && !appActive && banner != null) {
            root.findViewById<TextView>(R.id.systems_update_title).text = getString(R.string.oneios_update_available_title)
            root.findViewById<TextView>(R.id.systems_update_text).text = avail.parts.joinToString(" · ")
            val action = root.findViewById<TextView>(R.id.systems_update_action)
            action.text = getString(R.string.systems_update_action)
            action.visibility = View.VISIBLE
            val go = View.OnClickListener { startActivity(OneiosActivity.intent(ctx)) }
            banner.setOnClickListener(go)
            action.setOnClickListener(go)
            banner.isClickable = true
            banner.contentDescription = avail.line
            banner.visibility = View.VISIBLE
            line.setOnClickListener(null)
            line.visibility = View.GONE
            return
        }
        val showAppBanner = com.fahadali.oneos.session.AppUpdater.shouldShowBanner(ctx, next)
        if (next != null && showAppBanner && banner != null) {
            // 0.4.47 (owner: "the update bar is so small on the main page"): a banner with the version,
            // what it fixes or its progress, and an Update button; the whole card is the tap target.
            val system = EnvironmentNavigation.preparedImage(ctx)?.takeIf { next.changes(it.id) }
            val highlight = com.fahadali.oneos.core.model.OneiosChangelog.firstHighlight(next.changelog)
            root.findViewById<TextView>(R.id.systems_update_title).text = getString(R.string.systems_update_banner_title, next.versionName)
            root.findViewById<TextView>(R.id.systems_update_text).text = when (u.phase) {
                com.fahadali.oneos.session.AppUpdater.Phase.DOWNLOADING -> getString(R.string.home_update_downloading, u.percent)
                com.fahadali.oneos.session.AppUpdater.Phase.INSTALLING -> getString(R.string.home_app_update_installing)
                com.fahadali.oneos.session.AppUpdater.Phase.FAILED -> getString(R.string.systems_update_banner_failed)
                com.fahadali.oneos.session.AppUpdater.Phase.CONFIRM -> getString(R.string.systems_update_banner_confirm)
                else -> highlight ?: next.notes ?: system?.let { getString(R.string.systems_update_banner_for, it.name) }
                    ?: getString(R.string.systems_update_banner_default)
            }
            val action = root.findViewById<TextView>(R.id.systems_update_action)
            action.text = getString(
                when (u.phase) {
                    com.fahadali.oneos.session.AppUpdater.Phase.FAILED -> R.string.systems_update_action_retry
                    com.fahadali.oneos.session.AppUpdater.Phase.CONFIRM -> R.string.systems_update_action_confirm
                    else -> R.string.systems_update_action
                },
            )
            action.visibility = if (u.busy) View.GONE else View.VISIBLE
            val go = View.OnClickListener { activity?.let { if (!com.fahadali.oneos.session.AppUpdater.state.busy) FixActions.confirmAppUpdate(it) } }
            banner.setOnClickListener(go)
            action.setOnClickListener(go)
            banner.isClickable = !u.busy
            banner.contentDescription = root.findViewById<TextView>(R.id.systems_update_title).text.toString() + ". " +
                root.findViewById<TextView>(R.id.systems_update_text).text
            banner.visibility = View.VISIBLE
            line.setOnClickListener(null)
            line.visibility = View.GONE
            return
        }
        banner?.visibility = View.GONE
        line.setOnClickListener(null)
        line.isClickable = false
        if (profileRead && profile == null && oneiosOffer() == OneiosSystem.Offer.UNAVAILABLE) {
            line.text = getString(R.string.systems_none_line)
            line.visibility = View.VISIBLE
        } else {
            line.visibility = View.GONE
        }
        val host = activity
        if (isResumed && host != null && whatsNewDialog?.isShowing != true &&
            com.fahadali.oneos.session.AppUpdater.shouldShowWhatsNew(ctx)
        ) {
            whatsNewDialog = AppUpdateDialog.showWhatsNew(
                host,
                com.fahadali.oneos.session.UpdateCheck.installedReleaseNotes(ctx),
                isPostUpgrade = true,
            )
        }
    }

    private fun redraw(force: Boolean = false) {
        if (navigatingAway) return
        val root = view ?: return
        val ctx = context ?: return
        val p = profile
        val check = StageCheck.state
        val prep = PrepareJob.state
        val picked = SessionPrefs.picked(ctx)
        val jobsBusy = prep.busy || LaunchJob.state.busy || LogJob.state.busy || OldStagesJob.state.busy || com.fahadali.oneos.session.RemoveJob.state.busy
        // PrepareJob reports every few MB: redraw only when something on the cards changes.
        val offer = oneiosOffer()
        val key = listOf(
            p?.id, profileRead, offer, check.busy, check.result?.at, prep.phase, prep.image?.id,
            picked?.uri, picked?.sha256, jobsBusy, resources.configuration.screenWidthDp,
        )
        if (key == lastKey && root.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel).adapter != null) return
        lastKey = key

        updateLine()
        val carousel = root.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel)
        val available = p?.images().orEmpty()
        val st = check.result?.status
        val rememberedImage = EnvironmentNavigation.preparedImage(ctx)
        val setUpId = st?.marker?.takeIf { st.ours && it.profileId == p?.id }?.imageId
            ?: check.result?.takeIf { it.status.partial }?.let(ImageMaintenance::identifiedImage)?.id
            ?: rememberedImage?.id?.takeIf { st?.complete != true }
        val maintenance = rememberedImage?.let { ImageMaintenance.message(ctx, it, check.result) }
        val pickedId = p?.let { FixActions.pickedImage(ctx, it)?.id }
        val settingUpId = prep.image?.id?.takeIf { prep.busy }
        // 0.5.27: HyperOS 4 Global has a card of its own, so the family's card leaves it out (except).
        fun image(family: com.fahadali.oneos.core.model.SystemFamily, fallback: ImageRef, vararg except: String): ImageRef =
            available.firstOrNull { it.family == family && it.id !in except && it.id == setUpId }
                ?: available.firstOrNull { it.family == family && it.id !in except && it.id in st?.oldImages.orEmpty().values }
                ?: rememberedImage?.takeIf { it.family == family && it.id !in except && it.id == setUpId }
                ?: available.firstOrNull { it.family == family && it.id !in except } ?: fallback
        val color = image(com.fahadali.oneos.core.model.SystemFamily.COLOROS, Images.FIND_N6)
        // 0.5.56: Evolution X is in the Pixel family (its data) but has a card of its own, so the Pixel card leaves it out.
        // Android 18 (testing) the same: Pixel family for its data, a card of its own.
        val pixel = image(com.fahadali.oneos.core.model.SystemFamily.PIXEL, Images.PIXEL_YOGI, Images.ID_EVOX_GARNET, Images.ID_ANDROID18_GSI, Images.ID_PIXEL18_PANTHER)
        val evox = Images.EVOX_GARNET
        val android18 = Images.ANDROID18_GSI
        val pixel18 = Images.PIXEL18_PANTHER
        val infinity = image(com.fahadali.oneos.core.model.SystemFamily.INFINITYX, Images.INFINITYX)
        val hyper = image(com.fahadali.oneos.core.model.SystemFamily.HYPEROS, Images.HYPEROS_LHASA, Images.ID_HYPEROS_HONGKONG)
        val hyperGlobal = Images.HYPEROS_HONGKONG
        val nothing = image(com.fahadali.oneos.core.model.SystemFamily.NOTHING, Images.NOTHING_METROID)
        val oxygen = image(com.fahadali.oneos.core.model.SystemFamily.OXYGENOS, Images.OXYGEN16)
        val origin = image(com.fahadali.oneos.core.model.SystemFamily.ORIGINOS, Images.ORIGINOS7)
        val lineage = image(com.fahadali.oneos.core.model.SystemFamily.LINEAGE, Images.LINEAGE24)
        val oneui = image(com.fahadali.oneos.core.model.SystemFamily.ONEUI, Images.ONEUI95)
        val pixelOs = image(com.fahadali.oneos.core.model.SystemFamily.PIXELOS, Images.PIXELOS_ONYX)
        // OxygenOS 16 (Android 16, 0.4.67) only where the phone can take it (One UI 8), and first there.
        val entries = listOfNotNull(
            // HyperOS 4 Global (0.5.27, tested on the Galaxy A36) first, with its own artwork, on the phones that offer it.
            CatalogEntry(hyperGlobal.shortName, hyperGlobal, R.drawable.os_hyperos_global, true).takeIf { available.any { it.id == hyperGlobal.id } },
            // 0.5.42: on the tablets this is ColorOS 17 (the Pad 4 build), with ColorOS's artwork.
            CatalogEntry(oxygen.name, oxygen, if (oxygen.id == Images.ID_OXYGEN17_PAD) R.drawable.os_coloros else R.drawable.os_oxygenos, true)
                .takeIf { available.any { it.id == oxygen.id } },
            // OriginOS 7 (0.4.73, experimental) only on its phones (the Snapdragon S23 to S26 series, the Exynos S24 and S24+, and Z Fold7/8).
            CatalogEntry(origin.name, origin, R.drawable.os_originos, true).takeIf { available.any { it.id == origin.id } },
            // LineageOS 24 (0.5.06, experimental) only on the phones that offer it.
            CatalogEntry(lineage.name, lineage, R.drawable.os_lineage, true).takeIf { available.any { it.id == lineage.id } },
            // PixelOS 17 (0.5.35), a custom ROM with a card and artwork of its own (not the Pixel card), only on the phones that offer it.
            CatalogEntry(pixelOs.name, pixelOs, R.drawable.os_pixelos, true).takeIf { available.any { it.id == pixelOs.id } },
            // Evolution X 17 (0.5.56, testing) with its own card and artwork, only on the phones that offer it.
            CatalogEntry(evox.name, evox, R.drawable.os_evox, true).takeIf { available.any { it.id == evox.id } },
            // Android 18 Developer Preview (testing) with its own card (its default wallpaper), only on the phones that offer it.
            CatalogEntry(android18.name, android18, R.drawable.os_android18, true).takeIf { available.any { it.id == android18.id } },
            // Android 18 Developer Preview, Pixel 7 build (testing) with its own card (a Pixel wallpaper).
            CatalogEntry(pixel18.name, pixel18, R.drawable.os_pixel18, true).takeIf { available.any { it.id == pixel18.id } },
            // One UI 9.5 (0.5.22, untested) only on the phones on One UI 9 that offer it.
            CatalogEntry(oneui.name, oneui, R.drawable.os_oneui, true).takeIf { available.any { it.id == oneui.id } },
            CatalogEntry(infinity.name, infinity, R.drawable.os_infinity, available.any { it.id == infinity.id }),
            CatalogEntry(hyper.name, hyper, R.drawable.os_hyperos, available.any { it.id == hyper.id }),
            CatalogEntry(color.name, color, R.drawable.os_coloros, available.any { it.id == color.id }),
            CatalogEntry(nothing.name, nothing, R.drawable.os_nothing, available.any { it.id == nothing.id }),
            CatalogEntry(pixel.name, pixel, R.drawable.os_pixel, available.any { it.id == pixel.id }),
            // The trial offer is specific to iOS. It never unlocks another system's images.
            CatalogEntry(OneiosSystem.NAME, null, R.drawable.os_oneios, true, own = true)
                .takeIf { offer != OneiosSystem.Offer.UNAVAILABLE },
            // macOS 27 (OneMacOS): its own page with the iOS 27 page's look, set up on this phone. The S24 Ultra only.
            CatalogEntry(com.fahadali.oneos.core.root.OnemacosSteps.NAME, null, R.drawable.os_onemacos, true, own = true, macos = true)
                .takeIf { offer != OneiosSystem.Offer.UNAVAILABLE && OnemacosSystem.supportedHere() },
        )


        currentEntries = entries
        if (newLook) {
            ring.catalog(entries.size)
            ring.radiusShare = if (resources.getBoolean(R.bool.home_two_pane)) 0.72f else 1.40f
        }
        val state = if (revealed) carousel.layoutManager?.onSaveInstanceState() else null
        carousel.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<CarouselHolder>() {
            override fun getItemCount() = Int.MAX_VALUE
            override fun onCreateViewHolder(parent: ViewGroup, type: Int): CarouselHolder =
                CarouselHolder(android.widget.FrameLayout(parent.context).also { if (newLook) CylinderCarousel.shade(it, dp(28).toFloat()) })
            override fun onBindViewHolder(holder: CarouselHolder, position: Int) {
                val entry = entries[position % entries.size]
                val image = entry.image
                holder.box.removeAllViews()
                val (width, height) = cardSize(carousel)
                val verticalInset = ((visibleCardHeight(carousel) - height) / 2).coerceAtLeast(0)
                holder.box.layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(width, height).apply {
                    marginStart = cardSideMargin(); marginEnd = cardSideMargin()
                    topMargin = verticalInset; bottomMargin = verticalInset
                }
                holder.box.addView(card(holder.box, p, entry, position,
                    image?.id == setUpId && setUpId != null, image?.id == pickedId && pickedId != null, image?.id == settingUpId && settingUpId != null, prep.busy, jobsBusy, maintenance?.takeIf { image?.id == setUpId }, st?.oldImages?.entries?.firstOrNull { it.value == image?.id }?.key))
            }
        }
        if (carousel.layoutManager == null && newLook) {
            carousel.layoutManager = CylinderCarousel.LayoutManager(ctx, ring) { scaleCards(carousel) }
            // Not attached (the drum never snaps): it only finds the front card and centres the first one.
            snapHelper = androidx.recyclerview.widget.PagerSnapHelper()
        } else if (carousel.layoutManager == null) {
            carousel.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(ctx, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
            snapHelper = androidx.recyclerview.widget.PagerSnapHelper().also { it.attachToRecyclerView(carousel) }
        }
        if (state != null) carousel.layoutManager?.onRestoreInstanceState(state)
        if (!revealed) {
            initialDraw?.let { carousel.viewTreeObserver.removeOnPreDrawListener(it) }
            val family = CarouselSelection.family(ctx)
            val selected = entries.indexOfFirst { it.image?.family == family }.takeIf { it >= 0 } ?: 2
            val target = Int.MAX_VALUE / 2 - (Int.MAX_VALUE / 2 % entries.size) + selected
            initialDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val manager = carousel.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return true
                    if (carousel.width == 0 || carousel.height == 0) return false
                    val card = manager.findViewByPosition(target)
                    if (card == null) {
                        val (width, _) = cardSize(carousel)
                        manager.scrollToPositionWithOffset(target, (carousel.width - width - 2 * cardSideMargin()) / 2)
                        carousel.postInvalidateOnAnimation()
                        return false
                    }
                    val distance = snapHelper?.calculateDistanceToFinalSnap(manager, card)
                    if (distance != null && (distance[0] != 0 || distance[1] != 0)) {
                        carousel.scrollBy(distance[0], distance[1])
                        carousel.postInvalidateOnAnimation()
                        return false
                    }
                    carousel.viewTreeObserver.removeOnPreDrawListener(this)
                    initialDraw = null
                    revealed = true
                    scaleCards(carousel)
                    carousel.animate().alpha(1f).translationY(0f).setDuration(220)
                        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                    return true
                }
            }.also { carousel.viewTreeObserver.addOnPreDrawListener(it) }
        }
    }

    /** Continuous, layout-independent emphasis; snapping still uses the unscaled card bounds. */
    private fun scaleCards(carousel: androidx.recyclerview.widget.RecyclerView) {
        // New look: places the cards on the drum (CylinderCarousel); snapping still uses the flat card bounds.
        if (newLook) { CylinderCarousel.apply(carousel, ring); return }
        val centre = carousel.paddingLeft + (carousel.width - carousel.paddingLeft - carousel.paddingRight) / 2f
        for (index in 0 until carousel.childCount) {
            val child = carousel.getChildAt(index)
            if (child.width == 0) continue
            val params = child.layoutParams as androidx.recyclerview.widget.RecyclerView.LayoutParams
            val step = child.width + params.leftMargin + params.rightMargin
            val distance = (kotlin.math.abs((child.left + child.right) / 2f - centre) / step).coerceIn(0f, 1f)
            val eased = distance * distance * (3f - 2f * distance)
            val scale = 1f - .08f * eased
            child.pivotX = child.width / 2f
            child.pivotY = child.height / 2f
            child.scaleX = scale
            child.scaleY = scale
        }
    }

    /** [own]: a system that is not an image of the table and has its own screen. */
    private data class CatalogEntry(val name: String, val image: ImageRef?, val art: Int, val supported: Boolean, val own: Boolean = false, val macos: Boolean = false)

    private class CarouselHolder(val box: android.widget.FrameLayout) : androidx.recyclerview.widget.RecyclerView.ViewHolder(box)

    private fun card(
        parent: ViewGroup,
        p: PhoneProfile?,
        entry: CatalogEntry,
        index: Int,
        setUp: Boolean,
        picked: Boolean,
        settingUp: Boolean,
        prepBusy: Boolean,
        jobsBusy: Boolean,
        maintenance: com.fahadali.oneos.core.model.PlainMessage?,
        savedCopy: String?,
    ): View {
        val ctx = parent.context
        val inflater = LayoutInflater.from(ctx)
        val v = inflater.inflate(R.layout.systems_card, parent, false)
        val image = entry.image
        v.contentDescription = entry.name
        v.isScreenReaderFocusable = true
        v.findViewById<OsArtworkView>(R.id.systems_artwork).apply {
            if (entry.art != 0) bindArtwork(entry.art) else bind(image)
        }
        val badge = v.findViewById<TextView>(R.id.systems_badge)
        badge.text = getString(when {
            !entry.supported -> R.string.catalog_unsupported
            p?.choice(image?.id.orEmpty())?.tested == true -> R.string.catalog_optimised
            else -> R.string.catalog_experimental
        })
        badge.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_catalog_device, 0, 0, 0)
        badge.compoundDrawablePadding = dp(8)
        // A system with its own screens (iOS 27): always experimental here. Its button reads as an Android
        // system's does: Show progress while a download or an import runs, Set up while root has reported
        // no runtime or no image set, else Open, which is iOS 27's page (the switch is there).
        if (entry.own) {
            badge.setText(R.string.catalog_experimental)
            val ios = com.fahadali.oneos.session.OneiosJob.state
            // macOS 27 (OneMacOS) shares the runtime and the jobs with iOS 27, and has its own page and setup.
            val notSetUp = if (entry.macos) {
                ios.status?.let { it.runtime == null || !it.macosRootReady } != false
            } else {
                ios.status?.let { it.runtime == null || it.image == null } == true
            }
            val running = ios.copying || (entry.macos && ios.job == com.fahadali.oneos.core.root.OneiosFlow.Job.PREPARE_MACOS)
            val label = when {
                running -> R.string.systems_show_progress
                notSetUp -> R.string.catalog_set_up
                else -> R.string.oneios_open
            }
            val open = View.OnClickListener {
                // Set up, Show progress and Open all land on the system's page since the redesign of 2026-11-25: its checklist is the setup.
                startActivity(if (entry.macos) OnemacosActivity.intent(ctx) else OneiosActivity.intent(ctx))
            }
            v.findViewById<Button>(R.id.systems_primary).apply {
                setText(label)
                contentDescription = getString(label) + " " + entry.name
                setOnClickListener(open)
            }
            v.setOnClickListener(open)
            v.findViewById<View>(R.id.systems_more).setOnClickListener(open)
            return v
        }
        // Not for this phone (0.4.43, UX audit): an Unsupported card used to run the whole setup flow and send
        // people to a download of several GB. Its button now says so, and nothing else on it starts setup.
        if (image == null || !entry.supported) {
            v.findViewById<Button>(R.id.systems_primary).apply {
                setText(R.string.catalog_not_available)
                setOnClickListener { showUnsupported(entry.name) }
            }
            v.setOnClickListener { showUnsupported(entry.name) }
            v.findViewById<View>(R.id.systems_more).setOnClickListener { showUnsupported(entry.name) }
            return v
        }
        val primary = v.findViewById<Button>(R.id.systems_primary)
        val features = GuestFeatures.forSystem(p, image.id)
        if (features.isNotEmpty()) {
            v.findViewById<Button>(R.id.systems_features).apply {
                visibility = View.VISIBLE
                setOnClickListener { showGuestFeatureFlags(ctx, image.id, features) }
            }
        }
        // The menu follows the card's state (0.5.09): the set-up system offers Start fresh and Remove, a saved
        // copy offers its delete, a system not set up the download and file items. A long press opens it too.
        fun showMenu(anchor: View) {
            val host = activity ?: return
            // Always tappable: while another job runs, the tap says why (a greyed item gave no reason, 11-14).
            androidx.appcompat.widget.PopupMenu(ctx, anchor, android.view.Gravity.END).apply {
                fun details() = menu.add(R.string.catalog_details).setOnMenuItemClickListener {
                    AlertDialog.Builder(ctx).setTitle(image.displayName).setMessage(com.fahadali.oneos.ModelText.imageDescription(ctx, image) + "\n\n" + image.variant.orEmpty() + "\n" + Units.bytes(image.gzBytes)).setPositiveButton(android.R.string.ok, null).show(); true
                }
                if (features.isNotEmpty()) {
                    menu.add(R.string.system_features).setOnMenuItemClickListener {
                        showGuestFeatureFlags(ctx, image.id, features)
                        true
                    }
                }
                when {
                    setUp && !settingUp -> {
                        menu.add(R.string.manage_start_fresh).setOnMenuItemClickListener { SystemManage.confirmStartFresh(host, image); true }
                        menu.add(getString(R.string.manage_remove, image.name)).setOnMenuItemClickListener { SystemManage.confirmRemove(host, image); true }
                        details()
                    }
                    savedCopy != null -> {
                        menu.add(getString(R.string.manage_delete_saved, image.name)).setOnMenuItemClickListener { SystemManage.confirmDeleteSaved(host, image, savedCopy); true }
                        details()
                    }
                    else -> {
                        menu.add(R.string.systems_download).setOnMenuItemClickListener { SystemsNav.download(host, image); true }
                        menu.add(R.string.systems_have_file).setOnMenuItemClickListener { (host as? SystemsActivity)?.choose(image.id); true }
                        menu.add(R.string.systems_phone_status).setOnMenuItemClickListener {
                            startActivity(Intent(ctx, MainActivity::class.java).putExtra("system_detail", true)); true
                        }
                        details()
                    }
                }
            }.show()
        }
        val more = v.findViewById<View>(R.id.systems_more)
        more.setOnClickListener { showMenu(it) }
        v.setOnLongClickListener { showMenu(more); true }
        val a = activity as? SystemsActivity
        fun makeCardClickable(description: CharSequence, enabled: Boolean, onClick: () -> Unit) {
            v.isFocusable = true
            v.isEnabled = enabled
            v.contentDescription = description
            val attributes = ctx.obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.colorControlHighlight))
            val highlight = attributes.getColorStateList(0) ?: android.content.res.ColorStateList.valueOf(0)
            attributes.recycle()
            v.foreground = android.graphics.drawable.RippleDrawable(highlight, v.foreground,
                androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, R.drawable.catalog_card_bg))
            v.setOnClickListener { CarouselSelection.remember(ctx, image); onClick() }
        }
        fun only(text: CharSequence, enabled: Boolean, onCardClick: (() -> Unit)? = null, onClick: () -> Unit) {
            primary.visibility = View.VISIBLE
            primary.text = text
            primary.isEnabled = enabled
            primary.setOnClickListener { CarouselSelection.remember(ctx, image); onClick() }
            makeCardClickable("$text ${image.nameWithVariant}", if (onCardClick != null) true else enabled, onCardClick ?: onClick)
        }
        fun openCard(onClick: () -> Unit) {
            primary.visibility = View.GONE
            makeCardClickable(getString(R.string.catalog_open_checks, image.nameWithVariant), true, onClick)
        }
        val removing = com.fahadali.oneos.session.RemoveJob.state.takeIf { it.busy }
        val deletingSaved = OldStagesJob.state.takeIf { it.busy }?.deleting?.takeIf { it == savedCopy }
        when {
            // Say on the card what runs on it (0.5.09): a disabled button with its old label read as "not working".
            setUp && removing != null && removing.kind != com.fahadali.oneos.session.RemoveJob.Kind.ALL ->
                only(getString(if (removing.kind == com.fahadali.oneos.session.RemoveJob.Kind.DATA) R.string.manage_card_erasing else R.string.manage_card_removing), false) {}
            deletingSaved != null -> only(getString(R.string.manage_card_deleting), false) {}
            settingUp -> only(getString(R.string.systems_show_progress), true) { a?.let { startArtwork(it, Intent(it, SetupProgressActivity::class.java), v.findViewById(R.id.systems_artwork)) } }
            setUp && maintenance != null -> only(maintenance.actionLabel ?: getString(R.string.catalog_update),
                !jobsBusy && StageCheck.state.phase == StageCheck.Phase.DONE,
                onCardClick = { a?.let { startArtwork(it, EnvironmentNavigation.intent(it, image), v.findViewById(R.id.systems_artwork)) } }) {
                a?.let {
                    if (maintenance.action == FixAction.SET_UP_AGAIN) askDownloaded(image, v.findViewById(R.id.systems_artwork))
                    else FixActions.run(it, maintenance.action, image)
                }
            }
            setUp -> openCard { a?.let { startArtwork(it, EnvironmentNavigation.intent(it, image), v.findViewById(R.id.systems_artwork)) } }
            savedCopy != null -> only(getString(R.string.catalog_switch), !jobsBusy && !StageCheck.state.busy) {
                val current = StageCheck.state.result?.status?.marker?.imageId?.let { Images.byId(it) }?.name ?: getString(R.string.home_other_current_unknown)
                AlertDialog.Builder(ctx).setTitle(getString(R.string.home_other_confirm_title, image.name))
                    .setMessage(getString(R.string.home_other_confirm_message, image.name, current))
                    .setPositiveButton(R.string.home_other_confirm_go) { _, _ ->
                        if (a != null) {
                            OldStagesJob.restore(a, com.fahadali.oneos.core.root.OldStage(savedCopy, 0, image.id, hasData = true, busy = false))
                            if (OldStagesJob.state.restoring == savedCopy && OldStagesJob.state.busy) {
                                startArtwork(a, EnvironmentNavigation.intent(a, image), v.findViewById(R.id.systems_artwork))
                            }
                        }
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            else -> {
                // The file of this system is already picked (0.4.49): Set up starts the setup, not another pick.
                val ready = profile?.let { FixActions.pickedImage(ctx, it) }?.id == image.id
                only(getString(R.string.catalog_set_up), !jobsBusy) {
                    if (ready && a != null) FixActions.run(a, FixAction.SET_UP, image) else askDownloaded(image, v.findViewById(R.id.systems_artwork))
                }
            }
        }

        primary.contentDescription = primary.text.toString() + " " + image.nameWithVariant
        return v
    }

    /** Freeze the actual source view while Android captures and returns the shared artwork. */
    private fun startArtwork(a: Activity, intent: Intent, artwork: OsArtworkView) {
        if (navigatingAway) return
        navigatingAway = true
        spin?.stop()
        view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.systems_carousel)?.suppressLayout(true)
        ArtworkTransitions.start(a, intent, artwork)
    }

    private fun askDownloaded(image: ImageRef, artwork: OsArtworkView) {
        val a = activity as? SystemsActivity ?: return
        AlertDialog.Builder(a).setTitle(getString(R.string.setup_mock_title, image.name))
            .setMessage(R.string.setup_download_question)
            .setPositiveButton(R.string.setup_download_yes) { _, _ ->
                if (DebugPreview.enabled(a)) startPreview(image, artwork)
                else a.choose(image.id)
            }
            .setNegativeButton(R.string.setup_download_no) { _, _ ->
                SystemsNav.download(a, image)
            }
            .setNeutralButton(android.R.string.cancel, null).show()
    }

    private fun startPreview(image: ImageRef, artwork: OsArtworkView) {
        if (!DebugPreview.enabled(requireContext())) return
        if (PrepareJob.state.busy || LaunchJob.state.busy || StageCheck.state.busy || LogJob.state.busy || OldStagesJob.state.busy || com.fahadali.oneos.session.RemoveJob.state.busy) {
            Toast.makeText(requireContext(), R.string.setup_preview_busy, Toast.LENGTH_LONG).show()
            return
        }
        val a = activity ?: return
        startArtwork(a, Intent(a, SetupProgressActivity::class.java)
            .putExtra(SetupProgressActivity.EXTRA_PREVIEW_IMAGE, image.id), artwork)
    }

    private fun showUnsupported(name: String) {
        val dialog = AlertDialog.Builder(requireContext()).setTitle(name)
            .setMessage(getString(R.string.catalog_unsupported_message, name, profile?.label ?: getString(R.string.catalog_this_phone)))
            .setPositiveButton(android.R.string.ok, null)
        dialog.show()
    }

    /** A card with a header and an optional line (reading this phone, or no system for it). */
    private fun note(column: LinearLayout, title: String, line: String?, level: Level) {
        val card = Cards.section(column, title, null, level)
        if (line != null) {
            val t = TextView(column.context)
            t.setTextAppearance(R.style.OneOS_Text_Body)
            t.text = line
            card.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun visibleCardHeight(carousel: View): Int {
        // A shared-element return can temporarily hide the view. Its measured
        // viewport is still valid; getGlobalVisibleRect would fall back to an
        // oversized card while hidden.
        val location = IntArray(2)
        carousel.getLocationInWindow(location)
        val navigation = carousel.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
        val safeBottom = carousel.rootView.height - navigation
        val measured = carousel.height.takeIf { it > 0 } ?: carousel.measuredHeight
        var safeHeight = if (safeBottom > location[1]) minOf(measured, safeBottom - location[1]) else measured
        val visible = android.graphics.Rect()
        if (carousel.getGlobalVisibleRect(visible) && visible.height() > 0) {
            safeHeight = minOf(safeHeight, visible.height())
        }
        return (safeHeight - carousel.paddingTop - carousel.paddingBottom).coerceAtLeast(1)
    }

    private fun resizeVisibleCards(carousel: androidx.recyclerview.widget.RecyclerView) {
        if (navigatingAway || carousel.width <= 0 || carousel.height <= 0) return
        val manager = carousel.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return
        val selected = snapHelper?.findSnapView(manager)?.let(manager::getPosition)
        val (width, height) = cardSize(carousel)
        val verticalInset = ((visibleCardHeight(carousel) - height) / 2).coerceAtLeast(0)
        var changed = false
        for (index in 0 until carousel.childCount) {
            val child = carousel.getChildAt(index)
            val params = child.layoutParams as androidx.recyclerview.widget.RecyclerView.LayoutParams
            val side = cardSideMargin()
            if (params.width != width || params.height != height || params.topMargin != verticalInset || params.bottomMargin != verticalInset ||
                params.marginStart != side || params.marginEnd != side) {
                child.layoutParams = params.apply {
                    this.width = width; this.height = height
                    topMargin = verticalInset; bottomMargin = verticalInset
                    marginStart = side; marginEnd = side
                }
                changed = true
            }
        }
        if (changed && selected != null && selected != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
            manager.scrollToPositionWithOffset(selected, (carousel.width - width - 2 * cardSideMargin()) / 2)
            carousel.post { scaleCards(carousel) }
        }
    }

    private fun cardSideMargin() = dp(if (resources.getBoolean(R.bool.home_two_pane)) 8 else 4)

    private fun cardSize(carousel: View): Pair<Int, Int> {
        val height = visibleCardHeight(carousel)
        val aspect = cardAspect()
        val viewport = carousel.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        // New look: narrower than the screen so the cards turned round the drum show at each side.
        val widthLimit = if (newLook) {
            if (resources.getBoolean(R.bool.home_two_pane)) (viewport * .40f).toInt()
            else maxOf((viewport * .64f).toInt(), minOf(dp(216), (viewport * .86f).toInt()))
        } else if (resources.getBoolean(R.bool.home_two_pane)) Int.MAX_VALUE else (viewport * .78f).toInt()
        val width = minOf((height * aspect).toInt(), widthLimit).coerceAtLeast(1)
        return width to (width / aspect).toInt().coerceIn(1, height)
    }

    private fun cardAspect(): Float = if (resources.getBoolean(R.bool.home_two_pane)) 1050f / 1548f else 730f / 1464f

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** Device glyphs by the system's place in the phone's list (never by brand). */
        val GLYPHS = intArrayOf(R.drawable.ic_oneos_system_0, R.drawable.ic_oneos_system_1, R.drawable.ic_oneos_system_2)
    }
}
