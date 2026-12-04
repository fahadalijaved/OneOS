"""HyperOS's gaze alert passes its "face enrolled" and "featured device" checks in a guest on a Galaxy.

Two checks of HyperOS's Security app, both answered in miui-framework.jar, stop gaze detection on a Galaxy:
  - android.hardware.face.MiuiFaceManager.hasEnrolledTemplates() ("skip: no face enrolled"): it now starts
    with OneOSFaceGate.enrolled() (not forced when the guest enrols its own face: hyperos_face_own.py);
  - miui.util.FeatureParser.getBoolean("support_owner_faces_aon_v2", ...) ("bind: not supported",
    "supportAntiPeeping: not featured device"): a Galaxy has no device_features file, so every feature is its
    default. getBoolean now starts with OneOSFaceGate.feature(name).
  - FeatureParser.getStringArray("support_face_unlock_region_global" / "_dom"): the regions with face unlock,
    null without a device_features file, so Settings showed no face unlock. It now starts with
    OneOSFaceGate.strings(name) ("ALL" when the guest enrols its own face).
Both are true only in the Security app's processes while the session runs the sensing stand-in
(OneOSFaceGate.java, OneOSAon.java); everywhere else the methods run as before.

Nothing to do (exit 0, nothing printed) in a jar without MiuiFaceManager. Otherwise each method must be found
exactly once, or the build stops (fail closed). The helper goes into the dex of MiuiFaceManager; the dex of
FeatureParser reaches it through the same class loader.

Usage: hyperos_face_enrolled.py <smali root dir of miui-framework.jar> <helper smali>
Prints the smali_* directories (dex files) it changed.
"""
import os
import re
import shutil
import sys

FACE = "android/hardware/face/MiuiFaceManager.smali"
FEATURE = "miui/util/FeatureParser.smali"
MARK = "# OneOS: gaze alert's face gate (hyperos_face_enrolled.py)"
GATE = "Landroid/hardware/face/OneOSFaceGate;"
FACE_HOOK = ("\n    " + MARK + "\n"
             "    invoke-static {}, " + GATE + "->enrolled()Z\n\n"
             "    move-result v0\n\n"
             "    if-eqz v0, :oneos_face_gate\n\n"
             "    const/4 v0, 0x1\n\n"
             "    return v0\n\n"
             "    :oneos_face_gate\n")
STRINGS_HOOK = ("\n    " + MARK + "\n"
                "    invoke-static {p0}, " + GATE + "->strings(Ljava/lang/String;)[Ljava/lang/String;\n\n"
                "    move-result-object v0\n\n"
                "    if-eqz v0, :oneos_face_gate\n\n"
                "    return-object v0\n\n"
                "    :oneos_face_gate\n")
FEATURE_HOOK = ("\n    " + MARK + "\n"
                "    invoke-static {p0}, " + GATE + "->feature(Ljava/lang/String;)Z\n\n"
                "    move-result v0\n\n"
                "    if-eqz v0, :oneos_face_gate\n\n"
                "    const/4 v0, 0x1\n\n"
                "    return v0\n\n"
                "    :oneos_face_gate\n")


def fail(msg):
    sys.exit("hyperos_face_enrolled: " + msg)


def find(root, cls):
    return [os.path.join(root, d, cls) for d in sorted(os.listdir(root)) if os.path.isfile(os.path.join(root, d, cls))]


def hook(root, path, sig, code):
    """Insert code after .locals of the one method with this signature; returns the dex directory."""
    s = open(path).read()
    if code in s:
        fail(f"{os.path.basename(path)} already patched")
    pat = re.compile(r"^(\.method public[^\n]* %s\n(?:[^\n]*\n)*?\s*\.locals )(\d+)\n" % re.escape(sig), re.M)
    found = pat.findall(s)
    if len(found) != 1:
        fail(f"{sig} found {len(found)} times")
    if int(found[0][1]) < 1:
        fail(f"{sig} has no local register")
    s = pat.sub(lambda m: m.group(1) + m.group(2) + "\n" + code, s, count=1)
    open(path, "w").write(s)
    return os.path.relpath(path, root).split(os.sep)[0]


def main(root, helper):
    faces = find(root, FACE)
    if not faces:
        print("hyperos_face_enrolled: no MiuiFaceManager; left alone", file=sys.stderr)
        return
    features = find(root, FEATURE)
    if len(faces) != 1 or len(features) != 1:
        fail(f"{FACE} found {len(faces)} times, {FEATURE} {len(features)} times")
    top = hook(root, faces[0], "hasEnrolledTemplates()Z", FACE_HOOK)
    changed = {top, hook(root, features[0], "getBoolean(Ljava/lang/String;Z)Z", FEATURE_HOOK)}
    changed.add(hook(root, features[0], "getStringArray(Ljava/lang/String;)[Ljava/lang/String;", STRINGS_HOOK))
    shutil.copy(helper, os.path.join(root, top, "android", "hardware", "face", os.path.basename(helper)))
    print(f"MiuiFaceManager.hasEnrolledTemplates and FeatureParser.getBoolean through OneOSFaceGate (helper in {top})",
          file=sys.stderr)
    for c in sorted(changed):
        print(c)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
