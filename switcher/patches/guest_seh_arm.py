"""Arm the panel's local HBM while the guest's fingerprint overlay is up, as One UI does (0.5.56).

On a Galaxy with an optical in-display sensor One UI writes /sys/class/lcd/panel/local_hbm 1 (armed) as soon as its
fingerprint icon is shown, 2 while a finger is down, back to 1 on lift and 0 when the icon goes away (measured on the
A36's One UI fingerprint enrolment, 2026-11-29). The guest went 0 -> 2 on each touch (OneOSSehTouch): from cold the
spot lit too late, the sensor captured in the dark and ~30% of enrolment captures were BAD_QUALITY (A36, Evolution X).

SensorOverlays.show(...) and SensorOverlays.hide(I) are where the framework shows and hides the UDFPS overlay for every
enrolment, authentication and detection client; their entries now call OneOSSehTouch.arm() and disarm(), which do
nothing on a phone without /data/system/oneos_fp_lhbm. Needs guest_seh_touch.py's helper (OneOSSehTouch with arm and
disarm; refreshed here from the checked-in smali). A jar that already has the calls is left as it is.

Usage: guest_seh_arm.py <smali root dir> [helper smali]
Prints the smali_* directories it changed, one per line.
"""
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SO_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "SensorOverlays.smali")
HELPER_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl", "OneOSSehTouch.smali")
HELPER = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;"
SHOW = ".method public show(IILcom/android/server/biometrics/sensors/AcquisitionClient;)V"
HIDE = ".method public hide(I)V"


def one(root, rel):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + rel)]
    return hits


def entry(lines, i):
    """Index of the first instruction of the method whose header is lines[i]."""
    j = i + 1
    depth = 0
    while j < len(lines):
        t = lines[j].strip()
        if t.startswith(".annotation"):
            depth += 1
            j += 1
            continue
        if t == ".end annotation":
            depth -= 1
            j += 1
            continue
        if depth > 0 or t == "" or t.startswith(".locals") or t.startswith(".registers") or t.startswith(".param") \
                or t == ".end param" or t.startswith(".line") or t.startswith("#"):
            j += 1
            continue
        return j
    sys.exit("guest_seh_arm: method has no instructions")


def main(root, helper=None):
    so = one(root, SO_REL)
    hp = one(root, HELPER_REL)
    if len(so) != 1:
        sys.exit(f"guest_seh_arm: expected one SensorOverlays.smali, found {len(so)}")
    if len(hp) != 1:
        sys.exit("guest_seh_arm: OneOSSehTouch is not in this jar (run guest_seh_touch.py first)")
    lines = open(so[0], encoding="utf-8").read().split("\n")
    if any(HELPER + "->arm()V" in l for l in lines):
        print("guest_seh_arm: already in this jar", file=sys.stderr)
        return
    out, done = list(lines), 0
    for header, call in ((HIDE, "disarm"), (SHOW, "arm")):
        idx = [k for k, l in enumerate(out) if l.strip() == header]
        if len(idx) != 1:
            sys.exit(f"guest_seh_arm: {header} is not there once")
        e = entry(out, idx[0])
        out[e:e] = [f"    # OneOS: local HBM {'armed while the fingerprint overlay is up' if call == 'arm' else 'off when it goes'}"
                    f" (patches/guest_seh_arm.py).",
                    f"    invoke-static {{}}, {HELPER}->{call}()V", ""]
        done += 1
    open(so[0], "w", encoding="utf-8").write("\n".join(out))
    shutil.copyfile(helper or os.path.join(HERE, "OneOSSehTouch.smali"), hp[0])
    print("guest_seh_arm: local HBM armed (1) while the fingerprint overlay is up, as One UI", file=sys.stderr)
    dirs = {os.path.relpath(so[0], root).split(os.sep)[0], os.path.relpath(hp[0], root).split(os.sep)[0]}
    for d in sorted(dirs):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
