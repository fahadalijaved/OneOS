#!/usr/bin/env python3
"""Tests for Galaxy S22 Wave 3 ColorOS 17 AI, Media, Display & Perf optimizations on OneOS v0.5.60:
- ADSP_LIBRARY_PATH export in guest_start.sh and /data/oneos_genv.sh (Qualcomm DSP hosts only)
- Hardware video encoder priority extended to Qualcomm c2.qti.(avc|hevc).encoder hosts
- ColorOS 17 blur/animation/gaussian tiers (scaled with ALV 1/2 vs 3/4) and SF display power
  timer generalized from coloros17-findn6 to all coloros17-* images
- Snapdragon SM8450+ ro.product.oplus.cpuinfo exposure in guest_props.sh and non-duplicate
  entries in oneos_config_processor.xml
- OPPO AI runtime tuning: aiboost_xnn_cache directory + odm/etc/public.libraries.txt
  (libaiboost.so) + vendor/etc/public.libraries.txt (libOpenCL.so / libcdsprpc.so)
- Lightweight selective hot-path ART dexopt (ONEOS_GUEST_HOT_DEXOPT:-1) in app_storage_loop.sh
"""
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
GUEST_PREPARE = ROOT / 'switcher/assets/guest_prepare.sh'
GUEST_START = ROOT / 'switcher/assets/guest_start.sh'
GUEST_PROPS = ROOT / 'switcher/assets/guest_props.sh'


class Wave3ColorOs17AiMediaTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.gp = GUEST_PREPARE.read_text()
        cls.gs = GUEST_START.read_text()
        cls.pr = GUEST_PROPS.read_text()

    def test_shell_syntax_all_modified_scripts(self):
        for p in (GUEST_PREPARE, GUEST_START, GUEST_PROPS):
            r = subprocess.run(['sh', '-n', str(p)], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, f'{p.name}: {r.stderr}')

    def test_adsp_library_path_export_and_genv(self):
        self.assertIn('ONEOS_GUEST_ADSP_PATH:-1', self.gs)
        self.assertIn('[ -d /vendor/lib/rfsa/adsp ] || [ -d /vendor/dsp/cdsp ]', self.gs)
        self.assertIn('export ADSP_LIBRARY_PATH="$ONEOS_ADSP_PATH"', self.gs)
        self.assertIn('export ADSP_LIBRARY_PATH="%s"', self.gs)
        # Ensure oneos_genv.sh still ends with exec "$@"
        self.assertIn('printf \'exec "$@"\\n\' >> /data/oneos_genv.sh', self.gs)

    def test_qti_hardware_video_encoder_priority(self):
        self.assertIn('name="c2\\.(exynos|qti)\\.(h264|avc|hevc|h265)\\.encoder"', self.gs)
        # Live awk check on a Qualcomm S22-like media_codecs_performance.xml
        sample_xml = '<MediaCodecs>\n  <Encoders>\n    <MediaCodec name="c2.qti.avc.encoder" type="video/avc" />\n  </Encoders>\n</MediaCodecs>\n'
        vadd = (
            '    <MediaCodec name="c2.android.avc.encoder" type="video/avc" update="true" rank="4096" />\\n'
            '    <MediaCodec name="c2.android.hevc.encoder" type="video/hevc" update="true" rank="4096" />\\n'
        )
        awk_prog = '{ l[NR] = $0 } /<\\/MediaCodecs>/ { last = NR } END { for (i = 1; i <= NR; i++) { if (i == last) printf "  <Encoders>\\n%s  </Encoders>\\n", add; print l[i] } }'
        r = subprocess.run(['awk', '-v', f'add={vadd}', awk_prog], input=sample_xml, capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertIn('c2.android.avc.encoder" type="video/avc" update="true" rank="4096"', r.stdout)
        self.assertIn('c2.android.hevc.encoder" type="video/hevc" update="true" rank="4096"', r.stdout)
        self.assertTrue(r.stdout.strip().endswith('</MediaCodecs>'))

    def test_coloros17_props_generalized_and_alv_scaled(self):
        self.assertIn('if grep -q \'"image": "coloros17-\' "$STAGE/.oneos_stage"; then', self.pr)
        self.assertIn('if [ -n "$PTV" ] && grep -q \'"image": "coloros17-\' "$STAGE/.oneos_stage"; then', self.pr)
        self.assertIn('3|4) _cos_anim_kvs="ro.launcher.blur.appLaunch=0 ro.oplus.animationlevel=2 ro.oplus.gaussianlevel=1" ;;', self.pr)
        self.assertIn('*)   _cos_anim_kvs="ro.launcher.blur.appLaunch=1 ro.oplus.animationlevel=3 ro.oplus.gaussianlevel=3" ;;', self.pr)
        # Verify stage matching works for both Find N6 and Find X9 Ultra IN
        with tempfile.TemporaryDirectory() as td:
            for img in ('coloros17-findn6', 'coloros17-findx9u-in-1105'):
                st = Path(td) / f'{img}.json'
                st.write_text(f'{{\n  "image": "{img}"\n}}\n')
                r = subprocess.run(['grep', '-q', '"image": "coloros17-', str(st)])
                self.assertEqual(0, r.returncode, f'{img} should match coloros17-')
            other = Path(td) / 'oneui95.json'
            other.write_text('{\n  "image": "oneui95-s948b"\n}\n')
            r2 = subprocess.run(['grep', '-q', '"image": "coloros17-', str(other)])
            self.assertNotEqual(0, r2.returncode)

    def test_snapdragon_cpuinfo_and_processor_xml(self):
        self.assertIn('SM8450|SM8475|SM8550|SM8650|SM8750', self.pr)
        self.assertIn('sm8450|sm8475|sm8550|sm8650|sm8750', self.pr)
        self.assertIn('model_name="SM8450"', self.gp)
        self.assertIn('Qualcomm Snapdragon 8 Gen 1', self.gp)
        # Non-duplicate guard ensures XML is clean even when ColorOS already includes SM8450
        self.assertIn('grep -q \'model_name="SM8450"\' "$PCFG" || echo', self.gp)

    def test_oppo_ai_xnn_cache_and_public_libraries(self):
        self.assertIn('aiboost_xnn_cache', self.gp)
        self.assertIn('chmod 1777 "$STAGE/data/local/tmp/aiboost_xnn_cache"', self.gp)
        self.assertIn('ONEOS_GUEST_ODM_AI_PUBLIBS:-1', self.gp)
        self.assertIn('OPL="$ROOTFS/odm/etc/public.libraries.txt"', self.gp)
        self.assertIn('VPL="$ROOTFS/vendor/etc/public.libraries.txt"', self.gp)
        self.assertIn('for vlib in libOpenCL.so libcdsprpc.so; do', self.gp)
        self.assertIn('if type unfarm_dir >/dev/null 2>&1; then', self.gp)

    def test_selective_hot_path_dexopt(self):
        self.assertIn('ONEOS_GUEST_HOT_DEXOPT:-1', self.gp)
        self.assertIn('oneos_hot_dexopt.disable', self.gp)
        self.assertIn('if [ $up -eq 9 ] && [ ! -f /data/oneos_dexopt.enable ] && [ ! -f /data/oneos_hot_dexopt.disable ]; then', self.gp)
        self.assertIn('/data/oneos_hot_dexopt.done', self.gp)
        for pkg in (
            'com.android.systemui',
            'com.oplus.launcher',
            'com.coloros.gallery3d',
            'com.sec.android.app.camera',
            'com.android.settings',
            'com.oplus.aiunit',
            'com.oplus.battery',
        ):
            self.assertIn(pkg, self.gp)
        # Verify the embedded app_storage_loop.sh itself passes sh -n
        m = re.search(r"cat > \"\$STAGE/data/local/tmp/app_storage_loop\.sh\" <<'APPLOOP'\n(.*?)\nAPPLOOP\n", self.gp, re.S)
        self.assertIsNotNone(m, 'app_storage_loop.sh heredoc not found')
        with tempfile.NamedTemporaryFile('w', suffix='.sh', delete=False) as tf:
            tf.write(m.group(1) + '\n')
            tpath = Path(tf.name)
        try:
            r = subprocess.run(['sh', '-n', str(tpath)], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
        finally:
            tpath.unlink(missing_ok=True)


if __name__ == '__main__':
    unittest.main()
