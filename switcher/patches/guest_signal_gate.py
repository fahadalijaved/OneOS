"""Fewer signal strength updates in the guest (0.5.57).

Samsung's RIL pushes each SIM's signal strength about every 1.3 s, screen on or off (A34 HyperOS c11d22df: 94 a
minute for 45 minutes, each one running about ten handlers), and a guest cannot turn that down the way One UI
does. In SignalStrengthController.onSignalStrengthResult, right after the result is taken as a SignalStrength,
OneOSSignalGate.drop(this, strength) skips an update with the same level as the last one taken, until 10 s
(screen on) or 60 s (screen off) have passed; a new level or the first value goes through, an error is never
gated. Adds OneOSSignalGate.smali beside the controller. A jar that already has it is left as it is.

Usage: guest_signal_gate.py <smali root dir>
Prints the smali_* directory it changed.
"""
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = os.path.join("com", "android", "internal", "telephony")
NAME = "SignalStrengthController.smali"
HELPER = "Lcom/android/internal/telephony/OneOSSignalGate;"


def main(root):
    hits = [os.path.join(d, NAME) for d, _, fs in os.walk(root) if NAME in fs and d.endswith(os.sep + PKG)]
    if len(hits) != 1:
        sys.exit(f"expected one {NAME}, found {len(hits)}")
    path = hits[0]
    lines = open(path).read().split("\n")
    if any(HELPER in l for l in lines):
        print("guest_signal_gate: already in this jar", file=sys.stderr)
        return
    s = next((i for i, l in enumerate(lines) if l.startswith(".method") and " onSignalStrengthResult(Landroid/os/AsyncResult;)V" in l), None)
    if s is None:
        sys.exit(f"{path}: no onSignalStrengthResult(AsyncResult)")
    e = next(i for i in range(s, len(lines)) if lines[i].startswith(".end method"))
    casts = [i for i in range(s, e) if re.match(r"\s*check-cast ([vp]\d+), Landroid/telephony/SignalStrength;$", lines[i])]
    if len(casts) != 1:
        sys.exit(f"{path}: expected one SignalStrength cast in onSignalStrengthResult, found {len(casts)}")
    reg = lines[casts[0]].split()[1].rstrip(",")
    m = re.match(r"\s*\.locals (\d+)", next(l for l in lines[s:e] if l.strip().startswith(".locals")))
    locals_ = int(m.group(1))
    used = {reg}
    flag = next((f"v{n}" for n in range(locals_) if f"v{n}" not in used), None)
    if flag is None:
        sys.exit(f"{path}: no free register after the cast")
    lines[casts[0] + 1:casts[0] + 1] = [
        "",
        "    # OneOS: skip a same-level signal strength update that came too soon (OneOSSignalGate).",
        f"    invoke-static {{p0, {reg}}}, {HELPER}->drop(Ljava/lang/Object;Landroid/telephony/SignalStrength;)Z",
        "",
        f"    move-result {flag}",
        "",
        f"    if-eqz {flag}, :oneos_signal_pass",
        "",
        "    return-void",
        "",
        "    :oneos_signal_pass",
    ]
    open(path, "w").write("\n".join(lines))
    shutil.copyfile(os.path.join(HERE, "OneOSSignalGate.smali"), os.path.join(os.path.dirname(path), "OneOSSignalGate.smali"))
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
