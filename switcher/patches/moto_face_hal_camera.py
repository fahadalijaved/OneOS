#!/usr/bin/env python3
"""Face enrolment with Samsung's face HAL in Motorola's Settings (SettingsMoto, Hello UI 17).

Moto's Settings keeps AOSP's older FaceEnrollPreviewFragment: onResume (or the texture listener)
calls openCamera(II)V, which opens the front camera for Settings' own preview. Samsung's face HAL
opens the same camera for the enrolment; cameraserver refused the HAL as conflicting
(onCameraCallback msg=-5001, "isBiometricsFaceService: face AIDL HAL Pid is not same with
callingPid"), and every enrolment stopped at once (owner's A36, 12-20). LineageOS's Settings has
config_face_enroll_hal_owns_camera for this (oneos_switch.sh's UI activator turns it on);
SettingsMoto has no such resource, so the fabricated overlay could not apply (idmap2d: "failed to
find resource").

openCamera returns at once, so the HAL owns the camera, as with config_face_enroll_hal_owns_camera;
closeCamera already skips a camera that was never opened. Fail-closed: the method must be the one
expected (setUpCameraOutputs, then CameraManager.openCamera).

Usage: moto_face_hal_camera.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import sys

REL = os.path.join("com", "android", "settings", "biometrics", "face", "FaceEnrollPreviewFragment.smali")
MARK = "# OneOS: moto_face_hal_camera"
HEAD = ".method private openCamera(II)V"
NEEDED = (
    "Lcom/android/settings/biometrics/face/FaceEnrollPreviewFragment;->setUpCameraOutputs()V",
    "Landroid/hardware/camera2/CameraManager;->openCamera(Ljava/lang/String;Landroid/hardware/camera2/CameraDevice$StateCallback;Landroid/os/Handler;)V",
)


def find(root):
    hits = [os.path.join(root, d, REL) for d in sorted(os.listdir(root))
            if d.startswith("smali") and os.path.isfile(os.path.join(root, d, REL))]
    if len(hits) != 1:
        sys.exit(f"moto_face_hal_camera: FaceEnrollPreviewFragment found {len(hits)} times (1 expected)")
    return hits[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    path = find(root)
    text = open(path).read()
    if MARK in text:
        sys.exit("moto_face_hal_camera: already patched")
    if text.count(HEAD) != 1:
        sys.exit("moto_face_hal_camera: openCamera(II)V not found once")
    start = text.index(HEAD)
    end = text.index(".end method", start)
    body = text[start:end]
    if any(n not in body for n in NEEDED):
        sys.exit("moto_face_hal_camera: openCamera is not in the expected shape")
    lines = body.split("\n")
    at = next((i for i, l in enumerate(lines) if l.strip().startswith((".locals", ".registers"))), None)
    if at is None:
        sys.exit("moto_face_hal_camera: openCamera has no .locals line")
    lines.insert(at + 1, f"\n    {MARK}: the face HAL owns the camera (Samsung's HAL was refused as conflicting)\n    return-void")
    text = text[:start] + "\n".join(lines) + text[end:]
    open(path, "w").write(text)
    print("moto_face_hal_camera: FaceEnrollPreviewFragment.openCamera leaves the camera to the face HAL", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(*sys.argv[1:2] or [""])
