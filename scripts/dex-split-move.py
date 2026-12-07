#!/usr/bin/env python3
"""Move one untouched package out of a dex folder that apktool cannot write (past 65536 method references).

A decoded jar's patchers can fill a dex with members of their own (the Android 18 preview's framework.jar:
guest_secims_members.py's Samsung IMS stand-ins in smali_classes3 and smali_classes4) where no OneOS class can be
moved out. The classes of one jar's dex files share one class loader, so a package may sit in any of them. This
moves the largest package directory (two or three levels, up to 1500 classes) of <full> in which no file is newer
than <marker> (touched after the decode: a patcher changed it) to the same path under <own>, and prints it.
Exits 1 when there is none.

Usage: dex-split-move.py <decoded jar dir> <full folder> <own folder> <marker file>
"""
import os
import sys


def main(root, full, own, marker):
    since = os.path.getmtime(marker)
    base = os.path.join(root, full)
    best = None
    for dirpath, dirnames, filenames in os.walk(base):
        rel = os.path.relpath(dirpath, base)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth not in (2, 3):
            continue
        files = [os.path.join(d, f) for d, _, fs in os.walk(dirpath) for f in fs if f.endswith(".smali")]
        if not files or len(files) > 1500 or os.path.exists(os.path.join(root, own, rel)):
            continue
        if any(os.path.getmtime(f) > since for f in files):
            continue
        if best is None or len(files) > best[1]:
            best = (rel, len(files))
    if best is None:
        sys.exit(f"dex-split-move: no untouched package to move out of {full}")
    src, dst = os.path.join(base, best[0]), os.path.join(root, own, best[0])
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    os.rename(src, dst)
    print(f"{best[0]} ({best[1]} classes)")


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    main(*sys.argv[1:])
