"""Finger down and finger up from a Galaxy's fingerprint HAL, for HyperOS's fingerprint service.

HyperOS's fingerprint service is made for Xiaomi's HAL, which reports a finger on the sensor as the vendor
acquired code 22 and its leaving as 23 (miui-services, FingerprintServiceStubImpl.isFingerDownAcquireCode and
isFingerUpAcquireCode). On those the service sends the keyguard its own acquired 100 and 101, which start and
stop the lock screen's fingerprint animation (SystemUI, KeyguardUpdateMonitor: onFpsPointerDown / onFpsPointerUp),
and tells the power manager (extCmdAndArgs 100), which wakes the screen while the match still runs.

Samsung's HAL reports 10002 ("capture start") and 10004 ("finger leave"). HyperOS knew neither: the lock screen
showed no fingerprint animation and the screen woke only after the match (owner, S26 Ultra, 2026-12-03:
"1s lag after pressing fingerprint", "the fp anim aint working").

This patch turns the two Samsung codes into Xiaomi's at the top of both AidlResponseHandler.onAcquired methods
(OneOSGuestFp.fpVendor); every other code passes as it is. It needs the helper class of guest_fp_own.py in the
tree (it replaces it with the current one, which has fpVendor) and Xiaomi's FingerprintServiceStub call in the
handler; a tree without either, or already carrying the patch, is left alone: a note on stderr, nothing on
stdout, exit 0. Every anchor must match exactly once, or the build stops.

Usage: hyperos_fp_finger_codes.py <smali root dir> [helper smali]
Prints the smali_* directories (dex files) it changed, one per line.
"""

import os
import shutil
import sys

FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
HELPER_REL = os.path.join(
    "com", "android", "server", "locksettings", "OneOSGuestFp.smali"
)
RESP_REL = os.path.join(
    "com",
    "android",
    "server",
    "biometrics",
    "sensors",
    "fingerprint",
    "aidl",
    "AidlResponseHandler.smali",
)
MI_STUB = "Lcom/android/server/biometrics/sensors/fingerprint/FingerprintServiceStub;->handleAcquiredInfo("
METHODS = (".method public onAcquired(BI)V", ".method public onAcquired(II)V")
FIRST = "    const-class v0, "
BLOCK = (
    "    # OneOS: Samsung's finger down and finger up vendor codes as Xiaomi's, which this system's fingerprint\n"
    "    # service knows (hyperos_fp_finger_codes.py).\n"
    "    invoke-static {p2}, " + FP + "->fpVendor(I)I\n\n"
    "    move-result p2\n\n"
)


def fail(msg):
    sys.exit("hyperos_fp_finger_codes: " + msg)


def one(root, rel):
    hits = [
        os.path.join(d, f)
        for d, _, fs in os.walk(root)
        for f in fs
        if os.path.join(d, f).endswith(os.sep + rel)
    ]
    return hits[0] if len(hits) == 1 else None


def dex_dir(path, root):
    return os.path.relpath(path, root).split(os.sep)[0]


def hook(text, method):
    """text with BLOCK before the method's first instruction (a const-class into v0)."""
    if text.count(method) != 1:
        fail(method + " not found once in the fingerprint AidlResponseHandler")
    m = text.find(method)
    i = text.find(FIRST, m)
    if i < 0 or i > text.find(".end method", m):
        fail(method + " does not start with a const-class into v0")
    return text[:i] + BLOCK + text[i:]


def main(root, helper_smali=None):
    helper = one(root, HELPER_REL)
    resp = one(root, RESP_REL)
    if not helper:
        print(
            "hyperos_fp_finger_codes: no OneOSGuestFp (guest_fp_own.py did not run); left alone",
            file=sys.stderr,
        )
        return
    if not resp:
        print(
            "hyperos_fp_finger_codes: no AIDL fingerprint response handler; left alone",
            file=sys.stderr,
        )
        return
    text = open(resp, encoding="utf-8").read()
    if MI_STUB not in text:
        print(
            "hyperos_fp_finger_codes: not Xiaomi's fingerprint service; left alone",
            file=sys.stderr,
        )
        return
    if FP + "->fpVendor(I)I" in text:
        print("hyperos_fp_finger_codes: already applied", file=sys.stderr)
        return

    src = helper_smali or os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "OneOSGuestFp.smali"
    )
    if "fpVendor(I)I" not in open(src, encoding="utf-8").read():
        fail(f"{src} has no fpVendor (run scripts/build-guest-fp-smali.sh)")

    for method in METHODS:
        text = hook(text, method)
    open(resp, "w", encoding="utf-8").write(text)
    shutil.copyfile(src, helper)

    print(
        "hyperos_fp_finger_codes: Samsung's finger down and up reach HyperOS's fingerprint service as Xiaomi's",
        file=sys.stderr,
    )
    for d in sorted({dex_dir(resp, root), dex_dir(helper, root)}):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
