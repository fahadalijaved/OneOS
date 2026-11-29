"""HyperOS's gaze alert gets "a privacy layer is on the screen" from the guest's system_server.

android.view.SurfaceControlPrivacyShieldInfoListener (framework.jar, Xiaomi's addition) is how HyperOS's
Security app learns from SurfaceFlinger that a privacy mask is shown; its gaze detection starts and stops with
that. On Samsung's privacy panel OneOS keeps Xiaomi's mask off, so SurfaceFlinger reports nothing
(OneOSShieldInfo.java). startListening() and stopListening() now also call OneOSShieldInfo.start(this) and
stop(this), which follow Settings.Global "oneos_privacy_layer" in the Security app's processes.

Nothing to do (exit 0, nothing printed) in a framework without the class. Otherwise both methods must be found
exactly once, or the build stops (fail closed). The helper's classes go into the listener's dex.

Usage: hyperos_shield_info_bridge.py <smali root dir of framework.jar> <helper smali> [<helper smali> ...]
Prints the smali_* directories (dex files) it changed.
"""
import os
import re
import shutil
import sys

CLS = "android/view/SurfaceControlPrivacyShieldInfoListener.smali"
L = "Landroid/view/SurfaceControlPrivacyShieldInfoListener;"
MARK = "# OneOS: privacy layer from system_server (hyperos_shield_info_bridge.py)"


def fail(msg):
    sys.exit("hyperos_shield_info_bridge: " + msg)


def main(root, helpers):
    hits = [os.path.join(root, d, CLS) for d in sorted(os.listdir(root)) if os.path.isfile(os.path.join(root, d, CLS))]
    if not hits:
        print("hyperos_shield_info_bridge: no SurfaceControlPrivacyShieldInfoListener; left alone", file=sys.stderr)
        return
    if len(hits) != 1:
        fail(f"{CLS} found {len(hits)} times")
    path = hits[0]
    s = open(path).read()
    if MARK in s:
        fail("already patched")
    for name, call in (("startListening", "start"), ("stopListening", "stop")):
        pat = re.compile(r"^(\.method public[^\n]* %s\(\)V\n(?:[^\n]*\n)*?\s*\.locals \d+\n)" % name, re.M)
        if len(pat.findall(s)) != 1:
            fail(f"{name}()V not found exactly once")
        s = pat.sub(lambda m: m.group(1) + "\n    " + MARK + "\n"
                    + "    invoke-static {p0}, Landroid/view/OneOSShieldInfo;->" + call + "(" + L + ")V\n", s, count=1)
    open(path, "w").write(s)
    top = os.path.relpath(path, root).split(os.sep)[0]
    dest = os.path.join(root, top, "android", "view")
    for h in helpers:
        shutil.copy(h, os.path.join(dest, os.path.basename(h)))
    print(f"SurfaceControlPrivacyShieldInfoListener: start/stop through OneOSShieldInfo ({len(helpers)} helper classes in {top})",
          file=sys.stderr)
    print(top)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
