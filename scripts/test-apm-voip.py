#!/usr/bin/env python3
"""apm_voip (guest_prepare.sh): the VoIP ports on the guest's audio policy copy, checked the way Android's
APM::Serializer reads them: every route's sink and each comma-separated source must name a port of its module.

0.5.79 test 2 (Noah, S24 Ultra, Pixel 18, fd474297): on the 7.0-format copy the sources came out as
"mmap_no_irq_out voip_rx"; the serializer refused the file ("no source found with name ...", -22) and
audioserver ran on its built-in default: every call on the loudspeaker, no voip port, the echo stayed.

ONEOS_APM_VOIP_REAL=<audio_policy_configuration.xml> also runs it on a real vendor file (e.g. the S24 Ultra's,
pulled with asgard-rs).
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()


def between(text, start, end):
    return start + text.split(start, 1)[1].split(end, 1)[0]


FUNCS = (between(PREPARE, 'apm_format() {\n', '\n}\n') + '\n}\n' +
         between(PREPARE, 'apm_voip() {\n', '\n    return 0\n}\n') + '\n    return 0\n}\n')
FUNCS = FUNCS.replace('/vendor/etc/', '$V/etc/')

SKU = '''<?xml version="1.0" encoding="UTF-8"?>
<audioPolicyConfiguration version="7.0">
  <modules><module name="primary" halVersion="3.0"><mixPorts>
    <mixPort name="voip_rx" role="source" flags="AUDIO_OUTPUT_FLAG_VOIP_RX"/>
    <mixPort name="voip_tx" role="sink" flags="AUDIO_INPUT_FLAG_VOIP_TX"/>
  </mixPorts></module></modules>
</audioPolicyConfiguration>
'''


def policy(version):
    sp = ' ' if version.startswith('7') else ','
    prof_out = (f'<profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="44100{sp}48000" '
                f'channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>')
    prof_in = ('<profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="48000" '
               'channelMasks="AUDIO_CHANNEL_IN_MONO"/>')
    return f'''<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<audioPolicyConfiguration version="{version}" xmlns:xi="http://www.w3.org/2001/XInclude">
    <modules>
        <module name="primary" halVersion="3.0">
            <attachedDevices><item>Earpiece</item><item>Speaker</item><item>Built-In Mic</item><item>Built-In Back Mic</item></attachedDevices>
            <defaultOutputDevice>Speaker</defaultOutputDevice>
            <mixPorts>
                <mixPort name="primary-out" role="source" flags="AUDIO_OUTPUT_FLAG_PRIMARY">{prof_out}</mixPort>
                <mixPort name="mmap_no_irq_out" role="source" flags="AUDIO_OUTPUT_FLAG_DIRECT AUDIO_OUTPUT_FLAG_MMAP_NOIRQ">{prof_out}</mixPort>
                <mixPort name="primary-in" role="sink">{prof_in}</mixPort>
            </mixPorts>
            <devicePorts>
                <devicePort tagName="Earpiece" type="AUDIO_DEVICE_OUT_EARPIECE" role="sink">{prof_out}</devicePort>
                <devicePort tagName="Speaker" type="AUDIO_DEVICE_OUT_SPEAKER" role="sink">{prof_out}</devicePort>
                <devicePort tagName="Wired Headset" type="AUDIO_DEVICE_OUT_WIRED_HEADSET" role="sink">{prof_out}</devicePort>
                <devicePort tagName="BT SCO" type="AUDIO_DEVICE_OUT_BLUETOOTH_SCO" role="sink"/>
                <devicePort tagName="Built-In Mic" type="AUDIO_DEVICE_IN_BUILTIN_MIC" role="source">{prof_in}</devicePort>
                <devicePort tagName="Built-In Back Mic" type="AUDIO_DEVICE_IN_BACK_MIC" role="source">{prof_in}</devicePort>
            </devicePorts>
            <routes>
                <route type="mix" sink="Earpiece" sources="primary-out,mmap_no_irq_out"/>
                <route type="mix" sink="Speaker"
                       sources="primary-out,
                                mmap_no_irq_out"/>
                <route type="mix" sink="Wired Headset" sources="primary-out"/>
                <route type="mix" sink="BT SCO" sources="primary-out"/>
                <route type="mix" sink="primary-in" sources="Built-In Mic,Built-In Back Mic"/>
            </routes>
        </module>
    </modules>
</audioPolicyConfiguration>
'''


def serializer_errors(xml_text):
    """What APM::Serializer would refuse: a route sink or source that is no port of its module."""
    errs = []
    root = ET.fromstring(xml_text.encode())
    for mod in root.iter('module'):
        names = {p.get('name') for p in mod.iter('mixPort')} | {p.get('tagName') for p in mod.iter('devicePort')}
        for r in mod.iter('route'):
            if r.get('sink') not in names:
                errs.append(f'no sink {r.get("sink")!r}')
            for src in r.get('sources', '').split(','):
                if src.strip() not in names:
                    errs.append(f'no source found with name {src.strip()!r}')
    return errs


def run_voip(xml_text, env=None):
    with tempfile.TemporaryDirectory() as td:
        t = Path(td)
        (t / 'v/etc/audio/sku_pineapple_qssi').mkdir(parents=True)
        (t / 'v/etc/audio/sku_pineapple_qssi/audio_policy_configuration.xml').write_text(SKU)
        copy = t / 'copy.xml'
        copy.write_text(xml_text)
        script = (f'V="{t}/v"\nBB=\ngetprop() {{ [ "$1" = ro.soc.manufacturer ] && echo QTI; return 0; }}\n'
                  + FUNCS.replace('$BB ', '') + f'\napm_voip "{copy}"\necho "VOIP=$APM_VOIP"\n')
        res = subprocess.run(['busybox', 'sh', '-ec', script], capture_output=True, text=True,
                             env={**os.environ, **(env or {})})
        if res.returncode != 0:
            raise AssertionError(res.stderr)
        return copy.read_text(), res.stdout


class ApmVoip(unittest.TestCase):
    def check(self, version):
        out, said = run_voip(policy(version))
        self.assertIn('VoIP ports (voip_rx, voip_tx) added', said)
        self.assertEqual([], serializer_errors(out))
        root = ET.fromstring(out.encode())
        routes = {r.get('sink'): [s.strip() for s in r.get('sources').split(',')] for r in root.iter('route')}
        for sink in ('Earpiece', 'Speaker', 'Wired Headset', 'BT SCO'):
            self.assertIn('voip_rx', routes[sink], sink)
        self.assertEqual(['Built-In Mic', 'Built-In Back Mic'], routes['voip_tx'])
        rates = {p.get('name'): p.find('profile').get('samplingRates') for p in root.iter('mixPort')}
        sep = ' ' if version.startswith('7') else ','
        self.assertEqual(sep.join(['8000', '16000', '32000', '48000']), rates['voip_rx'])
        return out

    def test_70_format_sources_stay_comma_lists(self):
        out = self.check('7.0')
        self.assertNotIn('mmap_no_irq_out voip_rx', out)

    def test_10_format(self):
        self.check('1.0')

    def test_off_switch_leaves_the_copy(self):
        text = policy('7.0')
        out, said = run_voip(text, {'ONEOS_GUEST_APM_VOIP': '0'})
        self.assertEqual(text, out)
        self.assertNotIn('added', said)

    @unittest.skipUnless(os.environ.get('ONEOS_APM_VOIP_REAL'), 'ONEOS_APM_VOIP_REAL not set')
    def test_real_vendor_file(self):
        out, said = run_voip(Path(os.environ['ONEOS_APM_VOIP_REAL']).read_text())
        print(said.strip())
        self.assertEqual([], serializer_errors(out))


if __name__ == '__main__':
    unittest.main()
