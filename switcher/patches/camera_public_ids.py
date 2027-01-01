#!/usr/bin/env python3
"""Only the public camera IDs 0 and 1 in CameraManager's ID list, for frameworks without the Qualcomm aux path.

camera_aux_id_filter.py does this for frameworks that carry Qualcomm's shouldExposeAuxCamera policy (Infinity-X,
Evolution X). The Android 18 preview's CameraManagerGlobal.extractCameraIdListLocked has no such policy: it lists
every present ID the device policy does not hide, Samsung's vendor ID 23 among them, and Google Camera took 23 as
its camera ("No camera device with ID 23 available", then a crash; A36 Pixel 18 12-05). As camera_aux_id_filter.py
does for every caller: an ID is added only when it is "0" or "1" (One UI shows regular apps the same two).

The known loop shape is required: the DeviceCameraInfo's camera ID read through -$$Nest$fgetmCameraId into a register,
then List.add on the result list, inside extractCameraIdListLocked(II). Refuses on anything else; a framework
without the method prints nothing.
Usage: camera_public_ids.py <apktool decoded framework.jar dir>
Prints the smali directory changed.
"""
import os
import re
import sys

CLS = os.path.join("android", "hardware", "camera2", "CameraManager$CameraManagerGlobal.smali")
GLOBAL = "Landroid/hardware/camera2/CameraManager$CameraManagerGlobal"
ADD = re.compile(
    r"(    invoke-static \{(v\d+)\}, " + re.escape(GLOBAL) + r"\$DeviceCameraInfo;->-\$\$Nest\$fgetmCameraId\("
    + re.escape(GLOBAL) + r"\$DeviceCameraInfo;\)Ljava/lang/String;\n\n    move-result-object (v\d+)\n\n)"
    r"(    invoke-interface \{v\d+, \3\}, Ljava/util/List;->add\(Ljava/lang/Object;\)Z\n)"
    # Motorola Hello UI 17 keeps debug info: .line / .end local lines before the label.
    r"(\n(?:    \.(?:line|local|end local|restart local) [^\n]*\n)*    :(cond_\d+)\n)")


def main(root):
    hits = [os.path.join(root, d, CLS) for d in sorted(os.listdir(root))
            if d.startswith("smali") and os.path.isfile(os.path.join(root, d, CLS))]
    if len(hits) != 1:
        sys.exit(f"camera_public_ids: CameraManagerGlobal found {len(hits)} times")
    path = hits[0]
    text = open(path).read()
    if "oneos_public_id" in text:
        sys.exit("camera_public_ids: already patched")
    start = text.find(".method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;")
    if start < 0:
        start = text.find("extractCameraIdListLocked(II)[Ljava/lang/String;")
    if start < 0:
        return
    end = text.index(".end method", start)
    body = text[start:end]
    m = list(ADD.finditer(body))
    if len(m) != 1:
        sys.exit(f"camera_public_ids: the camera ID add found {len(m)} times in extractCameraIdListLocked")
    m = m[0]
    reg, skip = m.group(3), m.group(6)
    locals_m = re.search(r"\.locals (\d+)", body)
    nlocals = int(locals_m.group(1))
    scratch = nlocals - 1
    if scratch < 0 or f"v{scratch}" == reg:
        # No free local (ColorOS 17 CN: .locals 5, the ID is v4). Add one:
        # `.locals N` -> N+1; the new v<N> is unused by the original body and
        # the p0.. parameters keep their names.
        nlocals += 1
        scratch = nlocals - 1
        body = body[:locals_m.start()] + f".locals {nlocals}" + body[locals_m.end():]
        m = list(ADD.finditer(body))[0]
        reg, skip = m.group(3), m.group(6)
    s = f"v{scratch}"
    guard = (
        f"    # OneOS: only the public IDs 0 and 1 (camera_public_ids.py; Samsung's vendor IDs stay hidden).\n"
        f"    const-string {s}, \"0\"\n\n"
        f"    invoke-virtual {{{s}, {reg}}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
        f"    move-result {s}\n\n"
        f"    if-nez {s}, :oneos_public_id\n\n"
        f"    const-string {s}, \"1\"\n\n"
        f"    invoke-virtual {{{s}, {reg}}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
        f"    move-result {s}\n\n"
        f"    if-eqz {s}, :{skip}\n\n"
        f"    :oneos_public_id\n")
    body = body[:m.start(4)] + guard + body[m.start(4):]
    open(path, "w").write(text[:start] + body + text[end:])
    print(f"CameraManagerGlobal.extractCameraIdListLocked: only camera IDs 0 and 1 listed", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
