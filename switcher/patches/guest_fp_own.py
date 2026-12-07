"""The guest's own fingerprint, under a throwaway secure user One UI never owns (0.5.56).

The guest shares the phone's gatekeeper and fingerprint HAL, and One UI owns user 0. guest_local_lock.py
gives the guest a local screen lock but hands the fingerprint HAL a placeholder token the HAL's TEE refuses,
so the guest can only borrow One UI's enrolments (guest_prepare.sh), never enrol its own. This patch lets the
guest enrol its OWN fingerprint, kept apart from One UI:

  * OneOSGuestFp (the helper, beside OneOSGuestLock) enrols a separate gatekeeper user (uid 90) with the guest's
    PIN, so the chip mints a genuine HardwareAuthToken, and wipes that user on return. Validated on the A36
    2026-11-29: gatekeeper enroll+verify of a synthetic uid returns a real HAT; clearSecureUserId leaves One UI's
    user-0 biometric tree byte-for-byte unchanged.

Three hooks, all guarded by OneOSGuestFp.on() (guest_prepare.sh writes data/system/oneos_guest_fp_own for
ONEOS_GUEST_FP_OWN=1; off -> every call is a no-op and the guest behaves exactly as before):

  1. LockSettingsService.oneosGuestLockVerify, at the match: onPinVerified(credential) enrols/updates uid 90 with
     the guest PIN and remembers it for the enrolment's token.
  2. LockSettingsService.verifyGatekeeperPasswordHandle, before guest_local_lock's placeholder-token hook:
     hatForChallenge(challenge) returns a real challenge-bound HAT for uid 90; null -> the placeholder path runs.
  3. FingerprintStartUserClient.startHalOperation, at createSession: mapUser(userId) turns user 0 into uid 90, so
     the guest's templates are stored and matched in that user's own folder, never User_0's.

Runs after guest_local_lock.py (it needs that patch's hooks). A tree without them, or already carrying this patch,
is left alone: a note on stderr, nothing on stdout, exit 0, so make-overlays.sh (set -e) still builds the image.

Usage: guest_fp_own.py <smali root dir> [helper smali]
Prints the smali_* directories (dex files) it changed, one per line.
"""
import os
import shutil
import sys

HELPER_REL = os.path.join("com", "android", "server", "locksettings", "OneOSGuestFp.smali")
LSS_REL = os.path.join("com", "android", "server", "locksettings", "LockSettingsService.smali")
FSU_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl",
                       "FingerprintStartUserClient.smali")

FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
CRED = "Lcom/android/internal/widget/LockscreenCredential;"
BUILDER = "Lcom/android/internal/widget/VerifyCredentialResponse$Builder;"
VCR = "Lcom/android/internal/widget/VerifyCredentialResponse;"

# The markers that say guest_local_lock.py ran: its match-path handle (the magic gatekeeper-password
# handle 0x4f4e454f53 = "ONEOS") and its placeholder-token hook. Both are instructions, not labels, so
# they survive a rebuild+re-decode (apktool regenerates label names, so a custom label cannot be anchored).
GL_MAGIC = "const-wide v0, 0x4f4e454f53L"
GL_HAT_CALL = "invoke-static {p1, p2, p5}, Lcom/android/server/locksettings/OneOSGuestLock;->hat(JI)[B"

# The HAL call whose user id we remap, and the createSession interface line it sits on.
FSU_CREATESESSION = ("invoke-interface {v0, v2, v3, v4}, "
                     "Landroid/hardware/biometrics/fingerprint/IFingerprint;->createSession(IIL"
                     "android/hardware/biometrics/fingerprint/ISessionCallback;)"
                     "Landroid/hardware/biometrics/fingerprint/ISession;")


def one(root, rel):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + rel)]
    return hits[0] if len(hits) == 1 else None


def smali_dir(path, root):
    """The smali_classesN (or smali) directory a file lives in, relative to root."""
    rel = os.path.relpath(path, root)
    return rel.split(os.sep)[0]


def insert_before(text, anchor, block):
    """Insert block (already indented, newline-terminated) before the line holding anchor. Once."""
    i = text.find(anchor)
    if i < 0 or text.count(anchor) != 1:
        return None
    line_start = text.rfind("\n", 0, i) + 1
    return text[:line_start] + block + text[line_start:]


def insert_after_label(text, label, block):
    """Insert block right after the line that is the label. Once."""
    marker = "\n    " + label + "\n"
    if text.count(marker) != 1:
        marker = "\n" + label + "\n"
        if text.count(marker) != 1:
            return None
    i = text.find(marker) + len(marker)
    return text[:i] + block + text[i:]


def main(root, helper_smali=None):
    lss = one(root, LSS_REL)
    fsu = one(root, FSU_REL)
    if not lss or not fsu:
        print("guest_fp_own: no LockSettingsService/FingerprintStartUserClient; left alone", file=sys.stderr)
        return
    lss_text = open(lss, encoding="utf-8").read()
    if GL_MAGIC not in lss_text or GL_HAT_CALL not in lss_text:
        print("guest_fp_own: guest_local_lock hooks absent; left alone", file=sys.stderr)
        return
    if FP in lss_text:
        print("guest_fp_own: already applied", file=sys.stderr)
        return

    changed = set()

    # Helper class, beside OneOSGuestLock.
    dst = os.path.join(os.path.dirname(lss), "OneOSGuestFp.smali")
    src = helper_smali or os.path.join(os.path.dirname(os.path.abspath(__file__)), "OneOSGuestFp.smali")
    shutil.copyfile(src, dst)
    changed.add(smali_dir(dst, root))

    # Hook 1: enrol/update uid 90 with the matched guest PIN, right before the magic handle is built
    # (the confirmed-match path). v0 is dead here (the next instruction overwrites v0:v1); p1 is the credential.
    verify_block = (
        "    # OneOS fp-own: enrol the throwaway gatekeeper user with the matched guest PIN (guest_fp_own.py).\n"
        "    invoke-virtual {p1}, " + CRED + "->getCredential()[B\n\n"
        "    move-result-object v0\n\n"
        "    invoke-static {v0}, " + FP + "->onPinVerified([B)V\n\n"
    )
    t = insert_before(lss_text, GL_MAGIC, verify_block)
    if t is None:
        sys.exit("guest_fp_own: could not place onPinVerified before the match handle")
    lss_text = t

    # Hook 2: a real challenge-bound token for uid 90, before the placeholder-token hook.
    hat_block = (
        "    # OneOS fp-own: a real challenge-bound token for the guest's throwaway secure user; null -> the\n"
        "    # placeholder-token path below runs, as without this patch (guest_fp_own.py).\n"
        "    invoke-static {p3, p4}, " + FP + "->hatForChallenge(J)[B\n\n"
        "    move-result-object v0\n\n"
        "    if-eqz v0, :oneos_fp_skip\n\n"
        "    new-instance v1, " + BUILDER + "\n\n"
        "    invoke-direct {v1}, " + BUILDER + "-><init>()V\n\n"
        "    invoke-virtual {v1, v0}, " + BUILDER + "->setGatekeeperHAT([B)" + BUILDER + "\n\n"
        "    move-result-object v1\n\n"
        "    invoke-virtual {v1}, " + BUILDER + "->build()" + VCR + "\n\n"
        "    move-result-object v1\n\n"
        "    return-object v1\n\n"
        "    :oneos_fp_skip\n"
    )
    t = insert_before(lss_text, GL_HAT_CALL, hat_block)
    if t is None:
        sys.exit("guest_fp_own: could not place hatForChallenge before the token hook")
    lss_text = t

    open(lss, "w", encoding="utf-8").write(lss_text)
    changed.add(smali_dir(lss, root))

    # Hook 3: remap the fingerprint HAL session user 0 -> uid 90 at createSession.
    fsu_text = open(fsu, encoding="utf-8").read()
    map_block = (
        "    # OneOS fp-own: the guest's fingerprints live under a throwaway user, not One UI's user 0 "
        "(guest_fp_own.py).\n"
        "    invoke-static {v3}, " + FP + "->mapUser(I)I\n\n"
        "    move-result v3\n\n"
    )
    t = insert_before(fsu_text, FSU_CREATESESSION, map_block)
    if t is None:
        # Another register allocation of the same call (ColorOS 17: {v1, v4, v3, v5}, after OPPO's own
        # hookTargetUserIdToGid): remap whatever register carries createSession's user id (its 3rd argument).
        import re
        m = re.search(r"^ *invoke-interface \{(v\d+), (v\d+), (v\d+), (v\d+)\}, "
                      r"Landroid/hardware/biometrics/fingerprint/IFingerprint;->createSession\(IIL"
                      r"android/hardware/biometrics/fingerprint/ISessionCallback;\)"
                      r"Landroid/hardware/biometrics/fingerprint/ISession;$", fsu_text, re.M)
        if m and int(m.group(3)[1:]) < 16:
            reg = m.group(3)
            block = map_block.replace("{v3}", "{" + reg + "}").replace("move-result v3", "move-result " + reg)
            t = insert_before(fsu_text, m.group(0).strip(), block)
    if t is None:
        sys.exit("guest_fp_own: could not place mapUser before createSession")
    open(fsu, "w", encoding="utf-8").write(t)
    changed.add(smali_dir(fsu, root))

    print("guest_fp_own: the guest enrols its own fingerprint under a throwaway secure user (uid 90)",
          file=sys.stderr)
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
