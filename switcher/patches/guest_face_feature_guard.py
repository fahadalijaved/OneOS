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
    r"->convertAidlToFrameworkFeature\(B\)I\n(?:\s*\.line \d+\n)?\s*move-result (?P<i>v\d+)\n(?:\s*\.line \d+\n)?"
    r"\s*invoke-static \{(?P=i)\}, Ljava/lang/Integer;->valueOf\(I\)Ljava/lang/Integer;\n(?:\s*\.line \d+\n)?"
    r"\s*move-result-object (?P<k>v\d+)\n)"
    r"(?P<true>(?:\s*\.line \d+\n)?\s*sget-object (?P<t>v\d+), Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;\n"
    r"(?:\s*\.line \d+\n)?\s*invoke-virtual \{(?P<m>v\d+), (?P=k), (?P=t)\}, Ljava/util/HashMap;->put\("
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
        t = m.group("t")
        guard = (f"    invoke-virtual {{{m.group('m')}, {m.group('k')}}}, Ljava/util/HashMap;->containsKey("
                 f"Ljava/lang/Object;)Z\n    move-result {t}\n    if-eqz {t}, {MARK}\n")
        s = s[:m.start("true")] + guard + m.group("true") + f"    {MARK}\n" + s[m.end("true"):]
        open(p, "w").write(s)
        print(d)
        return
    print("guest_face_feature_guard: no FaceGetFeatureClient; left alone", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
