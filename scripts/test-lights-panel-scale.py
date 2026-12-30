#!/usr/bin/env python3
"""Lights-HAL panels use One UI's 1.0 brightness scale in OPPO's framework (#530).

On MediaTek/Exynos Galaxy A panels with no composer brightness support,
SurfaceFlinger drives the lights HAL (1.0 = node 255). Scaling OPPO's
getBacklightFromBrightness from One UI's brightnessMaximum left the slider top
at ~0.70; lights-HAL models must use the lights path's 1.0 scale.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PROPS = (ROOT / 'switcher/assets/guest_props.sh').read_text()
START = "    bm=$(grep 'DisplayDeviceInfo{'"
END = '    if [ "${ONEOS_GUEST_SAUPWK:-1}" = 1 ]; then'
BLOCK = PROPS[PROPS.index(START):PROPS.index(END, PROPS.index(START))]


class LightsPanelScaleTest(unittest.TestCase):
    def run_block(self, model='SM-A245', bm='1.894', usc=None, env=None, profile='a24'):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            (stage / 'rootfs/system/framework').mkdir(parents=True)
            (stage / 'rootfs/system/framework/oplus-services.jar').write_text('jar')
            (stage / 'display_modes_host.log').write_text(
                f'DisplayDeviceInfo{{uniqueId="local:0", brightnessMaximum {bm}, brightnessMinimum 0.0}}\n')
            if usc is not None:
                (stage / 'data').mkdir()
                (stage / 'data/oneos_bl_usc').write_text(usc + '\n')
            new = r / 'new.txt'
            new.write_text('')
            prelude = (
                f'STAGE="{stage}"\nNEW="{new}"\nONEOS_PROFILE="{profile}"\n'
                f'getprop() {{ [ "$1" = ro.product.model ] && echo "{model}"; return 0; }}\n'
            )
            e = {**os.environ, **(env or {})}
            res = subprocess.run(['sh', '-ec', prelude + BLOCK], env=e, check=True,
                                 capture_output=True, text=True)
            scale = [l.split('=', 1)[1] for l in new.read_text().splitlines()
                     if l.startswith('ro.oneos.panel_scale_milli=')]
            return res.stdout, int(scale[0])

    def test_a24_lights_hal_gets_full_one_ui_scale(self):
        out, sc = self.run_block()
        self.assertEqual(5298, sc)
        self.assertIn('panel brightness scale 5298/1000', out)

    def test_composer_panel_keeps_brightness_maximum_scale(self):
        out, sc = self.run_block(model='SM-A366B', bm='3.4', profile='a36')
        self.assertNotEqual(5298, sc)
        self.assertIn('panel brightness scale', out)

    def test_bl_usc_override_wins_over_model(self):
        _, sc = self.run_block(model='SM-A366B', bm='3.4', usc='false', profile='a36')
        self.assertEqual(5298, sc)
        _, sc2 = self.run_block(model='SM-A245', bm='1.894', usc='true', profile='a24')
        self.assertEqual(3581, sc2)


if __name__ == '__main__':
    unittest.main()
