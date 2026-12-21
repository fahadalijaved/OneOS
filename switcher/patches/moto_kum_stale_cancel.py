"""Moto's lock screen keeps its fingerprint listening state through a late CANCELED (Hello UI 17, A36 12-20).

KeyguardUpdateMonitor passes the same callback to every FingerprintManager.authenticate. When it gives up on an
operation without its CANCELED (the 5 s mFpCancelNotReceived watchdog: "Fp cancellation not received, transitioning to
STOPPED", fired here by 5 s stalls in system_server) or replaces a running one (the detect/authenticate switch calls
startListeningForFingerprint in state RUNNING), the server cancels the old operation when the next one is scheduled
([Cancelling Interruptable]) and that ERROR_CANCELED reaches the current callback. handleFingerprintError took it for
its own: RUNNING -> STOPPED while the new operation still ran. isFingerprintDetectionRunning() was false,
UdfpsController skipped the circle ("...isn't running on keyguard. Skip show."), the press went to the lock screen's
long-press (customise menu), and every later wake repeated it ("listening: actual=0 expected=1"; owner's A36: "second
time no fp and no hbm").

The patch counts those abandoned operations (oneosFpCancelOwed: +1 in the watchdog, +1 when a running operation is
replaced) and lets a CANCELED pay one back: in RUNNING it is dropped, in STOPPED it is handled as stock (nothing to
undo). CANCELED in STOPPING / STOPPED_PENDING_RESTART, every other error, and any CANCELED when nothing is owed (another
client preempting the lock screen, a user switch, the HAL) are handled exactly as stock.

Usage: moto_kum_stale_cancel.py <smali root dir>
Prints the smali_* directory (dex file) it changed. Exits with a message and changes nothing unless all three places
are found once in the known shape.
"""
import os
import re
import sys

KUM = "Lcom/android/keyguard/KeyguardUpdateMonitor;"
STATE = f"{KUM}->mFingerprintRunningState:I"
OWED = f"{KUM}->oneosFpCancelOwed:I"
CLASS = re.compile(r"^\.class (?:public |final )*Lcom/android/keyguard/KeyguardUpdateMonitor;$")
ERR = re.compile(r"^\.method public static -\$\$Nest\$mhandleFingerprintError\(" + re.escape(KUM) + r"ILjava/lang/String;\)V$")
START = ".method public final startListeningForFingerprint(Z)V"
WATCHDOG = '"Fp cancellation not received, transitioning to STOPPED"'
MARK = "    # OneOS: moto_kum_stale_cancel"


def die(msg):
    sys.exit(f"moto_kum_stale_cancel: {msg}")


def end_of(lines, k):
    return next(j for j in range(k, len(lines)) if lines[j] == ".end method")


def locals_of(lines, k):
    m = re.match(r"^\s*\.locals (\d+)$", lines[k + 1])
    if not m:
        die(f"no .locals after {lines[k]}")
    return int(m.group(1))


def main(root):
    found = []
    for dirpath, _, files in os.walk(root):
        if "KeyguardUpdateMonitor.smali" in files:
            path = os.path.join(dirpath, "KeyguardUpdateMonitor.smali")
            if CLASS.match(open(path).readline().strip()):
                found.append(path)
    if len(found) != 1:
        die(f"KeyguardUpdateMonitor found {len(found)} times")
    path = found[0]
    kdir = os.path.dirname(path)
    lines = open(path).read().split("\n")
    if any(l.startswith(MARK) for l in lines):
        die("already patched")
    if not any(l.startswith(".field ") and "mFingerprintRunningState:I" in l for l in lines):
        die("no mFingerprintRunningState field")

    # 1. handleFingerprintError (static accessor: p0 = the monitor, p1 = the error): a CANCELED that pays back an
    #    abandoned operation is dropped while RUNNING.
    heads = [k for k, l in enumerate(lines) if ERR.match(l)]
    if len(heads) != 1:
        die(f"handleFingerprintError accessor found {len(heads)} times")
    k = heads[0]
    end = end_of(lines, k)
    if not 2 <= locals_of(lines, k) <= 13:
        die("handleFingerprintError: unexpected .locals")
    body = "\n".join(lines[k:end])
    if STATE not in body or "mFingerprintCancelSignal" not in body:
        die("handleFingerprintError is not the known shape")
    a = next((j for j in range(k, end) if "Lcom/android/systemui/util/Assert;->isMainThread()V" in lines[j]), None)
    if a is None:
        die("handleFingerprintError: no main-thread assert at the start")
    err_ins = [
        "",
        MARK + ": a CANCELED owed by an operation this monitor abandoned (watchdog / replaced) is not the running one's",
        "    const/4 v0, 0x5",
        "",
        "    if-ne p1, v0, :oneos_fp_not_owed",
        "",
        f"    iget v0, p0, {STATE}",
        "",
        "    const/4 v1, 0x1",
        "",
        "    if-gt v0, v1, :oneos_fp_not_owed",
        "",
        f"    iget v1, p0, {OWED}",
        "",
        "    if-lez v1, :oneos_fp_not_owed",
        "",
        "    add-int/lit8 v1, v1, -0x1",
        "",
        f"    iput v1, p0, {OWED}",
        "",
        "    if-eqz v0, :oneos_fp_not_owed",
        "",
        "    return-void",
        "",
        "    :oneos_fp_not_owed",
    ]

    # 2. startListeningForFingerprint: after the STOPPING / STOPPED_PENDING_RESTART checks the state is STOPPED or
    #    RUNNING; RUNNING means the running operation is replaced without a stop and owes a CANCELED.
    starts = [j for j, l in enumerate(lines) if l == START]
    if len(starts) != 1:
        die(f"startListeningForFingerprint found {len(starts)} times")
    s = starts[0]
    send = end_of(lines, s)
    if locals_of(lines, s) > 14:
        die("startListeningForFingerprint: p0 is not a 4-bit register")
    st = [j for j in range(s, send) if lines[j].strip() == f"iget v4, p0, {STATE}"]
    if len(st) != 1:
        die("startListeningForFingerprint: state read not found once")
    nonblank = [j for j in range(st[0], send) if lines[j].strip()][:10]
    txt = [lines[j].strip() for j in nonblank]
    m = re.match(r"^if-ne v4, v5, (:cond_\w+)$", txt[7]) if len(txt) > 8 else None
    if (txt[:4] != [f"iget v4, p0, {STATE}", "const/4 v5, 0x3", "const/4 v6, 0x2", txt[3]] or
            not re.match(r"^if-ne v4, v6, :cond_\w+$", txt[3]) or
            txt[4] != "invoke-virtual {p0, v5}, " + KUM + "->setFingerprintRunningState(I)V" or txt[5] != "return-void" or
            not txt[6].startswith(":cond_") or not m or not txt[8].startswith("goto")):
        die("startListeningForFingerprint: state checks not the known shape")
    lab = [j for j in range(st[0], send) if lines[j].strip() == m.group(1)]
    if len(lab) != 1:
        die("startListeningForFingerprint: label after the state checks not found once")
    nxt = next(j for j in range(lab[0] + 1, send) if lines[j].strip())
    if not lines[nxt].strip().startswith("sget-boolean v4, "):
        die("startListeningForFingerprint: v4 is not free after the state checks")
    start_ins = [
        MARK + ": RUNNING here: the running operation is replaced without a stop and owes a CANCELED",
        f"    iget v4, p0, {STATE}",
        "",
        "    if-eqz v4, :oneos_fp_fresh",
        "",
        f"    iget v4, p0, {OWED}",
        "",
        "    add-int/lit8 v4, v4, 0x1",
        "",
        f"    iput v4, p0, {OWED}",
        "",
        "    :oneos_fp_fresh",
    ]

    # 3. The mFpCancelNotReceived watchdog (a lambda): the operation it gives up on still owes its CANCELED.
    wd = [os.path.join(kdir, f) for f in sorted(os.listdir(kdir))
          if f.startswith("KeyguardUpdateMonitor$") and f.endswith(".smali")
          and WATCHDOG in open(os.path.join(kdir, f)).read()]
    if len(wd) != 1:
        die(f"watchdog lambda found {len(wd)} times")
    wlines = open(wd[0]).read().split("\n")
    w = [j for j, l in enumerate(wlines) if WATCHDOG in l]
    if len(w) != 1:
        die("watchdog message not found once")
    nread = next((j for j in range(w[0], min(w[0] + 12, len(wlines)))
                  if wlines[j].strip() == f"iget v0, p0, {STATE}"), None)
    if nread is None:
        die("watchdog: state read after the message not found")
    if any(wlines[j].startswith((".method", ".end method")) or re.match(r"^\s*:", wlines[j]) for j in range(w[0], nread)):
        die("watchdog: message and state read are not one straight block")
    mstart = max(j for j in range(0, w[0]) if wlines[j].startswith(".method "))
    if locals_of(wlines, mstart) > 14:
        die("watchdog: p0 is not a 4-bit register")
    wd_ins = [
        MARK + ": the operation given up on here still owes its CANCELED",
        f"    iget v0, p0, {OWED}",
        "",
        "    add-int/lit8 v0, v0, 0x1",
        "",
        f"    iput v0, p0, {OWED}",
        "",
    ]

    for at, ins in sorted([(a + 1, err_ins), (lab[0] + 1, start_ins)], reverse=True):
        lines[at:at] = ins
    fld = next(j for j, l in enumerate(lines) if l.startswith(".field "))
    lines[fld:fld] = [MARK + ": CANCELEDs still owed by operations this monitor abandoned",
                      ".field public oneosFpCancelOwed:I", ""]
    wlines[nread:nread] = wd_ins
    open(path, "w").write("\n".join(lines))
    open(wd[0], "w").write("\n".join(wlines))
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
