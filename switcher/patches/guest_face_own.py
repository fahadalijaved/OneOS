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
  FaceEnrollClient.onAcquired / onEnrollmentFrame (AIDL): Samsung's vendor enrolment hints (acquired 22 VENDOR with
  a vendor code of 1000 or more: 1012/1014/1050/1051 while the head turns) are dropped before they reach the enrolling
  app. ColorOS's Settings counted each new one as a failed frame and ended the enrolment at 5 (A36 12-02: remaining
  100 -> 40, then "enrollComplete -- success = false"; owner: "it was a battle"). Progress (onEnrollmentProgress) is
  not touched.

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
    open(face, "w", encoding="utf-8", newline="\n").write(text)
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
        if SLEEP_CALL in text or "oneos_face_null_session" in text:
            print("guest_face_own: null-session guard already in", file=sys.stderr)
            return
        # 0.5.58's guard without the pause stays as it is: adding the pause inside its try block failed verification
        # on ColorOS (0.5.60). A fresh build puts the pause outside the try block.
        print("guest_face_own: 0.5.58 null-session guard kept as it is (no pause added)", file=sys.stderr)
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
    # 0.5.60: the null branch lives after the method's last instruction, outside its try block. Inside it (0.5.59 r22),
    # the pause's const-wide v0/v1 reached the catch handler, which ColorOS's startHalOperation reads v0 as a String
    # in: the verifier rejected the class (S25 Ultra b3e0be8f: "register v0 has type Conflict"). Out here nothing
    # catches, and every register is free (it returns).
    end = text.find("\n.end method", m.end())
    head = text.rfind("\n.method ", 0, m.end())
    loc = re.compile(r"\.locals (\d+)").search(text, head)
    if end < 0 or not loc or loc.start() > m.end() or int(loc.group(1)) < 2:
        print("guest_face_own: null-session guard: startHalOperation frame not as expected; left alone", file=sys.stderr)
        return
    nlocals = int(loc.group(1))
    if nlocals >= 16:
        cb_invoke = (
            "    invoke-virtual/range {p0 .. p0}, Lcom/android/server/biometrics/sensors/BaseClientMonitor;->getCallback()" + cb + "\n\n"
            "    move-result-object v0\n\n"
            "    const/4 v1, 0x0\n\n"
            "    move-object/from16 v2, p0\n\n"
            "    invoke-interface {v0, v2, v1}, " + cb +
            "->onClientFinished(Lcom/android/server/biometrics/sensors/BaseClientMonitor;Z)V\n\n"
        )
    else:
        cb_invoke = (
            "    invoke-virtual {p0}, Lcom/android/server/biometrics/sensors/BaseClientMonitor;->getCallback()" + cb + "\n\n"
            "    move-result-object v0\n\n"
            "    const/4 v1, 0x0\n\n"
            "    invoke-interface {v0, p0, v1}, " + cb +
            "->onClientFinished(Lcom/android/server/biometrics/sensors/BaseClientMonitor;Z)V\n\n"
        )
    jump = ("\n\n    # OneOS face-own: no session from the face HAL -> fail this start, don't crash (guest_face_own.py).\n"
            "    if-eqz " + r + ", :oneos_face_null_session")
    tail = ("    :oneos_face_null_session\n"
            "    const-string v0, \"FaceStartUserClient\"\n\n"
            "    const-string v1, \"OneOS: the face HAL gave no session; face unlock is off (next try in 5 s)\"\n\n"
            "    invoke-static {v0, v1}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;)I\n\n"
            + SLEEP +
            cb_invoke +
            "    return-void\n")
    text = text[:m.end()] + jump + text[m.end():end] + "\n\n" + tail + text[end:]
    open(face, "w", encoding="utf-8", newline="\n").write(text)
    print("guest_face_own: a null face session fails the start instead of crashing system_server", file=sys.stderr)
    print(os.path.relpath(face, root).split(os.sep)[0])


ENROLL_REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl", "FaceEnrollClient.smali")
ENROLL_HEAD = re.compile(r"^\.method (?:[a-z]+ )*onAcquired\(II\)V$")
ENROLL_FRAME_HEAD = re.compile(r"^\.method (?:[a-z]+ )*onEnrollmentFrame\(Landroid/hardware/face/FaceEnrollFrame;\)V$")


def _method_body(lines, head_idx):
    end = next((k for k in range(head_idx + 1, len(lines)) if lines[k].strip() == ".end method"), len(lines))
    return "\n".join(lines[head_idx:end])


def _method_entry(lines, head_idx, min_locals):
    if head_idx + 1 >= len(lines):
        return None
    m = re.fullmatch(r"\s*\.(locals|registers) (\d+)", lines[head_idx + 1])
    if not m or m.group(1) != "locals" or int(m.group(2)) < min_locals:
        return None
    j = head_idx + 2
    ann_depth = 0
    while j < len(lines):
        s = lines[j].strip()
        if s == ".end method":
            break
        if ann_depth > 0:
            if s == ".annotation" or s.startswith(".annotation "):
                ann_depth += 1
            elif s == ".end annotation":
                ann_depth -= 1
            j += 1
        elif s == "" or s.startswith(("#", ".param", ".end param")):
            j += 1
        elif s == ".annotation" or s.startswith(".annotation "):
            ann_depth += 1
            j += 1
        else:
            break
    return None if ann_depth != 0 else j


def enroll_hints(root):
    """Samsung's vendor enrolment hints never reach the enrolling app while OneOSGuestFp.on()."""
    path = one(root, ENROLL_REL)
    if not path:
        print("guest_face_own: no AIDL FaceEnrollClient; enrolment hints left as they are", file=sys.stderr)
        return
    lines = open(path, encoding="utf-8").read().split("\n")
    changed = False
    already_acq = False
    already_frame = False

    # Independent per-method idempotency: look for OneOSGuestFp->on()Z inside each method body separately.
    acq_heads = [i for i, l in enumerate(lines) if ENROLL_HEAD.match(l)]
    if len(acq_heads) != 1:
        print("guest_face_own: FaceEnrollClient.onAcquired(II)V found %d times; left alone" % len(acq_heads),
              file=sys.stderr)
    else:
        i = acq_heads[0]
        if FP + "->on()Z" in _method_body(lines, i):
            already_acq = True
        else:
            j = _method_entry(lines, i, 2)
            if j is None:
                print("guest_face_own: unexpected FaceEnrollClient.onAcquired frame; left alone", file=sys.stderr)
            else:
                lines[j:j] = [
                    "    # OneOS face-own: Samsung's vendor enrolment hints (22 VENDOR, code >= 1000) are not passed on; ColorOS",
                    "    # counted them as failed frames (patches/guest_face_own.py).",
                    "    invoke-static {}, " + FP + "->on()Z",
                    "",
                    "    move-result v0",
                    "",
                    "    if-eqz v0, :oneos_face_hint_keep",
                    "",
                    "    move/from16 v0, p1",
                    "",
                    "    const/16 v1, 0x16",
                    "",
                    "    if-ne v0, v1, :oneos_face_hint_keep",
                    "",
                    "    move/from16 v0, p2",
                    "",
                    "    const/16 v1, 0x3e8",
                    "",
                    "    if-lt v0, v1, :oneos_face_hint_keep",
                    "",
                    "    return-void",
                    "",
                    "    :oneos_face_hint_keep",
                ]
                changed = True

    frame_heads = [i for i, l in enumerate(lines) if ENROLL_FRAME_HEAD.match(l)]
    if len(frame_heads) != 1:
        print(
            "guest_face_own: FaceEnrollClient.onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V "
            "found %d times; left alone" % len(frame_heads),
            file=sys.stderr,
        )
    else:
        i = frame_heads[0]
        if FP + "->on()Z" in _method_body(lines, i):
            already_frame = True
        else:
            j = _method_entry(lines, i, 2)
            if j is None:
                print("guest_face_own: unexpected FaceEnrollClient.onEnrollmentFrame frame; left alone",
                      file=sys.stderr)
            else:
                lines[j:j] = [
                    "    # OneOS face-own: Samsung's vendor enrolment frames (22 VENDOR, code >= 1000) are not passed on; ColorOS",
                    "    # counted them as failed frames (patches/guest_face_own.py).",
                    "    invoke-static {}, " + FP + "->on()Z",
                    "",
                    "    move-result v0",
                    "",
                    "    if-eqz v0, :oneos_face_frame_keep",
                    "",
                    "    if-eqz p1, :oneos_face_frame_keep",
                    "",
                    "    invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;",
                    "",
                    "    move-result-object v0",
                    "",
                    "    if-eqz v0, :oneos_face_frame_keep",
                    "",
                    "    invoke-virtual {v0}, Landroid/hardware/face/FaceDataFrame;->getAcquiredInfo()I",
                    "",
                    "    move-result v1",
                    "",
                    "    const/16 v0, 0x16",
                    "",
                    "    if-ne v1, v0, :oneos_face_frame_keep",
                    "",
                    "    invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;",
                    "",
                    "    move-result-object v0",
                    "",
                    "    invoke-virtual {v0}, Landroid/hardware/face/FaceDataFrame;->getVendorCode()I",
                    "",
                    "    move-result v1",
                    "",
                    "    const/16 v0, 0x3e8",
                    "",
                    "    if-lt v1, v0, :oneos_face_frame_keep",
                    "",
                    "    return-void",
                    "",
                    "    :oneos_face_frame_keep",
                ]
                changed = True

    if changed:
        open(path, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
        print("guest_face_own: Samsung's vendor enrolment hints are not passed to the enrolling app", file=sys.stderr)
        print(os.path.relpath(path, root).split(os.sep)[0])
    elif already_acq or already_frame:
        print("guest_face_own: enrolment hints already filtered", file=sys.stderr)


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
