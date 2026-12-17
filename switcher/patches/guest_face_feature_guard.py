"""FaceGetFeatureClient.onFeatureGet keeps only the features it asked about (12-05).

AOSP sizes its answer arrays from getFeatureMap() and then puts every feature the HAL returns into that map.
Samsung's face HAL returns features the map does not hold, so the map grows past the arrays and system_server
dies: "ArrayIndexOutOfBoundsException: length=1; index=1 at FaceGetFeatureClient.onFeatureGet" right after a face
enrolment (Pixel 18 on the A36: "Looks good", then the whole guest froze and restarted). A feature the map does not
already hold is skipped here (HashMap.containsKey before put); the ones it asked about are answered as before.

A tree without the class or this shape, or already carrying the guard, is left alone: a note on stderr, nothing on
stdout, exit 0.

Usage: guest_face_feature_guard.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import sys

REL = os.path.join("com", "android", "server", "biometrics", "sensors", "face", "aidl", "FaceGetFeatureClient.smali")
MARK = ":oneos_feature_skip"
PUT = re.compile(
    r"(?P<conv>invoke-static \{v\d+\}, Lcom/android/server/biometrics/sensors/face/aidl/AidlConversionUtils;"
    r"->convertAidlToFrameworkFeature\(B\)I\n(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*move-result (?P<i>v\d+)\n"
    r"(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*invoke-static \{(?P=i)\}, Ljava/lang/Integer;->valueOf\(I\)Ljava/lang/Integer;\n"
    r"(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*move-result-object (?P<k>v\d+)\n)"
    r"(?P<true>(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*(?:"
    r"sget-object (?P<t>v\d+), Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;\n|"
    r"invoke-static \{v\d+\}, Ljava/lang/Boolean;->valueOf\(Z\)Ljava/lang/Boolean;\n"
    r"(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*move-result-object (?P<t2>v\d+)\n)"
    r"(?:[ \t]*(?:\.line \d+)?\n)*[ \t]*invoke-virtual \{(?P<m>v\d+), (?P=k), (?:v\d+)\}, Ljava/util/HashMap;->put\("
    r"Ljava/lang/Object;Ljava/lang/Object;\)Ljava/lang/Object;\n)")


def main(root):
    for d in sorted(os.listdir(root)):
        if not d.startswith("smali"):
            continue
        p = os.path.join(root, d, REL)
        if not os.path.isfile(p):
            continue
        s = open(p).read()
        if MARK in s:
            print("guest_face_feature_guard: already there", file=sys.stderr)
            return
        m = PUT.search(s)
        if not m:
            print("guest_face_feature_guard: onFeatureGet shape not found; left alone", file=sys.stderr)
            return
        t = m.group("t") or m.group("t2")
        if f", {t}}}, Ljava/util/HashMap;->put(" not in m.group("true"):
            print("guest_face_feature_guard: onFeatureGet put register mismatch; left alone", file=sys.stderr)
            return
        guard = (f"    invoke-virtual {{{m.group('m')}, {m.group('k')}}}, Ljava/util/HashMap;->containsKey("
                 f"Ljava/lang/Object;)Z\n    move-result {t}\n    if-eqz {t}, {MARK}\n")
        s = s[:m.start("true")] + guard + m.group("true") + f"    {MARK}\n" + s[m.end("true"):]
        open(p, "w").write(s)
        print(d)
        return
    print("guest_face_feature_guard: no FaceGetFeatureClient; left alone", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
