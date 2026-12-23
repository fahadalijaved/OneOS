#!/usr/bin/env python3
"""Add One UI 7 (Android 15) Samsung IMS compatibility bridges to Android 17 framework.jar.

Samsung's One UI 7 imsservice.apk (staged as /system_ext/priv-app/OneOSSecIms) runs against
the guest's bootclasspath framework.jar and directly invokes 6 Android 15 / Samsung-specific
methods removed or absent in AOSP/LineageOS 24 (Android 17):
  - android.telephony.ServiceState.getMobileDataRegState() -> getDataRegState()
  - android.telephony.TelephonyManager.getAllCellInfoBySubId(int) -> createForSubscriptionId(subId).getAllCellInfo()
  - android.telephony.TelephonyManager.getCurrentPhoneTypeForSlot(int) -> getCurrentPhoneType()
  - android.telephony.TelephonyManager.semGetNrMode() -> 0
  - android.telephony.ims.stub.ImsSmsImplBase.onSendSmsResultIncludeErrClass(6 ints) -> onSendSmsResultError(5 ints)
  - android.media.ToneGenerator.semSetVolume(float) -> no-op
  - android.os.UserHandle.{SEM_CURRENT,SEM_ALL,SEM_OWNER} -> {CURRENT,ALL,OWNER}

Idempotent: skips any method or field already present in the target class.
Usage: guest_secims_a15_compat.py <smali_root_dir>
Prints the smali_* directories modified, one per line.
"""
import os
import re
import sys

METHODS = {
    os.path.join("android", "telephony", "ServiceState.smali"): [
        (
            "getMobileDataRegState()I",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public getMobileDataRegState()I
    .locals 1

    invoke-virtual {p0}, Landroid/telephony/ServiceState;->getDataRegState()I

    move-result v0

    return v0
.end method
""",
        ),
        (
            "isPsOnlyReg()Z",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public isPsOnlyReg()Z
    .locals 2

    invoke-virtual {p0}, Landroid/telephony/ServiceState;->getVoiceRegState()I

    move-result v0

    const/4 v1, 0x0

    if-eqz v0, :cond_0

    invoke-virtual {p0}, Landroid/telephony/ServiceState;->getDataRegState()I

    move-result v0

    if-nez v0, :cond_0

    const/4 v1, 0x1

    :cond_0
    return v1
.end method
""",
        ),
        (
            "getSnapshotStatus()I",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public getSnapshotStatus()I
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
""",
        ),
    ],
    os.path.join("android", "telephony", "TelephonyManager.smali"): [
        (
            "getAllCellInfoBySubId(I)Ljava/util/List;",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public getAllCellInfoBySubId(I)Ljava/util/List;
    .locals 1
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(I)",
            "Ljava/util/List<",
            "Landroid/telephony/CellInfo;",
            ">;"
        }
    .end annotation

    invoke-virtual {p0, p1}, Landroid/telephony/TelephonyManager;->createForSubscriptionId(I)Landroid/telephony/TelephonyManager;

    move-result-object v0

    invoke-virtual {v0}, Landroid/telephony/TelephonyManager;->getAllCellInfo()Ljava/util/List;

    move-result-object v0

    return-object v0
.end method
""",
        ),
        (
            "getCurrentPhoneTypeForSlot(I)I",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public getCurrentPhoneTypeForSlot(I)I
    .locals 1

    invoke-virtual {p0}, Landroid/telephony/TelephonyManager;->getCurrentPhoneType()I

    move-result v0

    return v0
.end method
""",
        ),
        (
            "getGroupIdLevel2(I)Ljava/lang/String;",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public getGroupIdLevel2(I)Ljava/lang/String;
    .locals 1

    invoke-virtual {p0, p1}, Landroid/telephony/TelephonyManager;->createForSubscriptionId(I)Landroid/telephony/TelephonyManager;

    move-result-object v0

    invoke-virtual {v0}, Landroid/telephony/TelephonyManager;->getGroupIdLevel2()Ljava/lang/String;

    move-result-object v0

    return-object v0
.end method
""",
        ),
        (
            "semGetNrMode()I",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public semGetNrMode()I
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
""",
        ),
    ],
    os.path.join("android", "telephony", "ims", "stub", "ImsSmsImplBase.smali"): [
        (
            "onSendSmsResultIncludeErrClass(IIIIII)V",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public final onSendSmsResultIncludeErrClass(IIIIII)V
    .locals 0

    invoke-virtual/range {p0 .. p5}, Landroid/telephony/ims/stub/ImsSmsImplBase;->onSendSmsResultError(IIIII)V

    return-void
.end method
""",
        ),
    ],
    os.path.join("android", "media", "ToneGenerator.smali"): [
        (
            "semSetVolume(F)V",
            """
# OneOS Samsung IMS A15 compat (patches/guest_secims_a15_compat.py)
.method public semSetVolume(F)V
    .locals 0

    return-void
.end method
""",
        ),
    ],
}


def find_class(root, rel):
    matches = []
    for entry in sorted(os.listdir(root)):
        if not entry.startswith("smali"):
            continue
        cand = os.path.join(root, entry, rel)
        if os.path.isfile(cand):
            matches.append((entry, cand))
    return matches


def main():
    if len(sys.argv) != 2:
        sys.exit("Usage: guest_secims_a15_compat.py <smali_root_dir>")
    root = sys.argv[1]
    changed_dirs = []
    for rel, specs in METHODS.items():
        found = find_class(root, rel)
        if not found:
            sys.stderr.write(f"guest_secims_a15_compat: {rel} not found\n")
            continue
        top_dir, path = found[0]
        src = open(path, encoding="utf-8").read()
        add = []
        for sig, body in specs:
            if sig in src:
                continue
            add.append(body.lstrip("\n"))
        if add:
            if not src.endswith("\n"):
                src += "\n"
            src += "\n" + "\n".join(add)
            open(path, "w", encoding="utf-8").write(src)
            if top_dir not in changed_dirs:
                changed_dirs.append(top_dir)
    uh_found = find_class(root, os.path.join("android", "os", "UserHandle.smali"))
    bv_found = find_class(root, os.path.join("android", "os", "Build$VERSION.smali"))
    if bv_found:
        top_dir, path = bv_found[0]
        src = open(path, encoding="utf-8").read()
        if " SEM_INT:I" not in src:
            sdk_pat = re.compile(r"^(\.field [^\n]* SDK_INT:I[^\n]*)$", re.MULTILINE)
            if sdk_pat.search(src):
                src = sdk_pat.sub(
                    ".field public static final SEM_INT:I = 0x0\n\n\\1",
                    src,
                    count=1,
                )
                open(path, "w", encoding="utf-8").write(src)
                if top_dir not in changed_dirs:
                    changed_dirs.append(top_dir)
    if uh_found:
        top_dir, path = uh_found[0]
        src = open(path, encoding="utf-8").read()
        orig = src
        for alias, target in (("SEM_CURRENT", "CURRENT"), ("SEM_ALL", "ALL"), ("SEM_OWNER", "OWNER")):
            if f" {alias}:Landroid/os/UserHandle;" in src:
                continue
            sput_pat = re.compile(
                rf"^([ \t]*sput-object (v\d+), Landroid/os/UserHandle;->{target}:Landroid/os/UserHandle;)$",
                re.MULTILINE,
            )
            m = sput_pat.search(src)
            if not m:
                continue
            field_pat = re.compile(
                rf"^(\.field [^\n]* {target}:Landroid/os/UserHandle;)$",
                re.MULTILINE,
            )
            if not field_pat.search(src):
                continue
            src = field_pat.sub(
                f".field public static final {alias}:Landroid/os/UserHandle;\n\n\\1",
                src,
                count=1,
            )
            reg = m.group(2)
            src = sput_pat.sub(
                f"\\1\n\n    sput-object {reg}, Landroid/os/UserHandle;->{alias}:Landroid/os/UserHandle;",
                src,
                count=1,
            )
        if src != orig:
            open(path, "w", encoding="utf-8").write(src)
            if top_dir not in changed_dirs:
                changed_dirs.append(top_dir)
    for d in changed_dirs:
        print(d)


if __name__ == "__main__":
    main()
