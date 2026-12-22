#!/usr/bin/env python3
"""Tests for Android 17/18 Pixel side-fingerprint (SFPS) and FaceEnroll APK patching."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SFPS_PATCHER = ROOT / 'switcher/patches/pixel_sfps_pause_enroll.py'
FACE_PATCHER = ROOT / 'switcher/patches/pixel_face_enroll_pct.py'
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()

FACE_PKG = 'com/google/android/settings/future/biometrics/faceenroll'
FACE_ESC = """.class public Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController;
.super Ljava/lang/Object;
.source "EnrollStateController.java"

.field private final mContext:Landroid/content/Context;
"""
FACE_ESC1 = """.class public Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController$1;
.super Ljava/lang/Object;
.source "EnrollStateController.java"

.field final synthetic this$0:Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController;

.method public onEnrollmentProgress(I)V
    .locals 1
    return-void
.end method

.method public onEnrollmentHelp(ILjava/lang/CharSequence;)V
    .locals 1
    iget-object v0, p0, Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController$1;->this$0:Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController;
    invoke-static {v0, p1, p2}, Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController;->-$$Nest$mtranslateHelpMessage(Lcom/google/android/settings/future/biometrics/faceenroll/EnrollStateController;ILjava/lang/CharSequence;)V
    return-void
.end method
"""
FACE_SRC = """.class public Lcom/google/android/settings/future/biometrics/faceenroll/SegmentedRingController;
.super Ljava/lang/Object;
.source "SegmentedRingController.java"

.field private final mRingSegments:Ljava/util/List;

.method public constructor <init>()V
    .locals 0
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
"""
FACE_SEG = """.class public Lcom/google/android/settings/future/biometrics/faceenroll/RingSegment;
.super Ljava/lang/Object;
.source "RingSegment.java"

.method public final animateToEnrolled(I)V
    .locals 0
    return-void
.end method
"""
FACE_PSV = """.class public Lcom/google/android/settings/future/biometrics/faceenroll/PreviewSurfaceView;
.super Landroid/view/SurfaceView;
.source "PreviewSurfaceView.java"

.field private mWidth:I
.field private mHeight:I
.field private mScale:F

.method protected onMeasure(II)V
    .locals 1
    return-void
.end method
"""

SAMPLE_SMALI = """.class public final Lcom/google/android/settings/biometrics/sfps/widget/{cls};
.super Ljava/lang/Object;

.method public final getPauseEnrollThreshold()I
    .locals 3
    :try_start_0
    invoke-interface {{p0}}, Lcom/google/hardware/biometrics/sidefps/IFingerprintExt;->getPauseEnrollThreshold()I
    move-result p0
    :try_end_0
    .catch Landroid/os/RemoteException; {{:try_start_0 .. :try_end_0}} :catch_0
    return p0
    :catch_0
    return v0
.end method

.method public final resumeEnroll()V
    .locals 2
    :try_start_0
    invoke-interface {{p0}}, Lcom/google/hardware/biometrics/sidefps/IFingerprintExt;->resumeEnroll()V
    :try_end_0
    .catch Landroid/os/RemoteException; {{:try_start_0 .. :try_end_0}} :catch_0
    return-void
    :catch_0
    return-void
.end method
"""


class PixelSfpsAndFaceEnrollTest(unittest.TestCase):
    def run_sfps(self, smali_dir, cls_name):
        rel = Path(smali_dir) / 'com/google/android/settings/biometrics/sfps/widget' / f'{cls_name}.smali'
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / rel
            p.parent.mkdir(parents=True)
            p.write_text(SAMPLE_SMALI.format(cls=cls_name))
            res = subprocess.run([sys.executable, '-I', str(SFPS_PATCHER), td], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(res.stdout.strip(), smali_dir)
            patched = p.read_text()
            self.assertEqual(patched.count('.catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0'), 2)
            # Re-running fails closed as already patched.
            res2 = subprocess.run([sys.executable, '-I', str(SFPS_PATCHER), td], capture_output=True, text=True)
            self.assertNotEqual(res2.returncode, 0)
            self.assertIn('already patched', res2.stderr)

    def test_patches_android18_pause_enroll_use_case(self):
        self.run_sfps('smali_classes3', 'PauseEnrollUseCase')

    def test_patches_android17_fingerprint_ext_utils(self):
        self.run_sfps('smali_classes4', 'FingerprintExtUtils')

    def test_fails_closed_when_missing_or_duplicate(self):
        with tempfile.TemporaryDirectory() as td:
            res = subprocess.run([sys.executable, '-I', str(SFPS_PATCHER), td], capture_output=True, text=True)
            self.assertNotEqual(res.returncode, 0)
            for cls_name in ('PauseEnrollUseCase', 'FingerprintExtUtils'):
                p = Path(td) / 'smali/com/google/android/settings/biometrics/sfps/widget' / f'{cls_name}.smali'
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(SAMPLE_SMALI.format(cls=cls_name))
            res2 = subprocess.run([sys.executable, '-I', str(SFPS_PATCHER), td], capture_output=True, text=True)
            self.assertNotEqual(res2.returncode, 0)

    def test_guest_prepare_binds_future_face_enroll_apk_with_src_sha256_check(self):
        self.assertIn('SettingsGoogleFutureFaceEnroll_patched.apk.src_sha256', PREPARE)
        self.assertIn('$GUEST_SYSTEM_EXT/priv-app/SettingsGoogleFutureFaceEnroll/SettingsGoogleFutureFaceEnroll.apk', PREPARE)

    def _write_face_tree(self, root: Path, include_psv: bool = True):
        base = root / 'smali' / FACE_PKG
        base.mkdir(parents=True)
        (base / 'EnrollStateController.smali').write_text(FACE_ESC)
        (base / 'EnrollStateController$1.smali').write_text(FACE_ESC1)
        (base / 'SegmentedRingController.smali').write_text(FACE_SRC)
        (base / 'RingSegment.smali').write_text(FACE_SEG)
        if include_psv:
            (base / 'PreviewSurfaceView.smali').write_text(FACE_PSV)
        return base

    def test_face_enroll_patch_with_preview_surface_and_locals_1(self):
        with tempfile.TemporaryDirectory() as td:
            base = self._write_face_tree(Path(td), include_psv=True)
            res = subprocess.run([sys.executable, '-I', str(FACE_PATCHER), td], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(res.stdout.strip(), 'smali')

            esc = (base / 'EnrollStateController.smali').read_text()
            self.assertIn('oneosGetStr(', esc)
            self.assertIn('face_enrolling_center_head_circle', esc)
            self.assertIn('face_enrolling_tilt_head_up', esc)
            self.assertIn('face_enrolling_title_accessibility_progress', esc)
            self.assertIn('-$$Nest$monUserAcquired', esc)
            self.assertIn('oneosShowHint(', esc)

            esc1 = (base / 'EnrollStateController$1.smali').read_text()
            self.assertIn('oneosShowHint(', esc1)
            self.assertIn('if-eqz v0, :oneos_help_pass', esc1)

            psv = (base / 'PreviewSurfaceView.smali').read_text()
            self.assertIn('oneosFixAspect(', psv)
            self.assertIn('0x3faaaaab', psv)
            self.assertIn('setScaleY(F)V', psv)

    def test_face_enroll_patch_skips_missing_preview_surface_gracefully(self):
        with tempfile.TemporaryDirectory() as td:
            self._write_face_tree(Path(td), include_psv=False)
            res = subprocess.run([sys.executable, '-I', str(FACE_PATCHER), td], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(res.stdout.strip(), 'smali')


if __name__ == '__main__':
    unittest.main()
