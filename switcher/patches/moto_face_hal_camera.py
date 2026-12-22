#!/usr/bin/env python3
"""Face enrolment with Samsung's face HAL in Motorola's Settings (SettingsMoto, Hello UI 17).

Moto's Settings keeps AOSP's older FaceEnrollPreviewFragment + FaceEnrollSidecar +
FaceEnrollEnrolling:
1. FaceEnrollPreviewFragment.openCamera(II)V opened the front camera for Settings' own preview;
   cameraserver then refused Samsung's face HAL as conflicting (onCameraCallback -5001), stopping
   every enrolment at once (A36 12-20). Leaving the camera to the HAL avoided the conflict, but
   FaceEnrollSidecar called the 6-arg FaceUpdater.enroll(...) with a null preview Surface so the
   preview circle stayed completely black and onSurfaceTextureSizeChanged risked an NPE in
   configureTransform() because mPreviewSize was never initialized.
2. FaceEnrollEnrolling.onEnrollmentProgressChange() displayed raw debug text
   ("Steps: X Remaining: Y") in mErrorText instead of localized progress + Samsung's 3-stage pose
   guidance (0-29% straight, 30-69% tilt head up, 70-99% straight).
3. FaceEnrollEnrolling.onEnrollmentHelp() flashed error text on routine Samsung
   FACE_ACQUIRED_INSUFFICIENT (1) frames and ignored Samsung's no-text 2050/2051 pose-turn codes.

Changes (all in com/android/settings/biometrics/face):
- FaceEnrollPreviewFragment: openCamera(II)V skips CameraManager and instead applies a 4:3
  portrait-in-square aspect transform to mTextureView, wraps mTextureView.getSurfaceTexture() in
  sOneosSurface, and flushes any pending FaceEnrollSidecar enrolment. configureTransform() falls
  back to the same transform when mPreviewSize is null. closeCamera() and
  FaceEnrollPreviewFragment$2.onSurfaceTextureDestroyed() release sOneosSurface cleanly.
- FaceEnrollSidecar: startEnrollment() defers until sOneosSurface is ready and calls the 8-arg
  FaceUpdater.enroll(..., sOneosSurface, false, mIntent) so Samsung's face HAL renders the live
  preview directly into the circle.
- FaceEnrollEnrolling: onEnrollmentProgressChange() updates the Glif header with localized
  3-stage pose guidance + percentage (and clears mErrorText); onEnrollmentHelp() suppresses
  routine INSUFFICIENT (1) spam and maps no-text 2050/2051 to the current stage prompt.

Usage: moto_face_hal_camera.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import sys

PKG = os.path.join("com", "android", "settings", "biometrics", "face")
PF_REL = os.path.join(PKG, "FaceEnrollPreviewFragment.smali")
PF2_REL = os.path.join(PKG, "FaceEnrollPreviewFragment$2.smali")
SC_REL = os.path.join(PKG, "FaceEnrollSidecar.smali")
EN_REL = os.path.join(PKG, "FaceEnrollEnrolling.smali")

PF = "Lcom/android/settings/biometrics/face/FaceEnrollPreviewFragment;"
SC = "Lcom/android/settings/biometrics/face/FaceEnrollSidecar;"
EN = "Lcom/android/settings/biometrics/face/FaceEnrollEnrolling;"
FU = "Lcom/android/settings/biometrics/face/FaceUpdater;"
BS = "Lcom/android/settings/biometrics/BiometricEnrollSidecar;"
BB = "Lcom/android/settings/biometrics/BiometricEnrollBase;"

MARK = "# OneOS: moto_face_hal_camera"

PREVIEW_HELPERS = f"""
.method private oneosApplyTransform(II)V
    .locals 6

    {MARK}: 3:4 portrait camera frame inside 1:1 FaceSquareTextureView
    :try_start_0
    iget-object v0, p0, {PF}->mTextureView:Lcom/android/settings/biometrics/face/FaceSquareTextureView;

    if-eqz v0, :done

    if-lez p1, :done

    if-lez p2, :done

    const/high16 v1, 0x3f800000    # 1.0f

    const v2, 0x3faaaaab    # 1.3333334f

    if-eq p1, p2, :apply

    move v2, v1

    :apply
    int-to-float v3, p1

    const/high16 v4, 0x3f000000    # 0.5f

    mul-float/2addr v3, v4

    int-to-float v5, p2

    mul-float/2addr v5, v4

    new-instance v4, Landroid/graphics/Matrix;

    invoke-direct {{v4}}, Landroid/graphics/Matrix;-><init>()V

    invoke-virtual {{v4, v1, v2, v3, v5}}, Landroid/graphics/Matrix;->setScale(FFFF)V

    invoke-virtual {{v0, v4}}, Landroid/view/TextureView;->setTransform(Landroid/graphics/Matrix;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :done

    :done
    return-void
.end method

.method public static oneosReleaseSurface()V
    .locals 2

    const/4 v0, 0x0

    sput-object v0, {SC}->sOneosPending:{SC}

    sget-object v1, {PF}->sOneosSurface:Landroid/view/Surface;

    sput-object v0, {PF}->sOneosSurface:Landroid/view/Surface;

    if-eqz v1, :done

    :try_start_0
    invoke-virtual {{v1}}, Landroid/view/Surface;->release()V
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :done

    :done
    return-void
.end method

.method private oneosStartPreviewSurface(II)V
    .locals 2

    :try_start_0
    invoke-direct {{p0, p1, p2}}, {PF}->oneosApplyTransform(II)V

    iget-object v0, p0, {PF}->mTextureView:Lcom/android/settings/biometrics/face/FaceSquareTextureView;

    if-eqz v0, :done

    invoke-virtual {{v0}}, Landroid/view/TextureView;->getSurfaceTexture()Landroid/graphics/SurfaceTexture;

    move-result-object v0

    if-eqz v0, :done

    sget-object v1, {PF}->sOneosSurface:Landroid/view/Surface;

    if-eqz v1, :make

    :try_start_1
    invoke-virtual {{v1}}, Landroid/view/Surface;->release()V
    :try_end_1
    .catch Ljava/lang/Throwable; {{:try_start_1 .. :try_end_1}} :make

    :make
    new-instance v1, Landroid/view/Surface;

    invoke-direct {{v1, v0}}, Landroid/view/Surface;-><init>(Landroid/graphics/SurfaceTexture;)V

    sput-object v1, {PF}->sOneosSurface:Landroid/view/Surface;

    invoke-static {{}}, {SC}->oneosFlushPending()V
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :done

    :done
    return-void
.end method
"""

SIDECAR_HELPERS = f"""
.method private oneosEnrollNow()V
    .locals 9

    iget-object v0, p0, {SC}->mFaceUpdater:{FU}

    if-nez v0, :go

    return-void

    :go
    iget v1, p0, {BS}->mUserId:I

    iget-object v2, p0, {BS}->mToken:[B

    iget-object v3, p0, {BS}->mEnrollmentCancel:Landroid/os/CancellationSignal;

    iget-object v4, p0, {SC}->mEnrollmentCallback:Landroid/hardware/face/FaceManager$EnrollmentCallback;

    iget-object v5, p0, {SC}->mDisabledFeatures:[I

    sget-object v6, {PF}->sOneosSurface:Landroid/view/Surface;

    const/4 v7, 0x0

    iget-object v8, p0, {SC}->mIntent:Landroid/content/Intent;

    invoke-virtual/range {{v0 .. v8}}, {FU}->enroll(I[BLandroid/os/CancellationSignal;Landroid/hardware/face/FaceManager$EnrollmentCallback;[ILandroid/view/Surface;ZLandroid/content/Intent;)V

    return-void
.end method

.method public static oneosFlushPending()V
    .locals 2

    sget-object v0, {SC}->sOneosPending:{SC}

    if-eqz v0, :done

    const/4 v1, 0x0

    sput-object v1, {SC}->sOneosPending:{SC}

    invoke-virtual {{v0}}, {BS}->isEnrolling()Z

    move-result v1

    if-eqz v1, :done

    invoke-direct {{v0}}, {SC}->oneosEnrollNow()V

    :done
    return-void
.end method
"""

ENROLLING_HELPERS = f"""
.method private oneosStagePrompt(I)Ljava/lang/String;
    .locals 5

    # OneOS: Samsung face HAL 3-stage pose guidance (0-29% straight, 30-69% head up, 70-99% straight)
    const/16 v0, 0x1e

    if-ge p1, v0, :stage2

    const-string v0, "Center your face in the circle"

    :try_start_0
    invoke-virtual {{p0}}, Landroid/app/Activity;->getResources()Landroid/content/res/Resources;

    move-result-object v1

    const-string v2, "security_settings_face_enroll_repeat_title"

    const-string v3, "string"

    invoke-virtual {{p0}}, Landroid/app/Activity;->getPackageName()Ljava/lang/String;

    move-result-object v4

    invoke-virtual {{v1, v2, v3, v4}}, Landroid/content/res/Resources;->getIdentifier(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I

    move-result v2

    if-eqz v2, :fmt

    invoke-virtual {{v1, v2}}, Landroid/content/res/Resources;->getString(I)Ljava/lang/String;

    move-result-object v0
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :fmt

    goto :fmt

    :stage2
    const/16 v0, 0x46

    if-ge p1, v0, :stage3

    const-string v0, "Tilt your head up"

    :try_start_1
    invoke-static {{}}, Ljava/util/Locale;->getDefault()Ljava/util/Locale;

    move-result-object v1

    invoke-virtual {{v1}}, Ljava/util/Locale;->getLanguage()Ljava/lang/String;

    move-result-object v1

    const-string v2, "zh"

    invoke-virtual {{v2, v1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-eqz v2, :check_ja

    const-string v0, "\\u8bf7\\u7a0d\\u5fae\\u62ac\\u5934"

    goto :fmt

    :check_ja
    const-string v2, "ja"

    invoke-virtual {{v2, v1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-eqz v2, :check_ko

    const-string v0, "\\u5c11\\u3057\\u4e0a\\u3092\\u5411\\u3044\\u3066\\u304f\\u3060\\u3055\\u3044"

    goto :fmt

    :check_ko
    const-string v2, "ko"

    invoke-virtual {{v2, v1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-eqz v2, :fmt

    const-string v0, "\\uace0\\uac1c\\ub97c \\uc57d\\uac04 \\ub4e4\\uc5b4 \\uc8fc\\uc138\\uc694"
    :try_end_1
    .catch Ljava/lang/Throwable; {{:try_start_1 .. :try_end_1}} :fmt

    goto :fmt

    :stage3
    const-string v0, "Look straight at the phone"

    :try_start_2
    invoke-static {{}}, Landroid/content/res/Resources;->getSystem()Landroid/content/res/Resources;

    move-result-object v1

    const-string v2, "face_acquired_pan_too_extreme"

    const-string v3, "string"

    const-string v4, "android"

    invoke-virtual {{v1, v2, v3, v4}}, Landroid/content/res/Resources;->getIdentifier(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I

    move-result v2

    if-eqz v2, :fmt

    invoke-virtual {{v1, v2}}, Landroid/content/res/Resources;->getString(I)Ljava/lang/String;

    move-result-object v0
    :try_end_2
    .catch Ljava/lang/Throwable; {{:try_start_2 .. :try_end_2}} :fmt

    :fmt
    new-instance v1, Ljava/lang/StringBuilder;

    invoke-direct {{v1, v0}}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    const-string v2, " "

    invoke-virtual {{v1, v2}}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {{v1, p1}}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string v2, "%"

    invoke-virtual {{v1, v2}}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {{v1}}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    return-object v0
.end method

.method private oneosOnProgress(I)V
    .locals 2

    rsub-int/lit8 v0, p1, 0x64

    if-gez v0, :clamp_hi

    const/4 v0, 0x0

    :clamp_hi
    const/16 v1, 0x64

    if-le v0, v1, :save

    move v0, v1

    :save
    sput v0, {EN}->sOneosPct:I

    :try_start_0
    invoke-direct {{p0, v0}}, {EN}->oneosStagePrompt(I)Ljava/lang/String;

    move-result-object v1

    invoke-virtual {{p0, v1}}, {BB}->setHeaderText(Ljava/lang/CharSequence;)V

    iget-object v1, p0, {EN}->mErrorText:Landroid/widget/TextView;

    if-eqz v1, :done

    const-string v0, ""

    invoke-virtual {{v1, v0}}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :done

    :done
    return-void
.end method

.method private oneosFilterHelp(ILjava/lang/CharSequence;)Z
    .locals 2

    const/4 v0, 0x1

    if-ne p1, v0, :check_vendor

    return v0

    :check_vendor
    invoke-static {{p2}}, Landroid/text/TextUtils;->isEmpty(Ljava/lang/CharSequence;)Z

    move-result v1

    if-eqz v1, :pass

    const/16 v1, 0x802

    if-eq p1, v1, :pose

    const/16 v1, 0x803

    if-ne p1, v1, :pass

    :pose
    sget v1, {EN}->sOneosPct:I

    const/16 v0, 0x1e

    if-ge v1, v0, :show_pose

    move v1, v0

    :show_pose
    :try_start_0
    invoke-direct {{p0, v1}}, {EN}->oneosStagePrompt(I)Ljava/lang/String;

    move-result-object v1

    invoke-virtual {{p0, v1}}, {BB}->setHeaderText(Ljava/lang/CharSequence;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_0}} :pose_done

    :pose_done
    const/4 v0, 0x1

    return v0

    :pass
    const/4 v0, 0x0

    return v0
.end method
"""


def find(root, rel):
    hits = [
        os.path.join(root, d, rel)
        for d in sorted(os.listdir(root))
        if d.startswith("smali") and os.path.isfile(os.path.join(root, d, rel))
    ]
    if len(hits) != 1:
        sys.exit(f"moto_face_hal_camera: {os.path.basename(rel)} found {len(hits)} times (1 expected)")
    return hits[0]


def pick_spare_smali_dir(root, src_dir):
    """Pick the sparsest smali* dir != src_dir so a 65536-full dex (SettingsMoto classes2) never overflows."""
    cands = [
        d for d in sorted(os.listdir(root))
        if d.startswith("smali") and d != src_dir and os.path.isdir(os.path.join(root, d))
    ]
    if not cands:
        return src_dir
    def count_smali(d):
        total = 0
        for _, _, fs in os.walk(os.path.join(root, d)):
            total += len(fs)
        return total
    return min(cands, key=count_smali)


def relocate_if_needed(root, path, rel, target_dir):
    src_dir = os.path.relpath(path, root).split(os.sep)[0]
    if target_dir == src_dir:
        return [src_dir]
    dst = os.path.join(root, target_dir, rel)
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    os.replace(path, dst)
    return [src_dir, target_dir]


def insert_after_source(text, field_line):
    m = re.search(r"^\.source .*\n", text, re.MULTILINE)
    if not m:
        sys.exit("moto_face_hal_camera: no .source line")
    return text[: m.end()] + "\n" + field_line + "\n" + text[m.end() :]


def insert_after_locals(text, head, snippet, verify=()):
    if text.count(head) != 1:
        sys.exit(f"moto_face_hal_camera: {head} not found once")
    start = text.index(head)
    end = text.index(".end method", start)
    body = text[start:end]
    if any(n not in body for n in verify):
        sys.exit(f"moto_face_hal_camera: {head} is not in the expected shape")
    lines = body.split("\n")
    at = next((i for i, l in enumerate(lines) if l.strip().startswith((".locals", ".registers"))), None)
    if at is None:
        sys.exit(f"moto_face_hal_camera: {head} has no .locals line")
    lines.insert(at + 1, "\n" + snippet)
    return text[:start] + "\n".join(lines) + text[end:]


def patch_preview(root):
    path = find(root, PF_REL)
    text = open(path, encoding="utf-8").read()
    if "oneosStartPreviewSurface" in text:
        sys.exit("moto_face_hal_camera: FaceEnrollPreviewFragment already patched")

    text = insert_after_source(text, ".field public static sOneosSurface:Landroid/view/Surface;")

    text = insert_after_locals(
        text,
        ".method private openCamera(II)V",
        f"    {MARK}: hand the TextureView Surface to Samsung's face HAL instead of opening Camera2\n"
        f"    invoke-direct {{p0, p1, p2}}, {PF}->oneosStartPreviewSurface(II)V\n\n"
        f"    return-void",
        verify=(
            f"{PF}->setUpCameraOutputs()V",
            "Landroid/hardware/camera2/CameraManager;->openCamera(Ljava/lang/String;Landroid/hardware/camera2/CameraDevice$StateCallback;Landroid/os/Handler;)V",
        ),
    )

    text = insert_after_locals(
        text,
        ".method private configureTransform(II)V",
        f"    {MARK}: avoid NPE when mPreviewSize is null (HAL owns camera)\n"
        f"    iget-object v0, p0, {PF}->mPreviewSize:Landroid/util/Size;\n\n"
        f"    if-nez v0, :oneos_has_preview_size\n\n"
        f"    invoke-direct {{p0, p1, p2}}, {PF}->oneosApplyTransform(II)V\n\n"
        f"    return-void\n\n"
        f"    :oneos_has_preview_size",
        verify=(f"{PF}->mPreviewSize:Landroid/util/Size;",),
    )

    text = insert_after_locals(
        text,
        ".method private closeCamera()V",
        f"    invoke-static {{}}, {PF}->oneosReleaseSurface()V",
        verify=(f"{PF}->mCameraDevice:Landroid/hardware/camera2/CameraDevice;",),
    )

    text = text.rstrip() + "\n" + PREVIEW_HELPERS.lstrip("\n")
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    return os.path.relpath(path, root).split(os.sep)[0]


def patch_preview_listener(root):
    path = find(root, PF2_REL)
    text = open(path, encoding="utf-8").read()
    if "oneosReleaseSurface" in text:
        sys.exit("moto_face_hal_camera: FaceEnrollPreviewFragment$2 already patched")
    text = insert_after_locals(
        text,
        ".method public onSurfaceTextureDestroyed(Landroid/graphics/SurfaceTexture;)Z",
        f"    invoke-static {{}}, {PF}->oneosReleaseSurface()V",
    )
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    return os.path.relpath(path, root).split(os.sep)[0]


def patch_sidecar(root):
    path = find(root, SC_REL)
    text = open(path, encoding="utf-8").read()
    if "oneosFlushPending" in text:
        sys.exit("moto_face_hal_camera: FaceEnrollSidecar already patched")

    head = ".method public startEnrollment()V"
    if text.count(head) != 1:
        sys.exit("moto_face_hal_camera: FaceEnrollSidecar.startEnrollment()V not found once")
    start = text.index(head)
    end = text.index(".end method", start)
    body = text[start:end]
    old_call = (
        f"{FU}->enroll(I[BLandroid/os/CancellationSignal;"
        "Landroid/hardware/face/FaceManager$EnrollmentCallback;[ILandroid/content/Intent;)V"
    )
    super_call = f"    invoke-super {{p0}}, {BS}->startEnrollment()V"
    if old_call not in body or super_call not in body:
        sys.exit("moto_face_hal_camera: FaceEnrollSidecar.startEnrollment is not in the expected shape")

    new_body = (
        f"{head}\n"
        "    .locals 1\n\n"
        f"{super_call}\n\n"
        f"    {MARK}: pass TextureView Surface to FaceUpdater.enroll() once available\n"
        f"    sget-object v0, {PF}->sOneosSurface:Landroid/view/Surface;\n\n"
        "    if-nez v0, :oneos_ready\n\n"
        f"    sput-object p0, {SC}->sOneosPending:{SC}\n\n"
        "    return-void\n\n"
        "    :oneos_ready\n"
        "    const/4 v0, 0x0\n\n"
        f"    sput-object v0, {SC}->sOneosPending:{SC}\n\n"
        f"    invoke-direct {{p0}}, {SC}->oneosEnrollNow()V\n\n"
        "    return-void\n"
    )
    text = text[:start] + new_body + text[end:]
    text = insert_after_source(text, f".field public static sOneosPending:{SC}")
    text = text.rstrip() + "\n" + SIDECAR_HELPERS.lstrip("\n")
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    return os.path.relpath(path, root).split(os.sep)[0]


def patch_enrolling(root):
    path = find(root, EN_REL)
    text = open(path, encoding="utf-8").read()
    if "oneosOnProgress" in text:
        sys.exit("moto_face_hal_camera: FaceEnrollEnrolling already patched")

    text = insert_after_source(text, ".field private static sOneosPct:I")

    # Reset sOneosPct on each new enrolment activity.
    text = insert_after_locals(
        text,
        ".method protected onCreate(Landroid/os/Bundle;)V",
        f"    const/4 v0, 0x0\n\n    sput v0, {EN}->sOneosPct:I",
        verify=(f"{EN}->mErrorText:Landroid/widget/TextView;",),
    )

    # Filter routine Samsung INSUFFICIENT (1) spam and map 2050/2051 pose hints.
    text = insert_after_locals(
        text,
        ".method public onEnrollmentHelp(ILjava/lang/CharSequence;)V",
        f"    {MARK}: suppress Samsung INSUFFICIENT spam and show localized stage hints\n"
        f"    invoke-direct {{p0, p1, p2}}, {EN}->oneosFilterHelp(ILjava/lang/CharSequence;)Z\n\n"
        "    move-result v0\n\n"
        "    if-eqz v0, :oneos_help_cont\n\n"
        "    return-void\n\n"
        "    :oneos_help_cont",
        verify=(f"{EN}->showError(Ljava/lang/CharSequence;)V",),
    )

    # Replace debug "Steps: X Remaining: Y" in onEnrollmentProgressChange(II)V with localized stage prompt + pct%.
    head = ".method public onEnrollmentProgressChange(II)V"
    if text.count(head) != 1:
        sys.exit("moto_face_hal_camera: FaceEnrollEnrolling.onEnrollmentProgressChange not found once")
    start = text.index(head)
    end = text.index(".end method", start)
    body = text[start:end]
    debug_pat = re.compile(
        r'    new-instance v0, Ljava/lang/StringBuilder;\n\n'
        r'    const-string v1, "Steps: "\n\n'
        r'.*?'
        r'    invoke-direct \{p0, p1\}, ' + re.escape(EN) + r'->showError\(Ljava/lang/CharSequence;\)V\n',
        re.DOTALL,
    )
    if not debug_pat.search(body):
        sys.exit("moto_face_hal_camera: onEnrollmentProgressChange debug string block not found")
    new_body = debug_pat.sub(
        f"    {MARK}: localized 3-stage pose prompt + pct% instead of debug Steps/Remaining\n"
        f"    invoke-direct {{p0, p2}}, {EN}->oneosOnProgress(I)V\n",
        body,
        count=1,
    )
    text = text[:start] + new_body + text[end:]

    text = text.rstrip() + "\n" + ENROLLING_HELPERS.lstrip("\n")
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    return os.path.relpath(path, root).split(os.sep)[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    dirs = []
    pf_path = find(root, PF_REL)
    src_dir = os.path.relpath(pf_path, root).split(os.sep)[0]
    target_dir = pick_spare_smali_dir(root, src_dir)
    for fn, rel in (
        (patch_preview, PF_REL),
        (patch_preview_listener, PF2_REL),
        (patch_sidecar, SC_REL),
        (patch_enrolling, EN_REL),
    ):
        fn(root)
        p = find(root, rel)
        for d in relocate_if_needed(root, p, rel, target_dir):
            if d not in dirs:
                dirs.append(d)
    print(
        f"moto_face_hal_camera: FaceEnrollPreviewFragment passes TextureView Surface to Samsung's face HAL "
        f"with 4:3 aspect fix and localized 3-stage pose prompts (target={target_dir})",
        file=sys.stderr,
    )
    print("\n".join(dirs))


if __name__ == "__main__":
    main(*sys.argv[1:2] or [""])
