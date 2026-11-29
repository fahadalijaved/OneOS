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

## Partial regions (notifications, multi-window): built, staged, NOT yet checked from the side

`switcher/patches/hyperos_sf_privacy_regions.py` (cave source `hyperos_sf_privacy_regions.c`, built by
`scripts/build-sf-privacy-cave.sh` into `hyperos_sf_privacy_regions.hex`). Input: the library
`hyperos_sf_group.py` wrote (sha256 39b2c755...); output with the committed hex: see the tool's last line.

Where Xiaomi's SurfaceFlinger keeps the state (OS4.0.5.0.XFRMIXM Global, read from the library):

- `LayerFECompositionState +0x5bc` `privacyShieldType`: 1 MASK_POSITIVE (whole layer, `setPrivacyDisplay(1)`),
  2 MASK_NEGATIVE (`setPrivacyDisplay(2)`), 3 MASK_UNIT, 4 OVERLAY_LOCAL, 5 OVERLAY_GLOBAL (also 11..13, 0x65, 0x66).
- `+0x608/+0x610`: vector of shield units, 0x48 bytes each: `int type` (1 = shield) `+0`, `alpha +4`,
  `privacyAlpha +8`, `clipBounds +0xc`, `drawCornerRadius +0x1c`, `drawBounds +0x20` (floats, layer space),
  outline clips vector `+0x30` (20-byte entries).
- `+0x40` geomLayerTransform, `+0x124` geomLayerBounds, `+0x5c8` corner radii.
- `OutputLayerCompositionState +0x27c` displayFrame, `+0x440` the HWC2::Layer; Output state `+0x80` the
  display transform (`calculateOutputDisplayFrame`, 0x621098).
- Java side: `View.setRegionPrivacy` goes to HWUI only (`RenderNode.nSetPrivacyShield`); a notification
  row is shielded only if its package is a chosen privacy app (`miui.region.privacy`, set when it is posted
  by `NotificationManagerServiceImpl.handleRegionPrivacy`). The type sent with `updatePrivacyType` (0 on
  this phone) is write-only in Java; whether units still reach SurfaceFlinger with type 0 is the open check.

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

The patch: `OutputLayer::writeStateToHWC`'s call of `writeCompositionTypeToHWC` (0x623c40) goes to a cave at
0xcd5000 (zero bytes after `.plt`; the R+E segment is made to cover it), which makes that call and then, for
a layer of type 1 or 3 and only where `vendor.display.enable_privacy_layers` is 2 (the guest sees the
vendor's value), calls `QtiOutputExtension::qtiSetPrivacyRegions` with one region: type 3, the bounding box
of its shield units (layer transform, display transform, cut to the display frame), smallest radius,
index 1; type 1, the display frame, radius 0, index 2. Nothing is sent for other layers, so regions stop
by themselves.

State on 2026-11-29: a logging build (`-DOPD_LOG`, tag `OneOSPD`, sha256 721cc42b...) is staged on the
S26 Ultra (originals in `$STAGE/attic/pd-1795928322-sfregions`); the session starts and SurfaceFlinger
runs with it. Not yet seen: a shielded notification (no chosen-app notification was posted), so no region
was sent and nothing was checked from the side. Left: that check, the split-window check (do an app's
layers inherit type 1 from the task leash?), restaging the non-logging build, and the wiring into
`scripts/make-overlays.sh` (dump `/system/system_ext/lib64/libsurfaceflinger.so`, `hyperos_sf_group.py`,
then this tool) with the set's new hash in `packages/hyper-hk.guards.txt`.

## Mapping

| HyperOS | S26 Ultra |
| --- | --- |
| global on (+ deep) | `screen_mode "1 <level>"` |
| everything off | `screen_mode "0 0"` |
| app / page privacy (task leash) | HWC privacy region = that layer (whole layer) |
| notification privacy (view regions) | HWC privacy regions = the shield units' rects, corner radius |
| Xiaomi pixel mask | off on this panel |
