"""vivo's sensor helper skipped while it does not exist (OriginOS on a Samsung vendor).

OriginOS's system_server takes vivo's sensor helper with VivoSensorImpl.getInstance() (no
argument: the instance vivo's sensor service made, or null before it) and calls it at once,
e.g. TransitionController.finishTransition -> notifyTransition(int) after every window
transition. On vivo's own vendor the sensor service is up long before the first transition;
on a Samsung vendor it comes late ("vivosensortest getService failed"), and the first
transition killed system_server with a NullPointerException, the guest back to One UI ~2 min
after the start (Z Fold5 OriginOS 7, Mayank_Si R3399, 0.5.76, every start that evening).

Each `invoke-static {}, VivoSensorImpl->getInstance()` whose result is used at once for a
call returning void gets `if-eqz <reg>, :oneos_vsnull_N` before that call and the label after
it: with no helper the call is skipped, as if it had nothing to do. Calls that return a value
are left alone (none of them sits on the transition path).

Usage: vivo_sensor_null.py <apktool decoded jar dir>
Prints the smali_* directories it changed (none when there is nothing to change).
"""
import os
import re
import sys

CLS = "Lcom/vivo/sensor/implement/VivoSensorImpl;"
GET = re.compile(r"^\s*invoke-static \{\}, " + re.escape(CLS) + r"->getInstance\(\)" + re.escape(CLS) + r"$")
MOVE = re.compile(r"^(\s*)move-result-object ([vp]\d+)$")
CALL = re.compile(r"^\s*invoke-virtual(?:/range)? \{([vp]\d+)(?:[,.][^}]*)?\}, " + re.escape(CLS) + r"->([A-Za-z0-9_$]+)\([^)]*\)V$")
SKIP = re.compile(r"^\s*(\.line \d+|\.local .*|\.end local .*|#.*)?\s*$")


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = sys.argv[1]
    dirs, calls, n = set(), {}, 0
    for d in sorted(os.listdir(root)):
        if not d.startswith("smali"):
            continue
        for dp, _, fs in os.walk(os.path.join(root, d)):
            for f in fs:
                if not f.endswith(".smali"):
                    continue
                p = os.path.join(dp, f)
                text = open(p).read()
                if "VivoSensorImpl;->getInstance()" not in text:
                    continue
                lines = text.split("\n")
                out, i, changed = [], 0, False
                while i < len(lines):
                    out.append(lines[i])
                    if GET.match(lines[i]) and i + 1 < len(lines):
                        k = i + 1
                        while k < len(lines) and SKIP.match(lines[k]):
                            k += 1
                        m = MOVE.match(lines[k]) if k < len(lines) else None
                        j = k + 1
                        while m and j < len(lines) and SKIP.match(lines[j]):
                            j += 1
                        c = CALL.match(lines[j]) if m and j < len(lines) else None
                        if m and c and c.group(1) == m.group(2) and "oneos_vsnull_" not in lines[j + 1 if j + 1 < len(lines) else j]:
                            ind, reg, lab = m.group(1), m.group(2), f":oneos_vsnull_{n}"
                            n += 1
                            out.extend(lines[i + 1:j])
                            out.append(f"{ind}# OneOS (patches/vivo_sensor_null.py): no call while vivo's sensor helper does not exist yet.")
                            out.append(f"{ind}if-eqz {reg}, {lab}")
                            out.append(lines[j])
                            out.append(f"{ind}{lab}")
                            calls[c.group(2)] = calls.get(c.group(2), 0) + 1
                            changed = True
                            i = j + 1
                            continue
                    i += 1
                if changed:
                    open(p, "w").write("\n".join(out))
                    dirs.add(d)
    if calls:
        print("vivo_sensor_null: " + ", ".join(f"{k} x{v}" for k, v in sorted(calls.items())), file=sys.stderr)
    print("\n".join(sorted(dirs)))


if __name__ == "__main__":
    main()
