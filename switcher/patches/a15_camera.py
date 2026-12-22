#!/usr/bin/env python3
"""Patch Android 17 framework.jar Camera2 client classes for One UI 7 (Android 15 AP3A) cameraserver.

Injects android/hardware/camera2/impl/OneOSCameraA15Bridge*.smali into the roomiest dex folder
and patches the 5 framework.jar sites so Android 17 Camera2 clients speak One UI 7's AP3A wire ABI
without any frameworks/base source patches:
  1. CameraManager$CameraManagerGlobal: wrap ICameraService binder via OneOSCameraA15Bridge.wrap()
  2. CameraDeviceImpl: null-guard getCaptureResultMetadataQueue() + nativeClose(mFMQReader),
     and force non-batch beginConfigure/createStream/endConfigure path
  3. CaptureResultExtras.readFromParcel: skip trailing MultiResConcurrentReadersStartInfo array
  4. PhysicalCaptureResultInfo: read/write CameraMetadataNative instead of CameraMetadataInfo
  5. OutputConfiguration: skip mMirrorModeForSurfaces int[] on parcel read/write

Usage: a15_camera.py <decoded framework.jar dir>
"""
import glob
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SMALI_SRC = os.path.join(HERE, "a15_camera_smali")
BRIDGE_DESC = "Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;"


def find_smali(root, rel):
    hits = sorted(glob.glob(os.path.join(root, "smali*", rel)))
    if not hits:
        sys.exit(f"a15_camera: {rel} not found under {root}")
    return hits[0]


def dex_dir(root, path):
    return os.path.relpath(path, root).split(os.sep)[0]


def pick_roomiest_smali_dir(root):
    dirs = sorted(glob.glob(os.path.join(root, "smali*")))
    if not dirs:
        sys.exit(f"a15_camera: no smali* folders under {root}")
    # Count .smali files per dex dir as a fast proxy for remaining method-id headroom.
    best = min(dirs, key=lambda d: sum(len(fs) for _, _, fs in os.walk(d)))
    return os.path.basename(best)


def install_bridge_smali(root):
    if not os.path.isdir(SMALI_SRC):
        sys.exit(f"a15_camera: missing {SMALI_SRC}")
    srcs = sorted(glob.glob(os.path.join(SMALI_SRC, "OneOSCameraA15Bridge*.smali")))
    if len(srcs) < 5:
        sys.exit(f"a15_camera: expected 5 OneOSCameraA15Bridge*.smali files in {SMALI_SRC}, found {len(srcs)}")
    existing = sorted(glob.glob(os.path.join(root, "smali*", "android/hardware/camera2/impl/OneOSCameraA15Bridge.smali")))
    if existing:
        existing_txt = open(existing[0], encoding="utf-8").read()
        if ("makeMirrorModes(" in existing_txt
                and "isNonZero(J)Z" in existing_txt
                and "Landroid/os/Process;->myUid()I" in existing_txt):
            return None
        target_dex = dex_dir(root, existing[0])
    else:
        target_dex = pick_roomiest_smali_dir(root)
    dst_dir = os.path.join(root, target_dex, "android/hardware/camera2/impl")
    os.makedirs(dst_dir, exist_ok=True)
    for s in srcs:
        shutil.copyfile(s, os.path.join(dst_dir, os.path.basename(s)))
    return target_dex


def _patch_camera_manager_aux_allowlist(txt):
    """On One UI 7 (where OneOSApertureAux filters Samsung vendor IDs and guest_props.sh
    explicitly allowlists org.lineageos.aperture via vendor.camera.aux.packagelist),
    honor Camera.shouldExposeAuxCamera() for explicitly allowlisted camera apps while
    keeping com.android.systemui and all non-allowlisted callers restricted to IDs 0 and 1.
    """
    m = re.search(
        r"^\.method private (?:blacklist )?extractCameraIdListLocked\(II\)\[Ljava/lang/String;\n"
        r".*?^\.end method$",
        txt,
        re.M | re.S,
    )
    if not m:
        return txt, False
    body = m.group(0)
    if ":oneos_aux_policy_done" in body or "vendor.camera.aux.packagelist" in body:
        return txt, False

    gap = r"(?:\s*\n(?:\s*(?:\.line\s+\d+|#[^\n]*)\s*\n)*\s*)"
    m_pol = re.search(
        rf"(^[ \t]*invoke-static \{{\}}, Landroid/hardware/Camera;->shouldExposeAuxCamera\(\)Z{gap})"
        rf"const/4 (v\d+), 0x1({gap}"
        rf"const/4 (v\d+), 0x0{gap}"
        rf"move (v\d+), \4\b)",
        body,
        re.M,
    )
    if not m_pol:
        return txt, False

    r_pol, r_tmp1, r_tmp2 = m_pol.group(2), m_pol.group(4), m_pol.group(5)
    if len({r_pol, r_tmp1, r_tmp2}) != 3:
        return txt, False

    m_brk = re.search(
        rf"([ \t]*const/4 (v\d+), 0x2\s*\n)"
        rf"(?:[ \t]*\.line\s+\d+\s*\n|\s*\n)*"
        rf"[ \t]*if-nez {re.escape(r_pol)}, :(cond_\d+){gap}"
        rf"if-ne {re.escape(r_tmp2)}, \2, :\3{gap}"
        rf"goto :goto_\d+",
        body,
    )
    if not m_brk:
        return txt, False

    m_filt = re.search(
        rf"([ \t]*invoke-static \{{v\d+\}}, Landroid/hardware/camera2/CameraManager\$CameraManagerGlobal\$DeviceCameraInfo;->-\$\$Nest\$fgetmCameraId\(Landroid/hardware/camera2/CameraManager\$CameraManagerGlobal\$DeviceCameraInfo;\)Ljava/lang/String;{gap}"
        rf"move-result-object (v\d+){gap}"
        rf"const-string (v\d+), \"0\"{gap}"
        rf"invoke-virtual \{{\3, \2\}}, Ljava/lang/String;->equals\(Ljava/lang/Object;\)Z{gap}"
        rf"move-result \3{gap}"
        rf"if-nez \3, :(\w+){gap}"
        rf"const-string \3, \"1\")",
        body,
    )
    if not m_filt:
        return txt, False

    allow_label = m_filt.group(4)

    # 1. Insert policy bypass right before the "0"/"1" ID filter (highest offset first).
    body = (
        body[:m_filt.start()]
        + f"    if-nez {r_pol}, :{allow_label}\n\n"
        + body[m_filt.start():]
    )
    # 2. Remove the dead index-2 break while keeping `const/4 <v4>, 0x2` for status checks.
    body = body[:m_brk.start()] + m_brk.group(1) + body[m_brk.end():]
    # 3. Compute safe exposeAux into r_pol: requires non-null pkg != com.android.systemui,
    #    non-empty vendor.camera.aux.packagelist, and Camera.shouldExposeAuxCamera() == true.
    policy_block = (
        f"    const/4 {r_pol}, 0x0\n\n"
        f"    invoke-static {{}}, Landroid/app/ActivityThread;->currentOpPackageName()Ljava/lang/String;\n\n"
        f"    move-result-object {r_tmp1}\n\n"
        f"    if-eqz {r_tmp1}, :oneos_aux_policy_done\n\n"
        f"    const-string {r_tmp2}, \"com.android.systemui\"\n\n"
        f"    invoke-virtual {{{r_tmp2}, {r_tmp1}}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n"
        f"    move-result {r_tmp1}\n\n"
        f"    if-nez {r_tmp1}, :oneos_aux_policy_done\n\n"
        f"    const-string {r_tmp1}, \"vendor.camera.aux.packagelist\"\n\n"
        f"    const-string {r_tmp2}, \"\"\n\n"
        f"    invoke-static {{{r_tmp1}, {r_tmp2}}}, Landroid/os/SystemProperties;->get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;\n\n"
        f"    move-result-object {r_tmp1}\n\n"
        f"    invoke-virtual {{{r_tmp1}}}, Ljava/lang/String;->isEmpty()Z\n\n"
        f"    move-result {r_tmp1}\n\n"
        f"    if-nez {r_tmp1}, :oneos_aux_policy_done\n\n"
        f"    invoke-static {{}}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z\n\n"
        f"    move-result {r_pol}\n\n"
        f"    :oneos_aux_policy_done"
    )
    body = body[:m_pol.start()] + policy_block + m_pol.group(3) + body[m_pol.end():]
    return txt[:m.start()] + body + txt[m.end():], True


def patch_camera_manager(root):
    path = find_smali(root, "android/hardware/camera2/CameraManager$CameraManagerGlobal.smali")
    txt = open(path, encoding="utf-8").read()
    changed = False
    if f"{BRIDGE_DESC}->wrap(Landroid/os/IBinder;)Landroid/hardware/ICameraService;" not in txt:
        old = "Landroid/hardware/ICameraService$Stub;->asInterface(Landroid/os/IBinder;)Landroid/hardware/ICameraService;"
        new = f"{BRIDGE_DESC}->wrap(Landroid/os/IBinder;)Landroid/hardware/ICameraService;"
        if old not in txt:
            sys.exit("a15_camera: ICameraService$Stub;->asInterface not found in CameraManagerGlobal")
        txt = txt.replace(old, new, 1)
        changed = True
    txt, aux_changed = _patch_camera_manager_aux_allowlist(txt)
    if aux_changed:
        changed = True
    if not changed:
        return None
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(txt)
    return dex_dir(root, path)


def patch_camera_device_impl(root):
    path = find_smali(root, "android/hardware/camera2/impl/CameraDeviceImpl.smali")
    txt = open(path, encoding="utf-8").read()
    changed = False

    # 1. Null-guard getCaptureResultMetadataQueue() in setRemoteDevice().
    pat_fmq = re.compile(
        r"(invoke-virtual \{([vp]\d+)\}, Landroid/hardware/camera2/impl/ICameraDeviceUserWrapper;->getCaptureResultMetadataQueue\(\)Landroid/hardware/common/fmq/MQDescriptor;\s*\n"
        r"\s*move-result-object ([vp]\d+)\s*\n)"
        r"(.*?iput-wide ([vp]\d+), ([vp]\d+), Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J)",
        re.S,
    )
    m = pat_fmq.search(txt)
    if not m:
        sys.exit("a15_camera: getCaptureResultMetadataQueue block not found in CameraDeviceImpl")
    reg_mq = m.group(3)
    if not re.match(rf"\s*(?:if-eqz|if-nez)\s+{re.escape(reg_mq)},", m.group(4)):
        reg_wide = m.group(5)
        reg_this = m.group(6)
        # D8/R8 often shares `const/4 v3, 0x1` between writeToParcel(parcel, 1) and
        # later `mRemoteDeviceInit = true`; replay any const/* loads in the else branch
        # (except those targeting the wide result register) so ART verifier sees identical types.
        wide_hi = re.sub(r"\d+$", lambda n: str(int(n.group(0)) + 1), reg_wide)
        else_consts = []
        for cm in re.finditer(r"^[ \t]*(const(?:/4|/16|/high16)?[ \t]+([vp]\d+),[ \t]+[^\n]+)$", m.group(4), re.M):
            if cm.group(2) not in (reg_mq, reg_wide, reg_this, wide_hi):
                else_consts.append(f"    {cm.group(1).strip()}\n\n")
        else_consts_txt = "".join(else_consts)
        replacement = (
            f"{m.group(1)}"
            f"    if-eqz {reg_mq}, :cond_oneos_no_fmq\n\n"
            f"{m.group(4)}\n\n"
            f"    goto :goto_oneos_fmq_done\n\n"
            f"    :cond_oneos_no_fmq\n"
            f"{else_consts_txt}"
            f"    const-wide/16 {reg_wide}, 0x0\n\n"
            f"    iput-wide {reg_wide}, {reg_this}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n\n"
            f"    :goto_oneos_fmq_done"
        )
        txt = txt[:m.start()] + replacement + txt[m.end():]
        changed = True

    # 2. Force non-batch configureStreams path (Flags.configureStreamsBatch() -> false).
    pat_batch = re.compile(
        r"invoke-static \{\}, L[^;]+/Flags;->configureStreamsBatch\(\)Z\s*\n\s*move-result ([vp]\d+)"
    )
    if pat_batch.search(txt):
        txt = pat_batch.sub(r"const/4 \1, 0x0", txt)
        changed = True

    # 3. Zero-guard nativeClose(mFMQReader) in close().
    if f"{BRIDGE_DESC}->isNonZero(J)Z" not in txt:
        pat_close = re.compile(
            r"(iget-wide ([vp]\d+), ([vp]\d+), Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\s*\n\s*"
            r"invoke-static \{\2, ([vp]\d+)\}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->nativeClose\(J\)V)"
        )
        mc = pat_close.search(txt)
        if not mc:
            sys.exit("a15_camera: nativeClose(mFMQReader) not found in CameraDeviceImpl")
        r_lo = mc.group(2)
        r_this = mc.group(3)
        r_hi = mc.group(4)
        rep_close = (
            f"iget-wide {r_lo}, {r_this}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n\n"
            f"    invoke-static {{{r_lo}, {r_hi}}}, {BRIDGE_DESC}->isNonZero(J)Z\n\n"
            f"    move-result {r_lo}\n\n"
            f"    if-eqz {r_lo}, :cond_oneos_skip_fmq_close\n\n"
            f"    iget-wide {r_lo}, {r_this}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n\n"
            f"    invoke-static {{{r_lo}, {r_hi}}}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->nativeClose(J)V\n\n"
            f"    const-wide/16 {r_lo}, 0x0\n\n"
            f"    iput-wide {r_lo}, {r_this}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n\n"
            f"    :cond_oneos_skip_fmq_close"
        )
        txt = txt[:mc.start()] + rep_close + txt[mc.end():]
        changed = True

    if changed:
        open(path, "w", encoding="utf-8").write(txt)
        return dex_dir(root, path)
    return None


def patch_capture_result_extras(root):
    path = find_smali(root, "android/hardware/camera2/impl/CaptureResultExtras.smali")
    txt = open(path, encoding="utf-8").read()
    if "multiResConcurrentReadersStartInfo" not in txt:
        # Android 16 (SDK 36) CaptureResultExtras has no MultiResConcurrentReadersStartInfo field.
        return None
    pat = re.compile(
        r"sget-object ([vp]\d+), Landroid/hardware/camera2/impl/MultiResConcurrentReadersStartInfo;->CREATOR:Landroid/os/Parcelable\$Creator;\s*\n\s*"
        r"invoke-virtual \{[vp]\d+, \1\}, Landroid/os/Parcel;->createTypedArray\(Landroid/os/Parcelable\$Creator;\)\[Ljava/lang/Object;\s*\n\s*"
        r"move-result-object ([vp]\d+)\s*\n\s*"
        r"check-cast \2, \[Landroid/hardware/camera2/impl/MultiResConcurrentReadersStartInfo;\s*\n\s*"
        r"iput-object \2, ([vp]\d+), Landroid/hardware/camera2/impl/CaptureResultExtras;->multiResConcurrentReadersStartInfo:\[Landroid/hardware/camera2/impl/MultiResConcurrentReadersStartInfo;"
    )
    m = pat.search(txt)
    if not m:
        if "new-array" in txt and "multiResConcurrentReadersStartInfo" in txt:
            return None
        sys.exit("a15_camera: multiResConcurrentReadersStartInfo read not found in CaptureResultExtras")
    r_tmp = m.group(1)
    r_arr = m.group(2)
    r_this = m.group(3)
    rep = (
        f"const/4 {r_tmp}, 0x0\n\n"
        f"    new-array {r_arr}, {r_tmp}, [Landroid/hardware/camera2/impl/MultiResConcurrentReadersStartInfo;\n\n"
        f"    iput-object {r_arr}, {r_this}, Landroid/hardware/camera2/impl/CaptureResultExtras;->multiResConcurrentReadersStartInfo:[Landroid/hardware/camera2/impl/MultiResConcurrentReadersStartInfo;"
    )
    txt = txt[:m.start()] + rep + txt[m.end():]
    open(path, "w", encoding="utf-8").write(txt)
    return dex_dir(root, path)


def patch_physical_capture_result_info(root):
    path = find_smali(root, "android/hardware/camera2/impl/PhysicalCaptureResultInfo.smali")
    txt = open(path, encoding="utf-8").read()
    changed = False

    # readFromParcel: read CameraMetadataNative and wrap with CameraMetadataInfo.metadata(...)
    pat_read = re.compile(
        r"sget-object ([vp]\d+), Landroid/hardware/camera2/CameraMetadataInfo;->CREATOR:Landroid/os/Parcelable\$Creator;\s*\n\s*"
        r"invoke-interface \{\1, ([vp]\d+)\}, Landroid/os/Parcelable\$Creator;->createFromParcel\(Landroid/os/Parcel;\)Ljava/lang/Object;\s*\n\s*"
        r"move-result-object ([vp]\d+)\s*\n\s*"
        r"check-cast \3, Landroid/hardware/camera2/CameraMetadataInfo;\s*\n\s*"
        r"iput-object \3, ([vp]\d+), Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;->cameraMetadataInfo:Landroid/hardware/camera2/CameraMetadataInfo;"
    )
    mr = pat_read.search(txt)
    if mr:
        r_cr, r_in, r_out, r_this = mr.group(1), mr.group(2), mr.group(3), mr.group(4)
        rep_r = (
            f"sget-object {r_cr}, Landroid/hardware/camera2/impl/CameraMetadataNative;->CREATOR:Landroid/os/Parcelable$Creator;\n\n"
            f"    invoke-interface {{{r_cr}, {r_in}}}, Landroid/os/Parcelable$Creator;->createFromParcel(Landroid/os/Parcel;)Ljava/lang/Object;\n\n"
            f"    move-result-object {r_out}\n\n"
            f"    check-cast {r_out}, Landroid/hardware/camera2/impl/CameraMetadataNative;\n\n"
            f"    invoke-static {{{r_out}}}, Landroid/hardware/camera2/CameraMetadataInfo;->metadata(Landroid/hardware/camera2/impl/CameraMetadataNative;)Landroid/hardware/camera2/CameraMetadataInfo;\n\n"
            f"    move-result-object {r_out}\n\n"
            f"    iput-object {r_out}, {r_this}, Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;->cameraMetadataInfo:Landroid/hardware/camera2/CameraMetadataInfo;"
        )
        txt = txt[:mr.start()] + rep_r + txt[mr.end():]
        changed = True
    elif "CameraMetadataInfo;->metadata(Landroid/hardware/camera2/impl/CameraMetadataNative;)" not in txt:
        sys.exit("a15_camera: CameraMetadataInfo read not found in PhysicalCaptureResultInfo")

    # writeToParcel: unwrap CameraMetadataNative and write it directly
    pat_write = re.compile(
        r"iget-object ([vp]\d+), ([vp]\d+), Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;->cameraMetadataInfo:Landroid/hardware/camera2/CameraMetadataInfo;\s*\n\s*"
        r"invoke-virtual \{\1, ([vp]\d+), ([vp]\d+)\}, Landroid/hardware/camera2/CameraMetadataInfo;->writeToParcel\(Landroid/os/Parcel;I\)V"
    )
    mw = pat_write.search(txt)
    if mw:
        r_m, r_this, r_dest, r_flags = mw.group(1), mw.group(2), mw.group(3), mw.group(4)
        rep_w = (
            f"iget-object {r_m}, {r_this}, Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;->cameraMetadataInfo:Landroid/hardware/camera2/CameraMetadataInfo;\n\n"
            f"    if-eqz {r_m}, :cond_oneos_empty_meta\n\n"
            f"    invoke-virtual {{{r_m}}}, Landroid/hardware/camera2/CameraMetadataInfo;->getMetadata()Landroid/hardware/camera2/impl/CameraMetadataNative;\n\n"
            f"    move-result-object {r_m}\n\n"
            f"    goto :goto_oneos_write_meta\n\n"
            f"    :cond_oneos_empty_meta\n"
            f"    new-instance {r_m}, Landroid/hardware/camera2/impl/CameraMetadataNative;\n\n"
            f"    invoke-direct {{{r_m}}}, Landroid/hardware/camera2/impl/CameraMetadataNative;-><init>()V\n\n"
            f"    :goto_oneos_write_meta\n"
            f"    invoke-virtual {{{r_m}, {r_dest}, {r_flags}}}, Landroid/hardware/camera2/impl/CameraMetadataNative;->writeToParcel(Landroid/os/Parcel;I)V"
        )
        txt = txt[:mw.start()] + rep_w + txt[mw.end():]
        changed = True
    elif "CameraMetadataNative;->writeToParcel(Landroid/os/Parcel;I)V" not in txt:
        sys.exit("a15_camera: CameraMetadataInfo write not found in PhysicalCaptureResultInfo")

    if changed:
        open(path, "w", encoding="utf-8").write(txt)
        return dex_dir(root, path)
    return None


def patch_output_configuration(root):
    path = find_smali(root, "android/hardware/camera2/params/OutputConfiguration.smali")
    txt = open(path, encoding="utf-8").read()
    changed = False

    # 1. Parcel constructor: skip createIntArray() for mMirrorModeForSurfaces and build IntArray from mSurfaces + mMirrorMode.
    if f"{BRIDGE_DESC}->makeMirrorModes(" not in txt:
        gap = r"(?:\s*\n(?:\s*\.line\s+\d+\s*\n)*\s*)"
        m_wrap = re.search(
            rf"(iput ([vp]\d+), ([vp]\d+), Landroid/hardware/camera2/params/OutputConfiguration;->mMirrorMode:I{gap})"
            rf"invoke-static(?:/range)? \{{([vp]\d+)(?: \.\. \4)?\}}, Landroid/util/IntArray;->wrap\(\[I\)Landroid/util/IntArray;{gap}"
            rf"move-result-object ([vp]\d+){gap}"
            rf"iput-object \5, \3, Landroid/hardware/camera2/params/OutputConfiguration;->mMirrorModeForSurfaces:Landroid/util/IntArray;",
            txt,
        )
        if not m_wrap:
            sys.exit("a15_camera: mMirrorModeForSurfaces IntArray.wrap not found in OutputConfiguration")
        r_mm, r_this, r_arr, r_out = m_wrap.group(2), m_wrap.group(3), m_wrap.group(4), m_wrap.group(5)
        # Find the matching createIntArray()[I -> move-result-object <r_arr> preceding this block.
        pat_read = re.compile(
            rf"invoke-virtual(?:/range)? \{{[^}}]+\}}, Landroid/os/Parcel;->createIntArray\(\)\[I{gap}"
            rf"move-result-object {re.escape(r_arr)}\b"
        )
        reads = list(pat_read.finditer(txt, 0, m_wrap.start()))
        if not reads:
            sys.exit(f"a15_camera: createIntArray() -> {r_arr} not found in OutputConfiguration.<init>")
        mr = reads[-1]
        rep_wrap = (
            f"{m_wrap.group(1)}"
            f"invoke-static {{{r_this}, {r_mm}}}, {BRIDGE_DESC}->makeMirrorModes(Landroid/hardware/camera2/params/OutputConfiguration;I)Landroid/util/IntArray;\n\n"
            f"    move-result-object {r_out}\n\n"
            f"    iput-object {r_out}, {r_this}, Landroid/hardware/camera2/params/OutputConfiguration;->mMirrorModeForSurfaces:Landroid/util/IntArray;"
        )
        # Apply wrap replacement first (higher offset), then remove the createIntArray read.
        txt = txt[:m_wrap.start()] + rep_wrap + txt[m_wrap.end():]
        txt = txt[:mr.start()] + "nop" + txt[mr.end():]
        changed = True

    # 2. writeToParcel: skip mMirrorModeForSurfaces.toArray() + writeIntArray([I).
    pat_w = re.compile(
        r"iget-object ([vp]\d+), [vp]\d+, Landroid/hardware/camera2/params/OutputConfiguration;->mMirrorModeForSurfaces:Landroid/util/IntArray;\s*\n\s*"
        r"invoke-virtual \{\1\}, Landroid/util/IntArray;->toArray\(\)\[I\s*\n\s*"
        r"move-result-object ([vp]\d+)\s*\n\s*"
        r"invoke-virtual \{[vp]\d+, \2\}, Landroid/os/Parcel;->writeIntArray\(\[I\)V"
    )
    if pat_w.search(txt):
        txt = pat_w.sub("nop", txt, count=1)
        changed = True

    if changed:
        open(path, "w", encoding="utf-8").write(txt)
        return dex_dir(root, path)
    return None


def main(root):
    dirs = set()
    for fn in (
        install_bridge_smali,
        patch_camera_manager,
        patch_camera_device_impl,
        patch_capture_result_extras,
        patch_physical_capture_result_info,
        patch_output_configuration,
    ):
        d = fn(root)
        if d:
            dirs.add(d)
    print(f"a15_camera: patched {len(dirs)} dex dir(s)", file=sys.stderr)
    for d in sorted(dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
