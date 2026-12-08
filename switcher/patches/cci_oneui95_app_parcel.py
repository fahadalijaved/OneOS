#!/usr/bin/env python3
"""CompatibilityInfo keeps AOSP's five-field CameraCompatibilityInfo in app transactions (One UI 9.5 variants).

cci_oneui95.py makes CameraCompatibilityInfo write and read a sixth field, because One UI 9.5's cameraserver
reads six. The class is also parcelled inside CompatibilityInfo, which the guest's system_server sends to every
app (IApplicationThread.bindApplication and others). Java apps read it with the same patched class, so six and
six agree. HyperOS's rust runtime does not: its launcher (com.miui.home, libhyper_os_aidl) reads AOSP's five
fields, came out one int late, took the "services" map for null and the map's count for coreSettings, and
refused bindApplication (PERMISSION_DENIED); the launcher then aborted "GLOBAL_RUNTIME not set" at every start:
no home screen or Recents on any One UI 9.5 phone (S26 Ultra, HyperOS 4 Global, 189 aborts in one session,
2026-11-28; parcel read with a breakpoint tracer, the extra int after mShouldAllowTransformInverseDisplay).

The sixth field stays for the camera calls (ICameraService), where CameraCompatibilityInfo is written on its own.
Inside CompatibilityInfo it is five again, through two static helpers added to CameraCompatibilityInfo:

  oneosWriteAosp(Parcel, CameraCompatibilityInfo): writeTypedObject's presence int, then the first five ints of
      the object's own writeToParcel (written to a scratch Parcel first)
  oneosReadAosp(Parcel): the presence int, five ints, then the class's own CREATOR on a scratch Parcel holding
      those five and a false

Both only move ints (the five fields are int, boolean, boolean, int, boolean: one int each in a Parcel), so they
need no knowledge of the fields and work on R8-built frameworks too. CompatibilityInfo.writeToParcel and its
Parcel constructor call them instead of writeTypedObject / readTypedObject.

Only on a jar cci_oneui95.py changed (six writes in writeToParcel). A CompatibilityInfo that parcels the class
another way is left alone with a warning (exit 0): the jar is then as before this patch.

Usage: cci_oneui95_app_parcel.py <decoded jar dir>; prints the smali dirs it changed.
"""
import os
import re
import sys

CCI = "Landroid/content/res/CameraCompatibilityInfo;"
MARK = "OneOS (cci_oneui95_app_parcel.py)"
HELPERS = f"""
# {MARK}: CompatibilityInfo's five-field (AOSP) parcel form of this class
.method public static oneosWriteAosp(Landroid/os/Parcel;{CCI})V
    .locals 4

    if-nez p1, :cond_0

    const/4 v0, 0x0

    invoke-virtual {{p0, v0}}, Landroid/os/Parcel;->writeInt(I)V

    return-void

    :cond_0
    const/4 v0, 0x1

    invoke-virtual {{p0, v0}}, Landroid/os/Parcel;->writeInt(I)V

    invoke-static {{}}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v1

    :try_start_0
    const/4 v0, 0x0

    invoke-virtual {{p1, v1, v0}}, {CCI}->writeToParcel(Landroid/os/Parcel;I)V

    invoke-virtual {{v1, v0}}, Landroid/os/Parcel;->setDataPosition(I)V

    const/4 v2, 0x0

    :goto_0
    const/4 v3, 0x5

    if-ge v2, v3, :cond_1

    invoke-virtual {{v1}}, Landroid/os/Parcel;->readInt()I

    move-result v3

    invoke-virtual {{p0, v3}}, Landroid/os/Parcel;->writeInt(I)V

    add-int/lit8 v2, v2, 0x1

    goto :goto_0

    :cond_1
    :try_end_0
    .catchall {{:try_start_0 .. :try_end_0}} :catchall_0

    invoke-virtual {{v1}}, Landroid/os/Parcel;->recycle()V

    return-void

    :catchall_0
    move-exception v0

    invoke-virtual {{v1}}, Landroid/os/Parcel;->recycle()V

    throw v0
.end method

# {MARK}
.method public static oneosReadAosp(Landroid/os/Parcel;){CCI}
    .locals 4

    invoke-virtual {{p0}}, Landroid/os/Parcel;->readInt()I

    move-result v0

    if-nez v0, :cond_0

    const/4 v0, 0x0

    return-object v0

    :cond_0
    invoke-static {{}}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v1

    :try_start_0
    const/4 v2, 0x0

    :goto_0
    const/4 v3, 0x5

    if-ge v2, v3, :cond_1

    invoke-virtual {{p0}}, Landroid/os/Parcel;->readInt()I

    move-result v3

    invoke-virtual {{v1, v3}}, Landroid/os/Parcel;->writeInt(I)V

    add-int/lit8 v2, v2, 0x1

    goto :goto_0

    :cond_1
    const/4 v2, 0x0

    invoke-virtual {{v1, v2}}, Landroid/os/Parcel;->writeInt(I)V

    invoke-virtual {{v1, v2}}, Landroid/os/Parcel;->setDataPosition(I)V

    sget-object v2, {CCI}->CREATOR:Landroid/os/Parcelable$Creator;

    invoke-interface {{v2, v1}}, Landroid/os/Parcelable$Creator;->createFromParcel(Landroid/os/Parcel;)Ljava/lang/Object;

    move-result-object v2

    check-cast v2, {CCI}
    :try_end_0
    .catchall {{:try_start_0 .. :try_end_0}} :catchall_0

    invoke-virtual {{v1}}, Landroid/os/Parcel;->recycle()V

    return-object v2

    :catchall_0
    move-exception v0

    invoke-virtual {{v1}}, Landroid/os/Parcel;->recycle()V

    throw v0
.end method
"""

WRITE = re.compile(
    r"(iget-object ([vp]\d+), p0, Landroid/content/res/CompatibilityInfo;->cameraCompatibilityInfo:" + re.escape(CCI) + r"\n"
    r"(?:\s*\n|\s*const/4 [vp]\d+, 0x0\n|\s*\.line \d+\n)*)"
    r"(\s*)invoke-virtual \{([vp]\d+), \2, [vp]\d+\}, Landroid/os/Parcel;->writeTypedObject\(Landroid/os/Parcelable;I\)V\n")
READ = re.compile(
    r"(sget-object ([vp]\d+), " + re.escape(CCI) + r"->CREATOR:Landroid/os/Parcelable\$Creator;\n(?:\s*\n|\s*\.line \d+\n)*)"
    r"(\s*)invoke-virtual \{([vp]\d+), \2\}, Landroid/os/Parcel;->readTypedObject\(Landroid/os/Parcelable\$Creator;\)Ljava/lang/Object;\n")


def warn(msg):
    print("cci_oneui95_app_parcel: " + msg + "; left as it was", file=sys.stderr)
    return 0


def main(root):
    cci = ci = None
    for top in sorted(os.listdir(root)):
        if not top.startswith("smali"):
            continue
        p = os.path.join(root, top, "android", "content", "res", "CameraCompatibilityInfo.smali")
        if os.path.isfile(p):
            cci = (top, p)
        p = os.path.join(root, top, "android", "content", "res", "CompatibilityInfo.smali")
        if os.path.isfile(p):
            ci = (top, p)
    if not cci or not ci:
        return warn("no CameraCompatibilityInfo or CompatibilityInfo")
    s = open(cci[1], encoding="utf-8").read()
    if MARK in s:
        return 0
    m = re.search(r"\.method public [^\n]*writeToParcel\(Landroid/os/Parcel;I\)V\n(.*?)\.end method", s, re.S)
    writes = re.findall(r"Landroid/os/Parcel;->(write[A-Za-z]+)\(", m.group(1)) if m else []
    if writes != ["writeInt", "writeBoolean", "writeBoolean", "writeInt", "writeBoolean", "writeBoolean"]:
        return warn(f"CameraCompatibilityInfo writes {writes}, not cci_oneui95.py's six")
    if "oneosWriteAosp" in s or "oneosReadAosp" in s:
        sys.exit("cci_oneui95_app_parcel: helper names already in CameraCompatibilityInfo")
    c = open(ci[1], encoding="utf-8").read()
    if len(WRITE.findall(c)) != 1 or len(READ.findall(c)) != 1:
        return warn(f"CompatibilityInfo parcels the class {len(WRITE.findall(c))} times with writeTypedObject and "
                    f"reads it {len(READ.findall(c))} times with readTypedObject")
    if len(re.findall(re.escape(CCI) + r"->CREATOR", c)) != 1:
        return warn("CompatibilityInfo uses the class's CREATOR more than once")
    c = WRITE.sub(lambda w: f"{w.group(1)}{w.group(3)}# {MARK}: five fields, as AOSP apps and HyperOS's rust runtime read it\n"
                            f"{w.group(3)}invoke-static {{{w.group(4)}, {w.group(2)}}}, {CCI}->oneosWriteAosp(Landroid/os/Parcel;{CCI})V\n", c)
    c = READ.sub(lambda r: f"{r.group(1)}{r.group(3)}# {MARK}\n"
                           f"{r.group(3)}invoke-static {{{r.group(4)}}}, {CCI}->oneosReadAosp(Landroid/os/Parcel;){CCI}\n", c)
    open(ci[1], "w", encoding="utf-8").write(c)
    open(cci[1], "w", encoding="utf-8").write(s.rstrip("\n") + "\n" + HELPERS)
    print("cci_oneui95_app_parcel: CompatibilityInfo parcels CameraCompatibilityInfo with five fields again", file=sys.stderr)
    for top in sorted({cci[0], ci[0]}):
        print(top)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
