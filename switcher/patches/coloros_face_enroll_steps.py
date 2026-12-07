"""ColorOS: a Galaxy face HAL's enrolment countdown in ColorOS's 5 face steps (0.5.57).

Samsung's face HAL reports an enrolment's "remaining" as a countdown from 100 (100, 92, 85, 77, 70, ... 0); ColorOS
17's FaceEnrollNewActivity draws progress as (5 - remaining) / 5, as OPPO's face sensors count, so 70 drew -13 and the
ring never moved (A36, colorosfp4, 2026-12-01: "UPDATE_PROGRESS -- mEnrollProgress=-13.0").
FaceEnrollClient.onEnrollResult (AIDL) turns a positive remaining r into ceil(r * 5 / 100) before anything sees it
(100 -> 5, 70 -> 4, 30 -> 2, 1 -> 1, 0 stays 0). In services.jar. A jar without the method, or already patched, is
left alone. Samsung's enrolment also asks for a second pose at 30%: "Turn your head up slightly" (vendor codes
1050/1051, One UI's BiometricSetting); ColorOS has no text for them.

Usage: coloros_face_enroll_steps.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import glob
import os
import sys

REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl",
                   "FaceEnrollClient.smali")
SIG = ".method public onEnrollResult(Landroid/hardware/biometrics/BiometricAuthenticator$Identifier;I)V"
MARK = ":oneos_face_steps_keep"
SUPER = "invoke-super {p0, p1, p2}, Lcom/android/server/biometrics/sensors/EnrollClient;->onEnrollResult("


def main(root):
    hits = glob.glob(os.path.join(root, "smali*", REL))
    if len(hits) != 1:
        print("coloros_face_enroll_steps: no AIDL FaceEnrollClient; left alone", file=sys.stderr)
        return
    path = hits[0]
    text = open(path, encoding="utf-8").read()
    if MARK in text:
        print("coloros_face_enroll_steps: already patched", file=sys.stderr)
        return
    start = text.find(SIG)
    end = text.find(".end method", start)
    if start < 0:
        print("coloros_face_enroll_steps: no onEnrollResult; left alone", file=sys.stderr)
        return
    body = text[start:end]
    i = body.find(SUPER)
    if i < 0:
        sys.exit("coloros_face_enroll_steps: onEnrollResult has another shape")
    line_start = body.rfind("\n", 0, i) + 1
    block = ("    # OneOS: a Galaxy's countdown from 100 in ColorOS's 5 face steps (coloros_face_enroll_steps.py).\n"
             f"    if-lez p2, {MARK}\n\n"
             "    mul-int/lit8 p2, p2, 0x5\n\n"
             "    add-int/lit8 p2, p2, 0x63\n\n"
             "    div-int/lit8 p2, p2, 0x64\n\n"
             f"    {MARK}\n")
    body = body[:line_start] + block + body[line_start:]
    open(path, "w", encoding="utf-8").write(text[:start] + body + text[end:])
    print("coloros_face_enroll_steps: enrolment face countdown 100 -> 5 steps", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
