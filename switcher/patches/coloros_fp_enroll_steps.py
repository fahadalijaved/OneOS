"""ColorOS: a Galaxy sensor's enrolment countdown in ColorOS's steps (0.5.57).

A Galaxy's fingerprint HAL reports an enrolment's "remaining" as a countdown from 100 (100, 83, 74, ... 0); ColorOS
17's Settings takes it in steps, as OPPO's sensors count (about 20 touches): FingerprintEnrollProcessor.isAvailableProgress
accepts a step only when remaining <= mEnrollAnimationCount (39) and remaining * 60 / 100 <= mEnrollInnerCircleAnimCount
(21), so 74 was "remaining invalid" and the ring never moved (A36, colorosfp3, 2026-12-01, with the total already 100).
FingerprintEnrollClient.onEnrollResult (AIDL) turns a positive remaining r into ceil(r * 20 / 100) before anything sees
it (100 -> 20, 74 -> 15, 1 -> 1, 0 stays 0); coloros_fp_enroll_total.py reports the matching total of 20. In
services.jar. A jar without the method, or already patched, is left alone.

Usage: coloros_fp_enroll_steps.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import glob
import os
import sys

REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl",
                   "FingerprintEnrollClient.smali")
SIG = ".method public onEnrollResult(Landroid/hardware/biometrics/BiometricAuthenticator$Identifier;I)V"
MARK = ":oneos_enroll_steps_keep"
SUPER = "invoke-super {p0, p1, p2}, Lcom/android/server/biometrics/sensors/EnrollClient;->onEnrollResult("


def main(root):
    hits = glob.glob(os.path.join(root, "smali*", REL))
    if len(hits) != 1:
        print("coloros_fp_enroll_steps: no AIDL FingerprintEnrollClient; left alone", file=sys.stderr)
        return
    path = hits[0]
    text = open(path, encoding="utf-8").read()
    if MARK in text:
        print("coloros_fp_enroll_steps: already patched", file=sys.stderr)
        return
    start = text.find(SIG)
    end = text.find(".end method", start)
    if start < 0:
        print("coloros_fp_enroll_steps: no onEnrollResult; left alone", file=sys.stderr)
        return
    body = text[start:end]
    i = body.find(SUPER)
    if i < 0:
        sys.exit("coloros_fp_enroll_steps: onEnrollResult has another shape")
    line_start = body.rfind("\n", 0, i) + 1
    block = ("    # OneOS: a Galaxy's countdown from 100 in ColorOS's 20 steps (coloros_fp_enroll_steps.py).\n"
             f"    if-lez p2, {MARK}\n\n"
             "    mul-int/lit8 p2, p2, 0x14\n\n"
             "    add-int/lit8 p2, p2, 0x63\n\n"
             "    div-int/lit8 p2, p2, 0x64\n\n"
             f"    {MARK}\n")
    body = body[:line_start] + block + body[line_start:]
    open(path, "w", encoding="utf-8").write(text[:start] + body + text[end:])
    print("coloros_fp_enroll_steps: enrolment countdown 100 -> 20 steps", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
