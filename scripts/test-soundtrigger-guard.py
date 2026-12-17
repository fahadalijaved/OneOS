#!/usr/bin/env python3
"""Tests for skipping hardware SoundTrigger HAL while preserving voice assistant / Gemini."""
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[1]
PROPS = (ROOT / 'switcher/assets/guest_props.sh').read_text()
START = (ROOT / 'switcher/assets/guest_start.sh').read_text()

DUMP_FAKE_ONLY = """##Service-Wide logs:
Service Events
  12-17 18:48:10:238 LIST_MODULE [client= "com.google.android.as"] () -> [ {Id: 0, Implementor: android, Version: 1} ]
=========================================
Module 0
Properties{implementor: android, description: AOSP fake STHAL, version: 1, supportedModelArch: injection}
=========================================
"""

DUMP_NO_MODULES = """##Service-Wide logs:
Service Events
"""

DUMP_QCOM_ATTACHED = """##Service-Wide logs:
Service Events
=========================================
Module 0
Properties{implementor: QUALCOMM Technologies, Inc, description: Sound Trigger HAL, version: 259}
=========================================
Module 1
Properties{implementor: android, description: AOSP fake STHAL, version: 1, supportedModelArch: injection}
=========================================
"""


def extract_sthal_check():
    start = START.index('            if [ "${STHAL_WAIT:-0}" = 1 ] &&')
    end = START.index('            # 0.5.51 (S24 Ultra Snapdragon', start)
    return START[start:end]


class SoundTriggerGuardTest(unittest.TestCase):
    def test_guest_props_sets_mock_hal_sentinel_by_default(self):
        self.assertIn('key=debug.soundtrigger_middleware.use_mock_hal', PROPS)
        self.assertIn('ONEOS_GUEST_HOTWORD_KEEP:-0', PROPS)
        self.assertIn('echo "$key=99" >> "$NEW"', PROPS)

    def run_check(self, dump_text: str):
        snippet = extract_sthal_check().replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/service', 'mock_service'
        ).replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys', 'mock_dumpsys'
        ).replace(
            '/data/oneos_hotword_off.log', '/dev/null'
        )
        script = f"""
STHAL_WAIT=1
KALAMA_HW=0
HW_CALLED=0
hotword_off() {{ HW_CALLED=1; }}
mock_service() {{ echo "Service soundtrigger_middleware: found"; }}
mock_dumpsys() {{ cat <<'EOF'
{dump_text}
EOF
}}
{snippet}
echo "RESULT STHAL_WAIT=$STHAL_WAIT KALAMA_HW=$KALAMA_HW HW_CALLED=$HW_CALLED"
"""
        res = subprocess.run(['sh', '-c', script], capture_output=True, text=True)
        self.assertEqual(0, res.returncode, res.stderr)
        return res.stdout

    def test_fake_sthal_only_preserves_assistant_and_gemini(self):
        out = self.run_check(DUMP_FAKE_ONLY)
        self.assertIn('RESULT STHAL_WAIT=0 KALAMA_HW=0 HW_CALLED=0', out)
        self.assertIn('hardware SoundTrigger HAL skipped', out)

    def test_zero_modules_preserves_assistant_and_gemini(self):
        out = self.run_check(DUMP_NO_MODULES)
        self.assertIn('RESULT STHAL_WAIT=0 KALAMA_HW=0 HW_CALLED=0', out)

    def test_hardware_module_still_attached_falls_back_to_hotword_off(self):
        out = self.run_check(DUMP_QCOM_ATTACHED)
        self.assertIn('RESULT STHAL_WAIT=0 KALAMA_HW=1 HW_CALLED=1', out)
        self.assertIn('voice wake-up off (fallback)', out)


if __name__ == '__main__':
    unittest.main()
