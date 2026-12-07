#!/usr/bin/env python3
"""Filter hidden auxiliary cameras by camera ID, not ArrayMap position.

Some Samsung camera providers announce device status in an order unrelated to
the numeric camera ID. Android's CameraManager implementation in the
Infinity-X framework limits the device-status ArrayMap to its first two entries
when auxiliary cameras are hidden. On the Galaxy A15 one of those entries is
camera 23, while the real rear torch is camera 0. Infinity-X also allowlists
SystemUI for auxiliary cameras, so its flashlight controller sees 23 and saves
it instead of 0, then ignores torch callbacks for 0.

For every caller, force the existing auxiliary-camera policy off. Walk the
complete status map and, when that policy is off, keep the public IDs 0 and 1.
This is what One UI does to regular applications anyway: with the image's
original allowlist policy the whole status map leaks through in announcement
order, and a third-party app then takes the first entry — a wide or auxiliary
camera — as its default back camera (Telegram on the Galaxy A15 opened the
wide lens instead of camera 0). The existing status and device-policy checks
still run unchanged. Refuse unless the known method shape matches exactly.

Evolution X caps the loop with Math.min(size, 2) instead (A34 garnet build,
board R1494: SystemUI saved camera 23, the torch tile greyed out): the policy
result becomes true so the whole map is walked, and only IDs 0 and 1 are kept.

Usage: camera_aux_id_filter.py <apktool decoded framework.jar dir>
Prints the one smali directory changed.
"""
import os
import re
import sys


REL = os.path.join(
    "android", "hardware", "camera2", "CameraManager$CameraManagerGlobal.smali"
)
MARKER = "# OneOS: filter hidden auxiliary cameras by numeric ID, not map position."


def die(message):
    raise SystemExit(f"camera_aux_id_filter: {message}")


def find_smali(root):
    hits = [
        os.path.join(root, directory, REL)
        for directory in sorted(os.listdir(root))
        if directory.startswith("smali") and os.path.isfile(os.path.join(root, directory, REL))
    ]
    if len(hits) != 1:
        die(f"{REL} found {len(hits)} times under {root} (one expected)")
    return hits[0]


def method(text):
    pattern = re.compile(
        r"^\.method private (?:blacklist )?extractCameraIdListLocked\(II\)\[Ljava/lang/String;\n"
        r".*?^\.end method$",
        re.M | re.S,
    )
    hits = list(pattern.finditer(text))
    if len(hits) != 1:
        die(f"extractCameraIdListLocked found {len(hits)} times (one expected)")
    return hits[0]


def patch(root):
    path = find_smali(root)
    with open(path, encoding="utf-8") as source:
        text = source.read()
    hit = method(text)
    body = hit.group(0)
    if MARKER in body:
        return None

    locals_hits = re.findall(r"^    \.locals (\d+)$", body, re.M)

    # PixelOS 17 (onyx, 0.5.35): the loop already walks the whole status map and asks
    # shouldHideAuxCamera(id) per camera, which hides IDs 2 and up unless the caller is on the vendor's
    # aux-camera allowlist (Camera.shouldExposeAuxCamera). Only that allowlist is left to take away, so every
    # caller keeps the public IDs 0 and 1, as above: shouldHideAuxCamera no longer asks it.
    helper_call = "invoke-static {v5}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideAuxCamera(Ljava/lang/String;)Z"
    if helper_call in body and "shouldExposeAuxCamera" not in body:
        hm = re.search(
            r"^\.method private static (?:\w+ )*shouldHideAuxCamera\(Ljava/lang/String;\)Z\n.*?^\.end method\n",
            text, re.M | re.S)
        if not hm:
            die("shouldHideAuxCamera(String) not found next to its caller")
        hbody = hm.group(0)
        if MARKER in hbody:
            return None
        expose = re.compile(
            r"^(    )invoke-static \{\}, Landroid/hardware/Camera;->shouldExposeAuxCamera\(\)Z\n"
            r"((?:\s*\.line \d+\n|\s*\n)*)"
            r"    move-result (v\d+)\n", re.M)
        found = list(expose.finditer(hbody))
        if len(found) != 1:
            die(f"shouldHideAuxCamera: the allowlist call matched {len(found)} times (one expected)")
        if not re.search(r"const/4 v\d+, 0x2\n(?:\s*\.line \d+\n|\s*\n)*\s*if-lt p0, v\d+, :cond_\d+", hbody):
            die("shouldHideAuxCamera: not the 'ID below 2 stays visible' shape")
        e = found[0]
        hbody = hbody[:e.start()] + f"    {MARKER}\n    const/4 {e.group(3)}, 0x0\n" + hbody[e.end():]
        text = text[:hm.start()] + hbody + text[hm.end():]
        with open(path, "w", encoding="utf-8", newline="") as output:
            output.write(text)
        return os.path.relpath(path, root).split(os.sep, 1)[0]

    if "Landroid/hardware/camera2/impl/CameraExtStub;->isAuxCameraClient" in body:
        if locals_hits != ["8"]:
            die(f"HyperOS extractCameraIdListLocked locals are {locals_hits}, expected ['8']")

        limit = re.compile(
            r"(    const/4 v5, 0x2\n\n)"
            r"    if-nez v1, :cond_0\n\n"
            r"    if-nez v3, :cond_0\n\n"
            r"    if-ne v4, v5, :cond_0\n\n"
            r"    goto :goto_2\n\n"
            r"    \.line \d+\n"
            r"    :cond_0\n"
        )
        body, count = limit.subn(r"\1", body)
        if count != 1:
            die(f"HyperOS auxiliary-camera loop limit matched {count} times (one expected)")

        key = (
            "    check-cast v7, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;\n"
        )
        if body.count(key) != 1:
            die(f"HyperOS camera-info key matched {body.count(key)} times (one expected)")
        camera_id = (
            "\n    " + MARKER + "\n"
            "    invoke-static {v7}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;\n\n"
            "    move-result-object v8\n\n"
            "    const-string v9, \"0\"\n\n"
            "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
            "    move-result v9\n\n"
            "    if-nez v9, :oneos_camera_aux_allowed\n\n"
            "    const-string v9, \"1\"\n\n"
            "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
            "    move-result v9\n\n"
            "    if-eqz v9, :goto_1\n\n"
            "    :oneos_camera_aux_allowed\n"
        )
        body = body.replace(key, key + camera_id)
        body = body.replace("    .locals 8\n", "    .locals 10\n", 1)
        text = text[:hit.start()] + body + text[hit.end():]
        with open(path, "w", encoding="utf-8", newline="") as output:
            output.write(text)
        return os.path.relpath(path, root).split(os.sep, 1)[0]

    # Evolution X (A34 garnet build, board R1494): size = exposeAuxCamera ? map.size() : Math.min(map.size(), 2),
    # then a loop over the first `size` entries. The map is in hash order, so camera 23 got in and SystemUI's
    # flashlight saved it, then ignored the torch callbacks for camera 0 (tile greyed out). The policy result
    # becomes true so the loop walks the whole map, and every entry but the public IDs 0 and 1 is skipped,
    # as in the Infinity-X shape below.
    expose_min = re.compile(
        r"^    invoke-static \{\}, Landroid/hardware/Camera;->shouldExposeAuxCamera\(\)Z\n\n"
        r"    move-result (v\d+)\n"
        r"(?=.*?    invoke-static \{v\d+, v\d+\}, Ljava/lang/Math;->min\(II\)I\n)",
        re.M | re.S,
    )
    found = list(expose_min.finditer(body))
    if found:
        if len(found) != 1:
            die(f"Evolution X shouldExposeAuxCamera + Math.min matched {len(found)} times (one expected)")
        if locals_hits != ["8"]:
            die(f"Evolution X extractCameraIdListLocked locals are {locals_hits}, expected ['8']")
        e = found[0]
        if not re.search(
            r"    if-eqz " + e.group(1) + r", :cond_\d+\n\n"
            r"(?:    :try_start_\d+\n)?"
            r"    invoke-virtual \{v\d+\}, Landroid/util/ArrayMap;->size\(\)I\n",
            body[e.end():],
        ):
            die("Evolution X: the policy register does not pick the full map size")
        body = (
            body[:e.start()]
            + "    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z\n\n"
            + "    # OneOS: walk the whole status map; the IDs are filtered below.\n"
            + f"    const/4 {e.group(1)}, 0x1\n"
            + body[e.end():]
        )
        key = (
            "    check-cast v6, "
            "Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;\n"
        )
        if body.count(key) != 1:
            die(f"Evolution X device-info loop key matched {body.count(key)} times (one expected)")
        tail = body[body.index(key):]
        if not re.search(r"^    :goto_2\n    add-int/lit8 v4, v4, 0x1\n", tail, re.M):
            die("Evolution X: the loop continue label is not :goto_2")
        camera_id = (
            "\n"
            f"    {MARKER}\n"
            "    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;\n\n"
            "    move-result-object v8\n\n"
            "    const-string v9, \"0\"\n\n"
            "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
            "    move-result v9\n\n"
            "    if-nez v9, :oneos_camera_aux_allowed\n\n"
            "    const-string v9, \"1\"\n\n"
            "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
            "    move-result v9\n\n"
            "    if-eqz v9, :goto_2\n\n"
            "    :oneos_camera_aux_allowed\n"
        )
        body = body.replace(key, key + camera_id)
        body = body.replace("    .locals 8\n", "    .locals 10\n", 1)
        text = text[:hit.start()] + body + text[hit.end():]
        with open(path, "w", encoding="utf-8", newline="") as output:
            output.write(text)
        return os.path.relpath(path, root).split(os.sep, 1)[0]

    if locals_hits != ["7"]:
        die(f"extractCameraIdListLocked locals are {locals_hits}, expected ['7']")

    limit = re.compile(
        r"(    invoke-static \{\}, Landroid/hardware/Camera;->shouldExposeAuxCamera\(\)Z\n\n"
        r"    move-result )v1"
        r"(\n.*?    const/4 v2, 0x2\n\n)"
        r"    if-eqz v1, :cond_0\n\n"
        r"(    iget-object v1, p0, Landroid/hardware/camera2/CameraManager\$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;\n\n"
        r"    invoke-virtual \{v1\}, Landroid/util/ArrayMap;->size\(\)I\n\n"
        r"    move-result v1\n)"
        r"\n    goto :goto_0\n\n"
        r"    :cond_0\n"
        r"    move v1, v2\n"
        r"(\n.*?    :goto_0\n)",
        re.S,
    )
    policy = (
        r"\1v7"
        "\n\n"
        "    # OneOS: every caller gets the public camera IDs; aux cameras stay\n"
        "    # hidden from third-party apps exactly like One UI's own policy.\n"
        "    const/4 v7, 0x0\n\n"
        r"\2\3\4"
    )
    body, count = limit.subn(policy, body)
    if count != 1:
        die(f"auxiliary-camera loop limit matched {count} times (one expected)")

    key = (
        "    check-cast v6, "
        "Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;\n"
    )
    if body.count(key) != 1:
        die(f"device-info loop key matched {body.count(key)} times (one expected)")
    camera_id = (
        "\n"
        f"    {MARKER}\n"
        "    if-nez v7, :oneos_camera_aux_allowed\n\n"
        "    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;\n\n"
        "    move-result-object v8\n\n"
        "    const-string v9, \"0\"\n\n"
        "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
        "    move-result v9\n\n"
        "    if-nez v9, :oneos_camera_aux_allowed\n\n"
        "    const-string v9, \"1\"\n\n"
        "    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
        "    move-result v9\n\n"
        "    if-eqz v9, :goto_2\n\n"
        "    :oneos_camera_aux_allowed\n"
    )
    body = body.replace(key, key + camera_id)
    body = body.replace("    .locals 7\n", "    .locals 10\n", 1)

    text = text[:hit.start()] + body + text[hit.end():]
    with open(path, "w", encoding="utf-8", newline="") as output:
        output.write(text)
    return os.path.relpath(path, root).split(os.sep, 1)[0]


def main():
    if len(sys.argv) != 2 or not os.path.isdir(sys.argv[1]):
        die("usage: camera_aux_id_filter.py <apktool decoded framework.jar dir>")
    changed = patch(sys.argv[1])
    if changed:
        print(changed)
    else:
        print("unchanged", file=sys.stderr)


if __name__ == "__main__":
    main()
