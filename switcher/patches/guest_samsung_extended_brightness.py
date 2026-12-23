#!/usr/bin/env python3
"""Hook LightsService$LightImpl.setBrightness(FI)V for Treble Samsung extended brightness.

When persist.sys.phh.samsung_backlight=1, delegates LIGHT_ID_BACKLIGHT (0) writes to
OneOSSamsungBacklight.trySet(int, float) so the slider spans the panel's full sysfs
max_brightness (e.g. 0..459 on Galaxy S21) without fighting Samsung's 0..255 Lights HAL.
Inactive (zero-cost fall-through) whenever persist.sys.phh.samsung_backlight is unset/0.

Usage: guest_samsung_extended_brightness.py <decoded services.jar dir>
"""
import glob
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
HELPER_SMALI = os.path.join(HERE, "OneOSSamsungBacklight.smali")
HELPER_DESC = "Lcom/android/server/lights/OneOSSamsungBacklight;"


def find_smali(root, rel):
    hits = sorted(glob.glob(os.path.join(root, "smali*", rel)))
    return hits[0] if hits else None


def dex_dir(root, path):
    return os.path.relpath(path, root).split(os.sep)[0]


def main(root):
    if not os.path.isfile(HELPER_SMALI):
        sys.exit(f"guest_samsung_extended_brightness: missing {HELPER_SMALI}")
    target = find_smali(root, "com/android/server/lights/LightsService$LightImpl.smali")
    if not target:
        print("guest_samsung_extended_brightness: LightsService$LightImpl.smali not found, skipping", file=sys.stderr)
        return
    tdir = dex_dir(root, target)
    changed_dirs = set()

    txt = open(target, encoding="utf-8").read()
    already_hooked = f"{HELPER_DESC}->trySet(IF)Z" in txt
    m = None
    if not already_hooked:
        m = re.search(
            r"(\.method public setBrightness\(FI\)V\b.*?)(:try_start_\d+\s*\n\s*"
            r"invoke-static \{([vp]\d+)\}, Lcom/android/internal/display/BrightnessSynchronizer;->brightnessFloatToInt\(F\)I)",
            txt,
            re.S,
        )
        if not m:
            print(
                "guest_samsung_extended_brightness: AOSP setBrightness(FI)V anchor not found, skipping (OEM LightsService)",
                file=sys.stderr,
            )
            return

    # Install OneOSSamsungBacklight.smali alongside LightsService$LightImpl.smali only once anchor is verified.
    dst_helper = os.path.join(root, tdir, "com/android/server/lights/OneOSSamsungBacklight.smali")
    if not os.path.isfile(dst_helper) or "trySet(IF)Z" not in open(dst_helper, encoding="utf-8").read():
        shutil.copyfile(HELPER_SMALI, dst_helper)
        changed_dirs.add(tdir)

    if not already_hooked:
        r_brt = m.group(3)
        # p0 is `this` in non-static setBrightness(FI)V; v0 is dead at :cond_1 right before shl-int/lit8 v0.
        inject = (
            f"{m.group(2).splitlines()[0]}\n"
            f"    iget-object v0, p0, Lcom/android/server/lights/LightsService$LightImpl;->mHwLight:Landroid/hardware/light/HwLight;\n\n"
            f"    iget v0, v0, Landroid/hardware/light/HwLight;->id:I\n\n"
            f"    invoke-static {{v0, {r_brt}}}, {HELPER_DESC}->trySet(IF)Z\n\n"
            f"    move-result v0\n\n"
            f"    if-eqz v0, :cond_oneos_bl_fallback\n\n"
            f"    monitor-exit p0\n\n"
            f"    return-void\n\n"
            f"    :cond_oneos_bl_fallback\n"
            + "\n".join(m.group(2).splitlines()[1:])
        )
        start = m.start(2)
        end = m.end(2)
        txt = txt[:start] + inject + txt[end:]
        open(target, "w", encoding="utf-8").write(txt)
        changed_dirs.add(tdir)

    print(f"guest_samsung_extended_brightness: changed {len(changed_dirs)} dex dir(s)", file=sys.stderr)
    for d in sorted(changed_dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
