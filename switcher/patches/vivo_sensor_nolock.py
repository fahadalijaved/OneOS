#!/usr/bin/env python3
"""vivo's sensor helper looked up without its class lock (OriginOS on a Galaxy).

VivoSensorImpl.getInstance() (no argument) only reads the static mInstance, but under the class
lock that getInstance(Context) holds while it builds the helper. On a Samsung vendor vivo's sensor
service comes late, so the build runs on system_server's main thread while the system is already
busy: SDCImpl -> DataBaseManager -> DropDepth -> FactoryManager.registerBroadCast waits for the
ActivityManagerService lock, which the VivoOverlay thread holds while an overlay change starts a
window transition, and that transition's TransitionController.requestStartTransition calls
VivoSensorImpl.getInstance() and waits for the class lock: a deadlock, the watchdog killed
system_server after 63 s (owner's A36 12-15, origintest2, back to One UI 3 min after the start).

getInstance() becomes a plain read of mInstance (a static reference read is atomic): while the
helper is still being built it answers null, and every caller in services_patched.jar already
skips its call on null (patches/vivo_sensor_null.py).

Fail-closed: the method must be found exactly once with the expected body, or nothing is written.

Usage: vivo_sensor_nolock.py <apktool decoded vivo-framework.jar dir>
Prints the smali_* directory it changed.
"""
import os
import re
import sys

REL = os.path.join("com", "vivo", "sensor", "implement", "VivoSensorImpl.smali")
CLS = "Lcom/vivo/sensor/implement/VivoSensorImpl;"
MARK = "# OneOS: vivo_sensor_nolock"
METHOD = re.compile(r"^(\.method [a-z -]*\bstatic\b[a-z -]*getInstance\(\)" + re.escape(CLS) + r")[ \t]*\n(.*?)^\.end method$", re.M | re.S)
FIELD = re.compile(r"sget-object [vp]\d+, " + re.escape(CLS) + r"->(\w+):" + re.escape(CLS))


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = sys.argv[1]
    hits = [d for d in sorted(os.listdir(root)) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, REL))]
    if len(hits) != 1:
        sys.exit(f"vivo_sensor_nolock: VivoSensorImpl found in {len(hits)} dex dirs")
    d = hits[0]
    p = os.path.join(root, d, REL)
    text = open(p).read()
    if MARK in text:
        print(d)
        return
    ms = list(METHOD.finditer(text))
    if len(ms) != 1:
        sys.exit(f"vivo_sensor_nolock: getInstance() found {len(ms)} times")
    body = ms[0].group(2)
    fields = set(FIELD.findall(body))
    if len(fields) != 1 or "monitor-enter" not in body:
        sys.exit(f"vivo_sensor_nolock: unexpected getInstance() body (fields {fields})")
    field = fields.pop()
    new = (f"\n    .registers 1\n"
           f"    {MARK}: mInstance read without the class lock (deadlock with the helper's build on a Samsung vendor).\n"
           f"    sget-object v0, {CLS}->{field}:{CLS}\n"
           f"    return-object v0\n")
    text = text[:ms[0].start(2)] + new.lstrip("\n") + text[ms[0].end(2):]
    # declared-synchronized would take the lock again
    decl = ms[0].group(1)
    text = text.replace(decl, decl.replace("declared-synchronized ", ""), 1)
    open(p, "w").write(text)
    print(d)


if __name__ == "__main__":
    main()
