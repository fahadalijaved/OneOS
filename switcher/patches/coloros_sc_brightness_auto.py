"""Let Android choose the brightness path again in ColorOS's LocalDisplayAdapter.

ColorOS's LocalDisplayDevice.loadDisplayDeviceConfig() sets the backlight adapter's force flag from the
canSetBrightnessViaHwc quirk, then sets it to true anyway: every brightness goes through the composer
(SurfaceControl.setDisplayBrightness). Samsung's Snapdragon composers take it; the MediaTek Galaxy As' composer
answers setBrightness UNSUPPORTED, SurfaceFlinger drops the frame and the screen goes black when the slider moves
(Galaxy A16 4G, R3168, x9u_in_1105_a16 r16). Without the forced call the adapter uses the composer only where
SurfaceControl.getDisplayBrightnessSupport() says it can (stock Android), else the lights HAL, which
guest_prepare.sh's BL_LIGHTS curve and guest_start.sh's bridge already expect on those phones.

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
REL = os.path.join("com", "android", "server", "display", "LocalDisplayAdapter$LocalDisplayDevice.smali")


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + REL)]
    if len(hits) != 1:
        sys.exit(f"coloros_sc_brightness_auto: expected one LocalDisplayDevice.smali, found {len(hits)}")
    path = hits[0]
    s = open(path, encoding="utf-8").read()
    m = re.search(r"^\.method private loadDisplayDeviceConfig\(\)V\n.*?^\.end method\n", s, re.S | re.M)
    if not m:
        sys.exit("coloros_sc_brightness_auto: loadDisplayDeviceConfig()V not found")
    body = m.group(0)
    if "canSetBrightnessViaHwc" not in body:
        sys.exit("coloros_sc_brightness_auto: no canSetBrightnessViaHwc quirk call in loadDisplayDeviceConfig")
    n = len(FORCED.findall(body))
    if n == 0:
        print("coloros_sc_brightness_auto: no forced setForceSurfaceControl(true): left as it is", file=sys.stderr)
        return
    if n != 1:
        sys.exit(f"coloros_sc_brightness_auto: {n} forced calls, expected one")
    new = FORCED.sub(r"\1", body)
    open(path, "w", encoding="utf-8").write(s[:m.start()] + new + s[m.end():])
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
