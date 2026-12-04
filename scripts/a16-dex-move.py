#!/usr/bin/env python3
"""Move smali classes to another dex folder of the same decoded jar (scripts/make-a16-set.sh, after a16_camera.py).

0.5.57 (evox_a16_r1, owner 12-03: "add evox to s22 this build"): Evolution X 17's framework.jar has 65,536 method ids
in classes2.dex, the dex limit, and ICameraService$Stub$Proxy lives there. a16_camera.py (pixel_camera_abi.py with
ONEOS_CAMERA_COMPAT_AS_INT) adds oneosRotationOverride to that class, so apktool could not write classes2.dex
("Unsigned short value out of range: 65536"). The class goes to the dex with the most room: classes in one jar's dex
files are one class path, and nothing else in classes2 calls the Proxy's own methods (Stub.asInterface only makes
it), so classes2 loses its ids and the other dex takes them.

A16_MOVE: "<smali path relative to its dex folder>:<target folder>" items, space-separated (the folder must exist).
Prints the folders changed (source and target). Fails closed when a class is not found exactly once or the target
already has it.

Usage: A16_MOVE="android/hardware/ICameraService$Stub$Proxy.smali:smali_classes3" a16-dex-move.py <decoded jar dir>
"""
import os
import shutil
import sys


def main(root):
    items = os.environ.get("A16_MOVE", "").split()
    if not items:
        sys.exit("a16-dex-move: A16_MOVE is empty")
    dirs = set()
    for item in items:
        rel, _, target = item.rpartition(":")
        hits = [d for d in sorted(os.listdir(root)) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, rel))]
        if len(hits) != 1:
            sys.exit(f"a16-dex-move: {rel} found in {hits}")
        if not os.path.isdir(os.path.join(root, target)) or hits[0] == target:
            sys.exit(f"a16-dex-move: {target} is not another dex folder of this jar")
        dst = os.path.join(root, target, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.move(os.path.join(root, hits[0], rel), dst)
        print(f"a16-dex-move: {rel}: {hits[0]} -> {target}", file=sys.stderr)
        dirs.update((hits[0], target))
    print("\n".join(sorted(dirs)))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
