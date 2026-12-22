#!/usr/bin/env python3
"""Motorola Settings (SettingsMoto, Hello UI 17) on a Galaxy: biometric enrolment & About Phone hardware patches in one APK.

  moto_face_hal_camera.py    face HAL owns the front camera while rendering live preview into the
                             TextureView Surface (4:3 aspect fix, localized 3-stage pose guidance,
                             Samsung INSUFFICIENT spam suppression)
  moto_sfps_find_sensor.py   side-fingerprint FindSensor proceeds to enrolling when no Lottie view
                             is present (otherwise hung after the first sensor touch)
  moto_about_hardware.py     About Phone Camera & Display cards show real host physical cameras and
                             canonical single/dual-panel display resolutions

All or none: the APK is built only when each patcher finds its code in the known shape. Prints
the smali_* directories changed, one per line (scripts/make-overlays.sh patch_apk_dex).

Usage: moto_settings.py <smali root dir>
"""
import os
import subprocess
import sys

PATCHERS = ("moto_face_hal_camera.py", "moto_sfps_find_sensor.py", "moto_about_hardware.py")


def main(root):
    here = os.path.dirname(os.path.abspath(__file__))
    dirs = []
    for p in PATCHERS:
        r = subprocess.run([sys.executable, "-I", os.path.join(here, p), root], capture_output=True, text=True)
        if r.returncode != 0 or not r.stdout.strip():
            sys.exit(f"moto_settings: {p}: {(r.stderr or r.stdout).strip() or 'no output'}")
        for d in r.stdout.split():
            if d not in dirs:
                dirs.append(d)
    print("\n".join(dirs))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
