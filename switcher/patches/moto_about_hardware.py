#!/usr/bin/env python3
"""Motorola Settings (SettingsMoto, Hello UI 17) on a Galaxy: real host Camera & Display specs in About Phone.

Two Moto hardware controllers under com.motorola.settings.deviceinfo.hardwareinfo drive both the
About Phone cards (CameraInfoPreferenceController / DisplayInfoPreferenceController) and the
Hardware Information detail page:

  1. HardwareCameraPreferenceController:
     Queries CameraManager.getCameraIdList() and Moto/QTI QCFA vendor tags. On Samsung hosts,
     cameraserver hides auxiliary rear lenses (ultrawide/telephoto) and the second foldable front
     camera from non-Samsung apps, and exposes full remosaic resolutions only under Samsung's
     vendor tag, so Settings fell back to binned "Front 10MP / Rear 12MP".
     When guest_props.sh exports ro.oneos.about.camera_front and/or ro.oneos.about.camera_rear
     (comma-separated integer MPs probed from host cameraserver), format them with Moto's own
     retrieveSensorResolutionInteger + localized format strings; when unset, fall through to stock.

  2. HardwareDisplayPreferenceController:
     Gates dual-panel resolution on CLIManager.isCLISupported() || Build.IS_FOLD_DEVICE, assumes
     the cover panel is displayId=1 when CLI is on (Samsung Fold cover is displayId=2), identifies
     the external display via a Motorola framework uniqueId array (0x10700ab), and uses current
     rotated metrics. Enumerate all valid TYPE_INTERNAL displays via DisplayManager
     (ALL_INCLUDING_DISABLED), read each panel's canonical physical mode max(w,h) x min(w,h), and
     format single-panel hosts as "HxW" and dual-panel foldables as Internal (largest area) /
     External (smallest area) using Moto's own localized R$string.cli_hardware_display_sizes.

Both modified classes are relocated into the sparsest smali_classes* directory so SettingsMoto's
full classes2.dex (65,536/65,536 method_ids) never overflows. Prints all modified smali_* dirs.

Usage: moto_about_hardware.py <smali root dir>
"""
import os
import re
import sys

CAM_CLS = "com/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController.smali"
DISP_CLS = "com/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController.smali"

CAM_HELPER = """
.method private formatOneOsCameraList(Ljava/lang/String;I)Ljava/lang/String;
    .locals 7

    invoke-static {p1}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v0

    const/4 v1, 0x0

    if-eqz v0, :cond_0

    return-object v1

    :cond_0
    const-string v0, ","

    invoke-virtual {p1, v0}, Ljava/lang/String;->split(Ljava/lang/String;)[Ljava/lang/String;

    move-result-object p1

    array-length v0, p1

    const/4 v2, 0x0

    move-object v3, v1

    :goto_0
    if-ge v2, v0, :cond_3

    aget-object v4, p1, v2

    invoke-virtual {v4}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v4

    invoke-static {v4}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v5

    if-nez v5, :cond_2

    :try_start_0
    invoke-static {v4}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I

    move-result v4
    :try_end_0
    .catch Ljava/lang/NumberFormatException; {:try_start_0 .. :try_end_0} :catch_0

    if-lez v4, :cond_2

    int-to-float v4, v4

    const v5, 0x49742400    # 1000000.0f

    mul-float/2addr v4, v5

    invoke-virtual {p0, v4}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController;->retrieveSensorResolutionInteger(F)Ljava/lang/String;

    move-result-object v4

    if-nez v3, :cond_1

    iget-object v5, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    filled-new-array {v4}, [Ljava/lang/Object;

    move-result-object v4

    invoke-virtual {v5, p2, v4}, Landroid/content/Context;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object v3

    goto :goto_1

    :cond_1
    iget-object v5, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    sget v6, Lcom/android/settings/R$string;->concatenate_with_plus:I

    filled-new-array {v3, v4}, [Ljava/lang/Object;

    move-result-object v3

    invoke-virtual {v5, v6, v3}, Landroid/content/Context;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object v3

    goto :goto_1

    :catch_0
    :cond_2
    :goto_1
    add-int/lit8 v2, v2, 0x1

    goto :goto_0

    :cond_3
    return-object v3
.end method
"""

CAM_PROLOGUE = """    # OneOS: real host physical cameras from guest_props.sh (moto_about_hardware.py).
    const-string v0, "ro.oneos.about.camera_front"

    const-string v1, ""

    invoke-static {v0, v1}, Landroid/os/SystemProperties;->get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    const-string v2, "ro.oneos.about.camera_rear"

    invoke-static {v2, v1}, Landroid/os/SystemProperties;->get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v1

    invoke-static {v0}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v2

    if-eqz v2, :cond_oneos_cam_use

    invoke-static {v1}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v2

    if-nez v2, :cond_oneos_cam_orig

    :cond_oneos_cam_use
    sget v2, Lcom/android/settings/R$string;->settings_front_camera_format:I

    invoke-direct {p0, v0, v2}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController;->formatOneOsCameraList(Ljava/lang/String;I)Ljava/lang/String;

    move-result-object v0

    sget v2, Lcom/android/settings/R$string;->settings_rear_camera_format:I

    invoke-direct {p0, v1, v2}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController;->formatOneOsCameraList(Ljava/lang/String;I)Ljava/lang/String;

    move-result-object v1

    invoke-static {v0}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v2

    if-nez v2, :cond_oneos_cam_only_r

    invoke-static {v1}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v2

    if-nez v2, :cond_oneos_cam_only_f

    iget-object p0, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    sget v2, Lcom/android/settings/R$string;->concatenate_camera_res:I

    filled-new-array {v0, v1}, [Ljava/lang/Object;

    move-result-object v0

    invoke-virtual {p0, v2, v0}, Landroid/content/Context;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object p0

    return-object p0

    :cond_oneos_cam_only_f
    return-object v0

    :cond_oneos_cam_only_r
    invoke-static {v1}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v2

    if-nez v2, :cond_oneos_cam_orig

    return-object v1

    :cond_oneos_cam_orig
"""

DISP_GET_SUMMARY = """.method public getSummary()Ljava/lang/CharSequence;
    .locals 14

    # OneOS: enumerate all built-in displays from DisplayManager (moto_about_hardware.py).
    iget-object v0, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    invoke-virtual {v0}, Landroid/content/Context;->getResources()Landroid/content/res/Resources;

    move-result-object v0

    sget v1, Lcom/android/settings/R$bool;->config_display_physical_size:I

    invoke-virtual {v0, v1}, Landroid/content/res/Resources;->getBoolean(I)Z

    move-result v0

    if-eqz v0, :cond_0

    invoke-direct {p0}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;->getDisplaySize()Ljava/lang/String;

    move-result-object p0

    return-object p0

    :cond_0
    iget-object v0, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    const-class v1, Landroid/hardware/display/DisplayManager;

    invoke-virtual {v0, v1}, Landroid/content/Context;->getSystemService(Ljava/lang/Class;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Landroid/hardware/display/DisplayManager;

    const/4 v1, 0x0

    if-eqz v0, :cond_7

    const-string v2, "android.hardware.display.category.ALL_INCLUDING_DISABLED"

    invoke-virtual {v0, v2}, Landroid/hardware/display/DisplayManager;->getDisplays(Ljava/lang/String;)[Landroid/view/Display;

    move-result-object v0

    if-eqz v0, :cond_7

    # v2 = count, v3 = maxArea, v4 = maxLong, v5 = maxShort
    # v6 = minArea, v7 = minLong, v8 = minShort
    const/4 v2, 0x0

    const/4 v3, 0x0

    const/4 v4, 0x0

    const/4 v5, 0x0

    const v6, 0x7fffffff

    const/4 v7, 0x0

    const/4 v8, 0x0

    array-length v9, v0

    const/4 v10, 0x0

    :goto_0
    if-ge v10, v9, :cond_6

    aget-object v11, v0, v10

    if-eqz v11, :cond_5

    invoke-virtual {v11}, Landroid/view/Display;->isValid()Z

    move-result v12

    if-eqz v12, :cond_5

    invoke-virtual {v11}, Landroid/view/Display;->getType()I

    move-result v12

    const/4 v13, 0x1

    if-ne v12, v13, :cond_5

    invoke-virtual {v11}, Landroid/view/Display;->getMode()Landroid/view/Display$Mode;

    move-result-object v12

    if-eqz v12, :cond_1

    invoke-virtual {v12}, Landroid/view/Display$Mode;->getPhysicalWidth()I

    move-result v13

    invoke-virtual {v12}, Landroid/view/Display$Mode;->getPhysicalHeight()I

    move-result v12

    goto :goto_1

    :cond_1
    const/4 v13, 0x0

    const/4 v12, 0x0

    :goto_1
    if-lez v13, :cond_2

    if-gtz v12, :cond_3

    :cond_2
    new-instance v12, Landroid/util/DisplayMetrics;

    invoke-direct {v12}, Landroid/util/DisplayMetrics;-><init>()V

    invoke-virtual {v11, v12}, Landroid/view/Display;->getRealMetrics(Landroid/util/DisplayMetrics;)V

    iget v13, v12, Landroid/util/DisplayMetrics;->widthPixels:I

    iget v12, v12, Landroid/util/DisplayMetrics;->heightPixels:I

    :cond_3
    if-lez v13, :cond_5

    if-lez v12, :cond_5

    # Ensure v12 = longSide, v13 = shortSide
    if-ge v12, v13, :cond_4

    move v11, v12

    move v12, v13

    move v13, v11

    :cond_4
    mul-int v11, v12, v13

    add-int/lit8 v2, v2, 0x1

    if-le v11, v3, :cond_4a

    move v3, v11

    move v4, v12

    move v5, v13

    :cond_4a
    if-ge v11, v6, :cond_5

    move v6, v11

    move v7, v12

    move v8, v13

    :cond_5
    add-int/lit8 v10, v10, 0x1

    goto :goto_0

    :cond_6
    if-lez v2, :cond_7

    iget-object v0, p0, Lcom/android/settingslib/core/AbstractPreferenceController;->mContext:Landroid/content/Context;

    invoke-virtual {v0}, Landroid/content/Context;->getResources()Landroid/content/res/Resources;

    move-result-object v0

    sget v1, Lcom/android/settings/R$string;->hardware_display_x:I

    invoke-direct {p0, v4}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;->formatDisplaySizeValue(I)Ljava/lang/String;

    move-result-object v3

    invoke-direct {p0, v5}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;->formatDisplaySizeValue(I)Ljava/lang/String;

    move-result-object v4

    filled-new-array {v3, v4}, [Ljava/lang/Object;

    move-result-object v3

    invoke-virtual {v0, v1, v3}, Landroid/content/res/Resources;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object v3

    const/4 v4, 0x2

    if-lt v2, v4, :cond_6a

    if-lez v7, :cond_6a

    if-lez v8, :cond_6a

    invoke-direct {p0, v7}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;->formatDisplaySizeValue(I)Ljava/lang/String;

    move-result-object v2

    invoke-direct {p0, v8}, Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;->formatDisplaySizeValue(I)Ljava/lang/String;

    move-result-object v4

    filled-new-array {v2, v4}, [Ljava/lang/Object;

    move-result-object v2

    invoke-virtual {v0, v1, v2}, Landroid/content/res/Resources;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object v1

    sget v2, Lcom/android/settings/R$string;->cli_hardware_display_sizes:I

    filled-new-array {v3, v1}, [Ljava/lang/Object;

    move-result-object v1

    invoke-virtual {v0, v2, v1}, Landroid/content/res/Resources;->getString(I[Ljava/lang/Object;)Ljava/lang/String;

    move-result-object p0

    return-object p0

    :cond_6a
    return-object v3

    :cond_7
    const-string p0, ""

    return-object p0
.end method"""


def find_cls(root, rel):
    for d in sorted(os.listdir(root)):
        if d == "smali" or d.startswith("smali_classes"):
            p = os.path.join(root, d, rel)
            if os.path.isfile(p):
                return d, p
    sys.exit(f"moto_about_hardware: not found: {rel}")


def sparsest_smali_dir(root):
    best_d, best_n = None, 10**9
    for d in sorted(os.listdir(root)):
        if d == "smali" or d.startswith("smali_classes"):
            full = os.path.join(root, d)
            if not os.path.isdir(full):
                continue
            n = sum(len(fs) for _, _, fs in os.walk(full))
            if n < best_n:
                best_n, best_d = n, d
    if not best_d:
        sys.exit("moto_about_hardware: no smali directory")
    return best_d


def relocate(root, src_dir, rel, dst_dir, touched):
    if src_dir == dst_dir:
        return os.path.join(root, src_dir, rel)
    src = os.path.join(root, src_dir, rel)
    dst = os.path.join(root, dst_dir, rel)
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    os.rename(src, dst)
    touched.add(src_dir)
    touched.add(dst_dir)
    return dst


def patch_camera(path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    if "ro.oneos.about.camera_front" in text:
        return
    m = re.search(
        r"(\.method public getSummary\(\)Ljava/lang/String;\n    \.locals \d+\n)",
        text,
    )
    if not m:
        sys.exit("moto_about_hardware: HardwareCameraPreferenceController.getSummary() not found")
    text = text[: m.end()] + "\n" + CAM_PROLOGUE + text[m.end() :]
    marker = "\n# virtual methods\n"
    idx = text.find(marker)
    if idx < 0:
        sys.exit("moto_about_hardware: '# virtual methods' not found in HardwareCameraPreferenceController")
    text = text[:idx] + CAM_HELPER + text[idx:]
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def patch_display(path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    if "moto_about_hardware.py" in text:
        return
    m = re.search(
        r"\.method public getSummary\(\)Ljava/lang/CharSequence;.*?\.end method",
        text,
        re.DOTALL,
    )
    if not m:
        sys.exit("moto_about_hardware: HardwareDisplayPreferenceController.getSummary() not found")
    text = text[: m.start()] + DISP_GET_SUMMARY + text[m.end() :]
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def main(root):
    dst_dir = sparsest_smali_dir(root)
    touched = set()
    cam_dir, _ = find_cls(root, CAM_CLS)
    disp_dir, _ = find_cls(root, DISP_CLS)
    cam_path = relocate(root, cam_dir, CAM_CLS, dst_dir, touched)
    disp_path = relocate(root, disp_dir, DISP_CLS, dst_dir, touched)
    touched.add(dst_dir)
    patch_camera(cam_path)
    patch_display(disp_path)
    print("\n".join(sorted(touched)))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
