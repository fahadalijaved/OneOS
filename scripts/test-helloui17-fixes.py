#!/usr/bin/env python3
"""Unit tests for Motorola Hello UI 17 (helloui17-wukong) patches and adaptive guards."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / "switcher/assets/guest_prepare.sh").read_text()
PROPS = (ROOT / "switcher/assets/guest_props.sh").read_text()
SWITCH = (ROOT / "switcher/assets/oneos_switch.sh").read_text()
MAKE_OVL = (ROOT / "scripts/make-overlays.sh").read_text()


class HelloUi17FixesTest(unittest.TestCase):
    def test_shell_guards_present(self):
        # 1. Samsung IMS farm-bind fallback without overlayfs
        self.assertIn("sec_ims_farm_bind", PREPARE)
        # 2. Adaptive side-fingerprint sensor position parsing (3-field Samsung sysfs) without falsely marking optical LHBM
        self.assertIn("n == 2 || n == 3", PREPARE)
        self.assertIn('UINDISP=1; UXYR=${UXYR#in }', PREPARE)
        self.assertIn('[ "$UINDISP" = 1 ]', PREPARE)
        self.assertIn("*ultrasonic*|*side*|*powerkey*|*capacitive*|*rear*", PREPARE)
        # 3. Blur client composition cache re-enable
        self.assertIn("debug.sf.disable_client_composition_cache", PROPS)
        # 4. Side-FP excluded from persist.oneos.fp_bright
        self.assertIn("*ultrasonic*|*side*|*powerkey*|*capacitive*", PROPS)
        # 5. Dual-SIM default_network override + self-heal
        self.assertIn("ONEOS_GUEST_DUAL_SIM_NET", PROPS)
        self.assertIn("set-allowed-network-types-for-users", SWITCH)
        # 6. Native 120 Hz SF duration guard
        self.assertIn("ONEOS_GUEST_MOTO_SF_LOW_LATENCY", PROPS)
        # 7. Moto About Phone SoC + camera props & host_cameras probe
        self.assertIn("ro.product.soc.mkt_name", PROPS)
        self.assertIn("ro.oneos.about.camera_rear", PROPS)
        self.assertIn("host_cameras", SWITCH)
        # 8. Adaptive cover status bar cutout alignment & refresh rate 0 Hz fix
        self.assertIn("OneOSMotoCutout", SWITCH)
        self.assertIn("OneOSMotoSBPad", SWITCH)
        self.assertIn("OneOSPeakRefresh", SWITCH)
        # 9. workloadclassifier auto-disable for SettingsMoto
        self.assertIn("SettingsMoto/SettingsMoto.apk", SWITCH)
        # 10. make-overlays wires both moto_settings.py and moto_systemui.py
        self.assertIn("moto_settings.py", MAKE_OVL)
        self.assertIn("moto_systemui.py", MAKE_OVL)

    def test_moto_live_content_height_same_basic_block(self):
        vm = "Lcom/motorola/systemui/notification/livecontent/ui/viewmodel/LiveContentHeadlineViewModel;"
        sample = f""".class public final Lcom/motorola/systemui/notification/livecontent/ui/viewmodel/LiveContentHeadlineViewModel$special$$inlined$map$1$2;
.super Ljava/lang/Object;

.method public final emit(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;
    .locals 8

    iget-object p0, p0, {vm}->context:Landroid/content/Context;

    goto :cond_1

    :cond_1
    iget-object v4, v0, {vm}->context:Landroid/content/Context;

    invoke-virtual {{v4}}, Landroid/content/Context;->getResources()Landroid/content/res/Resources;

    move-result-object v4

    const/4 v5, 0x0

    invoke-static {{v4, v5}}, Lcom/android/internal/policy/SystemBarUtils;->getStatusBarHeight(Landroid/content/res/Resources;Landroid/view/DisplayCutout;)I

    move-result v4

    return-object p1
.end method
"""
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "smali_classes3/com/motorola/systemui/notification/livecontent/ui/viewmodel/LiveContentHeadlineViewModel$special$$inlined$map$1$2.smali"
            p.parent.mkdir(parents=True)
            p.write_text(sample)
            res = subprocess.run(
                [sys.executable, str(ROOT / "switcher/patches/moto_live_content_height.py"), td],
                capture_output=True, text=True,
            )
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual("smali_classes3", res.stdout.strip())
            out = p.read_text()
            self.assertIn(f"iget-object v4, v0, {vm}->context:Landroid/content/Context;", out)
            self.assertIn("SystemBarUtils;->getStatusBarHeight(Landroid/content/Context;)I", out)
            self.assertNotIn("getStatusBarHeight(Landroid/content/res/Resources;Landroid/view/DisplayCutout;)I", out)

    def test_moto_about_hardware_relocates_to_sparsest_dir(self):
        cam = """.class public Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController;
.super Lcom/android/settings/core/BasePreferenceController;

# virtual methods
.method public getSummary()Ljava/lang/String;
    .locals 14
    const-string v0, ""
    return-object v0
.end method
"""
        disp = """.class public Lcom/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController;
.super Lcom/android/settings/core/BasePreferenceController;

# virtual methods
.method public getSummary()Ljava/lang/CharSequence;
    .locals 7
    const-string v0, ""
    return-object v0
.end method
"""
        with tempfile.TemporaryDirectory() as td:
            d2 = Path(td) / "smali_classes2/com/motorola/settings/deviceinfo/hardwareinfo"
            d4 = Path(td) / "smali_classes4"
            d2.mkdir(parents=True)
            d4.mkdir(parents=True)
            (d2 / "HardwareCameraPreferenceController.smali").write_text(cam)
            (d2 / "HardwareDisplayPreferenceController.smali").write_text(disp)
            # Make smali_classes2 larger than smali_classes4
            (Path(td) / "smali_classes2/Dummy.smali").write_text(".class LDummy;")
            res = subprocess.run(
                [sys.executable, str(ROOT / "switcher/patches/moto_about_hardware.py"), td],
                capture_output=True, text=True,
            )
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertEqual(["smali_classes2", "smali_classes4"], res.stdout.split())
            self.assertFalse((d2 / "HardwareCameraPreferenceController.smali").exists())
            self.assertFalse((d2 / "HardwareDisplayPreferenceController.smali").exists())
            self.assertIn("ro.oneos.about.camera_front", (d4 / "com/motorola/settings/deviceinfo/hardwareinfo/HardwareCameraPreferenceController.smali").read_text())
            self.assertIn("moto_about_hardware.py", (d4 / "com/motorola/settings/deviceinfo/hardwareinfo/HardwareDisplayPreferenceController.smali").read_text())


if __name__ == "__main__":
    unittest.main()
