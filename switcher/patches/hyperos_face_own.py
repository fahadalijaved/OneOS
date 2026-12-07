"""The guest's own face in the phone's face HAL, under the throwaway secure user of guest_fp_own.py (HyperOS).

guest_fp_own.py gives the guest its own fingerprints: a separate gatekeeper user (uid 90) enrolled with the guest
PIN mints a genuine HardwareAuthToken, and the fingerprint HAL session is opened for user 90, so One UI's user-0
templates are never listed, matched or removed. A system whose face unlock is the framework's FaceService on the
phone's AIDL face HAL (HyperOS 4 Global: "support_tee_face_unlock", see OneOSFaceGate and
hyperos_face_enrolled.py) gets the same for faces. The token is the same one: LockSettingsService's
verifyGatekeeperPasswordHandle hook (guest_fp_own.py, hook 2) answers a face enrolment's challenge as well.

Three changes, each guarded by OneOSGuestFp.faceOn() (guest_prepare.sh writes data/system/oneos_guest_face_own
for ONEOS_GUEST_FACE_OWN=1 next to the fingerprint flag; off -> the jar behaves as with guest_fp_own.py alone):

  1. FaceStartUserClient.startHalOperation, at createSession: mapFaceUser(userId) turns user 0 into uid 90.
     A null session from the HAL becomes a RemoteException there (the method's own catch), with or without
     the flag: AOSP dereferences it, which ended system_server.
  2. InternalCleanupClient.startCleanupUnknownHalTemplates: the AIDL FaceInternalCleanupClient skips the guard
     like the fingerprint one (guest_fp_own_cleanup.py): an unknown face template in that session is the guest's.
  3. FaceRemovalClient.startHalOperation (AIDL) skips the removal guard, so Settings can delete a guest face.
  4. AidlResponseHandler.onEnrollmentProgress passes on only the final step (remaining 0): HyperOS's enrol
     screen takes any progress for "enrolled" (Xiaomi's HAL sends one), Samsung's HAL sends eight.

This is the HyperOS patch. patches/guest_face_own.py (0.5.57) is the one for a system that enrols through its
own Face Unlock app (ColorOS): it hooks the same createSession call under the fingerprint flag alone, so a tree
takes one of the two, and this one leaves a tree with that hook alone.

Runs after guest_fp_own.py and guest_fp_own_cleanup.py (it needs the helper and the cleanup's fingerprint check).
The helper class in the jar is replaced by the current one (it gained faceOn and mapFaceUser). A tree without
those patches or without the AIDL face classes is left alone: a note on stderr, nothing on stdout, exit 0.
Every anchor must match exactly once, or the build stops (fail closed).

Usage: hyperos_face_own.py <smali root dir> [helper smali]
Prints the smali_* directories (dex files) it changed, one per line.
"""

import os
import re
import shutil
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import guest_fp_own_cleanup as cu  # noqa: E402

FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
SENSORS = os.path.join("com", "android", "server", "biometrics", "sensors")
HELPER_REL = os.path.join(
    "com", "android", "server", "locksettings", "OneOSGuestFp.smali"
)
FSU_REL = os.path.join(SENSORS, "face", "aidl", "FaceStartUserClient.smali")
REMOVAL_REL = os.path.join(SENSORS, "face", "aidl", "FaceRemovalClient.smali")
CLEANUP_REL = os.path.join(SENSORS, "InternalCleanupClient.smali")
FP_CLEANUP = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/FingerprintInternalCleanupClient;"
FACE_CLEANUP = (
    "Lcom/android/server/biometrics/sensors/face/aidl/FaceInternalCleanupClient;"
)
FSU_CREATESESSION = (
    "invoke-interface {v0, v2, v3, v4}, "
    "Landroid/hardware/biometrics/face/IFace;->createSession(IIL"
    "android/hardware/biometrics/face/ISessionCallback;)"
    "Landroid/hardware/biometrics/face/ISession;"
)
# guest_fp_own_cleanup.py's check in startCleanupUnknownHalTemplates. The label names are apktool's after a
# rebuild + re-decode, so both are taken from the instructions.
FP_CHECK = re.compile(
    r"    if-eqz v0, (:\S+)\n\n    instance-of v0, p0, "
    + re.escape(FP_CLEANUP)
    + r"\n\n    if-nez v0, (:\S+)\n"
)


# createSession's answer. Samsung's face HAL returns no session when it cannot use the user's folder
# (/data/vendor_de/<user>/facedata; S26 Ultra, 2026-12-03: "setStorePath ... No such file or directory" for user
# 90), and AOSP's next line dereferences it: system_server died in FaceHandler and the session returned to One UI.
FSU_RESULT = FSU_CREATESESSION + "\n\n    move-result-object v2\n"
FSU_NULL_GUARD = (
    "\n    # OneOS face-own: no session from the HAL is a HAL failure (the catch below), not a crash "
    "(hyperos_face_own.py).\n"
    "    if-nez v2, :oneos_face_session\n\n"
    "    new-instance v2, Landroid/os/RemoteException;\n\n"
    '    const-string v3, "OneOS: the face HAL gave no session"\n\n'
    "    invoke-direct {v2, v3}, Landroid/os/RemoteException;-><init>(Ljava/lang/String;)V\n\n"
    "    throw v2\n\n"
    "    :oneos_face_session\n"
)


def guard_session(text):
    """FaceStartUserClient with the null-session guard after createSession's move-result (v3 is free there)."""
    if text.count(FSU_RESULT) != 1:
        fail(
            "createSession's move-result-object v2 not found once in FaceStartUserClient"
        )
    i = text.find(FSU_RESULT) + len(FSU_RESULT)
    return text[:i] + FSU_NULL_GUARD + text[i:]


# Enrolment progress. HyperOS's enrol screen (Settings, NewMultiFaceEnrollFragment) takes ANY onEnrollmentProgress
# for "the face is enrolled": Xiaomi's HAL sends one, at the end. Samsung's sends eight (remaining 92, 85 ... 0):
# the screen showed success at the first, its bars never moved, and it deleted the "unfinished" face when the
# owner left it, 11 s after the HAL had stored the template (S26 Ultra, 2026-12-03). Only the last one goes on;
# the others become the "stage captured" codes Xiaomi's HAL sends, which take the screen off "Loading camera" and
# move its five bars (OneOSGuestFp.faceProgress).
RESP_REL = os.path.join(SENSORS, "face", "aidl", "AidlResponseHandler.smali")
PROGRESS_METHOD = ".method public onEnrollmentProgress(II)V"
PROGRESS_FIRST = "    iget-object v0, p0, "
PROGRESS_GUARD = (
    "    # OneOS face-own: only the final progress (remaining 0) reaches the client, as Xiaomi's face HAL "
    "reports it; the steps before it become its stage codes (hyperos_face_own.py).\n"
    "    invoke-static {p0, p2}, " + FP + "->faceProgress(Ljava/lang/Object;I)Z\n\n"
    "    move-result v0\n\n"
    "    if-eqz v0, :oneos_face_progress\n\n"
    "    return-void\n\n"
    "    :oneos_face_progress\n"
)


def quiet_progress(text):
    """AidlResponseHandler.onEnrollmentProgress that drops the intermediate steps when faceOn()."""
    if text.count(PROGRESS_METHOD) != 1:
        fail("onEnrollmentProgress(II)V not found once in the face AidlResponseHandler")
    m = text.find(PROGRESS_METHOD)
    i = text.find(PROGRESS_FIRST, m)
    if i < 0 or i > text.find(".end method", m):
        fail("onEnrollmentProgress does not start with an iget-object into v0")
    return frame_hints(text[:i] + PROGRESS_GUARD + text[i:])


# Enrolment frames. Samsung's enrolment wants the head tilted up between 30 and 70 percent (its own enrol app's
# FaceGuideView.Pose UP) and straight before and after, and says so with vendor codes HyperOS's screen does not
# know; those frames become Xiaomi's codes for "raise your head", "lower your head" and "keep your face in the
# frame" (OneOSGuestFp.faceFrame).
FRAME_METHOD = ".method public onEnrollmentFrame(Landroid/hardware/biometrics/face/EnrollmentFrame;)V"
FRAME_FIRST = "    const-class v0, "
FRAME_GUARD = (
    "    # OneOS face-own: the system's enrol screen gets its own pose hints instead of the HAL's vendor frames "
    "(hyperos_face_own.py).\n"
    "    invoke-static {p0, p1}, "
    + FP
    + "->faceFrame(Ljava/lang/Object;Ljava/lang/Object;)Z\n\n"
    "    move-result v0\n\n"
    "    if-eqz v0, :oneos_face_frame\n\n"
    "    return-void\n\n"
    "    :oneos_face_frame\n"
)


def frame_hints(text):
    """AidlResponseHandler.onEnrollmentFrame that asks OneOSGuestFp.faceFrame first."""
    if text.count(FRAME_METHOD) != 1:
        fail(
            "onEnrollmentFrame(EnrollmentFrame)V not found once in the face AidlResponseHandler"
        )
    m = text.find(FRAME_METHOD)
    i = text.find(FRAME_FIRST, m)
    if i < 0 or i > text.find(".end method", m):
        fail("onEnrollmentFrame does not start with a const-class into v0")
    return text[:i] + FRAME_GUARD + text[i:]


def fail(msg):
    sys.exit("hyperos_face_own: " + msg)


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


def main(root, helper_smali=None):
    helper = one(root, HELPER_REL)
    fsu = one(root, FSU_REL)
    removal = one(root, REMOVAL_REL)
    cleanup = one(root, CLEANUP_REL)
    if not helper:
        print(
            "hyperos_face_own: no OneOSGuestFp (guest_fp_own.py did not run); left alone",
            file=sys.stderr,
        )
        return
    if not fsu or not removal or not cleanup:
        print("hyperos_face_own: no AIDL face clients; left alone", file=sys.stderr)
        return
    fsu_text = open(fsu, encoding="utf-8").read()
    if FP + "->mapFaceUser(I)I" in fsu_text:
        print("hyperos_face_own: already applied", file=sys.stderr)
        return
    if FP + "->mapUser(I)I" in fsu_text:
        print(
            "hyperos_face_own: guest_face_own.py's hook is in FaceStartUserClient; left alone",
            file=sys.stderr,
        )
        return
    cleanup_text = open(cleanup, encoding="utf-8").read()
    checks = list(FP_CHECK.finditer(cleanup_text))
    if len(checks) != 1:
        fail(
            f"guest_fp_own_cleanup's fingerprint check found {len(checks)} times in InternalCleanupClient "
            "(run guest_fp_own_cleanup.py first)"
        )
    m = checks[0]
    if fsu_text.count(FSU_CREATESESSION) != 1:
        fail("IFace.createSession not found once in FaceStartUserClient")

    changed = set()

    # The helper with faceOn() and mapFaceUser().
    src = helper_smali or os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "OneOSGuestFp.smali"
    )
    if "mapFaceUser(I)I" not in open(src, encoding="utf-8").read():
        fail(f"{src} has no mapFaceUser (run scripts/build-guest-fp-smali.sh)")
    shutil.copyfile(src, helper)
    changed.add(dex_dir(helper, root))

    # 1. The face HAL session's user: 0 -> uid 90. v3 holds the user id for the call only.
    i = fsu_text.find(FSU_CREATESESSION)
    line_start = fsu_text.rfind("\n", 0, i) + 1
    block = (
        "    # OneOS face-own: the guest's faces live under a throwaway user, not One UI's user 0 "
        "(hyperos_face_own.py).\n"
        "    invoke-static {v3}, " + FP + "->mapFaceUser(I)I\n\n"
        "    move-result v3\n\n"
    )
    guarded = guard_session(
        fsu_text
    )  # the guard goes after the call, so line_start still holds
    open(fsu, "w", encoding="utf-8").write(
        guarded[:line_start] + block + guarded[line_start:]
    )
    changed.add(dex_dir(fsu, root))

    # 1b. One enrolment progress, the last, for the system's enrol screen.
    resp = one(root, RESP_REL)
    if not resp:
        fail("no face AidlResponseHandler")
    resp_text = open(resp, encoding="utf-8").read()
    open(resp, "w", encoding="utf-8").write(quiet_progress(resp_text))
    changed.add(dex_dir(resp, root))

    # 2. The face cleanup client passes the guard as the fingerprint one does.
    guard, skip = m.group(1), m.group(2)
    block = (
        "\n    # OneOS face-own: so is the face session with ONEOS_GUEST_FACE_OWN (hyperos_face_own.py).\n"
        "    invoke-static {}, " + FP + "->faceOn()Z\n\n"
        "    move-result v0\n\n"
        "    if-eqz v0, " + guard + "\n\n"
        "    instance-of v0, p0, " + FACE_CLEANUP + "\n\n"
        "    if-nez v0, " + skip + "\n"
    )
    open(cleanup, "w", encoding="utf-8").write(
        cleanup_text[: m.end()] + block + cleanup_text[m.end() :]
    )
    changed.add(dex_dir(cleanup, root))

    # 3. A guest face may be deleted. cu.patch looks for OneOSGuestFp.on(), which this client never has.
    pre_r = [
        "    # OneOS face-own: this session is the throwaway user 90; a guest face may be deleted",
        "    # (patches/hyperos_face_own.py).",
        f"    invoke-static {{}}, {FP}->faceOn()Z",
        "",
        "    move-result v0",
        "",
        "    if-nez v0, :oneos_fp_own_fr_skip",
        "",
    ]
    if not cu.patch(removal, cu.REMOVAL_MARK, pre_r, "fr", "startHalOperation()V"):
        fail("FaceRemovalClient already carries a fingerprint-own guard")
    changed.add(dex_dir(removal, root))

    print(
        "hyperos_face_own: the guest enrols, cleans up and deletes its own faces under the throwaway secure "
        "user (uid 90)",
        file=sys.stderr,
    )
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
