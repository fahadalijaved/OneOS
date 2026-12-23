#!/usr/bin/env python3
"""Regression tests for ColorOS guest_prepare.sh fixes (power profile, persist_log/stamp, face orphan quarantine)."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"


def slice_block(text: str, start: str, end: str) -> str:
    i = text.index(start)
    j = text.index(end, i + len(start))
    return text[i:j]


def find_posix_sh() -> str | None:
    return shutil.which("dash") or shutil.which("sh")


class ColorosLogFixesTest(unittest.TestCase):
    def setUp(self) -> None:
        self.sh = find_posix_sh()
        if not self.sh:
            self.skipTest("No POSIX sh available")
        self.gp = PREPARE_SH.read_text(encoding="utf-8")

    def test_power_profile_excluded_for_coloros_and_kept_for_aosp(self) -> None:
        block = slice_block(
            self.gp,
            'PIXEL_OVL_OEM=""\n',
            "\n# AOD brightness for a HyperOS guest",
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            for label, has_oplus, expect_present in [
                ("coloros", True, False),
                ("pixel_aosp", False, True),
            ]:
                with self.subTest(guest=label):
                    case_dir = r / label
                    stage = case_dir / "stage"
                    rootfs = case_dir / "rootfs"
                    sys_ext = rootfs / "system_ext"
                    (stage / "oem/overlay").mkdir(parents=True)
                    (stage / "OneOSPowerProfile.apk").write_bytes(b"apk")
                    (stage / "oem/overlay/OneOSPowerProfile.apk").write_bytes(b"stale")
                    (sys_ext / "priv-app/SystemUI").mkdir(parents=True)
                    (sys_ext / "priv-app/SystemUI/SystemUI.apk").write_bytes(b"sysui")
                    (rootfs / "system/framework").mkdir(parents=True)
                    if has_oplus:
                        (rootfs / "system/framework/oplus-services.jar").write_bytes(b"jar")
                    scr = (
                        f'STAGE="{stage.as_posix()}"\n'
                        f'ROOTFS="{rootfs.as_posix()}"\n'
                        f'GUEST_SYSTEM_EXT="{sys_ext.as_posix()}"\n'
                        'OEM_FILES=""\n'
                        + block
                    )
                    res = subprocess.run([self.sh, "-e"], input=scr, capture_output=True, text=True, check=True)
                    out_apk = stage / "oem/overlay/OneOSPowerProfile.apk"
                    self.assertEqual(expect_present, out_apk.exists(), res.stdout + res.stderr)
                    if expect_present:
                        self.assertEqual(b"apk", out_apk.read_bytes())

    def test_persist_log_stamp_created_for_coloros_and_refuses_symlinks(self) -> None:
        block = slice_block(
            self.gp,
            'if [ -e "$ROOTFS/system/framework/oplus-services.jar" ]; then\n'
            '    if [ ! -L "$STAGE/data/persist_log" ] && [ ! -L "$STAGE/data/persist_log/stamp" ]; then\n',
            '\necho "=== 5.6 $(date +%T) theme folders ==="',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            # 1. Normal ColorOS case creates data/persist_log/stamp
            stage = r / "ok/stage"
            rootfs = r / "ok/rootfs"
            (stage / "data").mkdir(parents=True)
            (rootfs / "system/framework").mkdir(parents=True)
            (rootfs / "system/framework/oplus-services.jar").write_bytes(b"jar")
            scr = (
                f'STAGE="{stage.as_posix()}"\n'
                f'ROOTFS="{rootfs.as_posix()}"\n'
                "BB=true\n"
                "chown() { :; }\n"
                "chmod() { :; }\n"
                + block
            )
            subprocess.run([self.sh, "-e"], input=scr, capture_output=True, text=True, check=True)
            self.assertTrue((stage / "data/persist_log/stamp").is_dir())

            # 2. Symlink persist_log is skipped without creating target stamp dir
            sym_stage = r / "sym/stage"
            sym_target = r / "sym/outside"
            sym_target.mkdir(parents=True)
            (sym_stage / "data").mkdir(parents=True)
            (sym_stage / "data/persist_log").symlink_to(sym_target)
            scr_sym = (
                f'STAGE="{sym_stage.as_posix()}"\n'
                f'ROOTFS="{rootfs.as_posix()}"\n'
                "BB=true\n"
                + block
            )
            subprocess.run([self.sh, "-e"], input=scr_sym, capture_output=True, text=True, check=True)
            self.assertFalse((sym_target / "stamp").exists())

            # 3. Non-ColorOS guest skips creation
            non_stage = r / "non/stage"
            non_rootfs = r / "non/rootfs"
            (non_stage / "data").mkdir(parents=True)
            (non_rootfs / "system/framework").mkdir(parents=True)
            scr_non = (
                f'STAGE="{non_stage.as_posix()}"\n'
                f'ROOTFS="{non_rootfs.as_posix()}"\n'
                "BB=true\n"
                + block
            )
            subprocess.run([self.sh, "-e"], input=scr_non, capture_output=True, text=True, check=True)
            self.assertFalse((non_stage / "data/persist_log").exists())

    def test_face_orphan_quarantine_mtime_and_surfaceflinger_exclusion(self) -> None:
        block = slice_block(
            self.gp,
            '        FXML="$STAGE/data/system/users/0/settings_face.xml"\n',
            "\n    fi\n"
            '    echo "Guest biometrics: the guest enrols its own fingerprints',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            # Case A: older orphan 1tmpl.dat is quarantined, newer/matching 2tmpl.dat stays, surfaceflinger is never killed
            case_a = r / "older"
            stage_a = case_a / "stage"
            fdir_a = case_a / "facedata"
            bio_a = case_a / "bio"
            (stage_a / "data/system/users/0").mkdir(parents=True)
            fdir_a.mkdir(parents=True)
            fxml_a = stage_a / "data/system/users/0/settings_face.xml"
            fxml_a.write_text('<faces>\n    <face faceId="2" name="Face 1" deviceId="1" />\n</faces>\n', encoding="utf-8")
            t1_a = fdir_a / "1tmpl.dat"
            t2_a = fdir_a / "2tmpl.dat"
            t1_a.write_bytes(b"old-orphan")
            t2_a.write_bytes(b"enrolled")
            os.utime(t1_a, (1000, 1000))
            os.utime(fxml_a, (2000, 2000))
            os.utime(t2_a, (2000, 2000))

            killed_a = case_a / "killed.txt"
            scr_a = (
                f'STAGE="{stage_a.as_posix()}"\n'
                f'FDIR_OVR="{fdir_a.as_posix()}"\n'
                f'BIO_KEEP="{bio_a.as_posix()}"\n'
                'BIO_IMG="coloros17"\n'
                "BIO_MOVED=0\n"
                "getprop() {\n"
                "  printf '%s\\n' "
                "'[init.svc_debug_pid.sec-biometrics-face-aidl]: [1711]' "
                "'[init.svc_debug_pid.surfaceflinger]: [11097]' "
                "'[init.svc_debug_pid.vendor.fingerprint-default]: [1793]'\n"
                "}\n"
                f'kill() {{ echo "$1" >> "{killed_a.as_posix()}"; }}\n'
                + block.replace("FDIR=/data/vendor_de/90/facedata", 'FDIR="$FDIR_OVR"')
            )
            res_a = subprocess.run([self.sh, "-e"], input=scr_a, capture_output=True, text=True, check=True)
            self.assertFalse(t1_a.exists(), res_a.stdout + res_a.stderr)
            self.assertTrue(t2_a.exists())
            orphans = list((bio_a / "orphans").glob("coloros17-*-1.tmpl.dat"))
            self.assertEqual(1, len(orphans))
            killed_pids = killed_a.read_text(encoding="utf-8").splitlines()
            self.assertIn("1711", killed_pids)
            self.assertIn("1793", killed_pids)
            self.assertNotIn("11097", killed_pids)

            # Case B: newer 1tmpl.dat than settings_face.xml is kept (active Teegris template)
            case_b = r / "newer"
            stage_b = case_b / "stage"
            fdir_b = case_b / "facedata"
            bio_b = case_b / "bio"
            (stage_b / "data/system/users/0").mkdir(parents=True)
            fdir_b.mkdir(parents=True)
            fxml_b = stage_b / "data/system/users/0/settings_face.xml"
            fxml_b.write_text('<faces>\n    <face faceId="2" name="Face 1" deviceId="1" />\n</faces>\n', encoding="utf-8")
            t1_b = fdir_b / "1tmpl.dat"
            t2_b = fdir_b / "2tmpl.dat"
            t1_b.write_bytes(b"active-teegris")
            t2_b.write_bytes(b"stale-listed")
            os.utime(fxml_b, (2000, 2000))
            os.utime(t2_b, (2000, 2000))
            os.utime(t1_b, (3000, 3000))

            killed_b = case_b / "killed.txt"
            scr_b = (
                f'STAGE="{stage_b.as_posix()}"\n'
                f'FDIR_OVR="{fdir_b.as_posix()}"\n'
                f'BIO_KEEP="{bio_b.as_posix()}"\n'
                'BIO_IMG="coloros17"\n'
                "BIO_MOVED=0\n"
                "getprop() { :; }\n"
                f'kill() {{ echo "$1" >> "{killed_b.as_posix()}"; }}\n'
                + block.replace("FDIR=/data/vendor_de/90/facedata", 'FDIR="$FDIR_OVR"')
            )
            subprocess.run([self.sh, "-e"], input=scr_b, capture_output=True, text=True, check=True)
            self.assertTrue(t1_b.exists())
            self.assertTrue(t2_b.exists())
            self.assertFalse((bio_b / "orphans").exists())
            self.assertFalse(killed_b.exists())


if __name__ == "__main__":
    unittest.main()
