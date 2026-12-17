#!/usr/bin/env python3
"""Side fingerprint enrolment in Google's Settings (SettingsGoogle) on a Galaxy with a side sensor.

Google's side-sensor enrolment screen (biometrics/sfps) asks Pixel's fingerprint HAL extension
(com.google.hardware.biometrics.sidefps.IFingerprintExt) when to pause enrolment:
PauseEnrollUseCase.getPauseEnrollThreshold() and resumeEnroll(). Without an extension both log
"Failed to connect to the fingerprint extension" and go on (threshold -1, no pause). On a Galaxy the
extension the supplier finds is not Google's, and the call came back as an IllegalArgumentException,
which the methods do not catch (they catch RemoteException only): Settings crashed in
EnrollSfpsFragment.onViewCreated every time enrolment opened (A15 SM-A155F on Pixel 18, 0.5.62,
report d64d77ce6eaece00).

Both methods also catch RuntimeException into their RemoteException handler (logged, then the same
result as without an extension). Fail-closed: each method must have exactly one such catch line.

Usage: pixel_sfps_pause_enroll.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import sys

CANDIDATES = (
    os.path.join("com", "google", "android", "settings", "biometrics", "sfps", "widget", "PauseEnrollUseCase.smali"),
    os.path.join("com", "google", "android", "settings", "biometrics", "sfps", "widget", "FingerprintExtUtils.smali"),
)
MARK = "# OneOS: pixel_sfps_pause_enroll"
CATCH = "    .catch Landroid/os/RemoteException; {:try_start_0 .. :try_end_0} :catch_0"
ADDED = (CATCH + "\n" + "    " + MARK + ": a Galaxy's HAL extension is not Google's (IllegalArgumentException)\n" +
         "    .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0")
METHODS = (".method public final getPauseEnrollThreshold()I", ".method public final resumeEnroll()V")


def find(root):
    hits = [os.path.join(root, d, rel) for d in sorted(os.listdir(root))
            if d.startswith("smali")
            for rel in CANDIDATES
            if os.path.isfile(os.path.join(root, d, rel))]
    if len(hits) != 1:
        sys.exit(f"pixel_sfps_pause_enroll: PauseEnrollUseCase/FingerprintExtUtils found {len(hits)} times (1 expected)")
    return hits[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    path = find(root)
    text = open(path).read()
    if MARK in text:
        sys.exit("pixel_sfps_pause_enroll: already patched")
    out = []
    for part in text.split(".end method"):
        head = next((m for m in METHODS if m in part), None)
        if head is not None:
            if part.count(CATCH) != 1 or "invoke-interface {p0}, Lcom/google/hardware/biometrics/sidefps/IFingerprintExt;->" not in part:
                sys.exit(f"pixel_sfps_pause_enroll: {head.split()[-1]} is not in the expected shape")
            part = part.replace(CATCH, ADDED)
        out.append(part)
    new = ".end method".join(out)
    if new.count(MARK) != len(METHODS):
        sys.exit(f"pixel_sfps_pause_enroll: changed {new.count(MARK)} methods ({len(METHODS)} expected)")
    open(path, "w").write(new)
    print(f"pixel_sfps_pause_enroll: {os.path.basename(path)} catches RuntimeException from the HAL extension", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
