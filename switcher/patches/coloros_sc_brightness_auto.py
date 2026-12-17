"""Let Android choose the brightness path again in ColorOS's LocalDisplayAdapter, on MediaTek Galaxies only.

ColorOS's LocalDisplayDevice.loadDisplayDeviceConfig() sets the backlight adapter's force flag from the
canSetBrightnessViaHwc quirk, then sets it to true anyway: every brightness goes through the composer
(SurfaceControl.setDisplayBrightness). Samsung's Snapdragon composers take it; the MediaTek Galaxy As' composer
answers setBrightness UNSUPPORTED, SurfaceFlinger drops the frame and the screen goes black when the slider moves
(Galaxy A16 4G, R3168, x9u_in_1105_a16 r16). Without the forced call the adapter uses the composer only where
SurfaceControl.getDisplayBrightnessSupport() says it can (stock Android), else the lights HAL, which
guest_prepare.sh's BL_LIGHTS curve and guest_start.sh's bridge already expect on those phones.

0.5.77: only where persist.oneos.bl_hwc_auto is true (guest_props.sh: MediaTek Galaxies). r17-r20 dropped the forced
call on every One UI 8 phone, and ColorOS's app open/close stuttered on the S23 FE and F55 from 0.5.74 (Zeydush, Harsh
12-14; the A36's set never had it and stayed smooth). The forced call now stays, behind
SystemProperties.getBoolean("persist.oneos.bl_hwc_auto", false): a fresh image's forced call is wrapped, and a set
built with the old patch (the forced call gone, the quirk call right before return-void) gets it back, wrapped.

Usage: coloros_sc_brightness_auto.py <smali root dir>
Prints the smali_* directory it changed (nothing when the forced call is not there).
"""
import os
import re
import sys

A = "Lcom/android/server/display/LocalDisplayAdapter$BacklightAdapter;"
FORCED = re.compile(
    r"(    invoke-virtual \{v\d+, v\d+\}, " + re.escape(A) + r"->setForceSurfaceControl\(Z\)V\n)"
    r"\n(?:    \.line \d+\n)?"
    r"    iget-object (v\d+), p0, Lcom/android/server/display/LocalDisplayAdapter\$LocalDisplayDevice;->mBacklightAdapter:"
    + re.escape(A) + r"\n\n"
    r"    const/4 (v\d+), 0x1\n\n"
    r"    invoke-virtual \{\2, \3\}, " + re.escape(A) + r"->setForceSurfaceControl\(Z\)V\n")
PROP = "persist.oneos.bl_hwc_auto"
LABEL = ":oneos_bl_hwc_auto"
BUILT = re.compile(
    r"(    invoke-virtual \{v\d+, v\d+\}, " + re.escape(A) + r"->setForceSurfaceControl\(Z\)V\n)"
    r"\n(?:    \.line \d+\n)?    return-void\n")


def gate(adapter, flag):
    """The forced call, skipped when PROP is true. Both registers are free here: the original loads them anew."""
    return (f"\n    const-string {flag}, \"{PROP}\"\n\n    const/4 {adapter}, 0x0\n\n"
            f"    invoke-static {{{flag}, {adapter}}}, Landroid/os/SystemProperties;->getBoolean(Ljava/lang/String;Z)Z\n\n"
            f"    move-result {flag}\n\n    if-nez {flag}, {LABEL}\n\n"
            f"    iget-object {adapter}, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice;->mBacklightAdapter:{A}\n\n"
            f"    const/4 {flag}, 0x1\n\n    invoke-virtual {{{adapter}, {flag}}}, {A}->setForceSurfaceControl(Z)V\n\n    {LABEL}\n")


REL = os.path.join("com", "android", "server", "display", "LocalDisplayAdapter$LocalDisplayDevice.smali")


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + REL)]
    if len(hits) != 1:
        sys.exit(f"coloros_sc_brightness_auto: expected one LocalDisplayDevice.smali, found {len(hits)}")
    path = hits[0]
    s = open(path, encoding="utf-8").read()
    m = re.search(r"^\.method private loadDisplayDeviceConfig\(\)V\n.*?^\.end method\n", s, re.S | re.M)
    # Not ColorOS's LocalDisplayAdapter (One UI's has no loadDisplayDeviceConfig()V, AOSP's no quirk call):
    # make-overlays.sh runs this over every image, so nothing to do there (One UI 9.5 r15 stopped here 12-15).
    if not m or "canSetBrightnessViaHwc" not in m.group(0):
        print("coloros_sc_brightness_auto: no ColorOS canSetBrightnessViaHwc call in loadDisplayDeviceConfig: left as it is",
              file=sys.stderr)
        return
    body = m.group(0)
    if LABEL in body:
        print("coloros_sc_brightness_auto: already gated on " + PROP + ": left as it is", file=sys.stderr)
        return
    n = len(FORCED.findall(body))
    if n > 1:
        sys.exit(f"coloros_sc_brightness_auto: {n} forced calls, expected one")
    if n == 1:
        new = FORCED.sub(lambda m: m.group(1) + gate(m.group(2), m.group(3)), body)
    else:
        # A set built with the r17 patch: the quirk call ends the method.
        m2 = BUILT.search(body)
        if not m2:
            print("coloros_sc_brightness_auto: no forced setForceSurfaceControl(true): left as it is", file=sys.stderr)
            return
        new = body[:m2.end(1)] + gate("v0", "v1") + body[m2.end(1):]
    open(path, "w", encoding="utf-8").write(s[:m.start()] + new + s[m.end():])
    print(os.path.relpath(path, root).split(os.sep)[0])

if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
