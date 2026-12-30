"""Motorola's fingerprint HAL notices skipped: there is no Motorola fingerprint HAL on a Galaxy (Hello UI 17, A36 12-20).

Motorola's services tell their own fingerprint HAL about every touch (MotBiometricFingerprint.notifyMotFingerprintHal
from FingerprintAuthenticationClient.onPointerDown/onPointerUp, UdfpsHelper, MotoExtHwService; notifyCliState,
notifyTwoFactorAuth), all through the native setFodHalStateNative, which looks up
com.motorola.hardware.biometric.fingerprint.IMotoFingerPrint/default. On a Galaxy that service never exists, so each
call waited 5 s ("Waiting for service ... IMotoFingerPrint/default", "didn't start. Returning NULL") on the fingerprint
thread before the standard ISession.onPointerDown went to Samsung's HAL. Samsung's HAL had already matched on the first
press (IDENTIFY_SUCCESS) and held the result until that onPointerDown came: the lock screen unlocked only after 3-4
presses, 5 s late (owner's A36: "have to twist and turn"). Each public method that calls setFodHalStateNative returns
at once; nothing else in Motorola's or Android's code is changed.

Usage: moto_fod_hal_absent.py <smali root dir>
Prints the smali_* directory (dex file) it changed; prints nothing on an image without Motorola's
MotBiometricFingerprint (every other OS). Exits with a message and changes nothing when the class is there but no
method calls the native.
"""
import os
import re
import sys

CLASS = re.compile(r"^\.class (?:public |final )*Lcom/motorola/server/fingerprint/MotBiometricFingerprint;$")
NATIVE = "Lcom/motorola/server/fingerprint/MotBiometricFingerprint;->setFodHalStateNative(II)V"
MARK = "    # OneOS: moto_fod_hal_absent: no Motorola fingerprint HAL on a Galaxy (each lookup waited 5 s)"


def main(root):
    found = []
    for dirpath, _, files in os.walk(root):
        if "MotBiometricFingerprint.smali" in files:
            path = os.path.join(dirpath, "MotBiometricFingerprint.smali")
            if CLASS.match(open(path).readline().strip()):
                found.append(path)
    if not found:
        return
    if len(found) != 1:
        sys.exit(f"moto_fod_hal_absent: MotBiometricFingerprint found {len(found)} times")
    path = found[0]
    lines = open(path).read().split("\n")
    if MARK in lines:
        sys.exit("moto_fod_hal_absent: already patched")
    patched = []
    k = 0
    while k < len(lines):
        m = re.match(r"^\.method public (?!static|native)(?:final )?(\w+)\(.*\)V$", lines[k])
        if not m:
            k += 1
            continue
        end = next(j for j in range(k, len(lines)) if lines[j] == ".end method")
        if any(NATIVE in lines[j] for j in range(k, end)):
            loc = next((j for j in range(k, end) if re.match(r"^\s*\.(locals|registers) \d+$", lines[j])), None)
            if loc is None:
                sys.exit(f"moto_fod_hal_absent: {m.group(1)} has no .locals")
            at = loc + 1
            while True:
                s = lines[at].strip()
                if s == "" or s.startswith(".param") or s == ".end param":
                    at += 1
                elif s.startswith(".annotation"):
                    while lines[at].strip() != ".end annotation":
                        at += 1
                    at += 1
                else:
                    break
            lines[at:at] = [MARK, "    return-void", ""]
            patched.append(m.group(1))
            end += 3
        k = end + 1
    if not patched:
        sys.exit("moto_fod_hal_absent: no public method calls setFodHalStateNative")
    open(path, "w").write("\n".join(lines))
    print(f"moto_fod_hal_absent: {', '.join(patched)}", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
