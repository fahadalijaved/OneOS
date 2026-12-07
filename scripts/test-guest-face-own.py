#!/usr/bin/env python3
"""Unit tests for switcher/patches/guest_face_own.py (R4 Part B smali patcher)."""

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
PATCHER = ROOT / "switcher" / "patches" / "guest_face_own.py"
FP = "Lcom/android/server/locksettings/OneOSGuestFp;"

HELPER_REL = Path("smali/com/android/server/locksettings/OneOSGuestFp.smali")
START_REL = Path("smali/com/android/server/biometrics/sensors/face/aidl/FaceStartUserClient.smali")
ENROLL_REL = Path("smali_classes2/com/android/server/biometrics/sensors/face/aidl/FaceEnrollClient.smali")
REMOVAL_REL = Path("smali_classes2/com/android/server/biometrics/sensors/face/aidl/FaceRemovalClient.smali")


def build_helper_smali() -> str:
    return f".class public {FP}\n.super Ljava/lang/Object;\n"


def build_start_user_smali(patched: bool = False) -> str:
    if patched:
        return (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceStartUserClient;\n"
            ".method protected startHalOperation()V\n"
            "    .locals 2\n"
            f"    invoke-static {{v0}}, {FP}->mapUser(I)I\n"
            "    # OneOS: the face HAL gave no session; face unlock is off\n"
            "    invoke-static {v0, v1}, Landroid/os/SystemClock;->sleep(J)V\n"
            "    return-void\n"
            ".end method\n"
        )
    return (
        ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceStartUserClient;\n"
        ".method protected startHalOperation()V\n"
        "    .locals 2\n"
        "    :try_start_0\n"
        "    invoke-interface {v0, v1, v2, v3}, "
        "Landroid/hardware/biometrics/face/IFace;->createSession(IILandroid/hardware/biometrics/face/ISessionCallback;)"
        "Landroid/hardware/biometrics/face/ISession;\n"
        "    move-result-object v0\n"
        "    :try_end_0\n"
        "    return-void\n"
        ".end method\n"
    )


def build_removal_smali(patched: bool = False) -> str:
    mark = "    # OneOS: the sensors are the phone's; a fingerprint or face listed here is One UI's. Never removed.\n    const-string v0, \"BiometricsRemoval\""
    if patched:
        return (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceRemovalClient;\n"
            ".method protected startHalOperation()V\n"
            "    .locals 2\n"
            f"    invoke-static {{}}, {FP}->on()Z\n"
            "    if-nez v0, :oneos_fp_own_fr_skip\n"
            f"    {mark}\n"
            "    :oneos_fp_own_fr_skip\n"
            "    return-void\n"
            ".end method\n"
        )
    return (
        ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceRemovalClient;\n"
        ".method protected startHalOperation()V\n"
        "    .locals 2\n"
        f"{mark}\n"
        "    return-void\n"
        "    const/4 v0, 0x0\n"
        ".end method\n"
    )


def build_enroll_smali(
    acq_patched: bool = False,
    frame_patched: bool = False,
    frame_locals: int = 10,
    include_frame_method: bool = True,
    acq_locals: int = 2,
) -> str:
    acq_guard = ""
    if acq_patched:
        acq_guard = (
            f"    invoke-static {{}}, {FP}->on()Z\n\n"
            "    move-result v0\n\n"
            "    if-eqz v0, :oneos_face_hint_keep\n\n"
            "    return-void\n\n"
            "    :oneos_face_hint_keep\n"
        )
    frame_block = ""
    if include_frame_method:
        frame_guard = ""
        if frame_patched:
            frame_guard = (
                f"    invoke-static {{}}, {FP}->on()Z\n\n"
                "    move-result v0\n\n"
                "    if-eqz v0, :oneos_face_frame_keep\n\n"
                "    :oneos_face_frame_keep\n"
            )
        frame_block = (
            "\n"
            ".method public onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V\n"
            f"    .locals {frame_locals}\n"
            '    .param p1, "frame"    # Landroid/hardware/face/FaceEnrollFrame;\n'
            "    .annotation system Ldalvik/annotation/Throws;\n"
            "        value = {\n"
            "            Ljava/lang/Exception;\n"
            "        }\n"
            "    .end annotation\n\n"
            f"{frame_guard}"
            "    :try_start_0\n"
            "    invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;\n"
            "    move-result-object v0\n"
            "    :try_end_0\n"
            "    return-void\n"
            ".end method\n"
        )
    return (
        ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;\n"
        ".method public onAcquired(II)V\n"
        f"    .locals {acq_locals}\n"
        '    .param p1, "acquiredInfo"    # I\n'
        '    .param p2, "vendorCode"    # I\n\n'
        f"{acq_guard}"
        "    invoke-direct {p0, p1, p2}, Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;->shouldSendAcquiredMessage(II)Z\n"
        "    return-void\n"
        ".end method\n"
        f"{frame_block}"
    )


class GuestFaceOwnTest(unittest.TestCase):
    @staticmethod
    def run_patcher(root: Path) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, "-I", str(PATCHER), str(root)],
            capture_output=True,
            text=True,
        )

    @staticmethod
    def method_body(text: str, signature: str) -> str:
        start = text.index(signature)
        end = text.index(".end method", start)
        return text[start:end]

    def test_patches_both_on_acquired_and_on_enrollment_frame_in_fresh_tree(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(False)),
                (ENROLL_REL, build_enroll_smali(False, False)),
                (REMOVAL_REL, build_removal_smali(False)),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            out_lines = res.stdout.strip().splitlines()
            self.assertEqual({"smali", "smali_classes2"}, set(out_lines))
            self.assertEqual(2, out_lines.count("smali_classes2"))
            self.assertNotIn(b"\r\n", (root / REMOVAL_REL).read_bytes())

            enroll_txt = (root / ENROLL_REL).read_text(encoding="utf-8")
            acq = self.method_body(enroll_txt, "onAcquired(II)V")
            self.assertIn(f"{FP}->on()Z", acq)
            self.assertIn("move/from16 v0, p1", acq)
            self.assertIn("const/16 v1, 0x16", acq)
            self.assertIn("if-ne v0, v1, :oneos_face_hint_keep", acq)
            self.assertIn("move/from16 v0, p2", acq)
            self.assertIn("const/16 v1, 0x3e8", acq)
            self.assertIn("if-lt v0, v1, :oneos_face_hint_keep", acq)
            self.assertIn(":oneos_face_hint_keep", acq)
            self.assertGreater(acq.index(f"invoke-static {{}}, {FP}->on()Z"), acq.rindex(".param"))
            self.assertLess(
                acq.index(":oneos_face_hint_keep"),
                acq.index("invoke-direct {p0, p1, p2}"),
            )

            frm = self.method_body(enroll_txt, "onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V")
            self.assertIn("    .locals 10\n", frm)
            self.assertIn(f"invoke-static {{}}, {FP}->on()Z", frm)
            self.assertIn("if-eqz v0, :oneos_face_frame_keep", frm)
            self.assertIn("if-eqz p1, :oneos_face_frame_keep", frm)
            self.assertIn(
                "invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;",
                frm,
            )
            self.assertIn("invoke-virtual {v0}, Landroid/hardware/face/FaceDataFrame;->getAcquiredInfo()I", frm)
            self.assertIn("const/16 v0, 0x16", frm)
            self.assertIn("if-ne v1, v0, :oneos_face_frame_keep", frm)
            self.assertIn("invoke-virtual {v0}, Landroid/hardware/face/FaceDataFrame;->getVendorCode()I", frm)
            self.assertIn("const/16 v0, 0x3e8", frm)
            self.assertIn("if-lt v1, v0, :oneos_face_frame_keep", frm)
            self.assertIn("return-void", frm)
            self.assertGreater(frm.index(f"invoke-static {{}}, {FP}->on()Z"), frm.rindex(".end annotation"))
            self.assertGreater(frm.index(f"invoke-static {{}}, {FP}->on()Z"), frm.rindex(".param"))
            self.assertLess(frm.index(":oneos_face_frame_keep"), frm.index(":try_start_0"))

    def test_independent_idempotency_patches_on_enrollment_frame_when_on_acquired_already_patched(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(True)),
                (ENROLL_REL, build_enroll_smali(acq_patched=True, frame_patched=False)),
                (REMOVAL_REL, build_removal_smali(True)),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual(["smali_classes2"], res.stdout.strip().splitlines())

            enroll_txt = (root / ENROLL_REL).read_text(encoding="utf-8")
            acq = self.method_body(enroll_txt, "onAcquired(II)V")
            self.assertEqual(1, acq.count(f"{FP}->on()Z"))
            frm = self.method_body(enroll_txt, "onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V")
            self.assertEqual(1, frm.count(f"{FP}->on()Z"))
            self.assertIn(":oneos_face_frame_keep", frm)

            # Second run must be a pure no-op
            second = self.run_patcher(root)
            self.assertEqual(0, second.returncode, second.stderr)
            self.assertEqual("", second.stdout)
            self.assertIn("already filtered", second.stderr)
            self.assertEqual(enroll_txt, (root / ENROLL_REL).read_text(encoding="utf-8"))

    def test_high_locals_count_is_safe_for_both_on_acquired_and_on_enrollment_frame(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(True)),
                (
                    ENROLL_REL,
                    build_enroll_smali(
                        acq_patched=False,
                        frame_patched=False,
                        acq_locals=15,
                        frame_locals=15,
                    ),
                ),
                (REMOVAL_REL, build_removal_smali(True)),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            enroll_txt = (root / ENROLL_REL).read_text(encoding="utf-8")

            acq = self.method_body(enroll_txt, "onAcquired(II)V")
            self.assertIn("    .locals 15\n", acq)
            self.assertIn("move/from16 v0, p1", acq)
            self.assertIn("move/from16 v0, p2", acq)
            self.assertNotIn("if-ne p1,", acq)
            self.assertNotIn("if-lt p2,", acq)

            frm = self.method_body(enroll_txt, "onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V")
            self.assertIn("    .locals 15\n", frm)
            self.assertIn("if-eqz p1, :oneos_face_frame_keep", frm)
            self.assertIn("invoke-virtual/range {p1 .. p1}", frm)
            self.assertNotIn("invoke-virtual {p1}", frm)

    def test_skips_nested_param_annotations_and_multiline_method_annotations(self):
        annotated_enroll = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;\n"
            ".method public onAcquired(II)V\n"
            "    .locals 3\n"
            '    .param p1, "acquiredInfo"    # I\n'
            "        .annotation build Landroid/annotation/IntRange;\n"
            "            from = 0x0L\n"
            "        .end annotation\n"
            "    .end param\n"
            '    .param p2, "vendorCode"    # I\n'
            "    .annotation system Ldalvik/annotation/MethodParameters;\n"
            "        accessFlags = {\n"
            "            0x0,\n"
            "            0x0\n"
            "        }\n"
            "        names = {\n"
            '            "acquiredInfo",\n'
            '            "vendorCode"\n'
            "        }\n"
            "    .end annotation\n\n"
            "    :try_start_0\n"
            "    invoke-direct {p0, p1, p2}, Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;->shouldSendAcquiredMessage(II)Z\n"
            "    :try_end_0\n"
            "    return-void\n"
            ".end method\n\n"
            ".method public onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V\n"
            "    .locals 10\n"
            '    .param p1, "frame"    # Landroid/hardware/face/FaceEnrollFrame;\n'
            "        .annotation build Landroid/annotation/NonNull;\n"
            "            .subannotation Landroid/annotation/SuppressLint;\n"
            "                value = {\n"
            '                    "NewApi"\n'
            "                }\n"
            "            .end subannotation\n"
            "        .end annotation\n"
            "    .end param\n"
            "    .annotation system Ldalvik/annotation/Throws;\n"
            "        value = {\n"
            "            Ljava/lang/Exception;\n"
            "        }\n"
            "    .end annotation\n"
            "    .annotation system Ldalvik/annotation/MethodParameters;\n"
            "        accessFlags = {\n"
            "            0x0\n"
            "        }\n"
            "        names = {\n"
            '            "frame"\n'
            "        }\n"
            "    .end annotation\n\n"
            "    :try_start_0\n"
            "    invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;\n"
            "    move-result-object v0\n"
            "    :try_end_0\n"
            "    return-void\n"
            ".end method\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(True)),
                (ENROLL_REL, annotated_enroll),
                (REMOVAL_REL, build_removal_smali(True)),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            enroll_txt = (root / ENROLL_REL).read_text(encoding="utf-8")

            acq = self.method_body(enroll_txt, "onAcquired(II)V")
            self.assertGreater(acq.index(f"invoke-static {{}}, {FP}->on()Z"), acq.rindex(".end annotation"))
            self.assertGreater(acq.index(f"invoke-static {{}}, {FP}->on()Z"), acq.rindex(".end param"))
            self.assertLess(acq.index(":oneos_face_hint_keep"), acq.index(":try_start_0"))

            frm = self.method_body(enroll_txt, "onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V")
            self.assertGreater(frm.index(f"invoke-static {{}}, {FP}->on()Z"), frm.rindex(".end annotation"))
            self.assertGreater(frm.index(f"invoke-static {{}}, {FP}->on()Z"), frm.rindex(".end param"))
            self.assertLess(frm.index(":oneos_face_frame_keep"), frm.index(":try_start_0"))

    def test_skips_hash_comments_before_annotations_in_both_methods(self):
        commented_enroll = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;\n"
            ".method public onAcquired(II)V\n"
            "    .locals 2\n"
            "    # comment before param\n"
            '    .param p1, "acquiredInfo"    # I\n'
            '    .param p2, "vendorCode"    # I\n'
            "    # comment before annotation\n"
            "    .annotation system Ldalvik/annotation/MethodParameters;\n"
            "        accessFlags = {\n"
            "            0x0,\n"
            "            0x0\n"
            "        }\n"
            "        names = {\n"
            '            "acquiredInfo",\n'
            '            "vendorCode"\n'
            "        }\n"
            "    .end annotation\n"
            "    # comment after annotation\n\n"
            "    :try_start_0\n"
            "    invoke-direct {p0, p1, p2}, Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;->shouldSendAcquiredMessage(II)Z\n"
            "    :try_end_0\n"
            "    return-void\n"
            ".end method\n\n"
            ".method public onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V\n"
            "    .locals 10\n"
            '    .param p1, "frame"    # Landroid/hardware/face/FaceEnrollFrame;\n'
            "    # comment before annotation\n"
            "    .annotation system Ldalvik/annotation/Throws;\n"
            "        value = {\n"
            "            Ljava/lang/Exception;\n"
            "        }\n"
            "    .end annotation\n"
            "    # comment after annotation\n\n"
            "    :try_start_0\n"
            "    invoke-virtual/range {p1 .. p1}, Landroid/hardware/face/FaceEnrollFrame;->getData()Landroid/hardware/face/FaceDataFrame;\n"
            "    move-result-object v0\n"
            "    :try_end_0\n"
            "    return-void\n"
            ".end method\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(True)),
                (ENROLL_REL, commented_enroll),
                (REMOVAL_REL, build_removal_smali(True)),
            ):
                f = root / rel
                f.parent.mkdir(parents=True, exist_ok=True)
                f.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual(["smali_classes2"], res.stdout.strip().splitlines())
            enroll_txt = (root / ENROLL_REL).read_text(encoding="utf-8")

            acq = self.method_body(enroll_txt, "onAcquired(II)V")
            self.assertIn("# comment before annotation", acq)
            self.assertGreater(acq.index(f"invoke-static {{}}, {FP}->on()Z"), acq.rindex(".end annotation"))
            self.assertLess(acq.index(":oneos_face_hint_keep"), acq.index(":try_start_0"))

            frm = self.method_body(enroll_txt, "onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V")
            self.assertIn("# comment before annotation", frm)
            self.assertGreater(frm.index(f"invoke-static {{}}, {FP}->on()Z"), frm.rindex(".end annotation"))
            self.assertLess(frm.index(":oneos_face_frame_keep"), frm.index(":try_start_0"))

    def test_fails_closed_on_unclosed_annotation_and_low_locals(self):
        unclosed_method = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;\n"
            ".method public onAcquired(II)V\n"
            "    .locals 1\n"
            "    invoke-direct {p0, p1, p2}, Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;->shouldSendAcquiredMessage(II)Z\n"
            "    return-void\n"
            ".end method\n\n"
            ".method public onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V\n"
            "    .locals 10\n"
            "    .annotation system Ldalvik/annotation/Throws;\n"
            "        value = {\n"
            "            Ljava/lang/Exception;\n"
            "        }\n"
            "    return-void\n"
            ".end method\n"
        )
        truncated_eof = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceEnrollClient;\n"
            ".method public onAcquired(II)V\n"
            "    .locals 2\n"
            f"    invoke-static {{}}, {FP}->on()Z\n"
            "    return-void\n"
            ".end method\n\n"
            ".method public onEnrollmentFrame(Landroid/hardware/face/FaceEnrollFrame;)V\n"
            "    .locals 10\n"
            "    .annotation system Ldalvik/annotation/Throws;\n"
            "        value = {\n"
        )
        for fixture in (unclosed_method, truncated_eof):
            with self.subTest(truncated=fixture is truncated_eof):
                with tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    for rel, content in (
                        (HELPER_REL, build_helper_smali()),
                        (START_REL, build_start_user_smali(True)),
                        (ENROLL_REL, fixture),
                        (REMOVAL_REL, build_removal_smali(True)),
                    ):
                        p = root / rel
                        p.parent.mkdir(parents=True, exist_ok=True)
                        p.write_text(content, encoding="utf-8", newline="\n")

                    res = self.run_patcher(root)
                    self.assertEqual(0, res.returncode, res.stderr)
                    self.assertEqual("", res.stdout)
                    self.assertIn("unexpected FaceEnrollClient.onEnrollmentFrame frame", res.stderr)
                    self.assertEqual(fixture, (root / ENROLL_REL).read_text(encoding="utf-8"))

    def test_fails_closed_when_on_enrollment_frame_has_fewer_than_two_locals(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            orig = build_enroll_smali(acq_patched=True, frame_patched=False, frame_locals=1)
            for rel, content in (
                (HELPER_REL, build_helper_smali()),
                (START_REL, build_start_user_smali(True)),
                (ENROLL_REL, orig),
                (REMOVAL_REL, build_removal_smali(True)),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual("", res.stdout)
            self.assertIn("unexpected FaceEnrollClient.onEnrollmentFrame frame", res.stderr)
            self.assertEqual(orig, (root / ENROLL_REL).read_text(encoding="utf-8"))

    def test_leaves_tree_alone_when_oneos_guest_fp_is_absent(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            orig = build_enroll_smali(False, False)
            for rel, content in (
                (START_REL, build_start_user_smali(False)),
                (ENROLL_REL, orig),
            ):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8", newline="\n")

            res = self.run_patcher(root)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual("", res.stdout)
            self.assertIn("left alone", res.stderr)
            self.assertEqual(orig, (root / ENROLL_REL).read_text(encoding="utf-8"))


    def test_high_locals_null_session_guard_and_stripped_comment_cleanup(self):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            (r / HELPER_REL).parent.mkdir(parents=True, exist_ok=True)
            (r / ENROLL_REL).parent.mkdir(parents=True, exist_ok=True)
            (r / HELPER_REL).write_text(build_helper_smali(), encoding="utf-8")
            (r / START_REL).parent.mkdir(parents=True, exist_ok=True)
            (r / START_REL).write_text(
                build_start_user_smali(False).replace("    .locals 2", "    .locals 18"),
                encoding="utf-8",
            )
            (r / ENROLL_REL).write_text(build_enroll_smali(True), encoding="utf-8")
            (r / REMOVAL_REL).parent.mkdir(parents=True, exist_ok=True)
            # Stripped-comment BiometricsRemoval log without real cleanup guard span must NOT be treated as wrapped
            non_stub = (
                ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceRemovalClient;\n"
                ".method public start()V\n"
                "    .locals 4\n"
                '    const-string v0, "BiometricsRemoval"\n'
                '    const-string v1, "ordinary removal log"\n'
                "    invoke-static {v0, v1}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;)I\n"
                "    return-void\n"
                ".end method\n"
            )
            (r / REMOVAL_REL).write_text(build_removal_smali(False), encoding="utf-8")
            res = self.run_patcher(r)
            self.assertEqual(0, res.returncode, res.stderr)
            out_start = (r / START_REL).read_text(encoding="utf-8")
            self.assertNotIn("invoke-virtual {p0}", out_start)
            self.assertIn("invoke-virtual/range {p0 .. p0}", out_start)
            self.assertIn("move-object/from16 v2, p0", out_start)
            import importlib.util
            spec = importlib.util.spec_from_file_location("gfc_t", ROOT / "switcher" / "patches" / "guest_fp_own_cleanup.py")
            gfc = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(gfc)
            lines = non_stub.splitlines()
            self.assertFalse(gfc._is_stripped_guard_span(lines, 0, len(lines) - 1, gfc.REMOVAL_MARK))
            cleanup_missing_clear = [
                "    iget-object v0, p0, Lcom/android/server/biometrics/sensors/InternalCleanupClient;->mUnknownHALTemplates:Ljava/util/ArrayList;",
                '    const-string v0, "BiometricsCleanup"',
                "    invoke-static {v0, v1}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;)I",
                "    invoke-interface {p1, p0, v2}, Lcom/android/server/biometrics/sensors/ClientMonitorCallback;->onClientFinished(Lcom/android/server/biometrics/sensors/BaseClientMonitor;Z)V",
                "    return-void",
            ]
            self.assertFalse(gfc._is_stripped_guard_span(cleanup_missing_clear, 0, len(cleanup_missing_clear) - 1, gfc.CLEANUP_MARK))

if __name__ == "__main__":
    unittest.main()
