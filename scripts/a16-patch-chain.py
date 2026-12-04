#!/usr/bin/env python3
"""Several smali patchers on one decoded jar, for scripts/patch-built-jar.sh (one apktool decode and build for all).

0.5.57 (scripts/make-a16-set.sh, owner 12-03: "add evox to s22 this build"): a One UI 8 set takes six patchers on
services_patched.jar; one decode each took six decodes of a 40 MB jar, and decodes must never run in parallel.

A16_CHAIN: the patchers, space-separated paths, run in that order on the same tree. Each one's result goes to
stderr: the dex folders it changed, or "nothing to change (already in this jar or not used by this build)" when it
printed none and exited 0 (guest_prox_hover.py, guest_signal_gate.py, guest_face_own.py and
guest_seh_touch_refresh.py leave a jar that already has them alone). The first patcher that fails stops the chain
(fail closed): nothing is rebuilt. stdout: the union of the changed dex folders, as patch-built-jar.sh expects.

Usage: A16_CHAIN="<patcher.py> ..." a16-patch-chain.py <decoded jar dir>
"""
import os
import subprocess
import sys


def main(root):
    chain = os.environ.get("A16_CHAIN", "").split()
    if not chain:
        sys.exit("a16-patch-chain: A16_CHAIN is empty")
    dirs = set()
    for p in chain:
        name = os.path.basename(p)
        r = subprocess.run(["python3", "-I", p, root], capture_output=True, text=True)
        for line in r.stderr.splitlines():
            print(f"  {name}: {line}", file=sys.stderr)
        if r.returncode != 0:
            sys.exit(f"a16-patch-chain: {name} FAILED (exit {r.returncode}); nothing rebuilt")
        out = sorted({l for l in r.stdout.split() if l})
        if out:
            print(f"a16-patch-chain: {name}: changed {' '.join(out)}", file=sys.stderr)
        else:
            print(f"a16-patch-chain: {name}: nothing to change (already in this jar or not used by this build)", file=sys.stderr)
        dirs.update(out)
    print("\n".join(sorted(dirs)))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
