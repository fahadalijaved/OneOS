#!/usr/bin/env python3
"""QTI AIDL SM6475 hosts get a software A2DP session (#517).

On the Galaxy A36/A27 Samsung's QTI PAL has no Bluetooth provider session for
the hardware-offload A2DP session (session type 2, ret -19); guest_prepare.sh
marks guest_bt_sw so guest_props.sh turns offload off in the guest Bluetooth
stack, while other QTI SoCs (S25/S25+) keep their working offload path.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()
PROPS = (ROOT / 'switcher/assets/guest_props.sh').read_text()

START = '# Qualcomm AIDL hosts on SM6475 (Galaxy A36/A27, issue #517):'
END = '\n# ims-ext-common.jar with a 60 s'
BLOCK = PREPARE[PREPARE.index(START):PREPARE.index(END, PREPARE.index(START))]


class QtiAidlA2dpTest(unittest.TestCase):
    def run_prep(self, soc='QTI', model='SM6475', bt_svc=True, bt_offload='0', marker=None):
        with tempfile.TemporaryDirectory() as td:
            stage = Path(td) / 'stage'
            stage.mkdir()
            if marker is not None:
                (stage / 'guest_bt_sw').write_text(marker)
            script = (
                f'STAGE="{stage}"\n'
                f'ONEOS_GUEST_BT_OFFLOAD="{bt_offload}"\n'
                f'getprop() {{ [ "$1" = ro.soc.manufacturer ] && echo "{soc}"; '
                f'[ "$1" = ro.soc.model ] && echo "{model}"; return 0; }}\n'
                f'service() {{ if [ "{1 if bt_svc else 0}" = 1 ]; then echo "Service $2: found"; '
                'else echo "Service $2: not found"; fi; }\n'
                'bb() { case "$1" in timeout) shift 2; "$@" ;; grep) shift; grep "$@" ;; esac; }\n'
                'BB=bb\n'
                + BLOCK
            )
            res = subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
            f = stage / 'guest_bt_sw'
            return res.stdout, f.read_text().strip() if f.exists() else None

    def test_sm6475_qti_with_bluetooth_module_gets_software_marker(self):
        out, marker = self.run_prep()
        self.assertEqual('qti_aidl', marker)
        self.assertIn('QTI AIDL SM6475 -> software A2DP', out)

    def test_other_qtis_and_gates_keep_marker_unset(self):
        for label, kwargs in [
            ('s25', {'model': 'SM8750'}),
            ('exynos', {'soc': 'Samsung', 'model': 's5e8855'}),
            ('no_bt_module', {'bt_svc': False}),
            ('opt_out', {'bt_offload': '1'}),
        ]:
            with self.subTest(skip=label):
                out, marker = self.run_prep(**kwargs)
                self.assertIsNone(marker)
                self.assertEqual('', out)

    def test_guest_props_disables_offload_without_exynos_props(self):
        start = '    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ -f "$STAGE/guest_bt_sw" ]; then\n'
        end = '\n    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$GUEST_OPLUS" = 0 ]; then'
        block = PROPS[PROPS.index(start):PROPS.index(end, PROPS.index(start))]
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            stage.mkdir()
            (stage / 'guest_bt_sw').write_text('qti_aidl\n')
            store = r / 'props'
            store.mkdir()
            (store / 'persist.bluetooth.a2dp_offload.disabled').write_text('false')
            (store / 'ro.bluetooth.a2dp_offload.supported').write_text('true')
            host = r / 'host.txt'
            host.write_text('persist.bluetooth.a2dp_offload.disabled\nro.bluetooth.a2dp_offload.supported\n')
            new = r / 'new.txt'
            new.write_text('ro.bluetooth.a2dp_offload.supported=true\npersist.bluetooth.a2dp_offload.cap=sbc-aac\n')
            ovr = r / 'ovr.txt'
            ovr.write_text('')
            rp = r / 'rp'
            rp.write_text('#!/bin/sh\n[ "$1" = -n ] || exit 2\nprintf "%s" "$3" > "$PROPS/$2"\n')
            rp.chmod(0o755)
            prelude = (
                f'export PROPS="{store}"\nSTAGE="{stage}"\nHOST="{host}"\nNEW="{new}"\nOVR="{ovr}"\nRP="{rp}"\n'
                'getprop() { [ -f "$PROPS/$1" ] && cat "$PROPS/$1"; return 0; }\n'
            )
            res = subprocess.run(['sh', '-ec', prelude + block], check=True, capture_output=True, text=True)
            self.assertEqual('true', (store / 'persist.bluetooth.a2dp_offload.disabled').read_text())
            self.assertEqual('true', (store / 'ro.bluetooth.a2dp_offload.supported').read_text())
            self.assertIn('persist.bluetooth.a2dp_offload.disabled=false', ovr.read_text().splitlines())
            self.assertNotIn('ro.bluetooth.a2dp_offload.supported=true', ovr.read_text().splitlines())
            self.assertIn('ro.bluetooth.a2dp_offload.supported=true', new.read_text().splitlines())
            self.assertIn('persist.bluetooth.a2dp_offload.cap=sbc-aac', new.read_text().splitlines())
            self.assertNotIn('Exynos AIDL', res.stdout)


if __name__ == '__main__':
    unittest.main()
