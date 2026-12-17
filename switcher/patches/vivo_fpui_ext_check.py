#!/usr/bin/env python3
"""OriginOS FingerprintUI on a Galaxy: take the fingerprint HAL's extension only when it is vivo's.

vivo's FingerprintUI (com.vivo.fingerprintui, run in the persistent com.vivo.biometrics process with FaceUI)
looks up the AIDL fingerprint HAL, takes IBinder.getExtension() as vivo's own IBiometricsFingerprintExt and calls it
(HalBabun$HalAidl.checkHalServiceInternal). On a Galaxy the extension is Samsung's ISehBiometricsFingerprint: the
first call fails with IllegalArgumentException on the FpuiBg thread and the persistent process dies, is restarted
and dies again every 0.5-5 s (owner's A36 12-15: 1,204 crashes in one session, system_server 94-130 % CPU, SystemUI
55 %, logd 35 %, every animation stuttering). After getExtension() the extension's interface descriptor is compared
with vivo's (the same field queryLocalInterface uses); any other extension counts as none, the path vivo has for
"aidl hal get extension failed!".

Usage: vivo_fpui_ext_check.py <decoded FingerprintUI dir>   (prints the smali dir it changed; idempotent)
"""
import re
import sys
from pathlib import Path

MARK = "# OneOS: vivo_fpui_ext_check"


def die(msg):
    sys.exit("vivo_fpui_ext_check: " + msg)


def main():
    root = Path(sys.argv[1])
    hits = [p for p in root.glob("smali*/com/vivo/fingerprintui/util/HalBabun$HalAidl.smali")]
    if len(hits) != 1:
        die(f"HalBabun$HalAidl.smali found {len(hits)} times")
    p = hits[0]
    s = p.read_text()
    if MARK in s:
        print(p.relative_to(root).parts[0])
        return
    m = re.search(r"^\.method [^\n]*checkHalServiceInternal\(\)L[^\n]*\n(.*?)^\.end method$", s, re.M | re.S)
    if not m:
        die("checkHalServiceInternal not found")
    body = m.group(1)
    pat = re.compile(
        r"(    invoke-interface \{(v\d+)\}, Landroid/os/IBinder;->getExtension\(\)Landroid/os/IBinder;\n\n"
        r"    move-result-object \2\n)"
        r"(\n    if-eqz \2, :\w+\n\n"
        r"    sget-object (v\d+), (L[\w$/]+;)->(\w+):Ljava/lang/String;\n\n"
        r"    invoke-interface \{\2, \4\}, Landroid/os/IBinder;->queryLocalInterface\(Ljava/lang/String;\)Landroid/os/IInterface;\n\n"
        r"    move-result-object \4\n\n"
        r"    if-eqz \4, :\w+\n\n"
        r"    instance-of (v\d+), \4, \5\n)")
    found = pat.findall(body)
    if len(found) != 1:
        die(f"getExtension/queryLocalInterface anchor found {len(found)} times")
    ext, desc, cls, field, tmp = found[0][1], found[0][3], found[0][4], found[0][5], found[0][6]
    regs = int(re.search(r"^\s+\.locals (\d+)", body, re.M).group(1))
    if max(int(ext[1:]), int(desc[1:]), int(tmp[1:])) >= regs:
        die("registers out of range")
    add = (f"\n    {MARK}: only vivo's fingerprint extension (a Galaxy's is Samsung's ISehBiometricsFingerprint)\n"
           f"    if-eqz {ext}, :oneos_fpui_ext_ok\n\n"
           f"    invoke-interface {{{ext}}}, Landroid/os/IBinder;->getInterfaceDescriptor()Ljava/lang/String;\n\n"
           f"    move-result-object {desc}\n\n"
           f"    sget-object {tmp}, {cls}->{field}:Ljava/lang/String;\n\n"
           f"    invoke-virtual {{{tmp}, {desc}}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
           f"    move-result {tmp}\n\n"
           f"    if-nez {tmp}, :oneos_fpui_ext_ok\n\n"
           f"    const/4 {ext}, 0x0\n\n"
           f"    :oneos_fpui_ext_ok\n")
    new_body = pat.sub(lambda mm: mm.group(1) + add + mm.group(3), body, count=1)
    s = s[:m.start(1)] + new_body + s[m.end(1):]
    p.write_text(s)
    print(p.relative_to(root).parts[0])


if __name__ == "__main__":
    main()
