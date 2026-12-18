#!/usr/bin/env python3
"""A17-on-A16 host netd starts with One UI's SDK, not the guest's (#523)."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
START = (ROOT / 'switcher/assets/guest_start.sh').read_text()


class A17NetdSdkTest(unittest.TestCase):
    def test_host_version_props_are_saved_and_restored_around_netd_restart(self):
        self.assertIn('oneos_host_version_props', START)
        self.assertIn('oneos_guest_version_props', START)
        self.assertIn('One UI\'s version props for the host netd start', START)
        self.assertIn('guest\'s version props restored after netd started', START)
        self.assertLess(
            START.index('One UI\'s version props for the host netd start'),
            START.index('setprop ctl.restart netd'))
        self.assertLess(
            START.index('setprop ctl.restart netd'),
            START.index('guest\'s version props restored after netd started'))


if __name__ == '__main__':
    unittest.main()
