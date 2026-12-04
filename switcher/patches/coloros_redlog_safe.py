"""ColorOS: OPPO's RED logger after a fingerprint enrolment or removal can never kill system_server (0.5.57).

ColorOS 17's biometrics clients (RemovalClient.lambda$onRemoved$0, EnrollClient) call IRedLoggerExt.saveREDLog after
each removal or enrolment. In a guest its RedDatabaseHelper is not there, so saveREDLog throws a NullPointerException
on the client's handler thread and system_server dies: with the guest's own fingerprint (guest_fp_own.py, its cleanup
removing leftover templates of the throwaway user) ColorOS restarted at every boot until OneOS returned to One UI
(A36, colorosfp1, 2026-12-01: "Attempt to invoke virtual method ... RedDatabaseHelper.getWritableDatabase() on a null
object reference" at RedLoggerExtImpl.saveREDLog from RemovalClient.lambda$onRemoved$0). Each such call is wrapped in
a try/catch of Throwable that continues with the next instruction; nothing else changes. A jar without the calls, or
already patched, is left alone.

Usage: coloros_redlog_safe.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import glob
import os
import re
import sys

CALL = re.compile(r"^( *)(invoke-interface(?:/range)? \{[^}]*\}, Landroid/hardware/IRedLoggerExt;->saveREDLog\([^)]*\)V)$",
                  re.M)
MARK = ":oneos_redlog_try_"


def main(root):
    changed = set()
    n_total = 0
    for f in glob.glob(os.path.join(root, "smali*", "com", "android", "server", "biometrics", "**", "*.smali"),
                       recursive=True):
        text = open(f, encoding="utf-8").read()
        if "IRedLoggerExt;->saveREDLog" not in text or MARK in text:
            continue
        count = [0]

        def wrap(m):
            count[0] += 1
            i, call, k = m.group(1), m.group(2), count[0]
            return (f"{i}{MARK}start_{k}\n{i}{call}\n{i}{MARK}end_{k}\n"
                    f"{i}.catch Ljava/lang/Throwable; {{{MARK}start_{k} .. {MARK}end_{k}}} {MARK}catch_{k}\n"
                    f"{i}{MARK}catch_{k}\n")
        new = CALL.sub(wrap, text)
        if count[0]:
            open(f, "w", encoding="utf-8").write(new)
            n_total += count[0]
            rel = os.path.relpath(f, root).split(os.sep)[0]
            changed.add(rel)
    if not n_total:
        print("coloros_redlog_safe: no RED logger calls in the biometrics clients (or already patched); left alone",
              file=sys.stderr)
        return
    print(f"coloros_redlog_safe: {n_total} saveREDLog call(s) can no longer kill system_server", file=sys.stderr)
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1])
