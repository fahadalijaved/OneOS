"""Fix cci_oneui95.py's sixth-field read where R8 reused the Parcel register (0.5.55).

cci_oneui95.py (0.5.51) adds `invoke-virtual {pN}, Landroid/os/Parcel;->readBoolean()Z` before the return of
CameraCompatibilityInfo's Parcel constructor. In R8-built frameworks (Infinity-X, LineageOS, PixelOS) the
constructor's last readByte puts its result into that same register (`move-result pN`), so the added call ran on a
byte: the verifier rejected the class ("tried to get class from non-reference register v4 (type=Byte)") and the
guest's zygote aborted at startReg ("Unable to find field mRotateAndCropRotation") on every One UI 9.5 phone
(S26 Ultra Infinity-X 4611f1b81f6a896f, 0.5.54).

The constructor now keeps the Parcel in one more local, copied at its start, and the added read uses that copy.
A constructor whose Parcel register is never overwritten is left as it is.

Usage: cci_oneui95_read_fix.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import os
import re
import sys

REL = os.path.join("android", "content", "res", "CameraCompatibilityInfo.smali")
CTOR = re.compile(r"(\.method [^\n]*constructor [^\n]*<init>\(Landroid/os/Parcel;\)V\n)(.*?)(\.end method)", re.S)


def fix(s, p):
    m = CTOR.search(s)
    if not m:
        return None
    body = m.group(2)
    reads = re.findall(r"invoke-virtual \{(p\d+)\}, Landroid/os/Parcel;->readBoolean\(\)Z\n\s*(?:\n\s*)*return-void", body)
    if not reads:
        return None
    preg = reads[-1]
    if not re.search(r"^\s*move-result(?:-object|-wide)? " + preg + r"\s*$", body, re.M):
        return None
    lm = re.search(r"^(\s*)\.locals (\d+)\s*$", body, re.M)
    if not lm:
        sys.exit(f"cci_oneui95_read_fix: no .locals in {p}")
    n = int(lm.group(2))
    if n + 1 > 15:
        sys.exit(f"cci_oneui95_read_fix: too many locals ({n}) in {p}")
    keep = f"v{n}"
    body = body[:lm.start()] + f"{lm.group(1)}.locals {n + 1}" + body[lm.end():]
    # The copy goes before the first instruction (after .locals, .param and .annotation blocks).
    lines = body.split("\n")
    i, depth = 0, 0
    for i, l in enumerate(lines):
        t = l.strip()
        if t.startswith(".annotation"):
            depth += 1
            continue
        if t == ".end annotation":
            depth -= 1
            continue
        if depth or not t or t.startswith(".") or t.startswith("#"):
            continue
        break
    lines.insert(i, f"    move-object {keep}, {preg}\n")
    body = "\n".join(lines)
    old = f"invoke-virtual {{{preg}}}, Landroid/os/Parcel;->readBoolean()Z"
    k = body.rfind(old)
    body = body[:k] + f"invoke-virtual {{{keep}}}, Landroid/os/Parcel;->readBoolean()Z" + body[k + len(old):]
    return s[:m.start(2)] + body + s[m.end(2):]


def main(root):
    hits = []
    for d in sorted(os.listdir(root)):
        if not d.startswith("smali"):
            continue
        p = os.path.join(root, d, REL)
        if not os.path.isfile(p):
            continue
        s = open(p, encoding="utf-8").read()
        s2 = fix(s, p)
        if s2 is not None:
            open(p, "w", encoding="utf-8").write(s2)
            hits.append(d)
    if hits:
        print("cci_oneui95_read_fix: the sixth-field read uses a kept copy of the Parcel", file=sys.stderr)
    for h in hits:
        print(h)


if __name__ == "__main__":
    main(sys.argv[1])
