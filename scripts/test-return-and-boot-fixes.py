#!/usr/bin/env python3
"""Regression tests for #485 and #501.

#485: an in-place return must become a reboot when a root module has bound an
APK over an app in the host's /data/app (PowerManager rescans inconsistent
mounts otherwise).
#501: a first boot whose panel node is dim (not zero) gets a visible boot floor
until the activator finishes, and a booting system_server gets a grace period
before the black-screen auto-return fires.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
RETURN = (ROOT / 'switcher/assets/return_to_oneui.sh').read_text()
GUEST_START = (ROOT / 'switcher/assets/guest_start.sh').read_text()
SWITCH = (ROOT / 'switcher/assets/oneos_switch.sh').read_text()

APP_START = '# 0.5.77 (S25 HyperOS 4, issue #485):'
APP_END = '# Samsung\'s touch booster as One UI had it'
APP_BLOCK = RETURN[RETURN.index(APP_START):RETURN.index(APP_END, RETURN.index(APP_START))]


class ReturnAppBindTest(unittest.TestCase):
    def run_guard(self, mountinfo):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            mi = r / 'mountinfo'
            mi.write_text(mountinfo)
            block = APP_BLOCK.replace('/proc/1/mountinfo', str(mi))
            script = f'MODE=inplace\n{block}\necho "MODE=$MODE"\n'
            res = subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
            return res.stdout

    def test_plain_data_app_stays_inplace(self):
        out = self.run_guard(
            '1 1 0:1 / /data rw - f2fs /dev/block/sda rw\n'
            '2 1 0:1 / /data/app rw - f2fs /dev/block/sda rw\n'
        )
        self.assertNotIn('rebooting instead', out)
        self.assertIn('MODE=inplace', out)

    def test_bind_over_app_apk_forces_reboot(self):
        out = self.run_guard(
            '1 1 0:1 / /data rw - f2fs /dev/block/sda rw\n'
            '2 1 8:1 /morphe/base.apk /data/app/~~abc/com.app-xyz/base.apk rw - ext4 /dev/block/loop9 rw\n'
        )
        self.assertIn('bind mount over host /data/app: /data/app/~~abc/com.app-xyz/base.apk', out)
        self.assertIn('MODE=reboot', out)


class FirstBootBlackScreenTest(unittest.TestCase):
    def test_boot_panel_floor_is_not_zero_only(self):
        self.assertIn('BOOTBL=$((BLMAX / 5))', GUEST_START)
        self.assertIn('-lt $BOOTBL', GUEST_START)
        self.assertIn('actual_brightness', GUEST_START)

    def test_booting_system_server_gets_black_screen_grace(self):
        self.assertIn('ss=0', SWITCH)
        self.assertIn('pidof system_server >/dev/null; then ss=\\$((ss + 10))', SWITCH)
        self.assertIn('{ [ \\$ss = 0 ] || [ \\$ss -ge 120 ]; }', SWITCH)


if __name__ == '__main__':
    unittest.main()
