"""The guest's own fingerprints on Samsung's HIDL fingerprint HAL, in their own group (0.5.72).

guest_fp_own.py remaps the guest's fingerprint session to the throwaway user 90 in FingerprintStartUserClient, the
AIDL HAL's path. A phone whose fingerprint HAL is Samsung's HIDL one (Galaxy S23 FE, S22s, F55/M55s, A52s, S26+: no
android.hardware.biometrics.fingerprint.IFingerprint/default) is reached through Android's HidlToAidlSessionAdapter
instead, which picks its HAL group in setActiveGroup(userId, path) and passes its own mUserId to enroll, authenticate,
detectInteraction and remove. None of that was remapped, so the guest's session was One UI's group 0: its start-up
cleanup listed One UI's template as unknown and deleted it (R2988, S23 FE: "setActiveGroup(0, /data/vendor_de/0/fpdata)",
"remove(gid=0, fid=1)"). One UI itself keeps Secure Folder's prints apart in group 150 (User_150), so the HAL keeps
groups apart.

In HidlToAidlSessionAdapter (fingerprint/hidl) only:
  * setActiveGroup(I, String): the group goes through OneOSGuestFp.mapUser (0 -> 90 while the guest's own fingerprints
    are on) and the folder through OneOSGuestFp.hidlDir (group 90 -> /data/vendor/biometrics/fp/User_90);
  * every read of mUserId goes through OneOSGuestFp.mapUser, so enrolments, matches and removals use group 90 too.
The framework's own bookkeeping (FingerprintUpdateActiveUserClient's target user, authenticator ids, user-started
callbacks) keeps user 0, and the HAL's callbacks carry no group into the AIDL response handler. Off (no
data/system/oneos_guest_fp_own) both helpers return what they were given: the adapter behaves as before.
OneOSGuestFp.on() is false on these phones (data/system/oneos_guest_fp_hidl), so guest_no_biometric_cleanup.py's and
guest_no_biometric_remove.py's guards stay on: nothing can be deleted from the sensor while this is new.

One UI 9.5 (0.5.79 test 13, S22 Ultra R3856): its adapter has no setActiveGroup; FingerprintUpdateActiveUserClient calls
the HAL's IBiometricsFingerprint.setActiveGroup itself. The group and folder are remapped into two new registers right
before that call (the target user stays for the authenticator ids and onUserStarted); the adapter's user reads as above.

Also puts the checked-in OneOSGuestFp.smali (own(), hidl(), hidlDir()) over the jar's older copy.
Runs on a jar that already carries guest_fp_own.py. A jar without OneOSGuestFp or without the HIDL adapter is left
alone (a note on stderr, exit 0). A jar that already has this patch only gets the helper refreshed.

Usage: guest_fp_own_hidl.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import filecmp
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
HELPER_REL = os.path.join("com", "android", "server", "locksettings", "OneOSGuestFp.smali")
ADAPTER_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "hidl",
                           "HidlToAidlSessionAdapter.smali")
ADAPTER = "Lcom/android/server/biometrics/sensors/fingerprint/hidl/HidlToAidlSessionAdapter;"
SET_GROUP = re.compile(r"^\.method (?:(?:public|protected|private|final|synthetic|bridge) )*setActiveGroup\(ILjava/lang/String;\)V$")
# One UI 9.5 (0.5.79 test 13): the adapter has no setActiveGroup; FingerprintUpdateActiveUserClient.startHalOperation calls
# the HAL's IBiometricsFingerprint.setActiveGroup itself, with the target user it also uses afterwards (authenticator
# ids, onUserStarted), so the remapped group and folder go into two new registers and only the call takes them.
CLIENT_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "hidl",
                          "FingerprintUpdateActiveUserClient.smali")
HAL_SET = re.compile(r"^(\s*)invoke-interface \{([vp]\d+), ([vp]\d+), ([vp]\d+)\}, "
                     r"(Landroid/hardware/biometrics/fingerprint/V2_1/IBiometricsFingerprint;->setActiveGroup\(ILjava/lang/String;\)I)$")
LOCALS = re.compile(r"^(\s*)\.locals (\d+)$")
USER_READ = re.compile(r"^(\s*)iget ([vp]\d+), [vp]\d+, " + re.escape(ADAPTER) + r"->mUserId:I$")
MARK = "# OneOS fp-own HIDL (patches/guest_fp_own_hidl.py)"


def find(root, rel):
    return [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + rel)]


def top(root, path):
    return os.path.relpath(path, root).split(os.sep)[0]


def patch_update_client(path):
    """One UI 9.5: setActiveGroup(group, folder) called from FingerprintUpdateActiveUserClient, not the adapter."""
    lines = open(path, encoding="utf-8").read().split("\n")
    if any(MARK in l for l in lines):
        return False
    hits = [i for i, l in enumerate(lines) if HAL_SET.match(l)]
    if len(hits) != 1:
        sys.exit(f"guest_fp_own_hidl: {len(hits)} IBiometricsFingerprint.setActiveGroup calls in FingerprintUpdateActiveUserClient")
    i = hits[0]
    k = i
    while k >= 0 and not lines[k].startswith(".method "):
        k -= 1
    loc = next((j for j in range(k, i) if LOCALS.match(lines[j])), None)
    if k < 0 or loc is None:
        sys.exit("guest_fp_own_hidl: setActiveGroup's method has no .locals")
    n = int(LOCALS.match(lines[loc]).group(2))
    if n + 1 > 15:
        sys.exit("guest_fp_own_hidl: too many locals for the setActiveGroup call")
    ind, hal, grp, folder, ref = HAL_SET.match(lines[i]).groups()
    t, u = f"v{n}", f"v{n + 1}"
    lines[loc] = f"{LOCALS.match(lines[loc]).group(1)}.locals {n + 2}"
    lines[i:i + 1] = [
        f"{ind}{MARK}: group 0 -> 90 and its own folder while the guest's own fingerprints are on",
        f"{ind}invoke-static/range {{{grp} .. {grp}}}, {FP}->mapUser(I)I",
        "",
        f"{ind}move-result {t}",
        "",
        f"{ind}move-object/from16 {u}, {folder}",
        "",
        f"{ind}invoke-static/range {{{t} .. {u}}}, {FP}->hidlDir(ILjava/lang/String;)Ljava/lang/String;",
        "",
        f"{ind}move-result-object {u}",
        "",
        f"{ind}invoke-interface {{{hal}, {t}, {u}}}, {ref}",
    ]
    open(path, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
    print("guest_fp_own_hidl: FingerprintUpdateActiveUserClient's setActiveGroup remapped (One UI 9.5)", file=sys.stderr)
    return True


def patch_adapter(path, need_set=True):
    lines = open(path, encoding="utf-8").read().split("\n")
    if any(MARK in l for l in lines):
        return False
    out = []
    in_set = False
    in_block = False
    set_done = False
    reads = 0
    for l in lines:
        out.append(l)
        if SET_GROUP.match(l):
            in_set = True
            continue
        if in_set:
            s = l.strip()
            # An annotation block's inner lines (value = {...}) are not instructions.
            if in_block:
                if s == ".end annotation":
                    in_block = False
                continue
            if s.startswith(".annotation"):
                in_block = True
                continue
            if s.startswith(".end method"):
                sys.exit("guest_fp_own_hidl: setActiveGroup has no instruction")
            # Directives (.locals, .param, .end param, annotations), comments and blank lines come first; the remap
            # goes before the first instruction or label (running it twice changes nothing: mapUser(90) is 90).
            if not s or s.startswith(".") or s.startswith("#"):
                continue
            out.pop()
            out += [
                f"    {MARK}: group 0 -> 90 and its own folder while the guest's own fingerprints are on",
                f"    invoke-static/range {{p1 .. p1}}, {FP}->mapUser(I)I",
                "",
                "    move-result p1",
                "",
                f"    invoke-static/range {{p1 .. p2}}, {FP}->hidlDir(ILjava/lang/String;)Ljava/lang/String;",
                "",
                "    move-result-object p2",
                "",
                l,
            ]
            in_set = False
            set_done = True
            continue
        m = USER_READ.match(l)
        if m:
            ind, reg = m.group(1), m.group(2)
            out += [
                "",
                f"{ind}{MARK}: the HAL group is the guest's own",
                f"{ind}invoke-static/range {{{reg} .. {reg}}}, {FP}->mapUser(I)I",
                "",
                f"{ind}move-result {reg}",
            ]
            reads += 1
    if not set_done and need_set:
        sys.exit("guest_fp_own_hidl: setActiveGroup(ILjava/lang/String;)V not found in the HIDL adapter")
    if reads == 0:
        sys.exit("guest_fp_own_hidl: no mUserId read in the HIDL adapter")
    open(path, "w", encoding="utf-8", newline="\n").write("\n".join(out))
    print(f"guest_fp_own_hidl: setActiveGroup and {reads} mUserId read(s) remapped", file=sys.stderr)
    return True


def main(root):
    helpers = find(root, HELPER_REL)
    if len(helpers) != 1:
        print(f"guest_fp_own_hidl: {len(helpers)} OneOSGuestFp.smali (needs guest_fp_own.py first); left alone",
              file=sys.stderr)
        return
    adapters = find(root, ADAPTER_REL)
    if len(adapters) != 1:
        print(f"guest_fp_own_hidl: {len(adapters)} fingerprint HidlToAidlSessionAdapter.smali; left alone", file=sys.stderr)
        return
    changed = set()
    src = os.path.join(HERE, "OneOSGuestFp.smali")
    if not filecmp.cmp(src, helpers[0], shallow=False):
        shutil.copyfile(src, helpers[0])
        changed.add(top(root, helpers[0]))
    has_set = any(SET_GROUP.match(l) for l in open(adapters[0], encoding="utf-8").read().split("\n"))
    if not has_set:
        clients = find(root, CLIENT_REL)
        if len(clients) != 1:
            sys.exit("guest_fp_own_hidl: no setActiveGroup in the adapter and no FingerprintUpdateActiveUserClient")
        if patch_update_client(clients[0]):
            changed.add(top(root, clients[0]))
    if patch_adapter(adapters[0], need_set=has_set):
        changed.add(top(root, adapters[0]))
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
