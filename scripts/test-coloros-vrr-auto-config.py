#!/usr/bin/env python3
"""Tests for discrete 60/120 Hz Auto-select refresh_rate_config.xml remapping in guest_prepare.sh."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import json
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"

SAMPLE_CONFIG_XML = """\
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<refresh_rate_config version="20260918">
  <config defaultRateId="1-1-2-3" maxrefreshsettings="3" />
  <item package="com.example.auto90" rateId="1-1-2-3" />
  <item package="com.example.both90" rateId="1-2-2-1" />
  <item package="com.example.low60" rateId="2-1-2-3" />
  <item package="com.example.high144" rateId="4-1-2-4" />
  <item package="com.example.floatwin" rateId="3-1-2-3" floatWinRateId="1" />
  <item package="com.android.launcher" rateId="3-1-2-3" />
  <item package="com.android.settings" rateId="3-1-2-3" />
  <item package="com.oplus.wirelesssettings" rateId="3-1-2-3" />
</refresh_rate_config>
"""

DUMP_DISCRETE_60_120 = """\
DisplayDeviceInfo{"Built-in Screen": uniqueId="local:0", 1080 x 2340, modeId 2, renderFrameRate 60.0, frameRateCategoryRate FrameRateCategoryRate {normal=60.0, high=90.0}, supportedModes [{id=1, width=1080, height=2340, fps=120.00001, vsyncRate=120.00001, alternativeRefreshRates=[60.000004], supportedHdrTypes=[2, 3, 4]}, {id=2, width=1080, height=2340, fps=60.000004, vsyncRate=60.000004, alternativeRefreshRates=[120.00001], supportedHdrTypes=[2, 3, 4]}]}
  mBaseDisplayInfo=DisplayInfo{"Built-in", supportedModes=[]}
"""

DUMP_MODEREG_60_120 = """\
  DisplayDeviceInfo{frameRateCategoryRate FrameRateCategoryRate {normal=60.0, high=90.0}}
  DisplayModeRecord{mMode={id=1, parentModeId=-1, sfModeId=0, width=1080, height=2340, fps=120.00001, alternativeRefreshRates=[60.0], supportedHdrTypes=[2, 3, 4]}}
  DisplayModeRecord{mMode={id=2, parentModeId=-1, sfModeId=1, width=1080, height=2340, fps=60.0, alternativeRefreshRates=[120.00001], supportedHdrTypes=[2, 3, 4]}}
"""

DUMP_LTPO_60_90_120 = """\
  supportedModes [{id=1, fps=120.0}, {id=2, fps=90.00001}, {id=3, fps=60.0}]
"""

DUMP_144_60_120 = """\
  supportedModes [{id=1, fps=144.0}, {id=2, fps=120.0}, {id=3, fps=60.0}]
"""

DUMP_60_ONLY = """\
  frameRateCategoryRate FrameRateCategoryRate {normal=60.0, high=90.0}
  supportedModes [{id=1, fps=60.0}]
"""


def find_posix_sh() -> str | None:
    sh = shutil.which("sh")
    if sh:
        return sh
    if os.name == "nt":
        git_sh = Path(r"C:\Program Files\Git\bin\sh.exe")
        if git_sh.exists():
            return str(git_sh)
    return None


def extract_remap_block() -> str:
    gp = PREPARE_SH.read_text(encoding="utf-8")
    start = gp.index("# Discrete 60/120 Hz panel Auto-select fix")
    end = gp.index('echo "=== 5.4 $(date +%T) VRR config ==="', start)
    return gp[start:end]


class ColorosVrrAutoConfigTests(unittest.TestCase):
    def run_block(
        self,
        display_dump: str | None,
        extra_env: dict[str, str] | None = None,
        stale_xml: bool = False,
    ) -> tuple[str | None, str]:
        sh_exe = find_posix_sh()
        if not sh_exe:
            self.skipTest("No POSIX sh available")
        block = extract_remap_block()
        with tempfile.TemporaryDirectory() as td:
            stage = Path(td)
            (stage / "data/system").mkdir(parents=True)
            (stage / "rootfs/my_product/etc").mkdir(parents=True)
            (stage / "rootfs/my_product/etc/refresh_rate_config.xml").write_text(SAMPLE_CONFIG_XML, encoding="utf-8")
            if display_dump is not None:
                (stage / "display_host.txt").write_text(display_dump, encoding="utf-8")
            dst = stage / "data/system/refresh_rate_config.xml"
            if stale_xml:
                dst.write_text("<stale/>", encoding="utf-8")

            env_lines = [
                f'STAGE="{stage.as_posix()}"',
                f'ROOTFS="{(stage / "rootfs").as_posix()}"',
                "BB=true",
                "chown() { :; }; chcon() { :; }",
            ]
            for k, v in (extra_env or {}).items():
                env_lines.append(f'{k}="{v}"')
            res = subprocess.run(
                [sh_exe, "-e", "-s"],
                input="\n".join(env_lines) + "\n" + block,
                capture_output=True,
                text=True,
                check=True,
            )
            return (dst.read_text(encoding="utf-8") if dst.exists() else None), res.stdout

    def test_discrete_60_120_remaps_auto_to_0_and_high_to_3_while_preserving_standard(self):
        out_xml, stdout = self.run_block(DUMP_DISCRETE_60_120)
        self.assertIsNotNone(out_xml)
        self.assertIn("remapped Auto->dynamic(0) and High 90Hz->120Hz", stdout)
        self.assertIn("cap144=1", stdout)

        root = ET.fromstring(out_xml)
        self.assertEqual("20991231", root.attrib["version"])
        self.assertEqual("0-1-2-3", root.find("config").attrib["defaultRateId"])
        by_pkg = {item.attrib["package"]: item.attrib for item in root.findall("item")}
        self.assertEqual("0-1-2-3", by_pkg["com.example.auto90"]["rateId"])
        self.assertEqual("0-2-2-3", by_pkg["com.example.both90"]["rateId"])
        self.assertEqual("2-1-2-3", by_pkg["com.example.low60"]["rateId"])
        self.assertEqual("0-1-2-3", by_pkg["com.example.high144"]["rateId"])
        self.assertEqual("3-1-2-3", by_pkg["com.example.floatwin"]["rateId"])
        self.assertEqual("3", by_pkg["com.example.floatwin"]["floatWinRateId"])
        self.assertEqual("0-1-2-3", by_pkg["com.android.launcher"]["rateId"])
        self.assertEqual("0-1-2-3", by_pkg["com.android.settings"]["rateId"])
        self.assertEqual("0-1-2-3", by_pkg["com.oplus.wirelesssettings"]["rateId"])

    def test_display_mode_record_multiline_detected(self):
        out_xml, _ = self.run_block(DUMP_MODEREG_60_120)
        self.assertIsNotNone(out_xml)
        root = ET.fromstring(out_xml)
        self.assertEqual("0-1-2-3", root.find("config").attrib["defaultRateId"])

    def test_90hz_capable_panel_skips_remap_and_cleans_stale_file(self):
        out_xml, stdout = self.run_block(DUMP_LTPO_60_90_120, stale_xml=True)
        self.assertIsNone(out_xml)
        self.assertEqual("", stdout.strip())

    def test_144hz_panel_without_90hz_remaps_90_but_preserves_144(self):
        out_xml, stdout = self.run_block(DUMP_144_60_120)
        self.assertIsNotNone(out_xml)
        self.assertIn("cap144=0", stdout)
        root = ET.fromstring(out_xml)
        by_pkg = {item.attrib["package"]: item.attrib for item in root.findall("item")}
        self.assertEqual("0-1-2-3", by_pkg["com.example.auto90"]["rateId"])
        self.assertEqual("0-2-2-3", by_pkg["com.example.both90"]["rateId"])
        self.assertEqual("4-1-2-4", by_pkg["com.example.high144"]["rateId"])

    def test_60hz_only_missing_dump_and_opt_out(self):
        self.assertIsNone(self.run_block(DUMP_60_ONLY, stale_xml=True)[0])
        self.assertIsNone(self.run_block(None, stale_xml=True)[0])
        self.assertIsNone(
            self.run_block(DUMP_DISCRETE_60_120, extra_env={"ONEOS_GUEST_REFRESH_CONFIG_REMAP": "0"}, stale_xml=True)[0]
        )


    def test_vrr_oti_nested_arrays_malformed_json_and_display_host_external_filter(self):
        sh_exe = shutil.which("dash") or shutil.which("sh")
        if not sh_exe:
            self.skipTest("no POSIX sh")
        prep = PREPARE_SH.read_text(encoding="utf-8")
        # 1. Nested array + malformed JSON validation
        s0 = prep.index('if [ -f "$VRRCFG" ] && { [ "$VRR_OTI_OFF" = 1 ]')
        s1 = prep.index('unexpected oplus_vrr_config.json)"\n    fi\nfi', s0) + len('unexpected oplus_vrr_config.json)"\n    fi\nfi')
        vrr_blk = prep[s0:s1]
        with tempfile.TemporaryDirectory() as td:
            tp = Path(td)
            vi = tp / "in.json"
            vo = tp / "out.json"
            vi.write_text('{"version": 1, "hw_nit_lower_limit": [1, [2, 3]], "touch_idle": true}\n', encoding="utf-8")
            scr = f"VRRCFG={vi}\nVRRDATA={vo}\nVRR_OTI_OFF=0\nVRR_OTI_AUTO=1\nVRR_SR_CAP=0\nBB=\n{vrr_blk}\n"
            subprocess.run([sh_exe, "-e"], input=scr, check=True, capture_output=True, text=True)
            parsed = json.loads(vo.read_text(encoding="utf-8"))
            self.assertTrue(parsed["darkmode_enable"])
            self.assertEqual([], parsed["hw_nit_lower_limit"])
            vo.unlink()
            vi.write_text('{"version": 1, "broken": [1, 2\n', encoding="utf-8")
            res_bad = subprocess.run([sh_exe, "-e"], input=scr, check=True, capture_output=True, text=True)
            self.assertFalse(vo.exists())
            self.assertIn("WARNING: guest VRR config not staged", res_bad.stdout)
        # 2. EXTERNAL/VIRTUAL display ignored in OPLUS_RR_RATES
        dump = (
            'DisplayDeviceInfo{"HDMI", type EXTERNAL, supportedModes=[{id=1, fps=90.0}]}\n'
            'DisplayDeviceInfo{"Virtual", type VIRTUAL, supportedModes=[{id=2, fps=75.0}]}\n'
            'DisplayDeviceInfo{"Built-in Screen", uniqueId="local:0", type INTERNAL, supportedModes=[{id=3, fps=120.0}, {id=4, fps=60.0}]}\n'
        )
        r = self.run_block(dump)
        self.assertIsNotNone(r[0])

    def test_vrr_debug_overlay_disabled_multiline_singleline_and_opt_out(self):
        sh_exe = shutil.which("dash") or shutil.which("sh")
        if not sh_exe:
            self.skipTest("no POSIX sh")
        prep = PREPARE_SH.read_text(encoding="utf-8")
        s0 = prep.index('if [ -f "$VRRCFG" ] && { [ "$VRR_OTI_OFF" = 1 ]')
        s1 = prep.index('unexpected oplus_vrr_config.json)"\n    fi\nfi', s0) + len('unexpected oplus_vrr_config.json)"\n    fi\nfi')
        vrr_blk = prep[s0:s1]
        cases = [
            (
                "multiline",
                '[\n  {"version": 1},\n  {\n    "debug_overlay": [\n      "1",\n      "1",\n      "170",\n      "-1"\n    ]\n  }\n]\n',
                None,
                ["0", "0", "170", "-1"],
            ),
            (
                "singleline",
                '[{"version": 1}, {"debug_overlay": ["1", "1", "170"]}]\n',
                None,
                ["0", "0", "170"],
            ),
            (
                "opt_out",
                '[{"version": 1}, {"debug_overlay": ["1", "1", "170"]}]\n',
                "0",
                ["1", "1", "170"],
            ),
        ]
        with tempfile.TemporaryDirectory() as td:
            tp = Path(td)
            for name, payload, opt, expected in cases:
                with self.subTest(case=name):
                    vi = tp / f"{name}_in.json"
                    vo = tp / f"{name}_out.json"
                    vi.write_text(payload, encoding="utf-8")
                    env_line = "" if opt is None else f"ONEOS_GUEST_VRR_REAL_FPS={opt}\n"
                    scr = f"{env_line}VRRCFG={vi}\nVRRDATA={vo}\nVRR_OTI_OFF=0\nVRR_OTI_AUTO=1\nVRR_SR_CAP=0\nBB=\n{vrr_blk}\n"
                    subprocess.run([sh_exe, "-e"], input=scr, check=True, capture_output=True, text=True)
                    parsed = json.loads(vo.read_text(encoding="utf-8"))
                    self.assertEqual(expected, parsed[1]["debug_overlay"])

if __name__ == "__main__":
    unittest.main()
