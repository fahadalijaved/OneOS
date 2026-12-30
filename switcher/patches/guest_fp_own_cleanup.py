"""Let the guest manage ITS OWN fingerprint templates when it enrols under the throwaway secure user (0.5.56).

guest_no_biometric_cleanup.py and guest_no_biometric_remove.py stop the guest from removing sensor templates, because
the guest's sensor session used to be One UI's user 0: an "unknown" template or a "Delete" was One UI's. With
ONEOS_GUEST_FP_OWN (guest_fp_own.py) the guest's FINGERPRINT session is user 90 (createSession remapped), so every
fingerprint template it can enumerate or remove is its own; One UI's User_0 is never reachable through it. Blocking
cleanup there left orphans: enrolments whose guest list had been replaced at a start stayed on the sensor, and with
four templates (1:2:3:4, the guest knowing 3 and 4) the secure side failed every identify ("BAuth_Identify_Init Fail",
qsapp 51) and the lock screen restarted authentication in a loop (A36 Evolution X, 2026-11-29).

When OneOSGuestFp.on():
  * InternalCleanupClient.startCleanupUnknownHalTemplates skips the guard for the AIDL FingerprintInternalCleanupClient
    only (the face cleanup client shares the method and its session is still One UI's user 0: still guarded);
  * FingerprintRemovalClient.startHalOperation (AIDL) skips the guard, so Settings can delete a guest fingerprint.
Otherwise both guards run exactly as before.

0.5.79 test 17: the removal check is OneOSGuestFp.own(), not on(): also on Samsung's HIDL fingerprint HAL (S23 FE, S22s,
F55, A52s; guest_fp_own_hidl.py), where the AIDL removal client reaches the HAL through HidlToAidlSessionAdapter, whose
mUserId reads go through mapUser (own() -> group 90). R3913 (S23 FE ColorOS): setActiveGroup(90, .../User_90),
enroll(gid=90), and "removal refused" on Delete. The start-up cleanup stays on on() (AIDL only): on HIDL phones it
stays guarded (R2988 was that cleanup). A jar patched before (on() in the removal check) is moved to own(). Runs after those two patches and guest_fp_own.py. A jar that already has
this is left as it is.

Usage: guest_fp_own_cleanup.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import os
import sys

FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
CLEANUP_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "InternalCleanupClient.smali")
REMOVAL_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl",
                           "FingerprintRemovalClient.smali")
FP_CLEANUP = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/FingerprintInternalCleanupClient;"
CLEANUP_MARK = ("    # OneOS: the sensors are the phone's; templates the guest does not know are One UI's.",
                "iget-object v0, p0, Lcom/android/server/biometrics/sensors/InternalCleanupClient;->mUnknownHALTemplates:Ljava/util/ArrayList;")
REMOVAL_MARK = ("    # OneOS: the sensors are the phone's; a fingerprint or face listed here is One UI's. Never removed.",
                'const-string v0, "BiometricsRemoval"')


def one(root, rel):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + rel)]
    if len(hits) != 1:
        sys.exit(f"guest_fp_own_cleanup: expected one {rel}, found {len(hits)}")
    return hits[0]


def guard_end(lines, start):
    """Index of the guard's return-void (the first after start)."""
    for k in range(start, len(lines)):
        if lines[k].strip() == "return-void":
            return k
    sys.exit("guest_fp_own_cleanup: guard has no return-void")


def _is_stripped_guard_span(lines, s, e, mark):
    if e - s > 25:
        return False
    span = "\n".join(lines[s:e + 1])
    if ".end method" in span:
        return False
    if "->onClientFinished(Lcom/android/server/biometrics/sensors/BaseClientMonitor;Z)V" not in span:
        return False
    if "Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;)I" not in span:
        return False
    if "mUnknownHALTemplates" in mark[1] and "Ljava/util/ArrayList;->clear()V" not in span:
        return False
    return True


def patch(path, mark, pre, tag, method):
    lines = open(path, encoding="utf-8").read().split("\n")
    if tag == "r":
        # A removal check from before test 17 (on(): AIDL only) becomes own() (AIDL and HIDL).
        for k in range(len(lines) - 4):
            if lines[k].strip() == f"invoke-static {{}}, {FP}->on()Z" and \
                    any(l.strip() == "if-nez v0, :oneos_fp_own_r_skip" for l in lines[k + 1:k + 5]):
                lines[k] = lines[k].replace("->on()Z", "->own()Z")
                open(path, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
                return True
        if any(f"{FP}->own()Z" in l for l in lines):
            return False
    elif any(f"{FP}->on()Z" in l for l in lines):
        return False
    # The guard's comment in a fresh build; its first instruction in a rebuilt + re-decoded jar (comments are gone).
    idx = [k for k, l in enumerate(lines) if l == mark[0]]
    stripped_fallback = False
    if len(idx) != 1:
        # First match after the guarded method's header (the method's own code uses the same instruction later).
        h = [k for k, l in enumerate(lines) if l.startswith(".method") and method in l]
        end_m = next((k for k in range(h[0] + 1, len(lines)) if lines[k].strip() == ".end method"), len(lines)) if h else 0
        idx = [k for k, l in enumerate(lines) if h and h[0] < k < end_m and l.strip() == mark[1]][:1]
        stripped_fallback = True
    if len(idx) != 1:
        sys.exit(f"guest_fp_own_cleanup: guard not found once in {path}")
    s = idx[0]
    e = guard_end(lines, s)
    if stripped_fallback and not _is_stripped_guard_span(lines, s, e, mark):
        sys.exit(f"guest_fp_own_cleanup: stripped guard signature mismatch in {path}")
    lines[e + 1:e + 1] = ["", f"    :oneos_fp_own_{tag}_skip"]
    lines[s:s] = pre + [f"    :oneos_fp_own_{tag}_guard"]
    open(path, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
    return True


def main(root):
    changed = set()
    cleanup = one(root, CLEANUP_REL)
    pre_c = [
        "    # OneOS fp-own: the guest's fingerprint session is the throwaway user 90; its unknown templates are its",
        "    # own leftovers, so the fingerprint cleanup runs (face stays guarded) (patches/guest_fp_own_cleanup.py).",
        f"    invoke-static {{}}, {FP}->on()Z",
        "",
        "    move-result v0",
        "",
        "    if-eqz v0, :oneos_fp_own_c_guard",
        "",
        f"    instance-of v0, p0, {FP_CLEANUP}",
        "",
        "    if-nez v0, :oneos_fp_own_c_skip",
        "",
    ]
    if patch(cleanup, CLEANUP_MARK, pre_c, "c", "startCleanupUnknownHalTemplates()V"):
        changed.add(os.path.relpath(cleanup, root).split(os.sep)[0])
    removal = one(root, REMOVAL_REL)
    pre_r = [
        "    # OneOS fp-own: this session is the throwaway user 90; a guest fingerprint may be deleted",
        "    # (patches/guest_fp_own_cleanup.py).",
        f"    invoke-static {{}}, {FP}->own()Z",
        "",
        "    move-result v0",
        "",
        "    if-nez v0, :oneos_fp_own_r_skip",
        "",
    ]
    if patch(removal, REMOVAL_MARK, pre_r, "r", "startHalOperation()V"):
        changed.add(os.path.relpath(removal, root).split(os.sep)[0])
    if not changed:
        print("guest_fp_own_cleanup: already in this jar", file=sys.stderr)
        return
    print("guest_fp_own_cleanup: with ONEOS_GUEST_FP_OWN the guest cleans up and deletes its own fingerprint templates",
          file=sys.stderr)
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1])
