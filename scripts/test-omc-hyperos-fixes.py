#!/usr/bin/env python3
"""Guards for #493 (OMC carrier popup) and #525 (HyperOS fingerprint props)."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SWITCH = (ROOT / 'switcher/assets/oneos_switch.sh').read_text()
PROPS = (ROOT / 'switcher/assets/guest_props.sh').read_text()


class OmcHyperosFixesTest(unittest.TestCase):
    def test_omc_agent_package_disabled_when_omc_setup_off(self):
        self.assertIn('ONEOS_GUEST_OMC_SETUP', SWITCH)
        self.assertIn('pm disable com.samsung.android.app.omcagent/com.samsung.android.app.omcagent.rna.ui.SUWActivity 2>/dev/null | grep -q disabled', SWITCH)
        self.assertIn('the OMC agent setup screen off (no carrier files for this SKU in the image)', SWITCH)
        self.assertIn('/system/bin/pm disable com.samsung.android.app.omcagent 2>/dev/null', SWITCH)
        self.assertIn('OMC agent package off (carrier switch popup)', SWITCH)

    def test_hyperos_fingerprint_vendor_overrides_empty_or_none(self):
        self.assertIn('echo "$k=goodix" >> "$NEW"', PROPS)
        self.assertIn("''|none)", PROPS)
        self.assertIn('$k=$hv overridden to goodix for the session', PROPS)
        self.assertIn('HyperOS hides fingerprint without a vendor', PROPS)
        self.assertIn('$ROOTFS/system/framework/miui-services.jar', PROPS)

    def test_hyperos_fod_props_override_wrong_host_values(self):
        self.assertIn('overridden to $want for the session (HyperOS fingerprint glyph)', PROPS)


if __name__ == '__main__':
    unittest.main()
