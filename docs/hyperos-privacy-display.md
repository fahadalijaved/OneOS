# HyperOS Global: Privacy Display on the Galaxy S26 Ultra

Work in progress (2026-11-28). This page records how each side implements
Privacy Display, so that every HyperOS function can be mapped to the S26 Ultra
panel's own privacy hardware (Samsung "Flex Magic Pixel").

## One UI 9.5 on the S26 Ultra (host, measured on SM-S948U1)

- **Full screen**: `PrivacyDisplayController` (services.jar) sends
  SurfaceFlinger transaction `0x47e` on `android.ui.ISurfaceComposer`:
  `writeBoolean(enabled) writeInt(level) writeBoolean(...)`. SurfaceFlinger
  (`handleFullPrivacyRequest`, `writeScreenMode`) writes `"<on> <level>"` to
  `/sys/class/lcd/panel/screen_mode` (`system:system 0660`,
  `u:object_r:sysfs_lcd_writable:s0`). Checked with `cmd window pd token
  acquire on` and `privacy_display_level` 0..3: `1 0`, `1 1`, `1 2`, `1 3`;
  off is `0 0`. A direct root write gives the same state.
  Side effects One UI also drives: the light-sensor compensation in the sensor
  hub (`SSC_DAEMON: privacy mode on - level N`) and AfterimageCompensation
  (`nativeSetPrivacyIndex`).
- **Partial** (notifications, secured screens, locked apps, chosen apps):
  `Task.applyPrivacyModeIfNeeded` → `SurfaceControl.Transaction.setPrivacyDisplay`
  / layer privacy regions → SurfaceFlinger `qtiWritePrivacyRegionsToHWC` →
  `vendor.qti.hardware.display.composer3` `QtiPrivacyRegion` → HWC
  (`libsdmcore PrivacyRegionManager`, `libsdmdal HWDeviceDRM::SetPrivacyRegionsData`).
  `vendor.display.enable_privacy_layers=2` on the phone.

## HyperOS 4 Global (guest, OS4.0.5.0.XFRMIXM)

`ro.sf.support_privacy_shield=true`. The functions, all in
`com.android.server.wm.DisplayPrivacyImpl` (miui-services.jar), driven by
Secure settings:

| Setting | Function |
| --- | --- |
| `accessibility_display_privacy_enabled` | master switch |
| `accessibility_global_privacy_enabled` | whole screen |
| `peep_protection_enhanced_effect` | "deep" privacy (stronger effect) |
| `accessibility_activity_privacy_enabled` + `content://com.miui.securitycenter.peep_protection/{apps,pages}` | chosen apps / pages: `Transaction.setPrivacyDisplay` on the task leash |
| `accessibility_notification_privacy_enabled` | notifications: MiuiSystemUI `RegionPrivacyUtil` → `View.setRegionPrivacy` (RenderNode privacy shield units) |

Brightness compensation: `applyBrightnessParam` → DisplayManager `privacy_screen`.

Rendering: Xiaomi's SurfaceFlinger ("PrivacyShield") draws a pixel mask
(`/product/etc/privacy_mask.png`, `RE_MiPrivacyMask*Effect`, GPU or a DPU
override buffer, `debug.sf.privacy.use_dpu`) over the shielded areas, and
`MiSurfaceFlingerStub::setPrivacyMode` (libmisurfaceflinger.so) sends the
output's privacy mode to Xiaomi's displayfeature HAL. On the S26 Ultra:

- the displayfeature HAL does not exist: `setPrivacyMode AidlIntf is null`,
  6521 times in one session; the panel never changes mode;
- the mask is made for Xiaomi's panel; on Samsung's it only dims pixels and
  gives no narrow viewing angle;
- the QTI chain to the composer is complete in Xiaomi's libsurfaceflinger.so
  (`QtiOutputExtension::qtiSetPrivacyRegions` 0x62b8b0 →
  `QtiHWComposerExtension::qtiSetPrivacyRegions` 0x5bd484 →
  `QtiAidlComposerHalExtension::qtiSetPrivacyRegions` 0x5bde2c), but
  `OutputLayer::qtiWritePrivacyRegionsToHWC` (0x6263cc) is an empty function.

Inside Xiaomi's SurfaceFlinger:

- whole screen: `SurfaceFlinger::enablePrivacyShieldOverlay(type)` →
  `DisplayDevice` `PrivacyShieldOverlay` (a display-wide overlay layer);
- per layer (app/page leash, notification views): `PrivacyShieldOverrider::apply`
  (12 KB) aggregates each layer's masks in display space (`finalRegion += mask
  type=%d localBounds=[...] df=[...]`), decides the screen's type
  (`PrivacyShieldInfo decide: ... positive inverse unit other`) and dispatches
  it to listeners (DisplayPrivacyImpl's `mMaskShow`);
- `OutputLayer::writeStateToHWC` (0x623a9c): at 0x623c2c `x19` is the
  OutputLayer, `x20` its state (`+0x440` the HWC2::Layer), `x24` the
  LayerFECompositionState; no call to the QTI privacy hook exists (it was
  inlined away as empty).

## Done

- **Whole screen** (`switcher/patches/hyperos_privacy_panel.py`,
  `OneOSPrivacyPanel.java`): `DisplayPrivacyImpl`'s master, global and deep
  state → `screen_mode` `"1 0"` / `"1 1"` / `"0 0"`, deduplicated, from
  `applyBrightnessParam`, `switchGlobalPrivacy`, `onDeepPrivacyChange`,
  `onDisplayPrivacyChange`. One UI's value is saved at the switch
  (`$STAGE/screen_mode.host`) and set back at the return.
- **Xiaomi's pixel mask off on Samsung's panel**: every privacy type sent to Xiaomi's SurfaceFlinger
  (`updatePrivacyType`, transaction 0x84e9) is 0 on a phone with the `screen_mode` node
  (`OneOSPrivacyPanel.shieldType`). With type 1 the mask was drawn over the panel's real privacy mode and
  the picture was dimmed and dithered (owner: "buggy"; clean with type 0, checked live).
- Checked on the S26 Ultra, 2026-11-28: the Control Center toggle gives `screen_mode 1 0` / `0 0` each time,
  and the return gives One UI its own value back.

- **Chosen apps and pages** (`accessibility_activity_privacy_enabled`): while such an app is on the screen and
  not in a split or floating window, the panel's full privacy is on (`OneOSPrivacyPanel.appVisible`, from
  `DisplayPrivacyImpl.onActivityVisibleChange`), as One UI's PrivacyDisplayController does for its own chosen
  apps (full for a full-screen app, regions only in multi-window). Checked live: Gallery `1 0`, home `0 0`.

## Partial regions (notifications, chosen apps' windows)

`switcher/patches/hyperos_sf_privacy_regions.py` (cave source `hyperos_sf_privacy_regions.c`, built by
`scripts/build-sf-privacy-cave.sh` into `hyperos_sf_privacy_regions.hex`; `scripts/make-overlays.sh` runs it
after `hyperos_sf_group.py` for this one library build). Input: the library `hyperos_sf_group.py` wrote
(sha256 39b2c755...); output with the committed hex: see the tool's last line
(the set's `libsurfaceflinger_patched.so`: `packages/hyper-hk.guards.txt` and the set's file list need that
hash at the next release).

Where Xiaomi's SurfaceFlinger keeps the state (OS4.0.5.0.XFRMIXM Global, read from the library):

- `LayerFECompositionState +0x5bc` `privacyShieldType`: 1 MASK_POSITIVE (whole layer, `setPrivacyDisplay(1)`
  on a task leash), 2 MASK_NEGATIVE (`setPrivacyDisplay(2)`), 3 MASK_UNIT, 4 OVERLAY_LOCAL, 5 OVERLAY_GLOBAL;
  0x65 / 0x66 are what `LayerSnapshotBuilder::updateSnapshot` (0x4204ac..0x4206f0) gives a layer with no
  type of its own under a parent of type 1 / 2 (the windows of a chosen app: the leash itself has no buffer
  and never reaches the composer); 11 seen live on one layer, not private content.
- `+0x608/+0x610`: vector of shield units, 0x48 bytes each: `int type` (1 = shield) `+0`, `alpha +4`,
  `privacyAlpha +8`, `clipBounds +0xc`, `drawCornerRadius +0x1c`, `drawBounds +0x20` (floats, layer space),
  outline clips vector `+0x30` (20-byte entries).
- `+0x40` geomLayerTransform, `+0x124` geomLayerBounds, `+0x5c8` corner radii.
- `OutputLayerCompositionState +0x27c` displayFrame, `+0x440` the HWC2::Layer; Output state `+0x18` the
  layer stack content Rect, `+0x80` the display transform (`calculateOutputDisplayFrame`, 0x621098).
- Java side: `View.setRegionPrivacy` goes to HWUI only (`RenderNode.nSetPrivacyShield`); a notification
  row is shielded only if its package is a chosen privacy app (`miui.region.privacy`, set when it is posted
  by `NotificationManagerServiceImpl.handleRegionPrivacy`). The type sent with `updatePrivacyType` is
  write-only in Java, and with type 0 the units and the leash types still reach SurfaceFlinger (seen live).

What Samsung's composer expects (composer service, libsdmclient, libsdmcore of S948U1UEU6ZZKN):

- `QtiPrivacyRegion` on the wire: `float radius, Rect, int index` (One UI's own SurfaceFlinger has a fourth
  field, dimming, that this vendor's V4 parcelable does not read).
- Regions are per frame: `SDMDisplay::PostPrepareLayerStack` + `SDMLayer::IsPrivacyRegionUpdated` drop the
  regions of a layer that did not get them again. No clear command; an empty list is an error
  (`executeSetLayerPrivacyRegions`: "Provided empty privacy regions").
- A rect must lie inside the layer's display frame (`sdm::Contains`), in display pixels.
- Index: 1 or 2 with `vendor.display.enable_privacy_layers=2` (area mode). The panel has two areas:
  `PrivacyRegionManager::AreaModeCollapsing` joins all rects of one index, over all layers, into their
  bounding box with the smallest radius. One UI gives each "privacy origin" a slot (`assignPrivacyIndex`).
- Radius: corner radius in pixels (One UI: the region's or the layer's corner radius).
- Edges: `AreaModeBounds` adds the offsets of `/vendor/etc/display/privacy_regions_offsets.xml`
  (-1 -1 +2 +2) and needs its DimmingWidth (12) free around the area: a rect nearer than 14 px to an edge
  of the panel is removed whole ("PrivacyRegions outside of panel bounds", "Remove region"; seen live with
  a notification sliding in from the top). The cave keeps 16 px.

More that the composer does (found live, 2026-11-29 afternoon):

- GPU-composed layers: regions on a layer of composition type CLIENT are dropped. A floating chosen-app
  window (round corners) is CLIENT, so its own regions did nothing.
- Whole-screen mode and regions together: with a region set the panel is private inside the areas only,
  also while `screen_mode` is `1 x`. A full-screen chosen app with whole-screen mode on and an index 2
  region kept readable edges (owner).

The patch: `OutputLayer::writeStateToHWC`'s call of `writeCompositionTypeToHWC` (0x623c40) goes to a cave at
0xcd5000 (zero bytes after `.plt`; the R+E segment is made to cover it), which makes that call and then, for
the layer being written, looks at ALL the output's layers (`Output::getOutputLayerCount` /
`getOutputLayerOrderedByZByIndex`, as `PrivacyShieldOverrider::apply` does):

- nothing unless one of them is private (type 3, or 1 / 0x65 with a buffer: the leash itself, shadow and
  dim layers have none and are larger than the window), `vendor.display.enable_privacy_layers` is 2 (the
  guest sees the vendor's value) and `/sys/class/lcd/panel/screen_mode` does not start with `1` (whole-screen
  mode, from `OneOSPrivacyPanel`: HyperOS's global privacy or a full-screen chosen app);
- index 1: the bounding box of the shield units of the type 3 layers (layer transform, display transform),
  smallest unit radius;
- index 2: the bounding box of the private windows' display frames, radius = the window's corner radius
  (`LayerFECompositionState +0x5d0`, four corners, smallest, times the layer's and display's scale; the
  leash's if the window's layers carry none);
- both cut to this layer's display frame less 16 px at the panel's edges, and sent with
  `QtiOutputExtension::qtiSetPrivacyRegions` on this layer. So a hardware-composed layer under a
  GPU-composed private window (the launcher, the wallpaper) delivers the window's area. Nothing is sent
  otherwise, so regions stop by themselves.

**While the notifications move** (2026-12-03, owner: with a card swiped aside, or the shade sliding to the
control centre, the private area "stays on the original static position" and the text can be read until the
move ends; he wants it to follow the card, not a wide still area). What was found, read-only:

- The cave did send the moving area: the composer logged a new rect with every frame of the swipe
  (`PrivacyRegionMgr::AreaModeCollapsing: Collapsed PrivacyRegions [index:1 ... rect:16 1998 1334 2239]`, the
  right edge following the card from 1391 to 1246 and back, 331 frames in 4.4 s, each within a millisecond of
  SystemUI's `MiuiNotificationSwipeHelper: onMoveUpdate`). So what is late is below the composer, or the
  shield units reach SurfaceFlinger a frame apart from the picture; which, and by how many frames, could not
  be measured without a test session (the kernel log holds under three minutes and has no line for a region
  being applied; `msm_drm.ko` has one only as a DRM debug message).
- One UI uses the same composer in the same mode (`vendor.display.enable_privacy_layers=2`, area mode); no
  other path for its notification shade was found. Its SurfaceFlinger's regions have a fourth field
  ("dimming") that this vendor's parcelable does not read.
- The driver's "Privacy Smooth Dimming" (14 frames, `PRIVACY_DISPLAY_SMOOTH_CNT` in the panel data compiled
  into `msm_drm.ko`) belongs to a change of the panel's mode or level (`[Privacy] mode=%d, level=%d ...
  need_smooth=%d`); no property, sysfs node or XML key for it was found. `privacy_regions_offsets.xml` has the
  offsets and the spatial `DimmingWidth` only.

**What the cave does by default.** It sends the notifications' area a little ahead of and behind moving
cards: the area of this frame, joined with those of the last `debug.oneos.pd.trail` frames (1 if unset) and
with where its edges will be in `debug.oneos.pd.lead` frames (2 if unset) at the speed of the last frames; a
still area is sent as it is, with the cards' corner radius, and a moving one keeps that radius. The
properties are read again every quarter second, so `setprop debug.oneos.pd.lead 4` in the guest works at
once; 0 and 0 give the exact area. Samsung's `privacy_regions_offsets.xml` is left alone (`DimmingWidth` 12),
and the area stops 16 px from the panel's edges. The state (320 bytes reserved) is in memory the patch adds
after `.bss` (the last PT_LOAD's size, 0x117a8 to 0x11900).

This is the build the owner kept (S26 Ultra, 2026-12-03, lead 2 / trail 1: "the notification tracking is
better now"). Its limits, as he saw them: the cover is still a little behind a fast swipe, a card that runs
off the screen keeps a readable strip of about 16 px at that edge ("doesnt go till the edge like the notif"),
and the area is round at a side where the card is cut straight ("it still curves at the end").

**Optional, off by default.** Each of these was built for one of those limits. They ran on the phone only
together, in builds the owner did not keep ("i dont like this tracking in notifs gng. so bad", "cover lags and
cover shape is too instant looks off", then "leave the tracking, keep it as it was"), so none is judged on its
own:

- `debug.oneos.pd.lead` / `debug.oneos.pd.trail` above 2 / 1 (at most 12 and 8). 5 / 3 and 12 / 12 were set
  live: "it doesnt follow properly. not instant follow". 4 / 2 was set live and not judged.
- `debug.oneos.pd.steady=1`: the area of a move does not slide. From the frame the cards start to move it only
  grows, over every place they were in and the place they are heading for (the lead), outwards in steps of 32
  pixels; after two still frames it is the cards' exact area again. The panel gets a few changes of the area in
  a move, not one per frame. It was the default of one build; the owner liked it less than the sliding area.
- `debug.oneos.pd.corner=1`: radius 0 for an area whose cards the panel's edge, the edge inset or the view's
  clip really cut on some side (`[index:1 radius:84.00 rect:16 459 1336 696]` went out for a card at x 0..1210,
  so the text in the round corners at the cut side could be read), and for the coarse band below. An earlier
  form also sent every moving area square, and the cover jumped from round to square at the first frame of a
  swipe; that part is gone. The rule in its present form has not run on the phone.
- `debug.oneos.pd.motion=1`: a coarse fallback. While the area moves, a band over the panel's width at the
  cards' rows for a sideways move, the whole panel for any other. Never run on the phone.
- `ONEOS_PD_EDGE=1` (session scripts): the edge strip, below.

**The edge strip.** The cards' area stops `debug.oneos.pd_edge` pixels (16 if unset) from the panel's edges: the
composer removes a rect nearer than 14 (the vendor's `privacy_regions_offsets.xml`: offsets -1 -1 +2 +2 and
`DimmingWidth` 12), and the panel fades the area over those 12 pixels. So a card that runs off the screen keeps
a readable strip of about 16 pixels at that edge. With `ONEOS_PD_EDGE=1` the session scripts close it, as the
session of 2026-11-29 did by hand and with scripts that were never committed; without it, which is the
default, nothing below happens:

- `oneos_switch.sh` (preflight, before the composer is restarted for the guest, which is when it reads the
  file): a copy of the vendor file with a smaller `DimmingWidth` (`ONEOS_PD_FADE`, 6 unless set, at most 12 and
  never more than the vendor's; 0 is the hard border flush with the edge), `$STAGE/privacy_regions_offsets.xml`,
  made from the phone's own file at every switch and bound over it in init's mount namespace. The flag
  `$STAGE/pd_edge_bound` holds the width. Only for a HyperOS set whose `libsurfaceflinger_patched.so` carries
  the regions patch (it holds the string `debug.oneos.pd_edge`), with `vendor.display.enable_privacy_layers` 1
  or 2 and Samsung's panel node. A copy an earlier session left bound is unmounted at every switch, also with
  the step off.
- `guest_props.sh`: `debug.oneos.pd_edge` = that width + 2 for the guest while the flag is there (8 with width
  6; the offsets, -1 -1 +2 +2, need 2 px beside the width), none otherwise.
- `return_to_oneui.sh`: the copy is unmounted before One UI's composer is restarted, so One UI runs with
  Samsung's `DimmingWidth`; a return that ends in a reboot loses the bind anyway.

Checked on 2026-11-29 with the same steps: copy bound 19:11:18, composer started 19:12:49, property 2, no region
removed by the composer. Run again on 2026-12-03 with width 0 (bound at the preflight, `debug.oneos.pd_edge=2`,
"DimmingWidth 0 bound" and the property in the session's log): the area's border is then hard, not faded, which
the owner did not like; asked, he preferred a soft border with a small gap, and then dropped the change before
it ran. Width 6 with edge 8 follows the composer's own rule (offsets plus width) and has not run.

`/sys/class/lcd/panel/screen_mode` is now read at most every quarter second (with the three properties): the
display driver logs every read (`ss_privacy_display_show`), four lines a frame before.

Limits: one area for all notifications (the gap between two shielded cards is private too) and one for
all private windows (two chosen apps in a split: their bounding box); nothing within 16 px of the panel's
edges; no region in a frame where every layer under the area is GPU-composed; units of a rotated or scaled
layer use their bounding box. The cave reads the sysfs node at most every quarter second while private
content is on the screen (SurfaceFlinger of the guest: `u:r:ksu:s0`, permissive), so whole-screen privacy
turning on or off reaches it up to a quarter second late.

Checked live on the S26 Ultra, 2026-11-29 (logging builds, `scripts/build-sf-privacy-cave.sh -DOPD_LOG`, tag
`OneOSPD`; composer lines from `SDM: PrivacyRegionMgr`):

- notification of a chosen app: `[index:1 radius:84.00 rect:48 173 1393 568]`, none removed; from the side
  the card is dark and the rest readable (owner, first design: regions on the layer itself);
- Gallery in a floating window: cave `index=2 rect=[363,879,863,1887] radius=63 (window 63 leash 63)` on
  every layer under it, composer `[index:2 radius:64.00 rect:362 878 865 1889]`;
- Gallery full-screen: `screen_mode 1 0` from `OneOSPrivacyPanel`, the cave sends nothing, no composer region.

Open: the owner's look from the side at the last two; a split window. With the type sent to
SurfaceFlinger at 0, Xiaomi's SurfaceFlinger never calls its PrivacyShieldInfo listeners, so HyperOS's
privacy brightness parameter stays off (the gaze alert is fed from system_server instead, other patch).

Test notes: after a return, wait a minute before the next launch (the return's failsafe watches One UI's
system_server for about half a minute; a launch 10 s after a return ended in a reboot into One UI).

## Mapping

| HyperOS | S26 Ultra |
| --- | --- |
| global on (+ deep) | `screen_mode "1 <level>"` |
| everything off | `screen_mode "0 0"` |
| app / page privacy (task leash) | HWC privacy region = that layer (whole layer) |
| notification privacy (view regions) | HWC privacy regions = the shield units' rects, corner radius |
| Xiaomi pixel mask | off on this panel |
