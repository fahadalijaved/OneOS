"""Motorola SystemUI (Hello UI 17) on a Galaxy: SystemUI patches in one APK.

  moto_kum_stale_cancel.py     lock screen fingerprint state survives a late CANCELED (circle and bright spot on every
                               wake, a press no longer opens the lock screen's customise menu)
  moto_msdl_prebaked.py        SystemUI haptics play the Galaxy vibrator's baked effects instead of 10 ms steps
  moto_live_content_height.py  status bar Live Content pill (screen recording, etc.) includes the display cutout in
                               status bar height instead of collapsing to a ~6 dp line on sw600dp foldables

All or none: the APK is built only when each patcher finds its code in the known shape. Prints the smali_*
directories changed, one per line (scripts/make-overlays.sh patch_apk_dex).

Usage: moto_systemui.py <smali root dir>
"""
import os
import subprocess
import sys

PATCHERS = ("moto_kum_stale_cancel.py", "moto_msdl_prebaked.py", "moto_live_content_height.py")


def main(root):
    here = os.path.dirname(os.path.abspath(__file__))
    dirs = []
    for p in PATCHERS:
        r = subprocess.run([sys.executable, "-I", os.path.join(here, p), root], capture_output=True, text=True)
        if r.returncode != 0 or not r.stdout.strip():
            sys.exit(f"moto_systemui: {p}: {(r.stderr or r.stdout).strip() or 'no output'}")
        for d in r.stdout.split():
            if d not in dirs:
                dirs.append(d)
    print("\n".join(dirs))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
