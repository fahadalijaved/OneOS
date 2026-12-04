"""The guest's own face, under the same throwaway secure user as its fingerprint (0.5.57).

A system that enrols its face in Samsung's face HAL (ColorOS on a Galaxy: its Face Unlock talks to the phone's
secure face hardware, which One UI owns) wrote into One UI's own face slot for user 0; Samsung keeps one face.
guest_fp_own.py already gives the guest a throwaway gatekeeper user (uid 90) with a real HardwareAuthToken for
any challenge; this patch opens the face HAL's session for that user too, so the guest's face lives in user 90's
folder and One UI's is never touched (owner, 12-01: "guest only ofcourse!!!!", A36 ColorOS face enrolment).

Two hooks, guarded by OneOSGuestFp.on() (off -> mapUser returns the user unchanged, the guard runs):
  FaceStartUserClient.startHalOperation, at createSession: mapUser(userId) turns user 0 into uid 90.
  FaceRemovalClient.startHalOperation (AIDL): guest_no_biometric_remove.py's guard is skipped, as
  guest_fp_own_cleanup.py does for fingerprints: the session is user 90, so a face Settings deletes is the guest's
  own (A36 ColorOS 12-02, owner: "pressing delete ... its not deleted": "removal refused" in the log).
  FaceEnrollClient.onAcquired (AIDL): Samsung's vendor enrolment hints (acquired 22 VENDOR with a vendor code of 1000
  or more: 1012/1014/1050/1051 while the head turns) are dropped before they reach the enrolling app. ColorOS's
  Settings counted each new one as a failed frame and ended the enrolment at 5 (A36 12-02: remaining 100 -> 40, then
  "enrollComplete -- success = false"; owner: "it was a battle"). Progress (onEnrollmentProgress) is not touched.

Runs after guest_fp_own.py (it needs OneOSGuestFp). A tree without it, without the face AIDL client, or already
carrying this hook, is left alone: a note on stderr, nothing on stdout, exit 0, so make-overlays.sh (set -e)
still builds the image. A system with its own camera face unlock (ParanoidSense) never opens this session.

Usage: guest_face_own.py <smali root dir>
Prints the smali_* directories (dex files) it changed, one per line.
"""
import importlib.util
import os
import re
import sys

FP = "Lcom/android/server/locksettings/OneOSGuestFp;"
FACE_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl",
                        "FaceStartUserClient.smali")
HELPER_REL = os.path.join("com", "android", "server", "locksettings", "OneOSGuestFp.smali")
CREATE = re.compile(r"^ *invoke-interface \{(v\d+), (v\d+), (v\d+), (v\d+)\}, "
                    r"Landroid/hardware/biometrics/face/IFace;->createSession\(IIL"
                    r"android/hardware/biometrics/face/ISessionCallback;\)"
                    r"Landroid/hardware/biometrics/face/ISession;$", re.M)


def one(root, rel):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + rel)]
    return hits[0] if len(hits) == 1 else None


def main(root):
    face = one(root, FACE_REL)
    if not face or not one(root, HELPER_REL):
        print("guest_face_own: no FaceStartUserClient or no OneOSGuestFp (guest_fp_own.py); left alone",
              file=sys.stderr)
        return
    text = open(face, encoding="utf-8").read()
    if FP in text:
        print("guest_face_own: already applied", file=sys.stderr)
        null_session_guard(root)
        removal_unguard(root)
        enroll_hints(root)
        return
    hits = list(CREATE.finditer(text))
    if len(hits) != 1:
        print("guest_face_own: %d face createSession calls (want 1); left alone" % len(hits), file=sys.stderr)
        return
    m = hits[0]
    reg = m.group(3)
    if int(reg[1:]) >= 16:
        print("guest_face_own: createSession user in %s (needs a low register); left alone" % reg,
              file=sys.stderr)
        return
    block = ("    # OneOS face-own: the guest's face lives under the throwaway user, not One UI's user 0 "
             "(guest_face_own.py).\n"
             "    invoke-static {" + reg + "}, " + FP + "->mapUser(I)I\n\n"
             "    move-result " + reg + "\n\n")
    line_start = text.rfind("\n", 0, m.start(3)) + 1
    text = text[:line_start] + block + text[line_start:]
    open(face, "w", encoding="utf-8").write(text)
    print("guest_face_own: the guest enrols its own face under the throwaway secure user (uid 90)", file=sys.stderr)
    print(os.path.relpath(face, root).split(os.sep)[0])
    null_session_guard(root)
    removal_unguard(root)
    enroll_hints(root)


SLEEP_CALL = "Landroid/os/SystemClock;->sleep(J)V"
# v0/v1 are free in the null branch (it returns); 5 s between tries instead of a busy loop.
SLEEP = "    const-wide/16 v0, 0x1388\n\n    invoke-static {v0, v1}, " + SLEEP_CALL + "\n\n"
RESULT = re.compile(r"^ *move-result-object (v\d+)$", re.M)


def null_session_guard(root):
    """A face HAL that gives no session for the throwaway user fails the start instead of killing system_server.

    S23 (SM-S911U) LineageOS r19, 12-04: createSession for uid 90 returned null, asBinder() on it threw a
    NullPointerException in FaceHandler and the guest's system_server died at every boot. AOSP only expects a
    RemoteException here; a null session now takes the same way out (onClientFinished false): no face unlock in
    the guest on that phone, but it boots.
    """
    face = one(root, FACE_REL)
    if not face:
        return
    text = open(face, encoding="utf-8").read()
    if "OneOS: the face HAL gave no session" in text:
        if SLEEP_CALL in text:
            print("guest_face_own: null-session guard already in", file=sys.stderr)
            return
        # 0.5.58's guard: no pause, so the scheduler started the client again at once (S23 LineageOS r20
        # bf53646b: about 4,000 tries a second, a core and logd busy). The pause goes in after its log line.
        lines = text.split("\n")
        i = next((k for k, l in enumerate(lines) if "OneOS: the face HAL gave no session" in l), None)
        j = next((k for k in range(i + 1, min(i + 8, len(lines))) if "Landroid/util/Slog;->w(" in lines[k]), None) if i is not None else None
        if j is None:
            print("guest_face_own: null-session guard without its log call; pause not added", file=sys.stderr)
            return
        lines[i] = lines[i].replace("face unlock is off\"", "face unlock is off (next try in 5 s)\"")
        lines[j + 1:j + 1] = ["", SLEEP.strip("\n").replace("\n\n", "\n\n")]
        open(face, "w", encoding="utf-8").write("\n".join(lines))
        print("guest_face_own: null-session guard now waits 5 s before the next try", file=sys.stderr)
        print(os.path.relpath(face, root).split(os.sep)[0])
        return
    hits = list(CREATE.finditer(text))
    if len(hits) != 1:
        print("guest_face_own: null-session guard: %d createSession calls; left alone" % len(hits), file=sys.stderr)
        return
    m = RESULT.search(text, hits[0].end())
    if not m or text[hits[0].end():m.start()].strip():
        print("guest_face_own: null-session guard: no move-result-object after createSession; left alone",
              file=sys.stderr)
        return
    r = m.group(1)
    x = "v1" if r == "v0" else "v0"
    if int(r[1:]) >= 16:
        print("guest_face_own: null-session guard: session in %s; left alone" % r, file=sys.stderr)
        return
    cb = "Lcom/android/server/biometrics/sensors/ClientMonitorCallback;"
    block = ("\n\n    # OneOS face-own: no session from the face HAL -> fail this start, don't crash (guest_face_own.py).\n"
             "    if-nez " + r + ", :oneos_face_session_ok\n\n"
             "    const-string " + r + ", \"FaceStartUserClient\"\n\n"
             "    const-string " + x + ", \"OneOS: the face HAL gave no session; face unlock is off (next try in 5 s)\"\n\n"
             "    invoke-static {" + r + ", " + x + "}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;)I\n\n"
             + SLEEP +
             "    invoke-virtual {p0}, Lcom/android/server/biometrics/sensors/BaseClientMonitor;->getCallback()" + cb + "\n\n"
             "    move-result-object " + r + "\n\n"
             "    const/4 " + x + ", 0x0\n\n"
             "    invoke-interface {" + r + ", p0, " + x + "}, " + cb +
             "->onClientFinished(Lcom/android/server/biometrics/sensors/BaseClientMonitor;Z)V\n\n"
             "    return-void\n\n"
             "    :oneos_face_session_ok")
    text = text[:m.end()] + block + text[m.end():]
    open(face, "w", encoding="utf-8").write(text)
    print("guest_face_own: a null face session fails the start instead of crashing system_server", file=sys.stderr)
    print(os.path.relpath(face, root).split(os.sep)[0])


ENROLL_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl", "FaceEnrollClient.smali")
ENROLL_HEAD = re.compile(r"^\.method (?:[a-z]+ )*onAcquired\(II\)V$")


def enroll_hints(root):
    """Samsung's vendor enrolment hints never reach the enrolling app while OneOSGuestFp.on()."""
    path = one(root, ENROLL_REL)
    if not path:
        print("guest_face_own: no AIDL FaceEnrollClient; enrolment hints left as they are", file=sys.stderr)
        return
    lines = open(path, encoding="utf-8").read().split("\n")
    # labels do not survive a build: look for the on() call inside onAcquired itself
    body = "\n".join(lines)
    head = next((i for i, l in enumerate(lines) if ENROLL_HEAD.match(l)), None)
    if head is not None and FP + "->on()Z" in body[len("\n".join(lines[:head])):].split(".end method", 1)[0]:
        print("guest_face_own: enrolment hints already filtered", file=sys.stderr)
        return
    heads = [i for i, l in enumerate(lines) if ENROLL_HEAD.match(l)]
    if len(heads) != 1:
        print("guest_face_own: FaceEnrollClient.onAcquired(II)V found %d times; left alone" % len(heads), file=sys.stderr)
        return
    i = heads[0]
    m = re.fullmatch(r"\s*\.(locals|registers) (\d+)", lines[i + 1])
    if not m or m.group(1) != "locals" or int(m.group(2)) < 1:
        print("guest_face_own: unexpected FaceEnrollClient.onAcquired frame; left alone", file=sys.stderr)
        return
    j = i + 2
    while lines[j].strip() == "" or lines[j].lstrip().startswith((".param", ".end param", ".annotation", ".end annotation")):
        j += 1
    lines[j:j] = [
        "    # OneOS face-own: Samsung's vendor enrolment hints (22 VENDOR, code >= 1000) are not passed on; ColorOS",
        "    # counted them as failed frames (patches/guest_face_own.py).",
        "    invoke-static {}, " + FP + "->on()Z",
        "",
        "    move-result v0",
        "",
        "    if-eqz v0, :oneos_face_hint_keep",
        "",
        "    const/16 v0, 0x16",
        "",
        "    if-ne p1, v0, :oneos_face_hint_keep",
        "",
        "    const/16 v0, 0x3e8",
        "",
        "    if-lt p2, v0, :oneos_face_hint_keep",
        "",
        "    return-void",
        "",
        "    :oneos_face_hint_keep",
    ]
    open(path, "w", encoding="utf-8").write("\n".join(lines))
    print("guest_face_own: Samsung's vendor enrolment hints are not passed to the enrolling app", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


REMOVAL_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl",
                           "FaceRemovalClient.smali")


def removal_unguard(root):
    """The guest may delete its own face: skip the removal guard while OneOSGuestFp.on() (session user 90)."""
    removal = one(root, REMOVAL_REL)
    if not removal:
        print("guest_face_own: no AIDL FaceRemovalClient; removal guard left as it is", file=sys.stderr)
        return
    spec = importlib.util.spec_from_file_location(
        "guest_fp_own_cleanup", os.path.join(os.path.dirname(os.path.abspath(__file__)), "guest_fp_own_cleanup.py"))
    fpc = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fpc)
    pre = [
        "    # OneOS face-own: this session is the throwaway user 90; a guest face may be deleted",
        "    # (patches/guest_face_own.py).",
        "    invoke-static {}, " + FP + "->on()Z",
        "",
        "    move-result v0",
        "",
        "    if-nez v0, :oneos_fp_own_fr_skip",
        "",
    ]
    if fpc.patch(removal, fpc.REMOVAL_MARK, pre, "fr", "startHalOperation()V"):
        print("guest_face_own: the guest deletes its own face (removal guard off while uid 90 is on)", file=sys.stderr)
        print(os.path.relpath(removal, root).split(os.sep)[0])
    else:
        print("guest_face_own: face removal already unguarded", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
