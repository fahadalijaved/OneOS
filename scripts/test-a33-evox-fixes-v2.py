#!/usr/bin/env python3
"""A33 Evolution X v2 fixes: IMS farm-bind, displayconfig farm, Bluetooth
fallback regex, refresh overlay guard, BL_LIGHTS logging, audio policy
odm/SKU copy, probe v2, preflight warnings, locked auto-switch.

Static checks plus simulated runs of the guard decisions. No phone.
Run: python3 scripts/test-a33-evox-fixes-v2.py
"""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
START = (ROOT / "switcher/assets/guest_start.sh").read_text()
PREPARE = (ROOT / "switcher/assets/guest_prepare.sh").read_text()
SWITCH = (ROOT / "switcher/assets/oneos_switch.sh").read_text()
COMMANDS = (ROOT / "app-android/app/src/main/assets/probe/commands.list").read_text()


def run_sh(script, env=None):
    return subprocess.run(["sh", "-c", script], capture_output=True, text=True,
                          timeout=30, env=env)


class ImsFarmBind(unittest.TestCase):
    def guard_block(self):
        start = PREPARE.index("SECIMS_FARM_OK=0")
        end = PREPARE.index("\nfi\n", start) + 4
        return PREPARE[start:end]

    def decide(self, image, a17, nt):
        with tempfile.TemporaryDirectory() as td:
            stage = pathlib.Path(td)
            (stage / ".oneos_stage").write_text('{\n  "image": "%s",\n}\n' % image)
            script = (
                'STAGE=%s; A17_ON_A16=%s; NT_A16=%s\n' % (td, a17, nt)
                + self.guard_block()
                + 'echo $SECIMS_FARM_OK\n'
            )
            r = run_sh(script)
            self.assertEqual(0, r.returncode, r.stderr)
            return r.stdout.strip()

    def test_evox_a17_on_a16_gets_farm_bind(self):
        self.assertEqual("1", self.decide("evox17-garnet", 1, 0))

    def test_other_aosp_a17_on_a16_gets_farm_bind(self):
        for image in ("pixelos17-onyx", "lineage24-infiniti", "infinityx41-findx9u"):
            self.assertEqual("1", self.decide(image, 1, 0), image)

    def test_nothing_keeps_farm_bind(self):
        self.assertEqual("1", self.decide("nothingos5-asteroids", 1, 1))

    def test_non_aosp_and_non_a17_stay_off(self):
        self.assertEqual("0", self.decide("coloros17-findx9u-in-1105", 1, 0))
        self.assertEqual("0", self.decide("evox17-garnet", 0, 0))
        self.assertEqual("0", self.decide("oneui95-s948b", 1, 0))

    def test_both_call_sites_use_the_guard(self):
        self.assertIn("[ $SEC_IMS = 1 ] && [ $SECIMS_FARM_OK = 1 ]", PREPARE)
        self.assertIn("[ $SECIMS_FARM_OK = 1 ] && [ $SEC_IMS = 1 ] && [ $SECIMS_BOUND = 0 ]", PREPARE)
        self.assertNotIn("[ $NT_A16 = 1 ] && [ $SEC_IMS = 1 ]", PREPARE)
        # No merge_up is enabled by this: it stays opt-in.
        self.assertIn('[ "${ONEOS_MERGE_UP:-0}" = 1 ]', PREPARE)

    def test_ims_off_is_a_warning_with_the_consequence(self):
        self.assertIn("WARNING: Samsung IMS in the guest: off", PREPARE)
        self.assertIn("no VoLTE and no IMS SMS", PREPARE)


class DisplayConfigFarm(unittest.TestCase):
    def test_farm_fallback_when_folder_missing(self):
        self.assertIn('farm_dir "$PETC" "$STAGE/product_etc_farm" displayconfig/', PREPARE)
        self.assertIn('[ ! -e "$PETC/displayconfig" ] && [ ! -L "$PETC/displayconfig" ]', PREPARE)
        self.assertIn('$BB mount --bind "$DOV/up/displayconfig" "$PETC/displayconfig"', PREPARE)

    def test_generated_files_required(self):
        self.assertIn('ls "$DOV/up/displayconfig/"display_port_*.xml', PREPARE)


class BluetoothFallbackRegex(unittest.TestCase):
    def test_fallback_accepts_plural_factory(self):
        self.assertIn(
            "grep -rqs -E 'ISehBluetoothAudioProviders?Factory|IBluetoothAudioProviderFactory'",
            PREPARE,
        )
        # The fallback refusal no longer names only the singular factory.
        self.assertNotIn(
            "grep -rqs -E 'ISehBluetoothAudioProviderFactory|IBluetoothAudioProviderFactory' /vendor/etc/vintf/; then\n        APM_NOTE=\"no A2DP outputs added (no AIDL",
            PREPARE,
        )

    def test_hidl_distinction_kept_for_the_marker(self):
        # guest_bt_sw=module only when there is no AIDL factory and the
        # plural HIDL one exists: that test must stay singular.
        self.assertIn(
            "! $BB grep -rqs -E 'ISehBluetoothAudioProviderFactory|IBluetoothAudioProviderFactory' /vendor/etc/vintf/ &&",
            PREPARE,
        )


class RefreshOverlayGuard(unittest.TestCase):
    def guard_block(self):
        start = PREPARE.index("REFRESH_HOST_MAX=$(")
        end = PREPARE.index('rm -f "$STAGE/oem/overlay/OneOSDefaultRefresh.apk"', start)
        return PREPARE[start:end]

    def decide(self, profile_model, display_host, force="0"):
        with tempfile.TemporaryDirectory() as td:
            stage = pathlib.Path(td)
            (stage / "display_host.txt").write_text(display_host)
            script = (
                'STAGE=%s; ONEOS_PROFILE=%s; ONEOS_GUEST_DM_REFRESH_FORCE120=%s\n'
                'getprop() { echo %s; }\n' % (td, profile_model[0], force, profile_model[1])
                + self.guard_block()
                + 'echo "$REFRESH_OVERLAY_OK $REFRESH_HOST_MAX"\n'
            )
            r = run_sh(script)
            self.assertEqual(0, r.returncode, r.stderr)
            return r.stdout.strip()

    def test_a33_90hz_skips_120_overlay(self):
        self.assertEqual("0 90", self.decide(("a33", "SM-A336E"),
                                             "mode fps=60.0 fps=90.0\n"))

    def test_a33_without_dump_still_skips(self):
        self.assertEqual("0", self.decide(("a33", "SM-A336E"), "").split()[0])

    def test_120hz_panel_keeps_overlay(self):
        self.assertEqual("1 120", self.decide(("a36", "SM-A366B"),
                                              "mode fps=60.0 fps=120.00001\n"))

    def test_force120_overrides(self):
        self.assertEqual("1 90", self.decide(("a33", "SM-A336E"),
                                             "mode fps=90.0\n", force="1"))


class BlLightsLogging(unittest.TestCase):
    def test_source_is_logged_and_a33_listed(self):
        self.assertIn('echo "Brightness scale: BL_LIGHTS=$BL_LIGHTS ($BL_WHY)"', PREPARE)
        self.assertIn("oneos_bl_usc=false", PREPARE)
        model_list = PREPARE.split("SM-A155*")[1].split(")")[0]
        self.assertIn("SM-A336", model_list)  # proven on SM-A336E, 2026-12-25


class AudioPolicyFirstFile(unittest.TestCase):
    def test_odm_sku_copy_and_bind(self):
        self.assertIn("GAPM_SRC=${GAPM_FIRST:-$GAPM}", PREPARE)
        self.assertIn('apm_copy "$GAPM_SRC"', PREPARE)
        self.assertIn('$BB mount --bind "$GAPM_OV/audio_policy_configuration.xml" "$ROOTFS$GAPM_FIRST"', PREPARE)
        self.assertNotIn("left alone\"\n    elif mount", PREPARE)

    def test_fail_closed_on_non_plain_first_file(self):
        self.assertIn("GAPM_FIRST_BAD", PREPARE)
        self.assertIn('[ -f "$ROOTFS$f" ] && [ ! -L "$ROOTFS$f" ]', PREPARE)


class ProbeV2(unittest.TestCase):
    def test_new_entries_present(self):
        for entry in ("display.usc", "sensor.list", "fp.feature",
                      "audio.policy_ls", "nfc.apex", "ims.files"):
            self.assertIn(entry, COMMANDS)

    def test_read_only_shape(self):
        code = "\n".join(ln for ln in COMMANDS.splitlines()
                         if not ln.lstrip().startswith("#"))
        for bad in ("setprop", "service call", "logcat", "dumpsys sensorservice",
                    "dumpsys nfc", "dumpsys telephony"):
            self.assertNotIn(bad, code)
        self.assertIn("useSurfaceControl", COMMANDS)
        self.assertIn("/apex/com.android.nfcservices", COMMANDS)
        self.assertIn("floating_feature", COMMANDS)


class PreflightAndGuardsLog(unittest.TestCase):
    def test_guards_summary_logged(self):
        self.assertIn('echo "Guards summary:$GUARDS_SUM"', PREPARE)
        block = PREPARE.split('echo "Guards summary:')[0].rsplit("GUARDS_SUM=\"\"", 1)[1]
        for word in ("secims", "guest_fp_own_hidl", "framework_patched_oneui8.jar"):
            self.assertIn(word, block)

    def test_preflight_warnings_and_extreme_refusal(self):
        self.assertIn("preflight: battery", SWITCH)
        self.assertIn("battery under 40%", SWITCH)
        self.assertIn('refuse "battery ${PF_CAP}% and not charging', SWITCH)
        self.assertIn("ONEOS_PREFLIGHT_POWER=0 overrides", SWITCH)
        self.assertIn("locksettings get-disabled", SWITCH)
        self.assertIn("free space on /data", SWITCH)

    def test_guest_root_audit_earlier_warns_only(self):
        self.assertIn('"$STAGE/guest_root" --host-audit', SWITCH)
        self.assertIn("guest root host audit answers (read-only)", SWITCH)

    def test_autoswitch_locked(self):
        self.assertIn("auto-switch is locked until manual switch", SWITCH)
        self.assertNotIn("BOOT_COMPLETED", SWITCH)


class BlurAndBrightnessSessionFixes(unittest.TestCase):
    def test_evox_systemui_pinned_against_oom(self):
        self.assertIn("oom_score_adj", SWITCH)
        self.assertIn("Evolution X SystemUI pinned against OOM kill", SWITCH)

    def test_evox_nfc_crash_loop_disabled_on_a33(self):
        self.assertIn("pm disable com.android.nfc", SWITCH)

    def test_evox_window_blur_forced_off(self):
        self.assertIn("disable_window_blurs 1", SWITCH)
        self.assertIn("Evolution X dialog blur crashes system_server", SWITCH)
        self.assertIn("! grep -q evox $STAGE/.oneos_stage", SWITCH)


if __name__ == "__main__":
    unittest.main(verbosity=2)
