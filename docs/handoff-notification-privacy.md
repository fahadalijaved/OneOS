# New-session prompt: notification-only Privacy Display for HyperOS on the S26 Ultra

Paste everything below the line into a new session opened in `D:\Personal Projects\oneos3`.

---

I own this phone and this project. OneOS (this repo) runs HyperOS 4 Global as a guest next to One UI 9.5 on my
rooted Galaxy S26 Ultra (SM-S948U1, serial R3GL80420NB, KernelSU, adb root). I want HyperOS's Privacy Display
to work for **parts of the screen** (notifications only, and privacy apps in split screen) on Samsung's privacy
panel. Whole-screen and full-screen-app privacy already work. This is an interoperability fix for a feature
both systems ship; nothing here targets anyone else's device.

Read first: `docs/hyperos-privacy-display.md`, `docs/hyperos.md` (section "S26 Ultra, One UI 9.5"), and my
memory note `oneos-wsl-toolchain-and-live-test` (WSL toolchain in `~/tools/env.sh`, how to stage files with
`files.sha256` + `guards.txt`, how to launch and return a session over adb, `devsh`).

What is known:

- One UI does partial privacy by having SurfaceFlinger send per-layer privacy regions to the Qualcomm composer
  (`vendor.qti.hardware.display.composer3`, `QtiPrivacyRegion`); `vendor.display.enable_privacy_layers=2` on
  this phone.
- HyperOS marks private content itself: `Transaction.setPrivacyDisplay` on task leashes, and per-view
  "privacy shield units" (`View.setRegionPrivacy`, MiuiSystemUI `RegionPrivacyUtil` for notifications). Its
  SurfaceFlinger draws a pixel mask for Xiaomi's panel, which is useless on Samsung's; the mask is now off
  (`OneOSPrivacyPanel.shieldType` sends privacy type 0).
- In HyperOS's `libsurfaceflinger.so` (the set's `libsurfaceflinger_patched.so`, already byte-patched by
  `switcher/patches/hyperos_sf_group.py`; copy in WSL at `~/pd/src/libsurfaceflinger_patched.so`) the QTI path
  to the composer is complete: `QtiOutputExtension::qtiSetPrivacyRegions(HWC2::Layer*, vector<Rect>,
  vector<float>, vector<uint32_t>)` at 0x62b8b0 → `QtiHWComposerExtension::qtiSetPrivacyRegions` 0x5bd484 →
  `QtiAidlComposerHalExtension::qtiSetPrivacyRegions` 0x5bde2c. Only
  `compositionengine::impl::OutputLayer::qtiWritePrivacyRegionsToHWC(HWC2::Layer*, const
  LayerFECompositionState&)` at 0x6263cc is an empty function, and `OutputLayer::writeStateToHWC` (0x623a9c)
  has no call to it. There x19 = OutputLayer, x20 = its composition state (`+0x440` = the HWC2::Layer*),
  x24 = LayerFECompositionState. `MiSurfaceFlingerImpl::setPrivacyMode` reads a per-layer privacy byte at
  LayerFECompositionState `+0x400`.

What I want, in this order:

1. From the library, work out where HyperOS keeps each layer's privacy state (the whole-layer flag and the
   shield units: rect, corner radius), and the layer's display frame.
2. Design the smallest change that makes `writeStateToHWC` pass those rects to
   `QtiOutputExtension::qtiSetPrivacyRegions` for layers that have them (and clears them when they stop),
   in the style of `hyperos_sf_group.py` (exact sha256, exact original bytes, fail closed). Tell me what
   Samsung's composer expects for the index and radius values; One UI's own `surfaceflinger` binary is at
   `/system/bin/surfaceflinger` on the phone for comparison (strings `[GC_PD]`, `qtiWritePrivacyRegionsToHWC`).
3. Make sure HyperOS still computes the shield units with privacy type 0, or say what type must be sent
   instead while keeping Xiaomi's mask invisible.
4. Stage it on the phone, start a HyperOS session, turn on "notifications" privacy only, and check with me
   that only notifications are hidden from the side. Keep the originals in `$STAGE/attic`, and return to
   One UI if SurfaceFlinger does not come up.
5. Wire it into `scripts/make-overlays.sh` and document it in `docs/hyperos-privacy-display.md`.

Use WSL for all heavy work. Do not commit unless I ask.
