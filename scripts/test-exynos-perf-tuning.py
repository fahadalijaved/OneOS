#!/usr/bin/env python3
"""Exercise Exynos tuning, SurfaceFlinger durations, feature scan, and HAL stubs without a device."""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'

GUEST_PROPS = (ASSETS / 'guest_props.sh').read_text()
GUEST_PREPARE = (ASSETS / 'guest_prepare.sh').read_text()
ONEOS_SWITCH = (ASSETS / 'oneos_switch.sh').read_text()
RETURN_ONEUI = (ASSETS / 'return_to_oneui.sh').read_text()


def slice_block(text, start, end):
    assert start in text, f'missing start anchor: {start!r}'
    after = text.split(start, 1)[1]
    assert end in after, f'missing end anchor: {end!r}'
    return start + after.split(end, 1)[0]


SF_BLOCK = slice_block(
    GUEST_PROPS,
    '    if [ "${ONEOS_GUEST_SF_LOW_LATENCY:-1}" = 1 ] &&\n',
    '\n    if [ "${ONEOS_GUEST_SF_LATCH_UNSIGNALED:-1}" = 1 ] &&\n',
)

# Its own toggle, independent of ONEOS_GUEST_SF_LOW_LATENCY and of the panel's refresh rate.
SF_LATCH_BLOCK = slice_block(
    GUEST_PROPS,
    '    if [ "${ONEOS_GUEST_SF_LATCH_UNSIGNALED:-1}" = 1 ] &&\n',
    '\n    # 0.5.77 OriginOS',
)

STOCK_SCAN_BLOCK = slice_block(
    GUEST_PREPARE,
    '    if [ "${ONEOS_GUEST_STOCK_FEATURES:-1}" = 1 ]; then\n        SF=""\n',
    '\n    # Circle to Search',
)

HAL_STUB_BLOCK = slice_block(
    GUEST_PREPARE,
    'if [ "${ONEOS_GUEST_HAL_STUB_PATCH:-1}" = 1 ]; then\n    vintf_has()',
    '\n# Video thumbnail black-frame fix',
)

EXYNOS_PERF_BLOCK = slice_block(
    ONEOS_SWITCH,
    'if [ "${ONEOS_GUEST_EXYNOS_PERF:-1}" = 1 ]; then\n',
    '\n# Launch takeover inside isolated mount namespace',
)

EXYNOS_RESTORE_BLOCK = slice_block(
    RETURN_ONEUI,
    'if [ -f $S/exynos_perf.before ]; then\n',
    '\n# Every process still in the container\'s mount namespace',
)

DROP_NEW_BLOCK = slice_block(
    GUEST_PROPS,
    '    drop_new() {\n',
    '\n    GUEST_OPLUS=0',
)

ACTION_BUTTON_BLOCK = slice_block(
    GUEST_PROPS,
    '    if [ "$GUEST_OPLUS" = 1 ] && [ "${ONEOS_GUEST_OPLUS_ACTION_BUTTON:-0}" = 0 ]; then\n',
    '\n    echo "guest_props add: batch ',
)

OPLUS_PERF_PROPS_BLOCK = slice_block(
    GUEST_PROPS,
    '    if [ "$GUEST_OPLUS" = 1 ] && [ "${ONEOS_GUEST_OPLUS_PERF_PROPS:-1}" = 1 ]; then\n',
    '\n    # OPPO/OnePlus physical Action / Snap Key',
)

ASSERT_PANIC_BLOCK = slice_block(
    ONEOS_SWITCH,
    '# OneOS: persist.sys.assert.panic=true enables',
    '\n# An app that crashes three times',
)

LOG_TAGS_BLOCK = slice_block(
    ONEOS_SWITCH,
    'for t in CaptureStateTracker ',
    '\n# Wifi handover, recorded while One UI still runs.',
)

OS_INTRO_RAW = slice_block(
    ONEOS_SWITCH,
    '            if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_HIDE_OS_INTRO:-1}\\" = 1 ] &&\n',
    '\n            # Density and fold line of the inner panel',
)
OS_INTRO_BLOCK = (
    OS_INTRO_RAW
    .replace('$BB', 'bb')
    .replace('\\$', '$')
    .replace('\\"', '"')
    .replace('\\\\.', '\\.')
)

ODM_AI_BLOCK = slice_block(
    GUEST_PREPARE,
    'ODM_AI_TAR="$STAGE/oplus_odm_ai.tar"\n',
    '\n# apexd is a HOST daemon:',
)

UIA_OPLUS_PROPS_RAW = slice_block(
    ONEOS_SWITCH,
    '            if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_OPLUS_PERF_PROPS:-1}\\" = 1 ] && [ -x \\"$RP\\" ]; then\n',
    '\n            # ColorOS background freezer',
)

UIA_OAA_RAW = slice_block(
    ONEOS_SWITCH,
    '            if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_ODM_AI:-1}\\" = 1 ] && [ -f $STAGE/odm_ai/lib64/libaiboost.so ] && [ ! -L $STAGE/odm_ai/lib64/libaiboost.so ]; then\n',
    '\n            # Google Dialer and Nearby devices',
)

NET_WATCH_RAW = slice_block(
    ONEOS_SWITCH,
    'NETFIX="$STAGE/data/local/tmp/net_fix.sh"\n',
    '\n# The camera hole where the guest runs',
)

LIBTIMER_WATCH_RAW = slice_block(
    ONEOS_SWITCH,
    '            if [ \\$((total % 60)) -eq 0 ]; then\n',
    '\n            # The 10 s wait ends early on a request.',
)

WDOG_BLOCK = slice_block(
    GUEST_PREPARE,
    "    cat > \"$STAGE/oneos_wdog_feeder.sh\" <<'WDOG'\n",
    '\nWDOG\n',
)

RR_FEATURES_BLOCK = slice_block(
    GUEST_PREPARE,
    '    find_oplus_feature_decl() {\n',
    '\n    OPLUS_HW_RC=0',
)

VRR_CFG_BLOCK = slice_block(
    GUEST_PREPARE,
    'rm -f "$VRRDATA"\n',
    '\n\necho "=== 5.4 $(date +%T) VRR config ==="',
)

UIA_ORR_RAW = slice_block(
    ONEOS_SWITCH,
    '            if [ $GUEST_OPLUS = 1 ] && [ $GUEST_ORR_DYN = 1 ] && { grep -qF \'name=\\"oplus.software.display.dynamic_fps_switch\\"\' $STAGE/oplus_features_config.xml 2>/dev/null || [ -s $STAGE/data/system/oneos_udfps ]; }; then\n',
    '\n            # ColorOS\'s touch idle (OTI)',
)

UIA_SOUNDFX_RAW = slice_block(
    ONEOS_SWITCH,
    '            SFX_RUNNING=\\$(ps -A -o ARGS 2>/dev/null | awk -v p=\\"\\$PID\\" \'\\$1 == \\"app_process\\" && \\$3 == \\"OneOSSoundFx\\" && \\$4 == p { n++ } END { print n + 0 }\')\n',
    '\n            # Screen watch (0.5.15)',
)

WATCHER_SF_RAW = slice_block(
    ONEOS_SWITCH,
    '            # Filter at logd (-s SurfaceFlinger:E -T) and check once a minute after home is up:\n',
    '\n            # HW overlays are on for every guest',
)


def expand_sh_quoted(raw_block, switch_vars):
    harness = '\n'.join(f'{k}={subprocess.list2cmdline([str(v)])}' for k, v in switch_vars.items())
    harness += f'\n_EXPANDED="\n{raw_block}\n"\nprintf "%s\\n" "$_EXPANDED"\n'
    expanded = subprocess.run(['sh', '-ec', harness], check=True, capture_output=True, text=True).stdout
    subprocess.run(['sh', '-n'], input=expanded, check=True, capture_output=True, text=True)
    return expanded


class SurfaceFlingerLatencyTest(unittest.TestCase):
    def run_sf(self, has_oplus=True, host_props=None, display_fps='120.0', soc='S.LSI', env_over=None, block=SF_BLOCK):
        props = {'ro.soc.manufacturer': soc, **(host_props or {})}
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            stage.mkdir()
            if display_fps is not None:
                (stage / 'display_host.txt').write_text(
                    f'DisplayModeRecord{{mMode={{id=1, width=1080, height=2340, fps={display_fps}}}}}\n'
                )
            rootfs = r / 'rootfs'
            (rootfs / 'system/framework').mkdir(parents=True)
            if has_oplus:
                (rootfs / 'system/framework/oplus-services.jar').write_text('jar')
            ovr = r / 'override'
            added = r / 'added'
            calls = r / 'calls'
            for f in (ovr, added, calls):
                f.write_text('')
            rp = r / 'rp'
            rp.write_text('#!/bin/sh\nprintf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALL_LOG"\n')
            rp.chmod(0o755)
            cases = '\n'.join(f'    {k}) echo "{v}" ;;' for k, v in props.items())
            fn = f'getprop() {{\n  case "$1" in\n{cases}\n  esac\n}}\n'
            env = {
                **os.environ,
                'STAGE': str(stage),
                'ROOTFS': str(rootfs),
                'OVR': str(ovr),
                'ADDED': str(added),
                'RP': str(rp),
                'CALL_LOG': str(calls),
                **(env_over or {}),
            }
            res = subprocess.run(
                ['sh', '-ec', fn + block],
                env=env,
                check=True,
                capture_output=True,
                text=True,
            )
            return res.stdout.splitlines(), ovr.read_text().splitlines(), added.read_text().splitlines(), calls.read_text().splitlines()

    def test_coloros_gets_two_frame_durations_and_uclamp(self):
        lines, ovr, added, calls = self.run_sf(
            has_oplus=True,
            host_props={
                'debug.sf.hwc.min.duration': '2000000',
                'debug.sf.enable_adpf_cpu_hint': 'true',
            },
        )
        self.assertEqual(
            [
                '-n debug.sf.use_phase_offsets_as_durations 1',
                '-n debug.sf.late.app.duration 9500000',
                '-n debug.sf.late.sf.duration 7000000',
                '-n debug.sf.early.app.duration 12500000',
                '-n debug.sf.early.sf.duration 10500000',
                '-n debug.sf.earlyGl.app.duration 11500000',
                '-n debug.sf.earlyGl.sf.duration 12500000',
                '-n debug.sf.hwc.min.duration 0',
                '-n debug.sf.enable_adpf_cpu_hint false',
                '-n debug.sf.oplus_display_trace.enable 0',
                '-n ro.surface_flinger.uclamp.min 384',
            ],
            calls,
        )
        self.assertEqual(
            ['debug.sf.hwc.min.duration=2000000', 'debug.sf.enable_adpf_cpu_hint=true'],
            ovr,
        )
        self.assertIn('ro.surface_flinger.uclamp.min', added)
        self.assertIn('debug.sf.oplus_display_trace.enable', added)
        self.assertEqual(9, len(added))
        self.assertIn('hwc.min=0, adpf=false, display_trace=0, and uclamp.min=384 enabled', lines[0])

    def test_matching_host_hwc_and_adpf_are_not_re_overridden(self):
        lines, ovr, added, calls = self.run_sf(
            has_oplus=True,
            host_props={
                'debug.sf.hwc.min.duration': '0',
                'debug.sf.enable_adpf_cpu_hint': 'false',
            },
        )
        self.assertEqual([], ovr)
        self.assertEqual(9, len(added))
        self.assertEqual(9, len(calls))
        self.assertNotIn('-n debug.sf.hwc.min.duration 0', calls)
        self.assertNotIn('-n debug.sf.enable_adpf_cpu_hint false', calls)
        self.assertIn('hwc.min=0, adpf=false, display_trace=0, and uclamp.min=384 enabled', lines[0])

    def test_disabled_or_non_coloros_or_60hz_makes_no_changes(self):
        self.assertEqual(([], [], [], []), self.run_sf(has_oplus=True, env_over={'ONEOS_GUEST_SF_LOW_LATENCY': '0'}))
        self.assertEqual(([], [], [], []), self.run_sf(has_oplus=False))
        # 0.5.62: Qualcomm 120 Hz phones (A36) get the same block as Exynos.
        self.assertEqual(self.run_sf(has_oplus=True), self.run_sf(has_oplus=True, soc='QTI'))
        self.assertEqual(([], [], [], []), self.run_sf(has_oplus=True, display_fps='60.0'))

    def test_latch_unsignaled_has_its_own_toggle(self):
        kawase = 'persist.renderengine.window_blur_kawase2_preallocate_buffers'
        _, ovr, added, calls = self.run_sf(host_props={kawase: 'true'}, block=SF_LATCH_BLOCK)
        self.assertEqual(['-n oplus.debug.sf.latch_unsignaled 1', f'-n {kawase} false'], calls)
        self.assertEqual([f'{kawase}=true'], ovr)
        self.assertEqual(['oplus.debug.sf.latch_unsignaled'], added)
        _, _, _, calls = self.run_sf(env_over={'ONEOS_GUEST_SF_LOW_LATENCY': '0'}, block=SF_LATCH_BLOCK)
        self.assertEqual(['-n oplus.debug.sf.latch_unsignaled 1'], calls)
        off = {'ONEOS_GUEST_SF_LATCH_UNSIGNALED': '0'}
        self.assertEqual(([], [], [], []), self.run_sf(env_over=off, block=SF_LATCH_BLOCK))
        self.assertEqual(([], [], [], []), self.run_sf(has_oplus=False, block=SF_LATCH_BLOCK))


class StockAndProductFeatureScanTest(unittest.TestCase):
    def run_scan(self, stock_xml=None, product_xml=None, link_product=False, env_over=None):
        with tempfile.TemporaryDirectory() as td:
            rootfs = Path(td) / 'rootfs'
            for sub, content in (('my_stock', stock_xml), ('my_product', product_xml)):
                if content is None:
                    continue
                p = rootfs / sub / 'etc/extension/com.oplus.oplus-feature.xml'
                p.parent.mkdir(parents=True, exist_ok=True)
                if sub == 'my_product' and link_product:
                    real = Path(td) / 'real.xml'
                    real.write_text(content)
                    p.symlink_to(real)
                else:
                    p.write_text(content)
            script = 'ADDED="x.init"\n' + STOCK_SCAN_BLOCK + '\necho "ADDED=$ADDED"\n'
            env = {**os.environ, 'ROOTFS': str(rootfs), **(env_over or {})}
            res = subprocess.run(['sh', '-ec', script], env=env, check=True, capture_output=True, text=True)
            lines = res.stdout.splitlines()
            added = lines[-1][len('ADDED='):].split()
            return lines[:-1], added

    def test_scans_stock_and_product_without_duplicates_or_unvetted_flags(self):
        stock = (
            '<oplus-config>\n'
            '  <oplus-feature name="oplus.software.adaptive_smooth_animation"/>\n'
            '  <oplus-feature name="oplus.software.parallel_preload"/>\n'
            '  <oplus-feature name="oplus.software.vip_preload"/>\n'
            '  <oplus-feature name="oplus.software.next_preload"/>\n'
            '  <oplus-feature name="oplus.software.binder.thread_pool_expand"/>\n'
            '  <oplus-feature name="oplus.software.highload_pause_hyb_swapd"/>\n'
            '</oplus-config>\n'
        )
        product = (
            '<oplus-config>\n'
            '  <oplus-feature name="oplus.software.adaptive_smooth_animation"/>\n'
            '  <oplus-feature name="oplus.software.flexible_exchange_animation"/>\n'
            '  <oplus-feature name="oplus.software.starting_window_app_snapshot_support"/>\n'
            '  <oplus-feature name="oplus.software.enable_touch_preload"/>\n'
            '  <oplus-feature name="oplus.velocitytracker.strategy.support"/>\n'
            '</oplus-config>\n'
        )
        lines, added = self.run_scan(stock_xml=stock, product_xml=product)
        self.assertEqual(
            [
                'x.init',
                'oplus.software.adaptive_smooth_animation',
                'oplus.software.parallel_preload',
                'oplus.software.vip_preload',
                'oplus.software.next_preload',
                'oplus.software.binder.thread_pool_expand',
                'oplus.software.flexible_exchange_animation',
                'oplus.software.starting_window_app_snapshot_support',
                'oplus.software.enable_touch_preload',
                'oplus.velocitytracker.strategy.support',
            ],
            added,
        )
        self.assertNotIn('oplus.software.highload_pause_hyb_swapd', added)
        self.assertIn('starting_window_app_snapshot_support', lines[0])
        self.assertIn('parallel_preload', lines[0])

    def test_ignores_symlinks_and_respects_toggle(self):
        product = '<oplus-config><oplus-feature name="oplus.software.flexible_exchange_animation"/></oplus-config>\n'
        self.assertEqual(([], ['x.init']), self.run_scan(product_xml=product, link_product=True))
        self.assertEqual(([], ['x.init']), self.run_scan(product_xml=product, env_over={'ONEOS_GUEST_STOCK_FEATURES': '0'}))


class HalStubPatchTest(unittest.TestCase):
    def test_production_constants_present(self):
        for tok in (
            '1d2e604555fdc7d002bd21df3dbdb9a13a5b3e46ba02bd3ca275f8ede7db623d',
            '67de236f12d1668e88551923a3df1d0664cc032a626cbe61ef0bcfc3f0f01128',
            '52560:ret0 52964:ret0 57148:ret0 76052:ret0',
            'a7f01d33e898857ffb78b074c68983371dd5c1c6f7466500f6b40fc97e3cb802',
            '21114a68c7c8321aa203b85eca4633b9b31b4787a32136efd14345b19cac87c5',
            '23612:void',
            'acd28809b6fd813e887f0f4e9e5b42ed477ee72dca1b904956359f989b185073',
            '315588d55554fa28e6f2378d28d0210dee26b2df82333d9542586b607c7c8085',
            '69156:void 119892:retm1',
        ):
            self.assertIn(tok, HAL_STUB_BLOCK)

    def test_vintf_gate_and_hal_stub_bind_machine_code(self):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            rootfs = r / 'rootfs'
            (r / 'vintf/manifest').mkdir(parents=True)
            stage.mkdir()
            (rootfs / 'system/system_ext/lib64').mkdir(parents=True)

            # Build synthetic libraries and expected patched bytes for all three stub variants.
            ret0 = bytes.fromhex('5f2403d500008052c0035fd6')
            retm1 = bytes.fromhex('5f2403d500008012c0035fd6')
            void = bytes.fromhex('5f2403d5c0035fd6')

            raw = bytearray(b'\xaa' * 4096)
            src = rootfs / 'system/system_ext/lib64/libtest.so'
            src.write_bytes(raw)
            old_sha = hashlib.sha256(raw).hexdigest()

            expected = bytearray(raw)
            expected[100:100 + len(ret0)] = ret0
            expected[200:200 + len(retm1)] = retm1
            expected[300:300 + len(void)] = void
            new_sha = hashlib.sha256(expected).hexdigest()

            bb = r / 'bb'
            bb.write_text(
                '#!/bin/sh\n'
                'case "$1" in\n'
                '  mount) echo "BIND $3 -> $4" >> "$BIND_LOG"; return 0 ;;\n'
                '  umount|chcon) return 0 ;;\n'
                '  *) exec "$@" ;;\n'
                'esac\n'
            )
            bb.chmod(0o755)

            rewritten = (
                HAL_STUB_BLOCK
                .replace('/vendor/etc/vintf/manifest', str(r / 'vintf/manifest'))
                .replace('/odm/etc/vintf/manifest', str(r / 'odm_vintf/manifest'))
            )
            helper_part = (
                'vintf_has() {'
                + rewritten.split('vintf_has() {', 1)[1].split('\n    # 0.5.62: on Qualcomm hosts too', 1)[0]
            )
            prefix = f'getprop() {{ echo "${{MOCK_SOC:-S.LSI}}"; }}\nBB="{bb}"\nexport BIND_LOG="{r / "binds.log"}"\nSTAGE="{stage}"\nROOTFS="{rootfs}"\n'
            # 1. Production block gates: disabled toggle; a Qualcomm host without the libraries binds nothing.
            for env_flag, soc in (('0', 'S.LSI'), ('1', 'QTI')):
                r_gate = subprocess.run(
                    ['sh', '-ec', prefix + rewritten],
                    env={**os.environ, 'ONEOS_GUEST_HAL_STUB_PATCH': env_flag, 'MOCK_SOC': soc},
                    check=True,
                    capture_output=True,
                    text=True,
                )
                self.assertEqual('', r_gate.stdout)

            # 2. Direct helper test: VINTF lookup, hash-pinned machine code patch, and hash-mismatch guards.
            script = (
                prefix
                + ': > "$BIND_LOG"\n'
                + helper_part
                + '\nvintf_has "vendor.oplus.hardware.urcc" && exit 91\n'
                + f'hal_stub_bind "{src}" "{stage / "patched.so"}" "{old_sha}" "{new_sha}" "synth" 100:ret0 200:retm1 300:void\n'
                + f'hal_stub_bind "{src}" "{stage / "bad_old.so"}" "0000" "{new_sha}" "bad_old" 100:ret0\n'
                + f'hal_stub_bind "{src}" "{stage / "bad_new.so"}" "{old_sha}" "1111" "bad_new" 100:ret0\n'
                + f'printf "<manifest>vendor.oplus.hardware.urcc</manifest>\\n" > "{r / "vintf/manifest/urcc.xml"}"\n'
                + 'vintf_has "vendor.oplus.hardware.urcc" || exit 92\n'
            )
            res = subprocess.run(['sh', '-ec', script], capture_output=True, text=True, check=True)
            self.assertIn('Bound patched.so ->', res.stdout)
            self.assertIn('HAL stub patch (bad_new): hash mismatch after patch', res.stdout)
            self.assertEqual(bytes(expected), (stage / 'patched.so').read_bytes())
            self.assertFalse((stage / 'bad_old.so').exists())
            self.assertFalse((stage / 'bad_new.so').exists())
            self.assertEqual([f'BIND {stage / "patched.so"} -> {src}'], (r / 'binds.log').read_text().splitlines())


class ExynosPerfAndRestoreTest(unittest.TestCase):
    def make_tree(
        self,
        base: Path,
        uclamp_max='1024',
        boot_id='boot-1',
        ta_uclamp_min='1',
        fg_uclamp_min='0',
        ems_status='mode0 : normal\nmode2 : performance\n',
    ):
        files = {
            'proc/sys/kernel/random/boot_id': f'{boot_id}\n',
            'sys/devices/system/cpu/present': '0-9\n',
            'sys/kernel/gpu/gpu_governor': 'conservative \n',
            'sys/kernel/gpu/gpu_available_governor': 'static conservative interactive profiler \n',
            'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/downstay_times': '8 450000:32 \n',
            'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/max_thresholds': '75 315000:80 500000:85 900000:95 \n',
            'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/min_thresholds': '0 315000:60 400000:65 900000:78 \n',
            'dev/cpuset/sf/cpus': '4-8\n',
            'dev/cpuset/foreground/cpus': '0-8\n',
            'dev/cpuctl/top-app/cpu.uclamp.latency_sensitive': '0\n',
            'dev/cpuctl/foreground/cpu.uclamp.latency_sensitive': '0\n',
            'sys/kernel/ems/taskgroup/top-app/uclamp_max': f'{uclamp_max}\n',
            'sys/kernel/ems/taskgroup/top-app/uclamp_min': f'{ta_uclamp_min}\n',
            'sys/kernel/ems/taskgroup/foreground/uclamp_max': f'{uclamp_max}\n',
            'sys/kernel/ems/taskgroup/foreground/uclamp_min': f'{fg_uclamp_min}\n',
            'sys/kernel/ems/emstune/req_mode': '0\n',
            'sys/kernel/ems/emstune/status': ems_status,
            'sys/kernel/ems/emstune/cur_set': '     root  fg  bg  ta  rt\n',
            'sys/kernel/ems/emstune/aio_tuner': '',
            'sys/kernel/ems/emstune/reset': 'usage\n# <mode> <level> > reset\n',
            'proc/sys/vm/swappiness': '100\n',
        }
        for rel, content in files.items():
            p = base / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(content)
        stage = base / 'stage'
        stage.mkdir(exist_ok=True)
        return files

    def rewrite_paths(self, code: str, base: Path) -> str:
        return (
            code
            .replace('/proc/sys/kernel/random/boot_id', '__ONEOS_BOOT_ID__')
            .replace('/proc/sys/vm/swappiness', '__ONEOS_SWAPPINESS__')
            .replace('/dev/null', '__ONEOS_DEV_NULL__')
            .replace('/vendor/', str(base / 'vendor') + '/')
            .replace('/sys/', str(base / 'sys') + '/')
            .replace('/dev/', str(base / 'dev') + '/')
            .replace('__ONEOS_BOOT_ID__', str(base / 'proc/sys/kernel/random/boot_id'))
            .replace('__ONEOS_SWAPPINESS__', str(base / 'proc/sys/vm/swappiness'))
            .replace('__ONEOS_DEV_NULL__', '/dev/null')
        )

    def run_round_trip(
        self,
        uclamp_max='1024',
        restore_boot_id='boot-1',
        ta_uclamp_min='1',
        fg_uclamp_min='0',
        ems_status='mode0 : normal\nmode2 : performance\n',
        ems_req_mode='0',
    ):
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            orig = self.make_tree(
                base,
                uclamp_max=uclamp_max,
                ta_uclamp_min=ta_uclamp_min,
                fg_uclamp_min=fg_uclamp_min,
                ems_status=ems_status,
            )
            (base / 'sys/kernel/ems/emstune/req_mode').write_text(f'{ems_req_mode}\n')
            bb = base / 'bb'
            bb.write_text('#!/bin/sh\nexec "$@"\n')
            bb.chmod(0o755)

            apply_script = self.rewrite_paths(EXYNOS_PERF_BLOCK, base)
            apply_res = subprocess.run(
                ['sh', '-ec', f'STAGE="{base / "stage"}"\n' + apply_script],
                check=True,
                capture_output=True,
                text=True,
            )

            applied = {rel: (base / rel).read_text().strip() for rel in orig}
            before_lines = (base / 'stage/exynos_perf.before').read_text().splitlines()

            (base / 'proc/sys/kernel/random/boot_id').write_text(f'{restore_boot_id}\n')
            restore_script = self.rewrite_paths(EXYNOS_RESTORE_BLOCK, base)
            restore_res = subprocess.run(
                ['sh', '-ec', f'S="{base / "stage"}"\nBB="{bb}"\n' + restore_script],
                check=True,
                capture_output=True,
                text=True,
            )
            after = {rel: (base / rel).read_text().strip() for rel in orig}
            return apply_res.stdout.strip(), applied, before_lines, restore_res.stdout.strip(), after, base

    def run_qti_gpu_floor(self, min_freq='295000000', env=None):
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            files = {
                'proc/sys/kernel/random/boot_id': 'boot-1\n',
                'sys/devices/system/cpu/present': '0-7\n',
                'sys/class/kgsl/kgsl-3d0/gpu_model': 'Adreno710v1\n',
                'sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies':
                    '1010000000 875000000 816000000 734000000 650000000 600000000 500000000 345000000 295000000 \n',
                'sys/class/kgsl/kgsl-3d0/devfreq/min_freq': f'{min_freq}\n',
                'proc/sys/vm/swappiness': '40\n',
            }
            for rel, content in files.items():
                (base / rel).parent.mkdir(parents=True, exist_ok=True)
                (base / rel).write_text(content)
            (base / 'stage').mkdir()
            res = subprocess.run(
                ['sh', '-ec', f'STAGE="{base / "stage"}"\n' + self.rewrite_paths(EXYNOS_PERF_BLOCK, base)],
                env={**os.environ, **(env or {})}, check=True, capture_output=True, text=True,
            )
            mf = base / 'sys/class/kgsl/kgsl-3d0/devfreq/min_freq'
            applied = mf.read_text().strip()
            before = base / 'stage/exynos_perf.before'
            before_lines = before.read_text().splitlines() if before.exists() else []
            bb = base / 'bb'
            bb.write_text('#!/bin/sh\nexec "$@"\n')
            bb.chmod(0o755)
            subprocess.run(
                ['sh', '-ec', f'S="{base / "stage"}"\nBB="{bb}"\n' + self.rewrite_paths(EXYNOS_RESTORE_BLOCK, base)],
                check=True, capture_output=True, text=True,
            )
            return res.stdout, applied, before_lines, mf.read_text().strip()

    def test_qti_gpu_devfreq_floor_applied_and_restored(self):
        out, applied, before, restored = self.run_qti_gpu_floor()
        self.assertEqual('500000000', applied)
        self.assertEqual(1, sum(1 for l in before if l.endswith('kgsl-3d0/devfreq/min_freq\t295000000')))
        self.assertIn('min_freq=295000000->500000000', out)
        self.assertEqual('295000000', restored)
        # Already at or above the floor, opted out, or another floor.
        self.assertEqual('600000000', self.run_qti_gpu_floor(min_freq='600000000')[1])
        self.assertEqual('295000000', self.run_qti_gpu_floor(env={'ONEOS_GUEST_QTI_GPU_FLOOR': '0'})[1])
        self.assertEqual('600000000', self.run_qti_gpu_floor(env={'ONEOS_GUEST_QTI_GPU_FLOOR': '550'})[1])
        # The steady script keeps the Adreno floor.
        self.assertIn('*/kgsl-3d0/*) continue ;;', ONEOS_SWITCH)

    def test_ems_1024_scale_and_reverse_restore(self):
        apply_log, applied, before_lines, restore_log, after, base = self.run_round_trip(uclamp_max='1024')
        self.assertEqual('interactive', applied['sys/kernel/gpu/gpu_governor'])
        self.assertEqual('12 450000:32', applied['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/downstay_times'])
        self.assertEqual('65 315000:72 500000:80 900000:90', applied['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/max_thresholds'])
        self.assertEqual('0 315000:52 400000:58 900000:72', applied['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/min_thresholds'])
        self.assertEqual('4-9', applied['dev/cpuset/sf/cpus'])
        self.assertEqual('0-8', applied['dev/cpuset/foreground/cpus'])
        self.assertEqual('1', applied['dev/cpuctl/top-app/cpu.uclamp.latency_sensitive'])
        self.assertEqual('0', applied['dev/cpuctl/foreground/cpu.uclamp.latency_sensitive'])
        self.assertEqual('51', applied['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0', applied['sys/kernel/ems/taskgroup/foreground/uclamp_min'])
        self.assertEqual('0', applied['sys/kernel/ems/emstune/req_mode'])
        self.assertEqual('30,0,2,3 1', applied['sys/kernel/ems/emstune/aio_tuner'])
        self.assertIn('emstune_aio=0,0-2(ta_fclamp0,ontime1,cg1)', apply_log)
        self.assertNotIn('fg_fb5', apply_log)
        self.assertNotIn('ntu20', apply_log)
        self.assertNotIn(',1 ', apply_log)
        self.assertNotIn('33,2,0 3ff', EXYNOS_PERF_BLOCK)
        self.assertNotIn('emstune_aio=2,0', EXYNOS_PERF_BLOCK)
        for cmd in (
            '14,0,$em_lvl,3 0',
            '15,0,$em_lvl,3 1',
            '30,0,$em_lvl,3 1',
        ):
            self.assertIn(cmd, EXYNOS_PERF_BLOCK)
        for removed in (
            '2,0,$em_lvl',
            '14,0,$em_lvl,1',
            '15,0,$em_lvl,1',
            '25,0,$em_lvl',
            '30,0,$em_lvl,1',
        ):
            self.assertNotIn(removed, EXYNOS_PERF_BLOCK)
        self.assertIn('Exynos perf:', apply_log)
        self.assertEqual('40', applied['proc/sys/vm/swappiness'])
        self.assertEqual(11, len(before_lines))
        self.assertTrue(before_lines[-3].endswith('emstune/reset\t0 0'))
        self.assertTrue(before_lines[-2].endswith('emstune/reset\t0 1'))
        self.assertTrue(before_lines[-1].endswith('emstune/reset\t0 2'))

        # Reverse order: interface/* before gpu_governor, and emstune reset 0 2 -> 0 1 -> 0 0!
        self.assertLess(restore_log.index('min_thresholds='), restore_log.index('gpu_governor='))
        self.assertLess(restore_log.index('downstay_times='), restore_log.index('gpu_governor='))
        self.assertLess(restore_log.index('reset=0 2'), restore_log.index('reset=0 1'))
        self.assertLess(restore_log.index('reset=0 1'), restore_log.index('reset=0 0'))
        self.assertNotIn('# <mode>', restore_log)
        self.assertEqual(1, len(restore_log.splitlines()))
        # Exact multi-token restore
        self.assertEqual('conservative', after['sys/kernel/gpu/gpu_governor'])
        self.assertEqual('8 450000:32', after['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/downstay_times'])
        self.assertEqual('75 315000:80 500000:85 900000:95', after['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/max_thresholds'])
        self.assertEqual('0 315000:60 400000:65 900000:78', after['sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/min_thresholds'])
        self.assertEqual('4-8', after['dev/cpuset/sf/cpus'])
        self.assertEqual('0-8', after['dev/cpuset/foreground/cpus'])
        self.assertEqual('0', after['dev/cpuctl/top-app/cpu.uclamp.latency_sensitive'])
        self.assertEqual('0', after['dev/cpuctl/foreground/cpu.uclamp.latency_sensitive'])
        self.assertEqual('1', after['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0', after['sys/kernel/ems/taskgroup/foreground/uclamp_min'])
        self.assertEqual('0', after['sys/kernel/ems/emstune/req_mode'])
        self.assertEqual('0 0', after['sys/kernel/ems/emstune/reset'])
        self.assertEqual('100', after['proc/sys/vm/swappiness'])
        self.assertFalse((base / 'stage/exynos_perf.before').exists())
        self.assertFalse((base / 'stage/exynos_perf.boot').exists())

    def test_ems_100_scale_and_unknown_scale_and_stale_boot(self):
        _, applied_100, _, _, _, _ = self.run_round_trip(uclamp_max='100')
        self.assertEqual('5', applied_100['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0', applied_100['sys/kernel/ems/taskgroup/foreground/uclamp_min'])

        _, applied_unk, _, _, _, _ = self.run_round_trip(uclamp_max='999')
        self.assertEqual('1', applied_unk['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0', applied_unk['sys/kernel/ems/taskgroup/foreground/uclamp_min'])

        _, applied_stale, _, restore_log, after_stale, base = self.run_round_trip(uclamp_max='1024', restore_boot_id='boot-2')
        self.assertEqual('Exynos perf: skipped restore (stale boot_id)', restore_log)
        self.assertEqual(applied_stale['sys/kernel/gpu/gpu_governor'], after_stale['sys/kernel/gpu/gpu_governor'])
        self.assertFalse((base / 'stage/exynos_perf.before').exists())

    def test_ems_max_and_float_percent_uclamp_min(self):
        _, applied, before_lines, _, after, _ = self.run_round_trip(
            uclamp_max='max',
            ta_uclamp_min='1.00',
            fg_uclamp_min='0.00',
        )
        self.assertEqual('5', applied['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0.00', applied['sys/kernel/ems/taskgroup/foreground/uclamp_min'])
        before_map = dict(line.split('\t', 1) for line in before_lines)
        self.assertEqual('1', next(v for k, v in before_map.items() if k.endswith('top-app/uclamp_min')))
        self.assertFalse(any(k.endswith('foreground/uclamp_min') for k in before_map))
        self.assertEqual('1', after['sys/kernel/ems/taskgroup/top-app/uclamp_min'])
        self.assertEqual('0.00', after['sys/kernel/ems/taskgroup/foreground/uclamp_min'])

    def test_ems_skips_tuning_without_mode0_or_nonzero_req_mode(self):
        for status, req_mode in (('mode2 : performance\n', '0'), ('mode0 : normal\nmode2 : performance\n', '2')):
            apply_log, applied, before_lines, _, _, _ = self.run_round_trip(ems_status=status, ems_req_mode=req_mode)
            self.assertEqual(req_mode, applied['sys/kernel/ems/emstune/req_mode'])
            self.assertEqual('', applied['sys/kernel/ems/emstune/aio_tuner'])
            self.assertNotIn('emstune_aio', apply_log)
            self.assertEqual(8, len(before_lines))


class ActionButtonHideTest(unittest.TestCase):
    def run_action_button(self, new_lines, host_keys=(), live_props=None, guest_oplus='1', env_over=None):
        live_props = live_props or {}
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            new_f = r / 'new'
            host_f = r / 'host'
            ovr_f = r / 'ovr'
            calls_f = r / 'calls'
            props_dir = r / 'props'
            props_dir.mkdir()
            for k, v in live_props.items():
                (props_dir / k).write_text(v)
            new_f.write_text(''.join(f'{line}\n' for line in new_lines))
            host_f.write_text(''.join(f'{k}\n' for k in host_keys))
            ovr_f.write_text('')
            calls_f.write_text('')
            rp = r / 'rp'
            rp.write_text(
                '#!/bin/sh\n'
                'printf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALL_LOG"\n'
                'if [ "$1" = "-n" ] && [ -n "$2" ]; then\n'
                '    printf "%s" "$3" > "$PROPS_DIR/$2"\n'
                'fi\n'
            )
            rp.chmod(0o755)
            fn = (
                'getprop() {\n'
                '    [ -f "$PROPS_DIR/$1" ] && cat "$PROPS_DIR/$1"\n'
                '    return 0\n'
                '}\n'
            )
            env = {
                k: v
                for k, v in os.environ.items()
                if k != 'ONEOS_GUEST_OPLUS_ACTION_BUTTON'
            }
            env.update({
                'NEW': str(new_f),
                'HOST': str(host_f),
                'OVR': str(ovr_f),
                'RP': str(rp),
                'CALL_LOG': str(calls_f),
                'PROPS_DIR': str(props_dir),
                'GUEST_OPLUS': guest_oplus,
                **(env_over or {}),
            })
            res = subprocess.run(
                ['sh', '-ec', fn + DROP_NEW_BLOCK + '\n' + ACTION_BUTTON_BLOCK],
                env=env,
                check=True,
                capture_output=True,
                text=True,
            )
            return (
                res.stdout.splitlines(),
                new_f.read_text().splitlines(),
                ovr_f.read_text().splitlines(),
                calls_f.read_text().splitlines(),
                (props_dir / 'ro.oplus.key.actionbutton').read_text() if (props_dir / 'ro.oplus.key.actionbutton').exists() else None,
            )

    def test_coloros_drops_actionbutton_from_new(self):
        out, new, ovr, calls, live = self.run_action_button(
            new_lines=['ro.oplus.key.actionbutton=1', 'ro.oplus.other=1'],
            host_keys=[],
            guest_oplus='1',
        )
        self.assertEqual(['ro.oplus.other=1'], new)
        self.assertEqual([], ovr)
        self.assertEqual([], calls)
        self.assertIsNone(live)
        self.assertEqual(1, len(out))
        self.assertIn('dropped ro.oplus.key.actionbutton', out[0])

    def test_coloros_blanks_leftover_host_actionbutton(self):
        out, new, ovr, calls, live = self.run_action_button(
            new_lines=['ro.oplus.other=1'],
            host_keys=['ro.oplus.key.actionbutton'],
            live_props={'ro.oplus.key.actionbutton': '1'},
            guest_oplus='1',
        )
        self.assertEqual(['ro.oplus.other=1'], new)
        self.assertEqual(['ro.oplus.key.actionbutton=1'], ovr)
        self.assertEqual(['-n ro.oplus.key.actionbutton '], calls)
        self.assertEqual('', live)
        self.assertEqual(1, len(out))
        self.assertIn('blanked for the session', out[0])

    def test_opt_out_and_non_coloros_keep_actionbutton(self):
        for guest_oplus, env_over in (('1', {'ONEOS_GUEST_OPLUS_ACTION_BUTTON': '1'}), ('0', None)):
            out, new, ovr, calls, _ = self.run_action_button(
                new_lines=['ro.oplus.key.actionbutton=1', 'ro.oplus.other=1'],
                host_keys=[],
                guest_oplus=guest_oplus,
                env_over=env_over,
            )
            self.assertEqual(['ro.oplus.key.actionbutton=1', 'ro.oplus.other=1'], new)
            self.assertEqual([], ovr)
            self.assertEqual([], calls)
            self.assertEqual([], out)

    def test_absent_actionbutton_is_silent_noop(self):
        out, new, ovr, calls, _ = self.run_action_button(
            new_lines=['ro.oplus.other=1'],
            host_keys=[],
            guest_oplus='1',
        )
        self.assertEqual(['ro.oplus.other=1'], new)
        self.assertEqual([], ovr)
        self.assertEqual([], calls)
        self.assertEqual([], out)



class OsIntroHideTest(unittest.TestCase):
    def run_os_intro(self, guest_oplus='1', has_pkg=True, env_over=None):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            calls = r / 'pm_calls'
            calls.write_text('')
            bin_dir = r / 'bin'
            bin_dir.mkdir()
            pkgs_out = 'package:com.coloros.operationManual\n' if has_pkg else 'package:com.android.settings\n'
            (bin_dir / 'pm').write_text(
                f'#!/bin/sh\nif [ "$1" = "list" ]; then\n    printf "%s" "{pkgs_out}"\n'
                'else\n    printf "%s\n" "$*" >> "$PM_CALL_LOG"\nfi\n'
            )
            (bin_dir / 'pm').chmod(0o755)
            # Shim bb: handle `timeout 15 bb nsenter -t $PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm ...`
            shim = f"""bb() {{
    if [ "$1" = timeout ]; then shift 2; fi
    if [ "$1" = bb ]; then shift; fi
    if [ "$1" = nsenter ]; then shift 4; fi
    if [ "$1" = /system/bin/sh ] && [ "$2" = /data/oneos_genv.sh ]; then shift 2; fi
    case "$1" in
        /system/bin/pm) shift; "{bin_dir / 'pm'}" "$@" ;;
        *) "$@" ;;
    esac
}}
"""
            env = {k: v for k, v in os.environ.items() if k != 'ONEOS_GUEST_HIDE_OS_INTRO'}
            env.update({
                'PM_CALL_LOG': str(calls),
                'GUEST_OPLUS': guest_oplus,
                'PID': '1234',
                **(env_over or {}),
            })
            res = subprocess.run(
                ['sh', '-ec', shim + OS_INTRO_BLOCK],
                env=env,
                check=True,
                capture_output=True,
                text=True,
            )
            return res.stdout.splitlines(), calls.read_text().splitlines()

    def test_coloros_disables_os_intro_receiver_and_activity(self):
        out, calls = self.run_os_intro(guest_oplus='1', has_pkg=True)
        self.assertEqual(
            [
                'disable --user 0 com.coloros.operationManual/com.oplus.operationManual.card.os.recommend.settings.OSEventReceiver',
                'disable --user 0 com.coloros.operationManual/com.oplus.operationManual.business.tips.activity.TipsWebActivity',
            ],
            calls,
        )
        self.assertEqual(
            ['[UI Activator] os intro card: disabled OplusOperationManual OSEventReceiver and TipsWebActivity'],
            out,
        )

    def test_opt_out_non_coloros_and_missing_package_are_noops(self):
        for guest_oplus, has_pkg, env_over in (
            ('1', True, {'ONEOS_GUEST_HIDE_OS_INTRO': '0'}),
            ('0', True, None),
            ('1', False, None),
        ):
            out, calls = self.run_os_intro(guest_oplus=guest_oplus, has_pkg=has_pkg, env_over=env_over)
            self.assertEqual([], calls)
            self.assertEqual([], out)


class OplusPerfPropsTest(unittest.TestCase):
    def run_oplus_perf(self, new_lines, host_keys=(), live_props=None, guest_oplus='1', soc='S.LSI', env_over=None):
        live_props = {'ro.soc.manufacturer': soc, **(live_props or {})}
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            new_f = r / 'new'
            host_f = r / 'host'
            ovr_f = r / 'ovr'
            calls_f = r / 'calls'
            props_dir = r / 'props'
            props_dir.mkdir()
            for k, v in live_props.items():
                (props_dir / k).write_text(v)
            new_f.write_text(''.join(f'{line}\n' for line in new_lines))
            host_f.write_text(''.join(f'{k}\n' for k in host_keys))
            ovr_f.write_text('')
            calls_f.write_text('')
            rp = r / 'rp'
            rp.write_text(
                '#!/bin/sh\n'
                'printf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALL_LOG"\n'
                'if [ "$1" = "-n" ] && [ -n "$2" ]; then\n'
                '    printf "%s" "$3" > "$PROPS_DIR/$2"\n'
                'fi\n'
            )
            rp.chmod(0o755)
            fn = (
                'getprop() {\n'
                '    [ -f "$PROPS_DIR/$1" ] && cat "$PROPS_DIR/$1"\n'
                '    return 0\n'
                '}\n'
            )
            env = {
                k: v
                for k, v in os.environ.items()
                if k not in ('ONEOS_GUEST_OPLUS_PERF_PROPS', 'ONEOS_GUEST_ASSERT_PANIC')
            }
            env.update({
                'NEW': str(new_f),
                'HOST': str(host_f),
                'OVR': str(ovr_f),
                'RP': str(rp),
                'CALL_LOG': str(calls_f),
                'PROPS_DIR': str(props_dir),
                'GUEST_OPLUS': guest_oplus,
                **(env_over or {}),
            })
            res = subprocess.run(
                ['sh', '-ec', fn + DROP_NEW_BLOCK + '\n' + OPLUS_PERF_PROPS_BLOCK],
                env=env,
                check=True,
                capture_output=True,
                text=True,
            )
            return (
                res.stdout.splitlines(),
                new_f.read_text().splitlines(),
                ovr_f.read_text().splitlines(),
                calls_f.read_text().splitlines(),
                {p.name: p.read_text() for p in props_dir.iterdir()},
            )

    def test_coloros_non_qti_new_and_host_overrides(self):
        out, new, ovr, calls, live = self.run_oplus_perf(
            new_lines=['sys.gcsupression.optimize.enable=1', 'persist.sys.oplus.platformlevel=c:-1,g:-1', 'ro.oplus.keep=1'],
            host_keys=[],
            soc='S.LSI',
        )
        self.assertEqual(
            [
                'ro.oplus.keep=1',
                'persist.sys.assert.panic=false',
                'sys.gcsupression.optimize.enable=0',
                'persist.sys.oplus.platformlevel=c:3,g:3',
            ],
            new,
        )
        self.assertEqual([], ovr)
        self.assertEqual([], calls)
        self.assertEqual(1, len(out))
        self.assertIn('persist.sys.assert.panic=false', out[0])
        self.assertIn('sys.gcsupression.optimize.enable=0', out[0])
        self.assertIn('persist.sys.oplus.platformlevel=c:3,g:3', out[0])

        out_h, new_h, ovr_h, calls_h, live_h = self.run_oplus_perf(
            new_lines=['ro.oplus.keep=1'],
            host_keys=['persist.sys.assert.panic', 'sys.gcsupression.optimize.enable', 'persist.sys.oplus.platformlevel'],
            live_props={
                'persist.sys.assert.panic': 'true',
                'sys.gcsupression.optimize.enable': '1',
                'persist.sys.oplus.platformlevel': 'c:-1,g:-1',
            },
            soc='S.LSI',
        )
        self.assertEqual(['ro.oplus.keep=1'], new_h)
        self.assertEqual(
            [
                'persist.sys.assert.panic=true',
                'sys.gcsupression.optimize.enable=1',
                'persist.sys.oplus.platformlevel=c:-1,g:-1',
            ],
            ovr_h,
        )
        self.assertEqual(
            [
                '-n persist.sys.assert.panic false',
                '-n sys.gcsupression.optimize.enable 0',
                '-n persist.sys.oplus.platformlevel c:3,g:3',
            ],
            calls_h,
        )
        self.assertEqual('false', live_h['persist.sys.assert.panic'])
        self.assertEqual('0', live_h['sys.gcsupression.optimize.enable'])
        self.assertEqual('c:3,g:3', live_h['persist.sys.oplus.platformlevel'])
        self.assertEqual(1, len(out_h))

    def test_qti_fallback_platformlevel_gets_tier_3(self):
        # 0.5.62: the A36 (SM6475) reports c:-1,g:-1 like unknown Exynos chips.
        out, new, _, _, _ = self.run_oplus_perf(
            new_lines=['persist.sys.oplus.platformlevel=c:-1,g:-1'], host_keys=[], soc='QTI')
        self.assertIn('persist.sys.oplus.platformlevel=c:3,g:3', new)
        self.assertNotIn('persist.sys.oplus.platformlevel=c:-1,g:-1', new)
        _, new_off, _, _, _ = self.run_oplus_perf(
            new_lines=['persist.sys.oplus.platformlevel=c:-1,g:-1'], host_keys=[], soc='QTI',
            env_over={'ONEOS_GUEST_OPLUS_PLATFORMLEVEL': '0'})
        self.assertIn('persist.sys.oplus.platformlevel=c:-1,g:-1', new_off)

    def test_preserves_valid_platformlevel_and_respects_toggles(self):
        out, new, ovr, calls, _ = self.run_oplus_perf(
            new_lines=['persist.sys.oplus.platformlevel=c:3,g:3'],
            host_keys=[],
            soc='QTI',
            env_over={'ONEOS_GUEST_ASSERT_PANIC': '1'},
        )
        self.assertEqual(['persist.sys.oplus.platformlevel=c:3,g:3', 'sys.gcsupression.optimize.enable=0'], new)
        self.assertEqual([], ovr)
        self.assertEqual([], calls)
        self.assertNotIn('persist.sys.assert.panic', out[0])

        _, new_valid, _, _, _ = self.run_oplus_perf(
            new_lines=['persist.sys.oplus.platformlevel=c:2,g:3'],
            host_keys=[],
            soc='S.LSI',
        )
        self.assertIn('persist.sys.oplus.platformlevel=c:2,g:3', new_valid)
        self.assertEqual(1, sum(1 for l in new_valid if l.startswith('persist.sys.oplus.platformlevel=')))

        for guest_oplus, env_over in (('0', None), ('1', {'ONEOS_GUEST_OPLUS_PERF_PROPS': '0'})):
            out_n, new_n, ovr_n, calls_n, _ = self.run_oplus_perf(
                new_lines=['sys.gcsupression.optimize.enable=1'],
                host_keys=[],
                guest_oplus=guest_oplus,
                env_over=env_over,
            )
            self.assertEqual(['sys.gcsupression.optimize.enable=1'], new_n)
            self.assertEqual([], ovr_n)
            self.assertEqual([], calls_n)
            self.assertEqual([], out_n)


class AssertPanicAndLogTagsTest(unittest.TestCase):
    def run_switch_props(self, host_panic='', env_over=None):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            calls_f = r / 'setprop_calls'
            calls_f.write_text('')
            prelude = (
                f'getprop() {{ [ "$1" = "persist.sys.assert.panic" ] && printf "%s" "{host_panic}"; return 0; }}\n'
                f'setprop() {{ printf "%s %s\\n" "$1" "$2" >> "{calls_f}"; }}\n'
            )
            env = {k: v for k, v in os.environ.items() if k != 'ONEOS_GUEST_ASSERT_PANIC'}
            if env_over:
                env.update(env_over)
            subprocess.run(
                ['sh', '-ec', prelude + ASSERT_PANIC_BLOCK + '\n' + LOG_TAGS_BLOCK],
                env=env,
                check=True,
                capture_output=True,
                text=True,
            )
            return calls_f.read_text().splitlines()

    def test_assert_panic_gate_and_silent_log_tags(self):
        default_empty = self.run_switch_props(host_panic='')
        self.assertFalse(any(l.startswith('persist.sys.assert.panic ') for l in default_empty))

        default_true = self.run_switch_props(host_panic='true')
        self.assertIn('persist.sys.assert.panic false', default_true)
        self.assertNotIn('persist.sys.assert.panic true', default_true)

        debug_on = self.run_switch_props(host_panic='', env_over={'ONEOS_GUEST_ASSERT_PANIC': '1'})
        self.assertIn('persist.sys.assert.panic true', debug_on)

        tag_calls = [l for l in default_empty if l.startswith('log.tag.')]
        for tag in (
            'UAH-UahAdaptHelper', 'OplusGcSupressionHelper', 'OplusOptimizeRUSHelper',
            'QosScheduler', 'AEC.AudioxService', 'OplusUIFirst', 'OplusUIFirst_TPD', 'OplusUIFirst_FBA',
            'NullBinder', 'HoraeProxyUtil', 'OplusGcSupressionExtImpl',
        ):
            self.assertIn(f'log.tag.{tag} SILENT', tag_calls)
        for call in tag_calls:
            prop_name = call.split()[0]
            self.assertNotIn('[', prop_name)
            self.assertNotIn(']', prop_name)


class OdmAiTmpfsOverlayTest(unittest.TestCase):
    def test_stages_odm_ai_on_tmpfs_for_overlay_lowerdir(self):
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            rootfs = r / 'rootfs'
            stage.mkdir()
            (rootfs / 'odm').mkdir(parents=True)

            tar_path = stage / 'oplus_odm_ai.tar'
            payload_src = r / 'src'
            (payload_src / 'lib64/aiframe').mkdir(parents=True)
            (payload_src / 'lib64/libaiboost.so').write_bytes(b'aiboost')
            (payload_src / 'lib64/aiframe/libaiboost_litert.so').write_bytes(b'litert')
            (payload_src / 'lib64/aiframe/libaiboost_qnn_external_delegate.so').write_bytes(b'qnn')
            with tarfile.open(tar_path, 'w') as tf:
                for rel in (
                    'lib64',
                    'lib64/libaiboost.so',
                    'lib64/aiframe',
                    'lib64/aiframe/libaiboost_litert.so',
                    'lib64/aiframe/libaiboost_qnn_external_delegate.so',
                ):
                    ti = tf.gettarinfo(payload_src / rel, arcname=rel)
                    ti.uid = 0
                    ti.gid = 0
                    ti.uname = 'root'
                    ti.gname = 'root'
                    if ti.isfile():
                        with open(payload_src / rel, 'rb') as fp:
                            tf.addfile(ti, fp)
                    else:
                        tf.addfile(ti)

            mounts_log = r / 'mounts.log'
            bb = r / 'bb'
            bb.write_text(
                '#!/bin/sh\n'
                'cmd=$1; shift\n'
                'case "$cmd" in\n'
                '  mount)\n'
                '    printf "mount %s\\n" "$*" >> "$MOUNTS_LOG"\n'
                '    exit 0 ;;\n'
                '  umount|chcon)\n'
                '    exit 0 ;;\n'
                '  *)\n'
                '    exec "$cmd" "$@" ;;\n'
                'esac\n'
            )
            bb.chmod(0o755)
            bin_dir = r / 'bin'
            bin_dir.mkdir()
            (bin_dir / 'mount').write_text('#!/bin/sh\nexit 0\n')
            (bin_dir / 'mount').chmod(0o755)
            (bin_dir / 'chown').write_text('#!/bin/sh\nexit 0\n')
            (bin_dir / 'chown').chmod(0o755)

            env = {
                **os.environ,
                'PATH': f'{bin_dir}:{os.environ.get("PATH", "")}',
                'STAGE': str(stage),
                'ROOTFS': str(rootfs),
                'BB': str(bb),
                'MOUNTS_LOG': str(mounts_log),
                'ONEOS_GUEST_ODM_AI': '1',
            }
            res = subprocess.run(['sh', '-ec', ODM_AI_BLOCK], env=env, check=True, capture_output=True, text=True)
            self.assertIn('read-only overlay', res.stdout)

            mounts = mounts_log.read_text().splitlines()
            tmpfs_dst = str(stage / 'odm_ai_ov')
            self.assertTrue(any(f'-t tmpfs -o size=32m,mode=755 tmpfs {tmpfs_dst}' in m for m in mounts), mounts)
            expected_ov = f'-t overlay overlay -o ro,lowerdir={stage / "odm_ai_ov/up"}:/odm {rootfs / "odm"}'
            self.assertTrue(any(expected_ov in m for m in mounts), mounts)
            self.assertFalse(any(f'lowerdir={stage / "odm_ai"}:' in m for m in mounts), mounts)
            self.assertTrue((stage / 'odm_ai_ov/up/lib64/libaiboost.so').is_file())
            self.assertTrue((stage / 'odm_ai_ov/up/lib64/aiframe/libaiboost_litert.so').is_file())


class OplusAiOaaFallbackAndPostBootPropsTest(unittest.TestCase):
    def expand_uia_fragment(self, raw_block, switch_vars):
        return expand_sh_quoted(raw_block, switch_vars)

    def run_oaa_fragment(self, base: Path, pre_stage_fn=None, soc='S.LSI', guest_oplus='1', env_toggle='1'):
        r = base
        stage = r / 'stage'
        (stage / 'odm_ai/lib64/aiframe').mkdir(parents=True)
        (stage / 'odm_ai/lib64/libaiboost.so').write_bytes(b'aiboost-bin')
        (stage / 'odm_ai/lib64/aiframe/libaiboost_litert.so').write_bytes(b'litert-bin')
        (stage / 'odm_ai/.from_tar').write_text('123:456\n')
        ai_root = stage / 'data/user/0/com.oplus.aiunit'
        (ai_root / 'files').mkdir(parents=True)
        if pre_stage_fn:
            pre_stage_fn(stage, ai_root)

        bb = r / 'bb'
        bb.write_text(
            '#!/bin/sh\n'
            'cmd=$1; shift\n'
            'case "$cmd" in\n'
            '  nsenter)\n'
            '    echo "package:com.oplus.aiunit uid:15275" ;;\n'
            '  chown|chcon)\n'
            '    printf "%s %s\\n" "$cmd" "$*" >> "$PERM_LOG" ;;\n'
            '  *)\n'
            '    exec "$cmd" "$@" ;;\n'
            'esac\n'
        )
        bb.chmod(0o755)
        bin_dir = r / 'bin'
        bin_dir.mkdir()
        (bin_dir / 'ls').write_text(
            '#!/bin/sh\n'
            'if [ "$1" = "-Zd" ]; then echo "u:object_r:privapp_data_file:s0:c512,c768 $2"; exit 0; fi\n'
            'exec /bin/ls "$@"\n'
        )
        (bin_dir / 'ls').chmod(0o755)
        perm_log = r / 'perms.log'
        perm_log.write_text('')

        expanded = self.expand_uia_fragment(
            UIA_OAA_RAW,
            {
                'GUEST_OPLUS': guest_oplus,
                'ONEOS_GUEST_ODM_AI': env_toggle,
                'STAGE': stage,
                'BB': bb,
            },
        )
        prelude = (
            f'export PATH="{bin_dir}:{os.environ.get("PATH", "")}"\n'
            f'export PERM_LOG="{perm_log}"\n'
            'PID=999\n'
            f'getprop() {{ [ "$1" = "ro.soc.manufacturer" ] && echo "{soc}"; return 0; }}\n'
        )
        res = subprocess.run(['sh', '-ec', prelude + expanded], check=True, capture_output=True, text=True)
        return res.stdout.strip(), stage, ai_root, perm_log.read_text().splitlines()

    def test_oaa_fallback_seeds_updates_respects_existing_and_symlinks(self):
        with tempfile.TemporaryDirectory() as td1:
            out, _, ai_root, perms = self.run_oaa_fragment(Path(td1), soc='S.LSI')
            self.assertIn('seeded OAA/26214402/1000 for com.oplus.aiunit (uid 15275)', out)
            oaa_ver = ai_root / 'files/OAA/26214402/1000'
            self.assertEqual(b'aiboost-bin', (oaa_ver / 'assets/libs/arm64-v8a/libaiboost.so').read_bytes())
            self.assertEqual(b'litert-bin', (oaa_ver / 'assets/libs/arm64-v8a/aiframe/libaiboost_litert.so').read_bytes())
            self.assertEqual({'aiboostSource': 'OAA_auto'}, json.loads((oaa_ver / 'manifest.json').read_text()))
            self.assertEqual('123:456', (oaa_ver / '.oneos_odm_ai').read_text().strip())
            self.assertTrue(any('chown -R 15275:15275' in p for p in perms))
            self.assertTrue(any('chcon -R u:object_r:privapp_data_file:s0:c512,c768' in p for p in perms))

        # Second run with same .from_tar and present libaiboost skips copy
        def seed_up_to_date(stage, root):
            ver = root / 'files/OAA/26214402/1000'
            (ver / 'assets/libs/arm64-v8a').mkdir(parents=True)
            (ver / 'assets/libs/arm64-v8a/libaiboost.so').write_bytes(b'already')
            (ver / '.oneos_odm_ai').write_text('123:456\n')

        with tempfile.TemporaryDirectory() as td2:
            out2, _, ai_root2, _ = self.run_oaa_fragment(Path(td2), pre_stage_fn=seed_up_to_date)
            self.assertIn('already up to date (uid 15275)', out2)
            self.assertEqual(b'already', (ai_root2 / 'files/OAA/26214402/1000/assets/libs/arm64-v8a/libaiboost.so').read_bytes())

        # Pre-existing real AIUnit OAA dir without .oneos_odm_ai is never overwritten
        def real_oaa(stage, root):
            (root / 'files/OAA/26214402/2005').mkdir(parents=True)

        with tempfile.TemporaryDirectory() as td3:
            out3, _, ai_root3, _ = self.run_oaa_fragment(Path(td3), pre_stage_fn=real_oaa)
            self.assertIn('kept existing OAA/26214402 payload', out3)
            self.assertFalse((ai_root3 / 'files/OAA/26214402/1000').exists())

        # Symlinked OAA directory is refused
        def symlink_oaa(stage, root):
            (root / 'files/OAA').symlink_to('/tmp/escape')

        with tempfile.TemporaryDirectory() as td4:
            out4, _, _, _ = self.run_oaa_fragment(Path(td4), pre_stage_fn=symlink_oaa)
            self.assertEqual('', out4)

        # QTI selects OAA id 26214401
        with tempfile.TemporaryDirectory() as td5:
            out_qti, _, ai_root_qti, _ = self.run_oaa_fragment(Path(td5), soc='QTI')
            self.assertIn('seeded OAA/26214401/1000', out_qti)
            self.assertTrue((ai_root_qti / 'files/OAA/26214401/1000/assets/libs/arm64-v8a/libaiboost.so').is_file())

    def test_post_boot_perf_props_enforce_and_gate(self):
        def run_props(live_props, guest_oplus='1', perf_toggle='1', sf_toggle='1'):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                props_dir = r / 'props'
                props_dir.mkdir()
                for k, v in live_props.items():
                    (props_dir / k).write_text(v)
                calls = r / 'calls'
                calls.write_text('')
                rp = r / 'resetprop'
                rp.write_text(
                    '#!/bin/sh\n'
                    'printf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALL_LOG"\n'
                    '[ "$1" = "-n" ] && printf "%s" "$3" > "$PROPS_DIR/$2"\n'
                )
                rp.chmod(0o755)
                expanded = self.expand_uia_fragment(
                    UIA_OPLUS_PROPS_RAW,
                    {
                        'GUEST_OPLUS': guest_oplus,
                        'ONEOS_GUEST_OPLUS_PERF_PROPS': perf_toggle,
                        'ONEOS_GUEST_SF_LOW_LATENCY': sf_toggle,
                        'RP': rp,
                    },
                )
                prelude = (
                    f'export CALL_LOG="{calls}" PROPS_DIR="{props_dir}"\n'
                    'getprop() { [ -f "$PROPS_DIR/$1" ] && cat "$PROPS_DIR/$1"; return 0; }\n'
                )
                res = subprocess.run(['sh', '-ec', prelude + expanded], check=True, capture_output=True, text=True)
                return res.stdout.strip(), calls.read_text().splitlines(), {p.name: p.read_text() for p in props_dir.iterdir()}

        out, calls, live = run_props({
            'ro.soc.manufacturer': 'S.LSI',
            'sys.gcsupression.optimize.enable': '1',
            'persist.sys.oplus.platformlevel': 'c:-1,g:-1',
            'debug.sf.oplus_display_trace.enable': '1',
        })
        self.assertEqual([
            '-n sys.gcsupression.optimize.enable 0',
            '-n persist.sys.oplus.platformlevel c:3,g:3',
            '-n debug.sf.oplus_display_trace.enable 0',
        ], calls)
        self.assertIn('ColorOS perf props enforced:', out)
        self.assertEqual('0', live['sys.gcsupression.optimize.enable'])
        self.assertEqual('c:3,g:3', live['persist.sys.oplus.platformlevel'])
        self.assertEqual('0', live['debug.sf.oplus_display_trace.enable'])

        out_ok, calls_ok, _ = run_props({
            'ro.soc.manufacturer': 'S.LSI',
            'sys.gcsupression.optimize.enable': '0',
            'persist.sys.oplus.platformlevel': 'c:3,g:3',
            'debug.sf.oplus_display_trace.enable': '0',
        })
        self.assertEqual('', out_ok)
        self.assertEqual([], calls_ok)

        _, calls_qti, _ = run_props({
            'ro.soc.manufacturer': 'QTI',
            'sys.gcsupression.optimize.enable': '1',
            'persist.sys.oplus.platformlevel': 'c:-1,g:-1',
            'debug.sf.oplus_display_trace.enable': '1',
        })
        self.assertEqual(['-n sys.gcsupression.optimize.enable 0'], calls_qti)

        for go, pt in (('0', '1'), ('1', '0')):
            out_off, calls_off, _ = run_props({'sys.gcsupression.optimize.enable': '1'}, guest_oplus=go, perf_toggle=pt)
            self.assertEqual('', out_off)
            self.assertEqual([], calls_off)


class WatcherEfficiencyTest(unittest.TestCase):
    def test_net_apex_watch_expands_and_avoids_loop_fork_storm(self):
        harness = (
            'STAGE=/tmp/stage\n'
            'BB=/bin/sh\n'
            + NET_WATCH_RAW.replace('$BB sh -c "', 'cat <<\'NW_OUT\'\n').replace('" </dev/null >>"$STAGE/net_watch.log" 2>&1 &', '\nNW_OUT\n')
        )
        # Expand inside real sh double quotes directly to verify nested escaping
        expand_sh = 'STAGE=/tmp/stage\nBB=bb\ncat <<\'EOF\'\n'  # unused
        with tempfile.TemporaryDirectory() as td:
            inner_sh = subprocess.run(
                [
                    'sh',
                    '-ec',
                    'STAGE=/tmp/st; BB=bb\n'
                    + 'NETFIX="$STAGE/data/local/tmp/net_fix.sh"\n'
                    + 'INNER='
                    + NET_WATCH_RAW.split('$BB sh -c ', 1)[1].rsplit(' </dev/null', 1)[0]
                    + '\nprintf "%s\\n" "$INNER"\n',
                ],
                check=True,
                capture_output=True,
                text=True,
            ).stdout
            subprocess.run(['sh', '-n'], input=inner_sh, check=True, capture_output=True, text=True)
            self.assertIn("grep -H '^/data/apex/' /sys/block/loop*/loop/backing_file", inner_sh)
            self.assertNotIn('for l in /sys/block/loop*', inner_sh)
            self.assertIn('prev_net', inner_sh)
            self.assertIn('prev_apex', inner_sh)
            self.assertIn('sleep 60', inner_sh)
            # Extract and run the exact sed command on synthetic input
            sed_line = [l.strip() for l in inner_sh.splitlines() if 'backing_file' in l and 'sed' in l][0]
            sed_expr = sed_line.split('bb sed ', 1)[1].strip()
            sed_res = subprocess.run(
                ['sh', '-ec', f'printf "/sys/block/loop16/loop/backing_file:/data/apex/com.android.wifi.apex\\n" | sed {sed_expr}'],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertEqual('loop16: /data/apex/com.android.wifi.apex\n', sed_res.stdout)

    def test_libtimer_watch_single_pass_ls_awk_and_60s_gate(self):
        # Extract from `$BB sh -c "` down to LIBTIMER_WATCH_RAW end and close quotes cleanly
        inner = subprocess.run(
            [
                'sh',
                '-ec',
                'BB=bb\n'
                'SNIP="'
                + LIBTIMER_WATCH_RAW.rstrip()
                + '\n"\n'
                'printf "%s\\n" "$SNIP"\n',
            ],
            check=True,
            capture_output=True,
            text=True,
        ).stdout
        # Strip trailing `fi`? Wait: LIBTIMER_WATCH_RAW includes closing `fi`, let's wrap inside a dummy loop so `continue`/`sh -n` is valid.
        subprocess.run(['sh', '-n'], input=f'total=0\n{inner}', check=True, capture_output=True, text=True)
        self.assertIn('total % 60', inner)
        self.assertIn('ls -ln /proc/[0-9]*/exe', inner)
        self.assertNotIn('for ex in /proc/[0-9]*/exe', inner)

        # Exercise the awk command directly on synthetic ls -ln output
        awk_line = [l for l in inner.splitlines() if 'ls -ln /proc/' in l][0]
        awk_cmd = awk_line.split('| bb ', 1)[1].rsplit('); do', 1)[0]
        sample = '\n'.join([
            'lrwxrwxrwx 1 0 0 0 Nov 25 22:00 /proc/123/exe -> /data/local/tmp/libtimer.so',
            'lrwxrwxrwx 1 0 0 0 Nov 25 22:00 /proc/456/exe -> /data/app/libtimer.so (deleted)',
            'lrwxrwxrwx 1 0 0 0 Nov 25 22:00 /proc/789/exe -> /system/bin/app_process64',
            'lrwxrwxrwx 1 0 0 0 Nov 25 22:00 /proc/111/exe -> /data/local/tmp/libtimer.so.bak',
        ])
        res = subprocess.run(['sh', '-ec', awk_cmd], input=sample + '\n', check=True, capture_output=True, text=True)
        self.assertEqual(['123', '456'], res.stdout.splitlines())

    def test_watchdog_feeder_caches_host_nodes_and_sleeps_5s(self):
        subprocess.run(['sh', '-n'], input=WDOG_BLOCK, check=True, capture_output=True, text=True)
        self.assertIn('host_wds', WDOG_BLOCK)
        self.assertIn('sleep 5', WDOG_BLOCK)
        self.assertNotIn('sleep 2', WDOG_BLOCK)


class RefreshRateFeaturesAndVrrTest(unittest.TestCase):
    def run_rr_features(self, model='SM-S721B', soc='S.LSI', optical=True, fps_list=(60.0, 120.0), decl_features=None, feat_existing='', env_over=None):
        decl_features = decl_features if decl_features is not None else [
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
            'oplus.software.display.multi_device_decrease_refresh_rate',
        ]
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            rootfs = r / 'rootfs'
            stage.mkdir()
            (rootfs / 'my_product/etc/permissions').mkdir(parents=True)
            (stage / 'display_host.txt').write_text(
                ''.join(f'DisplayModeRecord{{mMode={{id={i+1}, width=1080, height=2340, fps={fps}}}}}\n' for i, fps in enumerate(fps_list))
            )
            xml_lines = ['<oplus-config>'] + [f'    <oplus-feature name="{f}"/>' for f in decl_features] + ['</oplus-config>']
            (rootfs / 'my_product/etc/permissions/oplus.product.feature_multimedia_unique.xml').write_text('\n'.join(xml_lines) + '\n')
            feat = r / 'feat.xml'
            feat.write_text(f'<oplus-config>\n{feat_existing}\n</oplus-config>\n')
            ff = r / 'floating_feature.xml'
            fp_val = 'optical,sensor' if optical else 'ultrasonic'
            ff.write_text(f'<SecFloatingFeatureSet>\n<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>{fp_val}</SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>\n</SecFloatingFeatureSet>\n')
            block = RR_FEATURES_BLOCK.replace('/system/etc/floating_feature.xml', str(ff))
            out_added = r / 'added.txt'
            prelude = (
                f'ROOTFS="{rootfs}"\n'
                f'STAGE="{stage}"\n'
                f'FEAT="{feat}"\n'
                'ADDED=""\n'
                f'getprop() {{ case "$1" in ro.product.model) echo "{model}" ;; ro.soc.manufacturer) echo "{soc}" ;; esac; }}\n'
            )
            epilogue = f'\nprintf "%s\\n" "$ADDED" > "{out_added}"\n'
            env = {**os.environ, **(env_over or {})}
            res = subprocess.run(['sh', '-ec', prelude + block + epilogue], env=env, check=True, capture_output=True, text=True)
            return res.stdout.splitlines(), out_added.read_text().strip().split()

    def test_s24fe_declares_menu_and_auto_by_default_screenrec_cap_opt_in(self):
        out, added = self.run_rr_features(model='SM-S721B', soc='S.LSI', optical=True)
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
        ], added)
        self.assertTrue(any('ColorOS refresh-rate menu: on' in l for l in out))
        self.assertTrue(any('ColorOS refresh-rate auto-select: on' in l for l in out))
        self.assertFalse(any('multi-device refresh cap' in l for l in out))

        out_qti, added_qti = self.run_rr_features(model='SM-S928B', soc='QTI', optical=False)
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
        ], added_qti)
        self.assertFalse(any('multi-device refresh cap' in l for l in out_qti))

        _, added_no_auto = self.run_rr_features(env_over={'ONEOS_GUEST_REFRESH_AUTO': '0'})
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
        ], added_no_auto)

        out_sr_on, added_sr_on = self.run_rr_features(env_over={'ONEOS_GUEST_SCREENREC_60HZ': '1'})
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
            'oplus.software.display.multi_device_decrease_refresh_rate',
        ], added_sr_on)
        self.assertTrue(any('ColorOS multi-device refresh cap: on' in l for l in out_sr_on))

        out_a56, added_a56 = self.run_rr_features(model='SM-A566B', soc='Samsung', optical=True)
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
        ], added_a56)
        self.assertTrue(any('ColorOS refresh-rate menu: on' in l for l in out_a56))
        self.assertFalse(any('multi-device refresh cap' in l for l in out_a56))

        out_a36, added_a36 = self.run_rr_features(model='SM-A366B', soc='QTI', optical=True)
        self.assertEqual([
            'oplus.software.display.dynamic_fps_switch',
            'oplus.software.display.refreshrate_default_smart',
        ], added_a36)
        self.assertTrue(any('ColorOS refresh-rate menu: on' in l for l in out_a36))

        out_off, added_off = self.run_rr_features(model='SM-A566B', soc='Samsung', optical=True, env_over={'ONEOS_GUEST_REFRESH_MENU': '0'})
        self.assertEqual([], added_off)
        self.assertTrue(any('ONEOS_GUEST_REFRESH_MENU=0' in l for l in out_off))

        # Android mksh treats unquoted '|' inside ${var%%...|...} / ${var#...|...} as extglob
        # alternation, which previously stripped everything and silently dropped auto-select.
        self.assertIsNone(
            re.search(r'\$\{[^}]*[#%][^}]*\|', RR_FEATURES_BLOCK),
            'RR_FEATURES_BLOCK must not use unquoted | in parameter expansion (breaks Android mksh)',
        )

    def test_vrr_config_staging_non_qti_qti_and_oti_combinations(self):
        sample_vrr = json.dumps([
            {'version': 20260420},
            {'sub_version': '20260420'},
            {'touch_idle': True},
            {'record_reduce_rate_config': {
                'wifi:': 2,
                'virtual:com.coloros.sharescreen': 2,
                'virtual:com.oplus.screenrecorder': 3,
            }},
        ], indent=4) + '\n'

        def run_vrr(soc='S.LSI', env_over=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                vrrcfg = r / 'oplus_vrr_config.json'
                vrrcfg.write_text(sample_vrr)
                vrrdata = r / 'data_vrr.json'
                bin_dir = r / 'bin'
                bin_dir.mkdir()
                (bin_dir / 'chown').write_text('#!/bin/sh\nexit 0\n')
                (bin_dir / 'chown').chmod(0o755)
                bb = r / 'bb'
                bb.write_text('#!/bin/sh\nexit 0\n')
                bb.chmod(0o755)
                prelude = (
                    f'export PATH="{bin_dir}:{os.environ.get("PATH", "")}"\n'
                    f'VRRCFG="{vrrcfg}"\n'
                    f'VRRDATA="{vrrdata}"\n'
                    f'BB="{bb}"\n'
                    f'getprop() {{ [ "$1" = ro.soc.manufacturer ] && echo "{soc}"; return 0; }}\n'
                )
                env = {**os.environ, **(env_over or {})}
                res = subprocess.run(['sh', '-ec', prelude + VRR_CFG_BLOCK], env=env, check=True, capture_output=True, text=True)
                staged = json.loads(vrrdata.read_text()) if vrrdata.exists() else None
                return res.stdout.splitlines(), staged

        out_exy, st_exy = run_vrr(soc='S.LSI')
        self.assertEqual(20991231, st_exy[0]['version'])
        self.assertEqual('20260420', st_exy[1]['sub_version'])
        self.assertFalse(st_exy[2]['touch_idle'])
        self.assertEqual(3, st_exy[3]['record_reduce_rate_config']['virtual:com.oplus.screenrecorder'])
        self.assertIn('Guest VRR config: touch idle (OTI) off', out_exy)
        self.assertFalse(any('screen recorder dynamic FPS' in l for l in out_exy))

        out_exy_sr, st_exy_sr = run_vrr(soc='S.LSI', env_over={'ONEOS_GUEST_SCREENREC_60HZ': '1'})
        self.assertEqual(20991231, st_exy_sr[0]['version'])
        self.assertFalse(st_exy_sr[2]['touch_idle'])
        self.assertEqual(2, st_exy_sr[3]['record_reduce_rate_config']['virtual:com.oplus.screenrecorder'])
        self.assertIn('Guest VRR config: screen recorder dynamic FPS capped to 60 Hz (non-QTI GPU VirtualDisplay)', out_exy_sr)

        out_qti, st_qti = run_vrr(soc='QTI')
        self.assertEqual(20991231, st_qti[0]['version'])
        self.assertFalse(st_qti[2]['touch_idle'])
        self.assertEqual(3, st_qti[3]['record_reduce_rate_config']['virtual:com.oplus.screenrecorder'])
        self.assertIn('Guest VRR config: touch idle (OTI) off', out_qti)
        self.assertFalse(any('screen recorder dynamic FPS' in l for l in out_qti))

        out_oti_on, st_oti_on = run_vrr(soc='S.LSI', env_over={'ONEOS_GUEST_OTI': '1', 'ONEOS_GUEST_SCREENREC_60HZ': '1'})
        self.assertEqual(20991231, st_oti_on[0]['version'])
        self.assertTrue(st_oti_on[2]['touch_idle'])
        self.assertEqual(2, st_oti_on[3]['record_reduce_rate_config']['virtual:com.oplus.screenrecorder'])
        self.assertFalse(any('touch idle (OTI) off' in l for l in out_oti_on))
        self.assertIn('Guest VRR config: screen recorder dynamic FPS capped to 60 Hz (non-QTI GPU VirtualDisplay)', out_oti_on)

        _, st_none = run_vrr(soc='S.LSI', env_over={'ONEOS_GUEST_OTI': '1'})
        self.assertIsNone(st_none)


class UiActivatorRefreshAndAudioxTest(unittest.TestCase):
    def _make_nsenter_bb(self, root: Path, pm_packages='', orr_val='', has_sound_fx_act=True):
        cmd_log = root / 'cmds.log'
        cmd_log.write_text('')
        bb = root / 'bb'
        has_sfx = '1' if has_sound_fx_act else '0'
        bb.write_text(
            '#!/bin/sh\n'
            'case "$1" in\n'
            '  nohup) exit 0 ;;\n'
            '  timeout) shift 2 ;;\n'
            'esac\n'
            '[ "$1" = "$0" ] && shift\n'
            'if [ "$1" = nsenter ]; then\n'
            '  # nsenter -t $PID -m /system/bin/sh /data/oneos_genv.sh <cmd...>\n'
            '  shift 6\n'
            '  cmd=$1; shift\n'
            '  printf "%s %s\\n" "$cmd" "$*" >> "$CMD_LOG"\n'
            '  case "$cmd:$*" in\n'
            '    "/system/bin/settings:get secure oplus_customize_screen_refresh_rate")\n'
            '      [ -n "$ORR_VAL" ] && printf "%s\\n" "$ORR_VAL" ;;\n'
            '    "/system/bin/dumpsys:package com.fahadali.oneos.guest")\n'
            f'      [ "{has_sfx}" = 1 ] && echo "SoundEffectsActivity" ;;\n'
            '    "/system/bin/pm:list packages")\n'
            '      printf "%s" "$PM_PKGS" ;;\n'
            '  esac\n'
            '  exit 0\n'
            'fi\n'
            '[ "$1" = "$0" ] && shift\n'
            'exec "$@"\n'
        )
        bb.chmod(0o755)
        return bb, cmd_log

    def test_orr_preserves_auto_select_and_standard_defaults_to_high(self):
        for orr_val, exp_calls, exp_msg in [
            ('0', [
                '/system/bin/settings get secure oplus_customize_screen_refresh_rate',
                '/system/bin/settings put system peak_refresh_rate 120.0',
                '/system/bin/settings put system min_refresh_rate 0',
            ], 'keeping user Auto-select (oplus_customize_screen_refresh_rate=0)'),
            ('1', [
                '/system/bin/settings get secure oplus_customize_screen_refresh_rate',
                '/system/bin/settings put secure oplus_customize_screen_refresh_rate 3',
                '/system/bin/settings put system peak_refresh_rate 120.0',
                '/system/bin/settings put system min_refresh_rate 0',
            ], ''),
            ('2', [
                '/system/bin/settings get secure oplus_customize_screen_refresh_rate',
                '/system/bin/settings put system peak_refresh_rate 60.0',
                '/system/bin/settings put system min_refresh_rate 0',
            ], 'keeping user Standard 60 Hz'),
            ('', [
                '/system/bin/settings get secure oplus_customize_screen_refresh_rate',
                '/system/bin/settings put secure oplus_customize_screen_refresh_rate 3',
                '/system/bin/settings put system peak_refresh_rate 120.0',
                '/system/bin/settings put system min_refresh_rate 0',
            ], 'default High set (oplus_customize_screen_refresh_rate=unset -> 3, peak 120.0)'),
        ]:
            with self.subTest(orr=orr_val), tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                stage.mkdir()
                (stage / 'oplus_features_config.xml').write_text('<oplus-feature name="oplus.software.display.dynamic_fps_switch"/>\n')
                bb, cmd_log = self._make_nsenter_bb(r, orr_val=orr_val)
                expanded = expand_sh_quoted(UIA_ORR_RAW, {
                    'GUEST_OPLUS': '1',
                    'GUEST_ORR_DYN': '1',
                    'GUEST_REFRESH': '120.0',
                    'GUEST_HIGH_ORR': '3',
                    'STAGE': stage,
                    'BB': bb,
                })
                env = {**os.environ, 'CMD_LOG': str(cmd_log), 'ORR_VAL': orr_val}
                res = subprocess.run(['sh', '-ec', f'PID=99\n{expanded}'], env=env, check=True, capture_output=True, text=True)
                self.assertEqual(exp_calls, cmd_log.read_text().splitlines())
                if exp_msg:
                    self.assertIn(exp_msg, res.stdout)

    def test_audiox_service_disabled_with_pm_disable_never_force_stopped(self):
        def run_soundfx(guest_oplus='1', disable_retry='1', pm_pkgs='package:com.oplus.audio.effectcenter\npackage:com.android.musicfx\n', ps_out='ARGS'):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                stage.mkdir()
                (stage / 'OneOSEdmStub.dex').write_bytes(b'dex')
                bb, cmd_log = self._make_nsenter_bb(r, pm_packages=pm_pkgs)
                bin_dir = r / 'bin'
                bin_dir.mkdir()
                (bin_dir / 'sleep').write_text('#!/bin/sh\nexit 0\n')
                (bin_dir / 'sleep').chmod(0o755)
                (bin_dir / 'ps').write_text('#!/bin/sh\nprintf "%s\\n" "$PS_OUT"\n')
                (bin_dir / 'ps').chmod(0o755)
                expanded = expand_sh_quoted(UIA_SOUNDFX_RAW, {
                    'ONEOS_GUEST_DOLBY': '1',
                    'HOST_TAB_S9_FE': '0',
                    'GUEST_ONEUI': '0',
                    'GUEST_OPLUS': guest_oplus,
                    'ONEOS_GUEST_DISABLE_MUSICFX': '1',
                    'ONEOS_GUEST_DISABLE_AUDIOX_RETRY': disable_retry,
                    'STAGE': stage,
                    'BB': bb,
                })
                env = {**os.environ, 'PATH': f'{bin_dir}:{os.environ.get("PATH", "")}', 'CMD_LOG': str(cmd_log), 'PM_PKGS': pm_pkgs, 'PS_OUT': ps_out}
                res = subprocess.run(['sh', '-ec', f'PID=99\n{expanded}'], env=env, check=True, capture_output=True, text=True)
                return res.stdout, cmd_log.read_text().splitlines()

        out, cmds = run_soundfx(guest_oplus='1', disable_retry='1')
        self.assertIn('/system/bin/pm disable --user 0 com.oplus.audio.effectcenter/.service.AudioxService', cmds)
        self.assertIn('/system/bin/am stopservice com.oplus.audio.effectcenter/.service.AudioxService', cmds)
        self.assertFalse(any('disable-user' in c and 'effectcenter' in c for c in cmds))
        self.assertFalse(any('force-stop' in c for c in cmds))
        self.assertIn('disabled com.oplus.audio.effectcenter/.service.AudioxService', out)

        out_dup, cmds_dup = run_soundfx(guest_oplus='1', disable_retry='1', ps_out='ARGS\napp_process /system/bin OneOSSoundFx 99')
        self.assertEqual([], cmds_dup)
        self.assertEqual('', out_dup)

        out_off, cmds_off = run_soundfx(guest_oplus='1', disable_retry='0')
        self.assertFalse(any('AudioxService' in c for c in cmds_off))
        self.assertNotIn('AudioxService', out_off)

        out_non_oplus, cmds_non_oplus = run_soundfx(guest_oplus='0', disable_retry='1')
        self.assertFalse(any('AudioxService' in c for c in cmds_non_oplus))
        self.assertNotIn('AudioxService', out_non_oplus)

    def test_host_tab_s9_fe_defined_before_preflight_subshell_and_guarded(self):
        sub_marker = '(\n# cut_after <text>'
        self.assertIn(sub_marker, ONEOS_SWITCH)
        sub_pos = ONEOS_SWITCH.index(sub_marker)
        def_pos = ONEOS_SWITCH.index('HOST_TAB_S9_FE=0')
        self.assertLess(def_pos, sub_pos)
        preflight_subshell = slice_block(ONEOS_SWITCH, sub_marker, '\n    HMP=')
        self.assertNotIn('HOST_TAB_S9_FE=0', preflight_subshell)
        self.assertIn('${HOST_TAB_S9_FE:-0} = 0', UIA_SOUNDFX_RAW)


class SessionWatcherLogcatBoundTest(unittest.TestCase):
    def test_watcher_surfaceflinger_logcat_uses_filter_and_throttles_after_home(self):
        # Verify sf_since is initialized before the watcher loop and reset on soft reboot.
        watcher_hdr = slice_block(ONEOS_SWITCH, '$BB sh -c "\n', '\n        while [ \\$t -lt $RETURN_MAX ]; do')
        self.assertIn('sf_since=\\$(date +%s)', watcher_hdr)
        soft_reboot_blk = slice_block(ONEOS_SWITCH, 'if BB=$BB timeout 120 /system/bin/sh $STAGE/tmp/guest_softreboot.sh', '\n                    homebase=')
        self.assertIn('prev_failed=0; sf_since=\\$(date +%s);', soft_reboot_blk)

        expanded = expand_sh_quoted(WATCHER_SF_RAW, {})

        def run_tick(home, total, sf_since, now_ts='1700000100', sf_lines='SurfaceFlinger: executeCommands failed\n'):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                bin_dir = r / 'bin'
                bin_dir.mkdir()
                log_args = r / 'logcat_args.txt'
                log_args.write_text('')
                (bin_dir / 'date').write_text(f'#!/bin/sh\necho "{now_ts}"\n')
                (bin_dir / 'logcat').write_text(
                    '#!/bin/sh\n'
                    'printf "%s\\n" "$*" >> "$LOG_ARGS"\n'
                    'printf "%s" "$SF_LINES"\n'
                )
                for p in (bin_dir / 'date', bin_dir / 'logcat'):
                    p.chmod(0o755)
                state_out = r / 'state.txt'
                script = (
                    f'export PATH="{bin_dir}:{os.environ.get("PATH", "")}"\n'
                    f'export LOG_ARGS="{log_args}"\n'
                    f'export SF_LINES={subprocess.list2cmdline([sf_lines])}\n'
                    f'home={home}; total={total}; sf_since={sf_since}; prev_failed=99\n'
                    + expanded
                    + f'\nprintf "%s|%s|%s\\n" "$sf_since" "$new_failed" "$prev_failed" > "{state_out}"\n'
                )
                subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
                return state_out.read_text().strip(), log_args.read_text().splitlines()

        state_boot, args_boot = run_tick(home=0, total=10, sf_since='1700000000', now_ts='1700000010', sf_lines='SurfaceFlinger: executeCommands failed\n')
        self.assertEqual('1700000010|1|0', state_boot)
        self.assertEqual(['-d -b main -s SurfaceFlinger:E -T 1700000000.000'], args_boot)

        state_idle_skip, args_idle_skip = run_tick(home=1, total=10, sf_since='1700000010')
        self.assertEqual('1700000010|0|99', state_idle_skip)
        self.assertEqual([], args_idle_skip)

        state_idle_60, args_idle_60 = run_tick(home=1, total=60, sf_since='1700000010', now_ts='1700000060', sf_lines='a presentOrValidate failed\nb executeCommands failed\n')
        self.assertEqual('1700000060|2|0', state_idle_60)
        self.assertEqual(['-d -b main -s SurfaceFlinger:E -T 1700000010.000'], args_idle_60)



class HeatCapThrottleAndMultiStubTest(unittest.TestCase):
    def test_heat_cap_throttles_dumpsys_and_clamps_restores_policy0_min_freq(self):
        hc_outer = slice_block(
            ONEOS_SWITCH,
            '    lvl=0; chl=0; chbl=0; slvl=0; llcd=-1; first=1; sfirst=1; tl=-1; lp=\'\'; htick=0; prev_on=-1; p0_saved=\'\'\n',
            '\n" </dev/null >/dev/null 2>&1 &',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            (stage / 'data').mkdir(parents=True)
            (stage / 'guest_mntns').write_text('mnt:[1]\n')
            p0 = r / 'policy0'
            p0.mkdir()
            (p0 / 'cpuinfo_min_freq').write_text('400000\n')
            (p0 / 'cpuinfo_max_freq').write_text('2000000\n')
            (p0 / 'scaling_min_freq').write_text('864000\n')
            (p0 / 'scaling_max_freq').write_text('2000000\n')
            bl = r / 'bl'
            bl.write_text('0\n')
            bt = r / 'btemp'
            bt.write_text('300\n')
            dumpsys_calls = r / 'dumpsys_calls.log'
            dumpsys_calls.write_text('')
            observed_min = r / 'observed_min.log'
            observed_min.write_text('')
            tick_count = r / 'ticks.cnt'
            tick_count.write_text('0')
            local = (
                hc_outer
                .replace('/sys/devices/system/cpu/cpufreq/policy0', str(p0))
                .replace('/sys/devices/system/cpu/cpufreq/policy*', str(p0))
                .replace('/sys/class/backlight/*/brightness', str(bl))
                .replace('/sys/class/power_supply/battery/temp', str(bt))
                .replace('/sys/class/power_supply/battery/status', str(r / 'bstatus'))
                .replace('/sys/class/power_supply/usb/type', str(r / 'usbtype'))
                .replace('\\"', '"')
                .replace('\\$', '$')
            )
            script = (
                f'F="{stage / "heat.log"}"\n'
                f'STAGE="{stage}"\n'
                f'BB=bb\n'
                f'CHARGE_BRIDGE=0; HOST_LOW_POWER=0; GUEST_THERMAL_MAP=0; HEAT_CAP=1\n'
                f'ONEOS_GUEST_EXYNOS_PERF=1; ONEOS_GUEST_POLICY0_MIN_CLAMP=1\n'
                f'CFL="{r / "none1"}"; OVER="{r / "none2"}"; BLCD="{r / "none3"}"; BSIOP="{r / "none4"}"\n'
                f'full() {{ :; }}\n'
                f'pidof() {{ [ "$1" = system_server ] && echo 1234; }}\n'
                f'timeout() {{\n'
                f'  shift 1\n'
                f'  echo "dumpsys_call" >> "{dumpsys_calls}"\n'
                f'  echo "Current temperatures from HAL"\n'
                f'  echo "mValue=35.0, mType=0, mName=SKIN,"\n'
                f'}}\n'
                f'sleep() {{\n'
                f'  cat "{p0 / "scaling_min_freq"}" >> "{observed_min}"\n'
                f'  c=$(cat "{tick_count}")\n'
                f'  c=$((c + 1))\n'
                f'  echo "$c" > "{tick_count}"\n'
                f'  [ "$c" -eq 6 ] && echo "128" > "{bl}"\n'
                f'  [ "$c" -ge 10 ] && : > "{stage / "data/oneos_rec_stop"}" || true\n'
                f'  return 0\n'
                f'}}\n'
                + local + '\n'
            )
            subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
            self.assertIn('400000', observed_min.read_text().splitlines())
            self.assertEqual('864000', (p0 / 'scaling_min_freq').read_text().strip())
            n_dumpsys = len(dumpsys_calls.read_text().splitlines())
            self.assertLess(n_dumpsys, 6, f'expected throttled dumpsys calls, got {n_dumpsys}')
            self.assertGreaterEqual(n_dumpsys, 3)

    def test_heat_cap_disabled_with_thermal_map_and_charge_bridge_throttles_dumpsys(self):
        hc_outer = slice_block(
            ONEOS_SWITCH,
            '    lvl=0; chl=0; chbl=0; slvl=0; llcd=-1; first=1; sfirst=1; tl=-1; lp=\'\'; htick=0; prev_on=-1; p0_saved=\'\'\n',
            '\n" </dev/null >/dev/null 2>&1 &',
        )
        for label, heat_cap, charge_bridge, skin_val in (
            ('heat_cap_0_map_1_bridge_1', '0', '1', '35.0'),
            ('heat_cap_1_empty_skin', '1', '0', ''),
        ):
            with self.subTest(case=label), tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                (stage / 'guest_mntns').write_text('mnt:[1]\n')
                p0 = r / 'policy0'
                p0.mkdir()
                (p0 / 'cpuinfo_min_freq').write_text('400000\n')
                (p0 / 'cpuinfo_max_freq').write_text('2000000\n')
                (p0 / 'scaling_min_freq').write_text('864000\n')
                (p0 / 'scaling_max_freq').write_text('2000000\n')
                bl = r / 'bl'
                bl.write_text('0\n')
                bt = r / 'btemp'
                bt.write_text('300\n')
                blcd = r / 'blcd'
                blcd.write_text('1\n')
                bsiop = r / 'bsiop'
                bsiop.write_text('100\n')
                dumpsys_calls = r / 'dumpsys_calls.log'
                dumpsys_calls.write_text('')
                cmd_calls = r / 'cmd_calls.log'
                cmd_calls.write_text('')
                tick_count = r / 'ticks.cnt'
                tick_count.write_text('0')
                local = (
                    hc_outer
                    .replace('/sys/devices/system/cpu/cpufreq/policy0', str(p0))
                    .replace('/sys/devices/system/cpu/cpufreq/policy*', str(p0))
                    .replace('/sys/class/backlight/*/brightness', str(bl))
                    .replace('/sys/class/power_supply/battery/temp', str(bt))
                    .replace('/sys/class/power_supply/battery/status', str(r / 'bstatus'))
                    .replace('/sys/class/power_supply/usb/type', str(r / 'usbtype'))
                    .replace('\\"', '"')
                    .replace('\\$', '$')
                )
                therm_reply = (
                    f'echo "Current temperatures from HAL"\n  echo "mValue={skin_val}, mType=0, mName=SKIN,"'
                    if skin_val else 'true'
                )
                script = (
                    f'F="{stage / "heat.log"}"\n'
                    f'STAGE="{stage}"\n'
                    f'BB=bb\n'
                    f'CHARGE_BRIDGE={charge_bridge}; HOST_LOW_POWER=0; GUEST_THERMAL_MAP=1; HEAT_CAP={heat_cap}\n'
                    f'ONEOS_GUEST_EXYNOS_PERF=1; ONEOS_GUEST_POLICY0_MIN_CLAMP=1\n'
                    f'CFL="{r / "none1"}"; OVER="{r / "none2"}"; BLCD="{blcd}"; BSIOP="{bsiop}"\n'
                    f'full() {{ :; }}\n'
                    f'pidof() {{ [ "$1" = system_server ] && echo 1234; }}\n'
                    f'timeout() {{\n'
                    f'  shift 1\n'
                    f'  case "$*" in\n'
                    f'    *dumpsys*thermalservice*)\n'
                    f'      echo "dumpsys_call" >> "{dumpsys_calls}"\n'
                    f'      {therm_reply}\n'
                    f'      ;;\n'
                    f'    *cmd*thermalservice*)\n'
                    f'      echo "$*" >> "{cmd_calls}"\n'
                    f'      ;;\n'
                    f'  esac\n'
                    f'}}\n'
                    f'sleep() {{\n'
                    f'  c=$(cat "{tick_count}")\n'
                    f'  c=$((c + 1))\n'
                    f'  echo "$c" > "{tick_count}"\n'
                    f'  [ "$c" -ge 12 ] && : > "{stage / "data/oneos_rec_stop"}" || true\n'
                    f'  return 0\n'
                    f'}}\n'
                    + local + '\n'
                )
                subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
                n_dumpsys = len(dumpsys_calls.read_text().splitlines())
                self.assertEqual(3, n_dumpsys, f'{label}: expected 3/12 throttled dumpsys calls, got {n_dumpsys}')
                self.assertEqual('864000', (p0 / 'scaling_min_freq').read_text().strip())
                if charge_bridge == '1':
                    self.assertEqual('1', blcd.read_text().strip())
                if skin_val:
                    self.assertEqual(1, len(cmd_calls.read_text().splitlines()))

    def test_thermal_override_skips_empty_pid_and_retries_failed_attempt(self):
        hc_outer = slice_block(
            ONEOS_SWITCH,
            '    lvl=0; chl=0; chbl=0; slvl=0; llcd=-1; first=1; sfirst=1; tl=-1; lp=\'\'; htick=0; prev_on=-1; p0_saved=\'\'\n',
            '\n" </dev/null >/dev/null 2>&1 &',
        )
        for label, failure in (
            ('missing_service_rc0', 'echo "cmd: Can\'t find service: thermalservice"'),
            ('nsenter_failed_rc1', 'return 1'),
        ):
            with self.subTest(case=label), tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                (stage / 'guest_mntns').write_text('mnt:[1]\n')
                p0 = r / 'policy0'
                p0.mkdir()
                (p0 / 'cpuinfo_min_freq').write_text('400000\n')
                (p0 / 'cpuinfo_max_freq').write_text('2000000\n')
                (p0 / 'scaling_min_freq').write_text('864000\n')
                (p0 / 'scaling_max_freq').write_text('2000000\n')
                bl = r / 'bl'
                bl.write_text('1\n')
                bt = r / 'btemp'
                bt.write_text('381\n')
                calls = r / 'calls.log'
                calls.write_text('')
                cmd_calls = r / 'cmd.cnt'
                cmd_calls.write_text('0')
                tick = r / 'tick.cnt'
                tick.write_text('0')
                local = (
                    hc_outer
                    .replace('/sys/devices/system/cpu/cpufreq/policy0', str(p0))
                    .replace('/sys/devices/system/cpu/cpufreq/policy*', str(p0))
                    .replace('/sys/class/backlight/*/brightness', str(bl))
                    .replace('/sys/class/power_supply/battery/temp', str(bt))
                    .replace('/sys/class/power_supply/battery/status', str(r / 'bstatus'))
                    .replace('/sys/class/power_supply/usb/type', str(r / 'usbtype'))
                    .replace('\\\\', '\\')
                    .replace('\\"', '"')
                    .replace('\\$', '$')
                )
                script = (
                    f'F="{stage / "heat.log"}"\n'
                    f'STAGE="{stage}"\n'
                    f'BB=bb\n'
                    f'CHARGE_BRIDGE=0; HOST_LOW_POWER=0; GUEST_THERMAL_MAP=1; HEAT_CAP=0\n'
                    f'ONEOS_GUEST_EXYNOS_PERF=0; ONEOS_GUEST_POLICY0_MIN_CLAMP=0\n'
                    f'CFL="{r / "none1"}"; OVER="{r / "none2"}"; BLCD="{r / "none3"}"; BSIOP="{r / "none4"}"\n'
                    f'full() {{ :; }}\n'
                    f'pidof() {{ [ "$1" = system_server ] && [ "$(cat "{tick}")" -ge 1 ] && echo 1234; }}\n'
                    f'timeout() {{\n'
                    f'  shift\n'
                    f'  echo "$*" >> "{calls}"\n'
                    f'  case "$*" in\n'
                    f'    *dumpsys*thermalservice*)\n'
                    f'      echo "Current temperatures from HAL"\n'
                    f'      echo "mValue=38.1, mType=0, mName=SKIN,"\n'
                    f'      ;;\n'
                    f'    *cmd*thermalservice*)\n'
                    f'      c=$(cat "{cmd_calls}")\n'
                    f'      c=$((c + 1))\n'
                    f'      echo "$c" > "{cmd_calls}"\n'
                    f'      if [ "$c" -eq 1 ]; then {failure}; fi\n'
                    f'      ;;\n'
                    f'  esac\n'
                    f'}}\n'
                    f'sleep() {{\n'
                    f'  c=$(cat "{tick}")\n'
                    f'  c=$((c + 1))\n'
                    f'  echo "$c" > "{tick}"\n'
                    f'  [ "$c" -ge 8 ] && : > "{stage}/data/oneos_rec_stop" || true\n'
                    f'  return 0\n'
                    f'}}\n'
                    + local + '\n'
                )
                subprocess.run(['sh', '-c', script], check=True, capture_output=True, text=True)
                call_lines = calls.read_text().splitlines()
                self.assertFalse(any('nsenter -t -m' in ln for ln in call_lines),
                                 f'{label}: tried nsenter with an empty pid: {call_lines}')
                self.assertGreaterEqual(sum('dumpsys' in ln for ln in call_lines), 2, label)
                self.assertEqual('2', cmd_calls.read_text().strip(),
                                 f'{label}: failed attempt was not retried exactly once')
                log_lines = (stage / 'heat.log').read_text().splitlines()
                status_lines = [ln for ln in log_lines if 'guest thermal status' in ln]
                self.assertEqual(2, len(status_lines), f'{label}: {status_lines}')
                self.assertIn('guest thermal status 0', status_lines[1])
                self.assertTrue(status_lines[1].endswith(': ok)'), status_lines[1])
                if label == 'missing_service_rc0':
                    self.assertIn("Can't find service", status_lines[0])
                else:
                    self.assertIn('rc=1', status_lines[0])

    def test_multi_stub_flags_and_soundfx_dedup(self):
        multi_blk = slice_block(
            ONEOS_SWITCH,
            '            MULTI_SFX=0\n',
            '\n            # Samsung\'s speaker tuning',
        )
        self.assertIn('--edm', multi_blk)
        self.assertIn('--cfms', multi_blk)
        self.assertIn('--perf', multi_blk)
        self.assertIn('--cota', multi_blk)
        self.assertIn('--netd', multi_blk)
        self.assertIn('--camera', multi_blk)
        self.assertIn('--soundfx', multi_blk)
        self.assertIn('--screenwatch', multi_blk)

        expanded = expand_sh_quoted(
            'SFX_MULTI_RUNNING=0\n' + UIA_SOUNDFX_RAW,
            {
                'ONEOS_GUEST_DOLBY': '1',
                'HOST_TAB_S9_FE': '0',
                'GUEST_ONEUI': '0',
                'GUEST_OPLUS': '1',
                'ONEOS_GUEST_DISABLE_MUSICFX': '1',
                'ONEOS_GUEST_DISABLE_AUDIOX_RETRY': '1',
                'STAGE': '/tmp/nonexistent_stage',
                'BB': 'bb',
            },
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            stage.mkdir()
            (stage / 'OneOSEdmStub.dex').write_text('dex')
            calls = r / 'calls.log'
            calls.write_text('')
            script = (
                f'PID=99; MULTI_SFX=1; SFX_MULTI_RUNNING=0\n'
                f'ps() {{ printf "ARGS\\n"; }}\n'
                f'sleep() {{ :; }}\n'
                f'pidof() {{ :; }}\n'
                f'bb() {{\n'
                f'  [ "$1" = "nohup" ] && {{ echo "nohup $*" >> "{calls}"; return 0; }}\n'
                f'  [ "$1" = "timeout" ] && shift 2\n'
                f'  [ "$1" = "bb" ] && shift\n'
                f'  [ "$1" = "nsenter" ] && shift 4\n'
                f'  [ "$1" = "/system/bin/sh" ] && shift 2\n'
                f'  cmd="$1"; shift\n'
                f'  case "$cmd" in\n'
                f'    /system/bin/dumpsys) echo "SoundEffectsActivity AudioxService" ;;\n'
                f'    /system/bin/pm) [ "$1" = "list" ] && printf "package:com.android.musicfx\\npackage:com.oplus.audio.effectcenter\\n" || echo "pm $*" >> "{calls}" ;;\n'
                f'    /system/bin/am) echo "am $*" >> "{calls}" ;;\n'
                f'  esac\n'
                f'}}\n'
                + expanded.replace('/tmp/nonexistent_stage', str(stage)) + '\n'
            )
            subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
            logged = calls.read_text().splitlines()
            self.assertFalse(any('OneOSSoundFx' in ln for ln in logged))
            self.assertIn('pm disable-user --user 0 com.android.musicfx', logged)
            self.assertIn('pm disable --user 0 com.oplus.audio.effectcenter/.service.AudioxService', logged)

    def test_policy0_min_freq_before_restore_and_negative_bt_and_bt_offload_cap(self):
        sw = (ROOT / 'switcher' / 'assets' / 'oneos_switch.sh').read_text(encoding='utf-8')
        ret = (ROOT / 'switcher' / 'assets' / 'return_to_oneui.sh').read_text(encoding='utf-8')
        gp = (ROOT / 'switcher' / 'assets' / 'guest_props.sh').read_text(encoding='utf-8')
        self.assertIn('policy0_scaling_min_freq.before', sw)
        self.assertIn('policy0_scaling_min_freq.before', ret)
        self.assertIn('_bt_abs=\\$((-bt))', sw)
        self.assertIn('persist.bluetooth.a2dp_offload.cap', gp)

    def test_oplus_cpuinfo_and_battery_capacity_props(self):
        cpu_blk = slice_block(
            GUEST_PROPS,
            '    if [ "$GUEST_OPLUS" = 1 ] && [ "${ONEOS_GUEST_OPLUS_CPU:-1}" = 1 ]; then\n',
            '\n    # ColorOS runtime perf & trace hygiene',
        )
        for key in (
            'ro.product.oplus.cpuinfo',
            'ro.product.cpuinfo',
            'ro.vendor.soc.model.part_name',
            'ro.product.cputype',
            'ro.product.batterycapacity',
        ):
            self.assertIn(key, cpu_blk)
        self.assertIn('charge_full_design', cpu_blk)
        self.assertIn('charge_full', cpu_blk)

        # Exercise shell logic in POSIX sh with mocked s5e8855 + sysfs charge_full_design
        import shutil
        sh_bin = shutil.which('sh')
        if not sh_bin:
            return
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            host = r / 'host'
            ovr = r / 'ovr'
            new = r / 'new'
            host.write_text('ro.product.cpuinfo\n', encoding='utf-8')
            ovr.write_text('', encoding='utf-8')
            new.write_text('ro.product.cpuinfo=Qualcomm\nro.product.cputype=Octa\n', encoding='utf-8')
            ps = r / 'charge_full_design'
            ps.write_text('4905000\n', encoding='utf-8')
            blk = cpu_blk.replace('/sys/class/power_supply/battery/charge_full_design', str(ps))
            blk = blk.replace('/sys/class/power_supply/battery/charge_full', str(r / 'missing'))
            rp = r / 'rp'
            rp_log = r / 'rp.log'
            rp.write_text(f'#!/bin/sh\necho "$*" >> "{rp_log}"\n', encoding='utf-8')
            rp.chmod(0o755)
            script = (
                f'GUEST_OPLUS=1; ONEOS_GUEST_OPLUS_CPU=1; HOST="{host}"; OVR="{ovr}"; NEW="{new}"; RP="{rp}"\n'
                'getprop() {\n'
                '  case "$1" in\n'
                '    ro.soc.model) echo s5e8855 ;;\n'
                '    ro.product.cpuinfo) echo old_cpu ;;\n'
                '  esac\n'
                '}\n'
                'drop_new() {\n'
                '  _dn_t="$NEW.dn"\n'
                '  grep -v "^$1=" "$NEW" > "$_dn_t" 2>/dev/null || : > "$_dn_t"\n'
                '  mv "$_dn_t" "$NEW"\n'
                '}\n'
                + blk + '\n'
            )
            subprocess.run([sh_bin, '-ec', script], check=True, capture_output=True, text=True)
            new_txt = new.read_text(encoding='utf-8')
            self.assertIn('ro.product.oplus.cpuinfo=s5e8855\n', new_txt)
            self.assertIn('ro.vendor.soc.model.part_name=s5e8855\n', new_txt)
            self.assertIn('ro.product.batterycapacity=4905\n', new_txt)
            self.assertNotIn('ro.product.cputype=', new_txt)
            self.assertIn('ro.product.cpuinfo=old_cpu\n', ovr.read_text(encoding='utf-8'))
            self.assertIn('-n ro.product.cpuinfo s5e8855\n', rp_log.read_text(encoding='utf-8'))

if __name__ == '__main__':
    unittest.main()
