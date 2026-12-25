#!/usr/bin/env python3
"""A33 Evolution X fixes: battery/lcd single owner, AOSP steady relax, probe entries.

Static checks plus a simulated run of the generated steady script. No phone.
Run: python3 scripts/test-a33-evox-fixes.py
"""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SWITCH = (ROOT / "switcher/assets/oneos_switch.sh").read_text()
GUEST_START = (ROOT / "switcher/assets/guest_start.sh").read_text()
COMMANDS = (ROOT / "app-android/app/src/main/assets/probe/commands.list").read_text()
PROPS = (ROOT / "switcher/assets/guest_props.sh").read_text()


class LcdSingleOwner(unittest.TestCase):
    def test_guest_reader_owns_lcd_for_non_oneui(self):
        self.assertIn("CHARGE_BRIDGE_LCD=0", SWITCH)
        self.assertIn('grep -qE \'^  "image": "oneui\'', SWITCH)
        self.assertIn("${CHARGE_BRIDGE_LCD:-1} = 1", SWITCH)
        # The guest reader itself is unchanged and still AOD-aware.
        self.assertIn("power_screen_state", GUEST_START)
        self.assertIn("ONEOS_GUEST_LCD_STATE", GUEST_START)

    def test_bridge_keeps_siop(self):
        self.assertIn("BSIOP=/sys/class/power_supply/battery/siop_level", SWITCH)
        self.assertIn("echo \\$wsiop > \\$BSIOP", SWITCH)


class SteadyRelaxAosp(unittest.TestCase):
    def steady_script(self):
        start = SWITCH.index("cat > \"$STAGE/oneos_exynos_steady.sh\" <<'EXSTEADY'")
        body = SWITCH.index("\n", start) + 1
        end = SWITCH.index("\nEXSTEADY", body)
        return SWITCH[body:end] + "\n"

    def run_steady(self, image):
        with tempfile.TemporaryDirectory() as td:
            stage = pathlib.Path(td)
            node = stage / "uclamp_min"
            node.write_text("51\n")
            boot = pathlib.Path("/proc/sys/kernel/random/boot_id").read_text().strip()
            (stage / "exynos_perf.before").write_text(f"{node}\t0\n")
            (stage / "exynos_perf.boot").write_text(boot + "\n")
            (stage / ".oneos_stage").write_text('{\n  "image": "%s",\n}\n' % image)
            script = stage / "steady.sh"
            script.write_text(self.steady_script())
            bb = stage / "bb"
            bb.write_text("#!/bin/sh\nexec \"$@\"\n")
            bb.chmod(0o755)
            r = subprocess.run(
                ["sh", str(script), str(stage), str(bb)],
                capture_output=True, text=True, timeout=30,
            )
            return r, node.read_text().strip()

    def test_evox_relaxes_without_urcc(self):
        r, value = self.run_steady("evox17-garnet")
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertEqual("0", value)
        self.assertIn("relaxed boot floors", r.stdout)

    def test_coloros_still_needs_urcc(self):
        r, value = self.run_steady("coloros17-findx9u-in-1105")
        self.assertEqual("51", value)

    def test_caller_not_oplus_only(self):
        self.assertNotIn(
            'if [ $GUEST_OPLUS = 1 ] && [ -f \\"$STAGE/oneos_exynos_steady.sh\\" ]',
            SWITCH,
        )


class DisplayAndBluetooth(unittest.TestCase):
    def test_aosp_exynos_mali_skiagl(self):
        self.assertIn("REV=skiaglthreaded", PROPS)
        self.assertIn("libGLES_mali.so", PROPS)

    def test_hidl_bt_audio_software_marker(self):
        self.assertIn("ISehBluetoothAudioProvidersFactory", PROPS)
        self.assertIn("echo hidl > \"$STAGE/guest_bt_sw\"", PROPS)
        # marker written before the Exynos offload block reads it
        self.assertLess(PROPS.index("echo hidl"), PROPS.index("SAMCAP="))

    def test_refresh_fallback_90_a33(self):
        self.assertIn("a33:*|*:SM-A336*) GUEST_REFRESH=90.0", SWITCH)


class ProbeEntries(unittest.TestCase):
    def test_new_entries_present_and_read_only(self):
        for entry in ("hal.vintf", "power.supply", "power.thermal",
                      "power.cpufreq", "display.panel"):
            self.assertIn(entry, COMMANDS)
        for bad in ("setprop", "service call", "logcat"):
            code = "\n".join(
                ln for ln in COMMANDS.splitlines()
                if not ln.lstrip().startswith("#")
            )
            self.assertNotIn(bad, code)


if __name__ == "__main__":
    unittest.main(verbosity=2)
