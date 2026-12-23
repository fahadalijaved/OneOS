#!/usr/bin/env python3
"""Tests for selfie LCD flash compat shims, manifest, guest_prepare wiring, and Gradle tracking."""

import glob
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "switcher" / "assets"
MANIFEST = ASSETS / "samcam_flash_compat.txt"
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"
BUILD_KTS = ROOT / "app-android" / "app" / "build.gradle.kts"
LCD_FLASH_JAVA = ROOT / "switcher" / "overlays" / "samcam_flash_compat" / "OneOSLcdFlash.java"
GEN_SEM_PY = ROOT / "scripts" / "samsung-camera" / "gen_sem.py"
CHECK_DEX = ROOT / "scripts" / "check-dex.py"


class SamcamFlashCompatTest(unittest.TestCase):
    def test_manifest_jars_gradle_and_check_dex(self):
        self.assertTrue(MANIFEST.is_file(), f"Missing {MANIFEST}")
        self.assertEqual(0, LCD_FLASH_JAVA.read_bytes().count(b"\r\n"))
        self.assertEqual(0, MANIFEST.read_bytes().count(b"\r\n"))

        kts = BUILD_KTS.read_text(encoding="utf-8")
        self.assertIn('"samcam_flash_compat.txt"', kts)

        lines = [
            ln.strip()
            for ln in MANIFEST.read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        self.assertGreaterEqual(len(lines), 2)

        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.join(os.environ.get("LOCALAPPDATA", "/opt"), "Android", "Sdk")
        if not os.path.isdir(sdk):
            sdk = "/opt/android-sdk"
        dexdumps = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump*")))

        for ln in lines:
            full_sha, sid = ln.split()
            self.assertEqual(64, len(full_sha))
            self.assertEqual(full_sha[:12], sid)
            jar_name = f"OneOSCamFlashCompat-{sid}.jar"
            jar_path = ASSETS / jar_name
            self.assertTrue(jar_path.is_file(), f"Missing {jar_path}")
            self.assertIn(f'"{jar_name}"', kts)

            with zipfile.ZipFile(jar_path) as zf:
                info = zf.getinfo("classes.dex")
                self.assertEqual(zipfile.ZIP_STORED, info.compress_type)
                dex = zf.read(info)
                self.assertTrue(dex.startswith(b"dex\n039\x00"))

            if dexdumps:
                chk = subprocess.run(
                    ["python" if os.name == "nt" else "python3", str(CHECK_DEX), str(jar_path)],
                    env={**os.environ, "ANDROID_HOME": sdk},
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(0, chk.returncode, chk.stdout + chk.stderr)

                with tempfile.TemporaryDirectory() as td:
                    dp = Path(td) / "classes.dex"
                    dp.write_bytes(dex)
                    dd = subprocess.check_output([dexdumps[-1], "-d", str(dp)], text=True, errors="replace")
                defined = set(re.findall(r"Class descriptor\s+:\s+'(L[^']+?;)'", dd))
                self.assertIn("Loneos/semcompat/Sem;", defined)
                self.assertIn("Loneos/semcompat/OneOSLcdFlash;", defined)
                # Ensure no stray references into other internal Sem classes omitted from the jar
                sem_idx = dd.index("Class descriptor  : 'Loneos/semcompat/Sem;'")
                sem_end = dd.find("Class descriptor  :", sem_idx + 20)
                sem_txt = dd[sem_idx:sem_end if sem_end != -1 else len(dd)]
                for fn in (
                    "android_os_PowerManager__semSetLcdFlashModeEnabled",
                    "android_os_PowerManager__semSetAutoBrightnessLimit",
                    "android_hardware_display_DisplayManager__semSetBrightness",
                    "android_hardware_display_DisplayManager__semGetBrightness",
                ):
                    pos = sem_txt.index(fn)
                    blk = sem_txt[pos:].split("catches")[0]
                    self.assertIn("OneOSLcdFlash", blk, f"{fn} must delegate to OneOSLcdFlash")
                # Check all Loneos/semcompat/* or Lcom/samsung/android/view/* references are defined
                referenced = set(re.findall(r"L(?:oneos/semcompat|com/samsung/android/view)/[A-Za-z0-9_/$]+;", dd))
                missing = referenced - defined
                self.assertEqual(set(), missing, f"Unresolved internal class refs in {jar_name}: {missing}")

    def test_gen_sem_and_guest_prepare_flash_wiring(self):
        gen_src = GEN_SEM_PY.read_text(encoding="utf-8")
        for key in (
            "Landroid/os/PowerManager;->semSetLcdFlashModeEnabled",
            "Landroid/os/PowerManager;->semSetAutoBrightnessLimit",
            "Landroid/hardware/display/DisplayManager;->semSetBrightness",
            "Landroid/hardware/display/DisplayManager;->semGetBrightness",
        ):
            self.assertIn(key, gen_src)

        sh = PREPARE_SH.read_text(encoding="utf-8")
        self.assertIn("samcam_flash_compat.txt", sh)
        self.assertIn("OneOSCamFlashCompat-$fl_id.jar", sh)
        self.assertIn("oneos-camera-flash-compat.jar", sh)
        self.assertIn("oneos_camera_flash_compat", sh)
        self.assertIn("CONTROL_DISPLAY_BRIGHTNESS", sh)
        # No double dependency attributes anywhere
        self.assertNotIn("oneos_camera_oneui_compat,oneos_camera_flash_compat", sh)


if __name__ == "__main__":
    unittest.main()
