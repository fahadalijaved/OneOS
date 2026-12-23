#!/usr/bin/env python3
"""Verify battery, RAM, ICharger bridge, Horae disable, auto-OTI, and watcher optimizations."""
from pathlib import Path
import glob
import hashlib
import json
import os
import platform
import shutil
import struct
import subprocess
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'
PATCHES = ROOT / 'switcher/patches'

GUEST_PROPS = (ASSETS / 'guest_props.sh').read_text(encoding='utf-8')
GUEST_PREPARE = (ASSETS / 'guest_prepare.sh').read_text(encoding='utf-8')
GUEST_START = (ASSETS / 'guest_start.sh').read_text(encoding='utf-8')
ONEOS_SWITCH = (ASSETS / 'oneos_switch.sh').read_text(encoding='utf-8')
RETURN_TO_ONEUI = (ASSETS / 'return_to_oneui.sh').read_text(encoding='utf-8')


def slice_block(text, start, end):
    assert start in text, f'missing start anchor: {start!r}'
    after = text.split(start, 1)[1]
    assert end in after, f'missing end anchor: {end!r}'
    return start + after.split(end, 1)[0]


def expand_sh_quoted(raw_block, switch_vars):
    harness = '\n'.join(f'{k}={subprocess.list2cmdline([str(v)])}' for k, v in switch_vars.items())
    harness += f'\n_EXPANDED="\n{raw_block}\n"\nprintf "%s\\n" "$_EXPANDED"\n'
    expanded = subprocess.run(['sh', '-ec', harness], check=True, capture_output=True, text=True).stdout
    subprocess.run(['sh', '-n'], input=expanded, check=True, capture_output=True, text=True)
    return expanded


@unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
class ShellOptimizationsTest(unittest.TestCase):
    def test_horae_disable_in_guest_props(self):
        block = slice_block(
            GUEST_PROPS,
            '    HR=persist.sys.horae.enable\n',
            '\n    RE=debug.renderengine.backend',
        )

        def run_horae(has_oplus=True, new_lines='persist.sys.horae.enable=1\n', host_has=False, has_service=False, env_over=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                rootfs = r / 'rootfs'
                if has_oplus:
                    (rootfs / 'system/framework').mkdir(parents=True)
                    (rootfs / 'system/framework/oplus-services.jar').write_text('jar')
                host = r / 'host.txt'
                host.write_text('persist.sys.horae.enable\n' if host_has else '')
                new = r / 'new.txt'
                new.write_text(new_lines)
                ovr = r / 'ovr.txt'
                ovr.write_text('')
                rp_log = r / 'rp.log'
                rp = r / 'rp'
                rp.write_text(f'#!/bin/sh\necho "$*" >> "{rp_log}"\n')
                rp.chmod(0o755)
                svc_out = 'Service horae: found' if has_service else 'Service horae: not found'
                prelude = (
                    f'ROOTFS="{rootfs}"\n'
                    f'HOST="{host}"\n'
                    f'NEW="{new}"\n'
                    f'OVR="{ovr}"\n'
                    f'RP="{rp}"\n'
                    f'timeout() {{ shift; "$@"; }}\n'
                    f'service() {{ echo "{svc_out}"; }}\n'
                    f'getprop() {{ [ "$1" = persist.sys.horae.enable ] && echo 1; return 0; }}\n'
                )
                env = {**os.environ, **(env_over or {})}
                res = subprocess.run(['sh', '-ec', prelude + block], env=env, check=True, capture_output=True, text=True)
                return res.stdout, new.read_text(), ovr.read_text(), rp_log.read_text() if rp_log.exists() else ''

        out, new_t, ovr_t, _ = run_horae()
        self.assertIn('persist.sys.horae.enable=0\n', new_t)
        self.assertNotIn('persist.sys.horae.enable=1', new_t)
        self.assertIn('stops Horae retry loops', out)
        self.assertEqual('', ovr_t)

        # Even if build.prop didn't set it, ColorOS guest still gets =0.
        _, new_unset, _, _ = run_horae(new_lines='')
        self.assertIn('persist.sys.horae.enable=0\n', new_unset)

        # If host already runs horae, leave alone.
        _, new_svc, _, _ = run_horae(has_service=True)
        self.assertIn('persist.sys.horae.enable=1\n', new_svc)

        # Opt-out leaves it alone.
        _, new_opt, _, _ = run_horae(env_over={'ONEOS_GUEST_DISABLE_HORAE': '0'})
        self.assertIn('persist.sys.horae.enable=1\n', new_opt)

        # Also in --recover guest(k) list.
        self.assertIn('k == "persist.sys.horae.enable"', GUEST_PROPS)

    def test_exynos_a2dp_offload_cap_includes_aac(self):
        bt_block = slice_block(
            GUEST_PROPS,
            '    SAMCAP=$(getprop persist.bluetooth.samsung.a2dp_offload.cap)\n',
            '\n    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$GUEST_OPLUS" = 0 ]; then',
        )

        def run_bt(soc='Samsung', samcap='sbc-aptx-ssc-hifi', aosp_sup='', bt_sw=False, bt_mod=False, env_over=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                stage.mkdir()
                if bt_sw:
                    (stage / 'guest_bt_sw').write_text('module\n')
                if bt_mod:
                    (stage / 'guest_bt_mod').write_text('module\n')
                new = r / 'new.txt'
                new.write_text('persist.bluetooth.a2dp_offload.cap=old\n')
                prelude = (
                    f'STAGE="{stage}"\n'
                    f'NEW="{new}"\n'
                    'getprop() {\n'
                    '  case "$1" in\n'
                    f'    persist.bluetooth.samsung.a2dp_offload.cap) echo "{samcap}" ;;\n'
                    f'    ro.soc.manufacturer) echo "{soc}" ;;\n'
                    f'    ro.bluetooth.a2dp_offload.supported) echo "{aosp_sup}" ;;\n'
                    '  esac\n'
                    '  return 0\n'
                    '}\n'
                )
                env = {**os.environ, **(env_over or {})}
                res = subprocess.run(['sh', '-ec', prelude + bt_block], env=env, check=True, capture_output=True, text=True)
                return res.stdout, new.read_text().splitlines()

        for soc, samcap, exp_cap in [
            ('Samsung', 'sbc-aptx-ssc-hifi', 'sbc-aptx-aac'),
            ('S.LSI', 'sbc-aptx-ssc-hifi', 'sbc-aptx-aac'),
            ('Samsung', 'sbc-aac-aptx-aac', 'sbc-aac-aptx'),
            ('Samsung', 'sbc-aptx-ldac-ssc', 'sbc-aptx-ldac-aac'),
            ('Samsung', 'ssc-hifi', 'sbc-aac'),
        ]:
            with self.subTest(soc=soc, samcap=samcap):
                out, lines = run_bt(soc=soc, samcap=samcap)
                self.assertIn(f'persist.bluetooth.a2dp_offload.cap={exp_cap}', lines)
                self.assertIn('ro.bluetooth.a2dp_offload.supported=true', lines)
                self.assertIn('persist.bluetooth.a2dp_offload.disabled=false', lines)
                self.assertNotIn('persist.bluetooth.a2dp_offload.cap=old', lines)
                self.assertIn(f'persist.bluetooth.a2dp_offload.cap={exp_cap}', out)

        for label, kwargs in [
            ('qti', {'soc': 'QTI'}),
            ('opt_out', {'env_over': {'ONEOS_GUEST_BT_OFFLOAD': '1'}}),
            ('bt_sw', {'bt_sw': True}),
            ('bt_mod', {'bt_mod': True}),
            ('already_supported', {'aosp_sup': 'true'}),
        ]:
            with self.subTest(skip=label):
                out, lines = run_bt(**kwargs)
                self.assertEqual(['persist.bluetooth.a2dp_offload.cap=old'], lines)
                self.assertEqual('', out)

    def test_auto_oti_in_guest_prepare_and_ui_activator(self):
        vrr_block = slice_block(
            GUEST_PREPARE,
            'rm -f "$VRRDATA"\n',
            '\n\necho "=== 5.4 $(date +%T) VRR config ==="',
        )
        # Stock ColorOS 17 Find X9 Ultra config omits darkmode_enable and sets hw_nit_limit=30 +
        # histogram_enable=true + hw_nit_lower_limit_dark=[30,2000]
        stock_vrr = json.dumps([
            {'version': 20260420},
            {
                'touch_idle': True,
                'hw_enable': True,
                'sw_enable': True,
                'hw_nit_limit': 30,
                'hw_nit_limit_pwm': 30,
                'histogram_enable': True,
                'hw_nit_lower_limit_dark': [30, 2000],
            },
            {'record_reduce_rate_config': {'virtual:com.oplus.screenrecorder': 3}},
        ], indent=4) + '\n'
        explicit_dm_vrr = json.dumps([
            {'version': 20260420},
            {
                'touch_idle': True,
                'darkmode_enable': False,
                'hw_nit_limit': 30,
                'hw_nit_limit_pwm': 30,
                'histogram_enable': True,
                'hw_nit_lower_limit_dark': [30, 2000],
            },
            {'record_reduce_rate_config': {'virtual:com.oplus.screenrecorder': 3}},
        ], indent=4) + '\n'
        compact_arr_vrr = (
            '[\n'
            '    {\n'
            '        "version": 20260420\n'
            '    },\n'
            '    {\n'
            '        "touch_idle": true,\n'
            '        "hw_enable": true,\n'
            '        "sw_enable": true,\n'
            '        "hw_nit_limit": 30,\n'
            '        "hw_nit_limit_pwm": 30,\n'
            '        "histogram_enable": true,\n'
            '        "hw_nit_lower_limit_dark": [30,2000],\n'
            '        "hw_nit_lower_limit_light": [10,1500],\n'
            '        "hw_nit_lower_limit": [30]\n'
            '    },\n'
            '    {\n'
            '        "record_reduce_rate_config": {\n'
            '            "virtual:com.oplus.screenrecorder": 3\n'
            '        }\n'
            '    }\n'
            ']\n'
        )

        def run_vrr(adaptive=None, has_dyn=False, soc='S.LSI', model='SM-S721B', optical=True, env_over=None, vrr_json=stock_vrr):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                if adaptive is not None:
                    (stage / 'adaptive_panel').write_text(f'{adaptive}\n')
                if has_dyn:
                    (stage / 'oplus_features_config.xml').write_text(
                        '<oplus-config>\n    <oplus-feature name="oplus.software.display.dynamic_fps_switch"/>\n</oplus-config>\n'
                    )
                ff = r / 'floating_feature.xml'
                fp_val = 'optical,sensor' if optical else 'ultrasonic'
                ff.write_text(
                    '<SecFloatingFeatureSet>\n'
                    f'<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>{fp_val}</SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>\n'
                    '</SecFloatingFeatureSet>\n'
                )
                vrrcfg = r / 'oplus_vrr_config.json'
                vrrcfg.write_text(vrr_json)
                vrrdata = stage / 'data/oplus_vrr_config.json'
                bin_dir = r / 'bin'
                bin_dir.mkdir()
                for n in ('chown', 'bb'):
                    p = bin_dir / n
                    p.write_text('#!/bin/sh\nexit 0\n')
                    p.chmod(0o755)
                prelude = (
                    f'export PATH="{bin_dir}:{os.environ.get("PATH", "")}"\n'
                    f'STAGE="{stage}"\n'
                    f'VRRCFG="{vrrcfg}"\n'
                    f'VRRDATA="{vrrdata}"\n'
                    f'BB="{bin_dir / "bb"}"\n'
                    f'getprop() {{ case "$1" in ro.soc.manufacturer) echo "{soc}" ;; ro.product.model) echo "{model}" ;; esac; return 0; }}\n'
                )
                block = vrr_block.replace('/system/etc/floating_feature.xml', str(ff))
                env = {**os.environ, **(env_over or {})}
                res = subprocess.run(['sh', '-ec', prelude + block], env=env, check=True, capture_output=True, text=True)
                staged = json.loads(vrrdata.read_text()) if vrrdata.exists() else None
                marker = (stage / 'data/oneos_oti_enabled').exists()
                return res.stdout, staged, marker

        # S24 FE & A56: adaptive_panel=1 + dynamic_fps_switch + optical -> OTI stays ON, inserts
        # darkmode_enable=true, sets hw_nit_limit/pwm=-1, histogram_enable=false, clears
        # hw_nit_lower_limit* arrays (both multi-line and compact single-line), screenrec=3 (uncapped by default).
        for allow_model, allow_soc in [('SM-S721B', 'S.LSI'), ('SM-A566B', 'Samsung')]:
            for label, payload in [
                ('stock_no_dm', stock_vrr),
                ('explicit_dm_false', explicit_dm_vrr),
                ('compact_arr', compact_arr_vrr),
            ]:
                with self.subTest(model=allow_model, label=label):
                    out_ok, st_ok, mk_ok = run_vrr(
                        adaptive=1, has_dyn=True, soc=allow_soc, model=allow_model, optical=True, vrr_json=payload
                    )
                    self.assertTrue(mk_ok)
                    self.assertTrue(st_ok[1]['touch_idle'])
                    self.assertTrue(st_ok[1]['darkmode_enable'])
                    self.assertEqual(-1, st_ok[1]['hw_nit_limit'])
                    self.assertEqual(-1, st_ok[1]['hw_nit_limit_pwm'])
                    self.assertFalse(st_ok[1]['histogram_enable'])
                    self.assertEqual([], st_ok[1]['hw_nit_lower_limit_dark'])
                    if 'hw_nit_lower_limit_light' in st_ok[1]:
                        self.assertEqual([], st_ok[1]['hw_nit_lower_limit_light'])
                    if 'hw_nit_lower_limit' in st_ok[1]:
                        self.assertEqual([], st_ok[1]['hw_nit_lower_limit'])
                    self.assertEqual(3, st_ok[2]['record_reduce_rate_config']['virtual:com.oplus.screenrecorder'])
                    self.assertIn('touch idle (OTI) on (discrete <=120 Hz panel', out_ok)

        # 240 Hz LTPO/VRR panel (adaptive_panel=0): OTI forced OFF.
        out_vrr, st_vrr, mk_vrr = run_vrr(adaptive=0, has_dyn=True, soc='QTI', model='SM-S928B', optical=False)
        self.assertFalse(mk_vrr)
        self.assertFalse(st_vrr[1]['touch_idle'])
        self.assertIn('touch idle (OTI) off', out_vrr)

        # 0.5.62: optical-FOD phones (A55 / A36) get Auto-OTI too (physical mode held at 120 Hz).
        for opt_model, opt_soc in [('SM-A556B', 'Samsung'), ('SM-A366B', 'QTI')]:
            with self.subTest(optical=opt_model):
                out_opt, st_opt, mk_opt = run_vrr(adaptive=1, has_dyn=True, soc=opt_soc, model=opt_model, optical=True)
                self.assertTrue(mk_opt)
                self.assertTrue(st_opt[1]['touch_idle'])
                self.assertIn('touch idle (OTI) on (discrete <=120 Hz panel', out_opt)
        _, st_optoff, mk_optoff = run_vrr(adaptive=1, has_dyn=True, soc='QTI', model='SM-A366B', optical=True,
                                          env_over={'ONEOS_GUEST_OTI': '0'})
        self.assertFalse(mk_optoff)
        self.assertFalse(st_optoff[1]['touch_idle'])

        # Non-optical discrete <=120 Hz panel: Auto-OTI stays ON.
        out_nonopt, st_nonopt, mk_nonopt = run_vrr(adaptive=1, has_dyn=True, soc='Samsung', model='SM-S921B', optical=False)
        self.assertTrue(mk_nonopt)
        self.assertTrue(st_nonopt[1]['touch_idle'])
        self.assertIn('touch idle (OTI) on (discrete <=120 Hz panel', out_nonopt)

        # Explicit ONEOS_GUEST_OTI=0 on S24 FE overrides auto.
        _, st_off, mk_off = run_vrr(adaptive=1, has_dyn=True, model='SM-S721B', optical=True, env_over={'ONEOS_GUEST_OTI': '0'})
        self.assertFalse(mk_off)
        self.assertFalse(st_off[1]['touch_idle'])

        # guest_props.sh sets debug.sf.show_refresh_rate_overlay_render_rate=1 when data/oneos_oti_enabled exists
        render_prop_blk = slice_block(
            GUEST_PROPS,
            '    if [ -f "$STAGE/data/oneos_oti_enabled" ] && [ ! -L "$STAGE/data/oneos_oti_enabled" ]; then\n',
            '\n    # Vsync phase offsets on a phone',
        )
        for has_mk in (True, False):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                if has_mk:
                    (stage / 'data/oneos_oti_enabled').write_text('')
                added = r / 'added.txt'; added.write_text('')
                ovr = r / 'ovr.txt'; ovr.write_text('')
                rp_log = r / 'rp.log'
                rp = r / 'rp'
                rp.write_text(f'#!/bin/sh\necho "$*" >> "{rp_log}"\n')
                rp.chmod(0o755)
                prelude = f'STAGE="{stage}"\nADDED="{added}"\nOVR="{ovr}"\nRP="{rp}"\ngetprop() {{ :; }}\n'
                subprocess.run(['sh', '-ec', prelude + render_prop_blk], check=True)
                if has_mk:
                    self.assertIn('debug.sf.show_refresh_rate_overlay_render_rate 1', rp_log.read_text())
                    self.assertIn('debug.sf.show_refresh_rate_overlay_render_rate\n', added.read_text())
                else:
                    self.assertFalse(rp_log.exists())

        # UI Activator OTI gate honors data/oneos_oti_enabled + GUEST_ORR_DYN.
        uia_oti = slice_block(
            ONEOS_SWITCH,
            '            if [ -f $STAGE/data/oneos_oti_enabled ] && [ ! -L $STAGE/data/oneos_oti_enabled ] && [ $GUEST_ORR_DYN = 1 ]; then\n',
            '\n            # 0.5.37 (owner, A36 ColorOS:',
        )
        for has_mk, dyn, expect_disable in [(True, '1', False), (False, '1', True), (True, '0', True)]:
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                if has_mk:
                    (stage / 'data/oneos_oti_enabled').write_text('')
                log = r / 'cmds.log'
                bb = r / 'bb'
                bb.write_text(f'#!/bin/sh\necho "$*" >> "{log}"\nexit 0\n')
                bb.chmod(0o755)
                exp = expand_sh_quoted(uia_oti, {'STAGE': stage, 'GUEST_ORR_DYN': dyn, 'BB': bb})
                res = subprocess.run(['sh', '-ec', f'PID=99\n{exp}'], check=True, capture_output=True, text=True)
                cmds = log.read_text() if log.exists() else ''
                if expect_disable:
                    self.assertIn('dumpsys oplus_vrr_service oti false', cmds)
                else:
                    self.assertEqual('', cmds)
                    self.assertIn('ColorOS touch idle on', res.stdout)

    def test_low_ram_and_background_freezer_tuning(self):
        # Must run AFTER user 0 unlock + Home activated so SettingsProvider persists device_config
        # and ColorOS Athena's setProcessLimit(96) override is cleared.
        home_idx = ONEOS_SWITCH.index("echo '[UI Activator] Home activated!'")
        tune_idx = ONEOS_SWITCH.index('ONEOS_GUEST_LOW_RAM_TUNE')
        self.assertGreater(tune_idx, home_idx)

        uia_ram = slice_block(
            ONEOS_SWITCH,
            '            if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_LOW_RAM_TUNE:-1}\\" = 1 ]; then\n',
            '\n            # ColorOS lock screen depth effect',
        )

        def run_ram(mem_kb, guest_oplus='1', toggle='1'):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                (stage / 'data/oneos_edm_stub.dex').write_bytes(b'dex')
                meminfo = r / 'meminfo'
                meminfo.write_text(f'MemTotal:       {mem_kb} kB\n')
                log = r / 'cmds.log'
                bb = r / 'bb'
                bb.write_text(f'#!/bin/sh\necho "$*" >> "{log}"\nexit 0\n')
                bb.chmod(0o755)
                exp = expand_sh_quoted(uia_ram, {
                    'GUEST_OPLUS': guest_oplus,
                    'ONEOS_GUEST_LOW_RAM_TUNE': toggle,
                    'STAGE': stage,
                    'BB': bb,
                }).replace('/proc/meminfo', str(meminfo))
                res = subprocess.run(['sh', '-ec', f'PID=999999\n{exp}'], check=True, capture_output=True, text=True)
                cmds = log.read_text().splitlines() if log.exists() else []
                return res.stdout, cmds

        # 8 GB host (S24 FE ~7.4 GB usable): sets use_freezer, debounce=5000, max_cached_processes=20,
        # and clears Athena's setProcessLimit(96) via OneOSEdmStub --set-process-limit -1.
        out8, cmds8 = run_ram(7759462)
        self.assertTrue(any('activity_manager_native_boot use_freezer true' in c for c in cmds8))
        self.assertTrue(any('activity_manager_native_boot freeze_debounce_timeout 5000' in c for c in cmds8))
        self.assertTrue(any('activity_manager max_cached_processes 20' in c for c in cmds8))
        self.assertTrue(any('OneOSEdmStub --set-process-limit -1' in c for c in cmds8))
        self.assertIn('max_cached_processes=20', out8)
        self.assertIn('process_limit=-1', out8)

        # 16 GB host (Ultra): sets debounce=5000, leaves max_cached_processes & process limit untouched
        out16, cmds16 = run_ram(15800000)
        self.assertTrue(any('freeze_debounce_timeout 5000' in c for c in cmds16))
        self.assertFalse(any('max_cached_processes' in c for c in cmds16))
        self.assertFalse(any('--set-process-limit' in c for c in cmds16))
        self.assertIn('default cache limit kept', out16)

        # Opt-out and non-ColorOS: no-op
        _, cmds_off = run_ram(7759462, toggle='0')
        self.assertEqual([], cmds_off)
        _, cmds_non = run_ram(7759462, guest_oplus='0')
        self.assertEqual([], cmds_non)

    def test_urcc_vintf_declares_icharger_v12(self):
        awk_blk = slice_block(
            ONEOS_SWITCH,
            '    $BB awk -v add_chg="$CHARGER_VINTF" \'/<\\/manifest>/ {',
            '\n    chmod 644 "$URCC_COPY"',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            frag = r / 'hyper.xml'
            frag.write_text('<manifest version="1.0" type="device">\n</manifest>\n')
            out_yes = r / 'yes.xml'
            out_no = r / 'no.xml'
            subprocess.run(['sh', '-ec', f'BB=""; CHARGER_VINTF=1; URCC_FRAG="{frag}"; URCC_COPY="{out_yes}"\n{awk_blk}'], check=True)
            subprocess.run(['sh', '-ec', f'BB=""; CHARGER_VINTF=0; URCC_FRAG="{frag}"; URCC_COPY="{out_no}"\n{awk_blk}'], check=True)
            yes_txt = out_yes.read_text()
            no_txt = out_no.read_text()
            self.assertIn('<name>vendor.oplus.hardware.urcc</name>', yes_txt)
            self.assertIn('<name>vendor.oplus.hardware.charger</name>', yes_txt)
            self.assertIn('<version>12</version>', yes_txt)
            self.assertIn('<fqname>ICharger/default</fqname>', yes_txt)
            self.assertIn('<name>vendor.oplus.hardware.urcc</name>', no_txt)
            self.assertNotIn('vendor.oplus.hardware.charger', no_txt)

    def test_dt2w_wake_fifo_unblocks_immediately_and_log_rotation(self):
        # Verify dt2w wake FIFO setup & instant wake latency (<1s vs 2s timeout) on shells with read -t
        # (Android busybox ash / mksh / bash), AND clean fallback to USE_WF=0 on dash (no read -t).
        with tempfile.TemporaryDirectory() as td:
            wf = Path(td) / 'wake.fifo'
            script = f'''
WF="{wf}"
USE_WF=0
if mkfifo "$WF" && chmod 666 "$WF"; then
    if exec 9<>"$WF"; then
        echo w >&9
        if read -t 1 _ <&9 2>/dev/null; then USE_WF=1; fi
    fi
fi
if [ "$USE_WF" = 1 ]; then
    ( sleep 0.05; echo w > "$WF" ) &
    read -t 2 _ <&9 || exit 3
    echo WOKEN
else
    echo FALLBACK
fi
'''
            t0 = time.monotonic()
            res = subprocess.run(['bash', '-ec', script], check=True, capture_output=True, text=True)
            dt = time.monotonic() - t0
            self.assertEqual('WOKEN', res.stdout.strip())
            self.assertLess(dt, 1.0)

            wf.unlink(missing_ok=True)
            res_fb = subprocess.run(['dash', '-ec', script], check=True, capture_output=True, text=True)
            self.assertEqual('FALLBACK', res_fb.stdout.strip())

        # Verify charge_watch & net_watch/apex_watch/watchdog_feeder contain rotation + throttles
        self.assertIn('sleep 180', ONEOS_SWITCH)
        self.assertIn('if [ \\$n -le 18 ] || [ \\$((n % 5)) -eq 0 ]; then', ONEOS_SWITCH)
        self.assertIn('charge_watch.log.tmp', ONEOS_SWITCH)
        self.assertIn('net_watch.log" "$STAGE/apex_watch.log"', ONEOS_SWITCH)
        self.assertIn('262144', GUEST_PREPARE)
        self.assertIn('USE_WF=1', GUEST_START)


class UrccChargerJavaAndDexTest(unittest.TestCase):
    def test_icharger_abi_and_shipped_dex(self):
        dex_bytes = (ASSETS / 'OneOSEdmStub.dex').read_bytes()
        for needle in (
            b'vendor.oplus.hardware.charger.ICharger/default',
            b'868f0bbef40e886a9d0f2c16520c828858cc2980',
            b'/data/oneos_dt2w_wake',
            b'CHARGER_READY ',
            b'set_fod_rect,',
            b'fod_enable,1,1,0',
            b'fod_lp_mode,1',
            b'--set-process-limit',
        ):
            self.assertIn(needle, dex_bytes, f'missing {needle!r} in OneOSEdmStub.dex')

        sdk = os.environ.get('ANDROID_HOME') or '/opt/android-sdk'
        ajs = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if not ajs:
            self.skipTest(f'no android.jar under {sdk}')
        aj = ajs[-1]
        harness = r'''
import java.util.*;
public class TestChargerAbi {
    public static void main(String[] args) {
        if (!"vendor.oplus.hardware.charger.ICharger/default".equals(OneOSUrccBridge.CHARGER_SERVICE_NAME))
            throw new AssertionError("bad service name");
        if (!"vendor.oplus.hardware.charger.ICharger".equals(OneOSUrccBridge.CHARGER_DESCRIPTOR))
            throw new AssertionError("bad descriptor");
        if (OneOSUrccBridge.CHARGER_INTERFACE_VERSION != 12)
            throw new AssertionError("bad version");
        if (!"868f0bbef40e886a9d0f2c16520c828858cc2980".equals(OneOSUrccBridge.CHARGER_INTERFACE_HASH))
            throw new AssertionError("bad hash");

        Set<Integer> expectedStrings = new HashSet<>(Arrays.asList(
            8, 13, 15, 17, 23, 38, 50, 51, 52, 53, 55, 56, 59, 67, 73, 76, 79,
            109, 110, 113, 114, 125, 126, 128, 130, 131, 132, 133, 134
        ));
        for (int c = 1; c <= 134; c++) {
            boolean got = OneOSUrccBridge.isChargerStringTx(c);
            boolean exp = expectedStrings.contains(c);
            if (got != exp) throw new AssertionError("tx " + c + " string mismatch: got=" + got + " exp=" + exp);
        }

        if (!"0".equals(OneOSUrccBridge.handleChargerGetChgConfig(31, "30", 1, 3290, 4700)))
            throw new AssertionError("type 31 must return 0 for getDataFromHalByUpdate");
        if (!"0".equals(OneOSUrccBridge.handleChargerGetChgConfig(21, "", 0, 3290, 4700)))
            throw new AssertionError("type 21 must return 0 for graphite battery");
        for (int t : new int[] {0, 1, 4, 6, 24}) {
            if (!"0".equals(OneOSUrccBridge.handleChargerGetChgConfig(t, "", 1, 3290, 4700)))
                throw new AssertionError("old interface int config " + t + " must return 0");
        }
        String upd = OneOSUrccBridge.handleChargerGetChgConfig(30, "Update", 1, 3290, 4700);
        System.out.println(upd);

        // Verify 15W AFC, 25W PDIC_APDO VOOC, 45W PDIC_APDO SuperVOOC, latch, unplug reset, and opt-out.
        OneOSUrccBridge.SamsungChargeInfo slow = OneOSUrccBridge.detectSamsungCharge(
                true, true, "Charging", "USB", "Standard", 0, 0, 0, 5000, -500, null);
        if (slow.uiIconType != 0 || slow.uiPower != 0 || slow.fastCharge != 0)
            throw new AssertionError("expected slow=0");

        OneOSUrccBridge.SamsungChargeInfo c15 = OneOSUrccBridge.detectSamsungCharge(
                true, true, "Charging", "AFC", "Fast", 0, 1, 15000, 9000, -1500, null);
        if (c15.uiIconType != 1 || c15.uiPower != 15 || c15.fastCharge != 1 || c15.isSupportSpeedCharge != 0)
            throw new AssertionError("expected 15W AFC fast");

        OneOSUrccBridge.SamsungChargeInfo c25 = OneOSUrccBridge.detectSamsungCharge(
                true, true, "Charging", "PDIC_APDO", "Fast", 1, 1, 25000000, 3976, 3640, null);
        if (c25.uiIconType != 2 || c25.uiPower != 25 || c25.ppsCharging != 1 || c25.isSupportSpeedCharge != 1)
            throw new AssertionError("expected 25W VOOC");

        OneOSUrccBridge.SamsungChargeInfo c45 = OneOSUrccBridge.detectSamsungCharge(
                true, true, "Charging", "PDIC_APDO", "Fast", 1, 1, 45000, 4100, 7500, null);
        if (c45.uiIconType != 3 || c45.uiPower != 45 || c45.ppsCharging != 1 || c45.isSupportSpeedCharge != 1)
            throw new AssertionError("expected 45W SuperVOOC");

        OneOSUrccBridge.SamsungChargeInfo latched = OneOSUrccBridge.detectSamsungCharge(
                true, true, "Charging", "PDIC_APDO", "Fast", 0, 0, 0, 4200, 1200, c45);
        if (latched.uiIconType != 3 || latched.uiPower != 45)
            throw new AssertionError("expected session latch to preserve 45W tier on taper");

        OneOSUrccBridge.SamsungChargeInfo unplugged = OneOSUrccBridge.detectSamsungCharge(
                true, false, "Discharging", "NONE", "", 0, 0, 45000, 4200, 0, latched);
        if (unplugged.uiIconType != 0 || unplugged.uiPower != 0)
            throw new AssertionError("expected unplug to clear latch");

        OneOSUrccBridge.SamsungChargeInfo disabled = OneOSUrccBridge.detectSamsungCharge(
                false, true, "Charging", "PDIC_APDO", "Fast", 1, 1, 45000, 4100, 7500, null);
        if (disabled.uiIconType != 0 || disabled.uiPower != 0)
            throw new AssertionError("expected disabled=0");

        if (!"2".equals(OneOSUrccBridge.handleChargerGetChgConfig(0, "", 1, 3290, 4700, c25)))
            throw new AssertionError("old interface type 0 must return uiIconType=2");
        if (!"25".equals(OneOSUrccBridge.handleChargerGetChgConfig(1, "", 1, 3290, 4700, c25)))
            throw new AssertionError("old interface type 1 must return uiPower=25");
        String u25 = OneOSUrccBridge.handleChargerGetChgConfig(30, "Update", 1, 3290, 4700, c25);
        String u45 = OneOSUrccBridge.handleChargerGetChgConfig(30, "Update", 1, 3290, 4700, c45);
        System.out.println("FAST25=" + u25);
        System.out.println("FAST45=" + u45);
    }
}
'''
        with tempfile.TemporaryDirectory() as td:
            tpath = Path(td)
            (tpath / 'TestChargerAbi.java').write_text(harness, encoding='utf-8')
            subprocess.run(
                ['javac', '-nowarn', '--release', '17', '-classpath', aj, '-d', td,
                 str(PATCHES / 'OneOSUrccBridge.java'), str(tpath / 'TestChargerAbi.java')],
                check=True,
            )
            res = subprocess.run(
                ['java', '-classpath', f'{td}{os.pathsep}{aj}', 'TestChargerAbi'],
                check=True, capture_output=True, text=True,
            )
            lines = [ln.strip() for ln in res.stdout.strip().splitlines() if ln.strip()]
            payload = json.loads(lines[0])
            u = payload['Update']
            self.assertEqual(0, u['notifyCode'])
            self.assertEqual(1, u['shortCHwStatus'])
            self.assertEqual(0, u['shortIcOtpStatus'])
            self.assertEqual(3290, u['batteryRm'])
            self.assertEqual(4700, u['batteryFcc'])
            self.assertEqual('disable', u['enableTx'])
            u25 = json.loads(lines[1].split('FAST25=', 1)[1])['Update']
            self.assertEqual((2, 25, 25, 1, 1, 25, 1), (
                u25['uiIconType'], u25['uiPower'], u25['cpaPower'],
                u25['fastCharge'], u25['ppsCharging'], u25['ppsChargePower'], u25['isSupportSpeedCharge'],
            ))
            u45 = json.loads(lines[2].split('FAST45=', 1)[1])['Update']
            self.assertEqual((3, 45, 45, 1, 1, 45, 1), (
                u45['uiIconType'], u45['uiPower'], u45['cpaPower'],
                u45['fastCharge'], u45['ppsCharging'], u45['ppsChargePower'], u45['isSupportSpeedCharge'],
            ))

    def test_soundfx_aidl_dax3s_and_restore_dual_speaker(self):
        src = (PATCHES / 'OneOSSoundFx.java').read_text(encoding='utf-8')
        # Never fall through to CPDP param 5 (REVERT_SPECIFIC_PARAMS on DAX3_S) when AIDL
        # accepts param 0 (profile) or param 21 (content proc) even if param 19 returns -2.
        self.assertIn('if (rEn >= 0 || rPr >= 0 || rCp >= 0)', src)
        # restoreDualSpeakerAmp must scan the full log (not just the first 6 lines).
        self.assertNotIn('for (int i = 0; i < 6; i++)', src)
        self.assertIn('have no l_dual_speaker_amp_left_power_enable', src)
        # Skip AIDL SoundAlive VOLUME_CTRL when android.hardware.audio.effect.IFactory/default exists.
        self.assertIn('AIDL_EFFECT_FACTORY_SVC = "android.hardware.audio.effect.IFactory/default"', src)
        self.assertIn('isAidlEffectHal()', src)
        self.assertIn('skipAidlSoundAlive', src)
        self.assertIn('!skipAidlSoundAlive && (primary.soundAlive != null)', src)
        # Verify compiled OneOSEdmStub.dex reflects the updated OneOSSoundFx.java and OneOSAudioParam.java.
        dex = (ASSETS / 'OneOSEdmStub.dex').read_bytes()
        self.assertIn(b'have no l_dual_speaker_amp_left_power_enable', dex)
        self.assertIn(b'restoreDualSpeakerAmp', dex)
        self.assertIn(b'android.hardware.audio.effect.IFactory/default', dex)
        self.assertIn(b'isAidlEffectHal', dex)
        self.assertIn(b'--module-vendor', dex)
        self.assertIn(b'--exynos-module', dex)
        self.assertIn(b'odm-specific', dex)
        self.assertIn(b'android.media.audio.IHalAdapterVendorExtension/default', dex)
        self.assertIn(b'android.hardware.audio.core.IModule/default', dex)
        # Verify guest_prepare.sh sets guest_bt_mod whenever vendor's Bluetooth module is bound.
        self.assertIn('echo module > "$STAGE/guest_bt_mod"', GUEST_PREPARE)
        self.assertIn('rm -f "$STAGE/guest_bt_sw" "$STAGE/guest_bt_mod"', GUEST_PREPARE)

    def test_oneos_audio_param_vendor_slice_parser(self):
        src = (PATCHES / 'OneOSAudioParam.java').read_text(encoding='utf-8')
        self.assertIn('TX_PARSE_VENDOR_PARAMETERS = 2', src)
        self.assertIn('TX_MODULE_SET_VENDOR_PARAMETERS = 34', src)
        self.assertIn('req.writeInt(0);     // out VendorParameter[] syncParameters', src)
        self.assertIn('req.writeInt(0);     // out VendorParameter[] asyncParameters', src)
        self.assertIn('buildExynosOdmArrayBytes', src)

        sdk = os.environ.get('ANDROID_HOME') or '/opt/android-sdk'
        ajs = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if not ajs:
            self.skipTest(f'no android.jar under {sdk}')
        aj = ajs[-1]
        harness = r'''
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
public class TestVendorSlice {
    static OneOSAudioParam.IntCursor cursor(byte[] data) {
        final ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        return new OneOSAudioParam.IntCursor() {
            public int pos() { return bb.position(); }
            public int size() { return bb.limit(); }
            public int readInt() { return bb.getInt(); }
            public void seek(int p) { bb.position(p); }
        };
    }
    public static void main(String[] args) {
        // 1. Verify buildExynosOdmArrayBytes("connect=128;format=2097152") matches the exact
        //    224-byte VendorParameter[] produced by live Galaxy A56 Audio_ParameterParser_exynos.
        int[] liveWords = {
            0x00000001, 0x00000001, 0x000000d8,
            0x0000000c, 0x0064006f, 0x002d006d, 0x00700073,
            0x00630065, 0x00660069, 0x00630069, 0x00000000,
            0x00000001, 0x00000001, 0x000000a8, 0x0000002b,
            0x006e0061, 0x00720064, 0x0069006f, 0x002e0064,
            0x00610068, 0x00640072, 0x00610077, 0x00650072,
            0x0061002e, 0x00640075, 0x006f0069, 0x0063002e,
            0x0072006f, 0x002e0065, 0x00650056, 0x0064006e,
            0x0072006f, 0x00610050, 0x00610072, 0x0065006d,
            0x00650074, 0x00000072, 0x0000004c, 0x0000001a,
            0x006f0063, 0x006e006e, 0x00630065, 0x003d0074,
            0x00320031, 0x003b0038, 0x006f0066, 0x006d0072,
            0x00740061, 0x0032003d, 0x00390030, 0x00310037,
            0x00320035, 0x00000000, 0x00000001, 0x00000001,
            0x00000000
        };
        ByteBuffer expBuf = ByteBuffer.allocate(liveWords.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int w : liveWords) expBuf.putInt(w);
        byte[] gotOdm = OneOSAudioParam.buildExynosOdmArrayBytes("connect=128;format=2097152");
        if (!Arrays.equals(gotOdm, expBuf.array())) {
            throw new AssertionError("Exynos odm-specific parcel mismatch: gotLen=" + gotOdm.length + " expLen=" + expBuf.array().length);
        }
        OneOSAudioParam.IntCursor odmCur = cursor(gotOdm);
        if (OneOSAudioParam.skipVendorParamArray(odmCur) != 1 || odmCur.pos() != gotOdm.length) {
            throw new AssertionError("skipVendorParamArray failed on live Exynos odm-specific parcel");
        }
        byte[] gotFmt = OneOSAudioParam.buildExynosOdmArrayBytes("l_a2dp_format=2097152");
        OneOSAudioParam.IntCursor fmtCur = cursor(gotFmt);
        if (OneOSAudioParam.skipVendorParamArray(fmtCur) != 1 || fmtCur.pos() != gotFmt.length) {
            throw new AssertionError("skipVendorParamArray failed on l_a2dp_format=2097152");
        }

        // 2. Synthetic multi-element parseVendorParameters reply (sync + async)
        ByteBuffer b = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        int syncStart = b.position();
        b.putInt(2);            // sync count
        b.putInt(1);            // elem 0 non-null
        b.putInt(12);           // elem 0 parcelable size (includes this 4B header)
        b.putInt(0x11223344);   // payload
        b.putInt(0x55667788);   // payload
        b.putInt(0);            // elem 1 null
        int syncEnd = b.position();
        int asyncStart = b.position();
        b.putInt(1);            // async count
        b.putInt(1);            // elem 0 non-null
        b.putInt(8);            // elem 0 parcelable size
        b.putInt(0xdeadbeef);   // payload
        int asyncEnd = b.position();

        byte[] raw = new byte[asyncEnd];
        System.arraycopy(b.array(), 0, raw, 0, asyncEnd);
        OneOSAudioParam.IntCursor cur = cursor(raw);
        if (cur.pos() != syncStart) throw new AssertionError("syncStart");
        int sc = OneOSAudioParam.skipVendorParamArray(cur);
        if (sc != 2 || cur.pos() != syncEnd) throw new AssertionError("sync mismatch: sc=" + sc + " pos=" + cur.pos() + " exp=" + syncEnd);
        if (cur.pos() != asyncStart) throw new AssertionError("asyncStart");
        int ac = OneOSAudioParam.skipVendorParamArray(cur);
        if (ac != 1 || cur.pos() != asyncEnd) throw new AssertionError("async mismatch: ac=" + ac + " pos=" + cur.pos() + " exp=" + asyncEnd);

        // Empty array (count=0)
        byte[] empty = new byte[4];
        OneOSAudioParam.IntCursor ec = cursor(empty);
        if (OneOSAudioParam.skipVendorParamArray(ec) != 0 || ec.pos() != 4) throw new AssertionError("empty mismatch");

        // Malformed: parcelable size out of bounds -> -1
        ByteBuffer bad = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        bad.putInt(1).putInt(1).putInt(100);
        if (OneOSAudioParam.skipVendorParamArray(cursor(bad.array())) != -1) throw new AssertionError("bad size must fail");

        // Malformed: parcelable size < 4 -> -1
        ByteBuffer bad2 = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        bad2.putInt(1).putInt(1).putInt(2);
        if (OneOSAudioParam.skipVendorParamArray(cursor(bad2.array())) != -1) throw new AssertionError("size<4 must fail");

        System.out.println("VENDOR_SLICE_OK");
    }
}
'''
        with tempfile.TemporaryDirectory() as td:
            tpath = Path(td)
            (tpath / 'TestVendorSlice.java').write_text(harness, encoding='utf-8')
            subprocess.run(
                ['javac', '-nowarn', '--release', '17', '-classpath', aj, '-d', td,
                 str(PATCHES / 'OneOSAudioParam.java'), str(tpath / 'TestVendorSlice.java')],
                check=True,
            )
            res = subprocess.run(
                ['java', '-classpath', f'{td}{os.pathsep}{aj}', 'TestVendorSlice'],
                check=True, capture_output=True, text=True,
            )
            self.assertEqual('VENDOR_SLICE_OK', res.stdout.strip())

    @unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
    def test_ihaladapter_vendor_extension_probe(self):
        audio_block = slice_block(
            ONEOS_SWITCH,
            'if [ "${ONEOS_GUEST_AUDIO:-1}" = "1" ]; then\n',
            '\nelse\n    rm -f "$STAGE/data/guest_audio.flag"',
        )

        def run_audio_handover(host_val, found, ahal='vendor.audio-hal-aidl', lazy_wake=False, companion_stopped=False):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                (stage / 'guest_props.overridden').write_text('')
                (stage / 'guest_props.added').write_text('')
                rp_log = r / 'rp.log'
                rp = r / 'rp'
                rp.write_text(f'#!/bin/sh\necho "$*" >> "{rp_log}"\n')
                rp.chmod(0o755)
                ctl_log = r / 'ctl.log'
                woken = r / 'woken'
                comp_state = r / 'comp_state'
                comp_state.write_text('running')
                as_state = r / 'as_state'
                as_state.write_text('running')
                prelude = (
                    f'STAGE="{stage}"\n'
                    f'RP="{rp}"\n'
                    f'ONEOS_GUEST_AUDIO=1\n'
                    f'pidof() {{ return 1; }}\n'
                    f'kill() {{ return 0; }}\n'
                    f'sleep() {{ :; }}\n'
                    f'timeout() {{ shift; "$@"; }}\n'
                    f'setprop() {{\n'
                    f'  echo "$1 $2" >> "{ctl_log}"\n'
                    f'  if [ "$1" = ctl.stop ] && [ "$2" = audioserver ]; then\n'
                    f'    echo stopped > "{as_state}"\n'
                    f'    {"echo stopped > " + repr(str(comp_state)) if companion_stopped else ":"}\n'
                    f'  elif [ "$1" = ctl.start ] && [ "$2" = vendor.audio-parameter-parser-aidl ]; then\n'
                    f'    echo running > "{comp_state}"\n'
                    f'  fi\n'
                    f'}}\n'
                    f'getprop() {{\n'
                    f'  if [ $# -eq 0 ]; then\n'
                    f'    echo "[init.svc.{ahal}]: [running]"\n'
                    f'    {"echo [init.svc.vendor.audio-parameter-parser-aidl]: [$(cat " + repr(str(comp_state)) + ")]" if companion_stopped else ":"}\n'
                    f'    echo "[init.svc.audioserver]: [$(cat "{as_state}")]"\n'
                    f'    return 0\n'
                    f'  fi\n'
                    f'  case "$1" in\n'
                    f'    ro.audio.ihaladaptervendorextension_enabled) echo "{host_val}" ;;\n'
                    f'    init.svc.audioserver) cat "{as_state}" ;;\n'
                    f'    init.svc.vendor.audio-parameter-parser-aidl) cat "{comp_state}" ;;\n'
                    f'  esac\n'
                    f'}}\n'
                    f'service() {{\n'
                    f'  if [ "$1" = call ] && [ "$2" = android.media.audio.IHalAdapterVendorExtension/default ] && [ "$3" = 1598968902 ]; then\n'
                    f'    {"touch " + repr(str(woken)) if lazy_wake else ":"}\n'
                    f'    return 0\n'
                    f'  fi\n'
                    f'  is_up=0\n'
                    f'  {"is_up=1" if found else ":"}\n'
                    f'  [ -f "{woken}" ] && is_up=1\n'
                    f'  {"[ \"$(cat " + repr(str(comp_state)) + ")\" = running ] && is_up=1" if companion_stopped else ":"}\n'
                    f'  if [ "$is_up" = 1 ]; then echo "Service android.media.audio.IHalAdapterVendorExtension/default: found"\n'
                    f'  else echo "Service android.media.audio.IHalAdapterVendorExtension/default: not found"; fi\n'
                    f'}}\n'
                )
                res = subprocess.run(['sh', '-ec', prelude + audio_block + '\nfi\n'], check=True, capture_output=True, text=True)
                return (
                    res.stdout,
                    rp_log.read_text().splitlines() if rp_log.exists() else [],
                    (stage / 'guest_props.overridden').read_text().splitlines(),
                    (stage / 'guest_props.added').read_text().splitlines(),
                    ctl_log.read_text().splitlines() if ctl_log.exists() else [],
                )

        # Galaxy A56 (companion service stopped when audioserver stops): companion restarted -> service found -> set true!
        out, calls, ovr, added, ctls = run_audio_handover('', False, companion_stopped=True)
        self.assertIn('ctl.start vendor.audio-parameter-parser-aidl', ctls)
        self.assertEqual(['-n ro.audio.ihaladaptervendorextension_enabled true'], calls)
        self.assertEqual([], ovr)
        self.assertEqual(['ro.audio.ihaladaptervendorextension_enabled'], added)
        self.assertIn('companions restarted: vendor.audio-parameter-parser-aidl', out)
        self.assertIn('=true for the session', out)

        # Galaxy A56 (lazy HAL): service check misses it until PING_TRANSACTION wakes it -> set true!
        out, calls, ovr, added, _ = run_audio_handover('', False, lazy_wake=True)
        self.assertEqual(['-n ro.audio.ihaladaptervendorextension_enabled true'], calls)
        self.assertEqual([], ovr)
        self.assertEqual(['ro.audio.ihaladaptervendorextension_enabled'], added)
        self.assertIn('=true for the session', out)

        # Host false, standalone service found -> set true & record overridden=false.
        _, calls, ovr, added, _ = run_audio_handover('false', True)
        self.assertEqual(['-n ro.audio.ihaladaptervendorextension_enabled true'], calls)
        self.assertEqual(['ro.audio.ihaladaptervendorextension_enabled=false'], ovr)
        self.assertEqual([], added)

        # S24 FE / S25 QTI: host true, service not found -> set false & record overridden=true.
        out, calls, ovr, added, _ = run_audio_handover('true', False, ahal='vendor.audio-hal')
        self.assertEqual(['-n ro.audio.ihaladaptervendorextension_enabled false'], calls)
        self.assertEqual(['ro.audio.ihaladaptervendorextension_enabled=true'], ovr)
        self.assertEqual([], added)
        self.assertIn('=false for the session', out)

        # HIDL host unset, service not found -> untouched.
        out, calls, ovr, added, _ = run_audio_handover('', False, ahal='vendor.audio-hal')
        self.assertEqual([], calls)
        self.assertEqual([], ovr)
        self.assertEqual([], added)
        self.assertNotIn('ihaladaptervendorextension_enabled', out)

    @unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
    def test_dual_speaker_apex_detection_and_logcat_watcher(self):
        ds_block = slice_block(
            GUEST_START,
            '        K=l_dual_speaker_amp_left_power_enable\n',
            '\n    \' </dev/null >/dev/null 2>&1 &',
        )
        self.assertIn('/apex/com.android.hardware.audio*/lib64/*.so', ds_block)
        self.assertIn('sec_audio_hw:V', ds_block)
        self.assertNotIn('sec_audio_hw:D', ds_block)
        self.assertNotIn(' -e ', ds_block)
        self.assertIn('*"unroutes to device"*) continue ;;', ds_block)
        self.assertIn('[ $pause = 0 ] || sleep 1', ds_block)
        self.assertNotIn('sleep 0.25', ds_block)

        # Behavioral check: APEX .so match works when /vendor has no match.
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            apex_lib = r / 'apex/com.android.hardware.audio.exynos/lib64'
            apex_lib.mkdir(parents=True)
            (apex_lib / 'libaudioproxy2.so').write_bytes(b'\x00l_dual_speaker_amp_left_power_enable\x00')
            cmd = f'K=l_dual_speaker_amp_left_power_enable; grep -l -s "$K" {r}/vendor/lib64/hw/*.so {r}/vendor/lib64/*.so {r}/apex/com.android.hardware.audio*/lib64/*.so {r}/apex/com.android.hardware.audio*/lib64/hw/*.so 2>/dev/null | head -n 1'
            res = subprocess.run(['sh', '-c', cmd], check=True, capture_output=True, text=True)
            self.assertTrue(res.stdout.strip().endswith('libaudioproxy2.so'))

    @unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
    def test_exynos_aidl_a2dp_connect_offload_watch(self):
        a2dp_block = slice_block(
            GUEST_START,
            '    case "$(getprop ro.soc.manufacturer)" in Samsung|S.LSI) _a2dp_sam=1 ;; *) _a2dp_sam=0 ;; esac\n',
            '\n    ([ -f /data/oneos_audio_rt ]',
        )
        self.assertIn('l_a2dp_format=2097152', a2dp_block)
        self.assertIn('connect=128;format=2097152', a2dp_block)
        self.assertIn('OneOSAudioParam --exynos-module "$@"', a2dp_block)
        self.assertIn('A2dpSuspended=false', a2dp_block)
        self.assertIn('disconnected BT A2DP Out Device', a2dp_block)
        self.assertIn('connected BT A2DP Out Device', a2dp_block)

        # Also verify audio_keeper reclaims IHalAdapterVendorExtension/default if hijacked by guest audioserver.
        keeper_block = slice_block(
            GUEST_START,
            '        echo "$(date +%T) guest audioserver $as registered after ${t}s"\n',
            '\n        # 0.5.13, Samsung SoC (Exynos): A2dpSuspended=false',
        )
        self.assertIn('android.media.audio.IHalAdapterVendorExtension/default', keeper_block)
        self.assertIn('setprop ctl.restart audio_parameter_parser_service', keeper_block)

        # Extract the inner $BB sh -c '...' body and execute it with mocked logcat + af_param + exynos_mod_param.
        inner = a2dp_block.split("$BB sh -c '", 1)[1].split("' oneos_a2dp_watch", 1)[0]
        inner_mocked = inner.replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "$@" ||\n                    { [ $# -eq 1 ] && service call media.audio_flinger 18 i32 0 s16 "$1"; }',
            'echo "af:$*" >> "$AF_LOG"; echo "ok af:$*"',
        ).replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam --exynos-module "$@"',
            'echo "exynos:$*" >> "$AF_LOG"; echo "ok exynos:$*"',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            af_log = r / 'af.log'
            fake_bin = r / 'bin'
            fake_bin.mkdir()
            (fake_bin / 'bb').write_text(
                '#!/bin/sh\n'
                'case "$1" in\n'
                '  usleep) exit 0 ;;\n'
                '  *) exec "$@" ;;\n'
                'esac\n'
            )
            (fake_bin / 'bb').chmod(0o755)
            # Emit connect, duplicate echo connect (must be suppressed!), disconnect, reconnect, and proxy_a2dp_open.
            log_lines = '\n'.join([
                'I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device',
                'I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device',
                'I/audio_hw_proxy2(1): proxy-check_device_connection: disconnected BT A2DP Out Device',
                'I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device',
                'I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device',
                'I/audio_hw_a2dp_proxy(1): proxy-proxy_a2dp_open: opened',
            ])
            (fake_bin / 'logcat').write_text(f'#!/bin/sh\ncat <<\'EOF\'\n{log_lines}\nEOF\n')
            (fake_bin / 'logcat').chmod(0o755)
            (fake_bin / 'dumpsys').write_text('#!/bin/sh\necho "mCallState=0"\n')
            (fake_bin / 'dumpsys').chmod(0o755)

            env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}', 'AF_LOG': str(af_log)}
            # 1) Samsung AIDL (sam=1, aidl=1): 2 distinct connects -> sequential l_a2dp_format=2097152 then connect=128;format=2097152 + AF A2dpSuspended=false, echoes suppressed.
            subprocess.run(['sh', '-ec', inner_mocked, 'oneos_a2dp_watch', str(fake_bin / 'bb'), '1', '1'], env=env, check=True, capture_output=True, text=True)
            self.assertEqual([
                'exynos:l_a2dp_format=2097152 connect=128;format=2097152',
                'af:A2dpSuspended=false',
                'exynos:l_a2dp_format=2097152 connect=128;format=2097152',
                'af:A2dpSuspended=false',
            ], af_log.read_text().splitlines())

            # 2) Samsung HIDL (sam=1, aidl=0, e.g. S24 FE): never sends --exynos-module.
            af_log.unlink()
            (fake_bin / 'logcat').write_text(
                '#!/bin/sh\n'
                'echo "I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device"\n'
                'echo "W/audio_hw_playback(1): deep_out-route_playback_device: A2dp routing was requested even though not ready"\n'
            )
            subprocess.run(['sh', '-ec', inner_mocked, 'oneos_a2dp_watch', str(fake_bin / 'bb'), '1', '0'], env=env, check=True, capture_output=True, text=True)
            self.assertEqual(['af:A2dpSuspended=false'], af_log.read_text().splitlines())

            # 3) checkPreConditionForWrite: skip triggers --reroute in addition to A2dpSuspended=false.
            af_log.unlink()
            (fake_bin / 'logcat').write_text(
                '#!/bin/sh\n'
                'echo "W/AHAL_StreamBluetooth(1): checkPreConditionForWrite: skip"\n'
            )
            subprocess.run(['sh', '-ec', inner_mocked, 'oneos_a2dp_watch', str(fake_bin / 'bb'), '1', '0'], env=env, check=True, capture_output=True, text=True)
            self.assertEqual(['af:A2dpSuspended=false', 'af:--reroute'], af_log.read_text().splitlines())

    @unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
    def test_mask_guest_qti_audio_vendor_ext_on_non_qti_host(self):
        qve_block = slice_block(
            GUEST_PREPARE,
            'if [ "${ONEOS_GUEST_KEEP_QTI_AUDIO_EXT:-0}" != 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]; then\n',
            '\n# Video thumbnail black-frame fix',
        )
        self.assertIn('libaudiohalvendorextn.so', qve_block)
        self.assertIn('qti[0-9]+audio[0-9]+core', qve_block)
        self.assertIn('qti-audio-types-aidl', qve_block)
        self.assertIn('NEEDED.*libaudiohalvendorextn', qve_block)

        def run_qve(
            soc: str,
            parser_svc: str,
            svc_found: bool,
            dt_needed: bool,
            keep_opt: str = '0',
            payload: bytes = b'\x7fELF\x00_ZN4aidl3qti5audio4core7VString10descriptorE\x00',
        ):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                rootfs = r / 'rootfs'
                sext = rootfs / 'system_ext'
                stage = r / 'stage'
                fake_bin = r / 'bin'
                (sext / 'lib64').mkdir(parents=True)
                (rootfs / 'system/bin').mkdir(parents=True)
                (rootfs / 'system/lib64').mkdir(parents=True)
                stage.mkdir()
                fake_bin.mkdir()
                (rootfs / 'system/bin/audioserver').write_bytes(b'\x7fELF')
                (sext / 'lib64/libaudiohalvendorextn.so').write_bytes(payload)
                mounts_log = r / 'mounts.log'
                (fake_bin / 'getprop').write_text(
                    '#!/bin/sh\n'
                    'case "$1" in\n'
                    f'  ro.soc.manufacturer) printf "%s\\n" "{soc}" ;;\n'
                    f'  init.svc.audio_parameter_parser_service) printf "%s\\n" "{parser_svc}" ;;\n'
                    'esac\n'
                )
                (fake_bin / 'getprop').chmod(0o755)
                (fake_bin / 'service').write_text(
                    '#!/bin/sh\n'
                    f'if [ "{1 if svc_found else 0}" = 1 ]; then echo "Service $2: found"; else echo "Service $2: not found"; fi\n'
                )
                (fake_bin / 'service').chmod(0o755)
                (fake_bin / 'readelf').write_text(
                    '#!/bin/sh\n'
                    + ('echo " 0x0000000000000001 (NEEDED) Shared library: [libaudiohalvendorextn.so]"\n'
                       if dt_needed else
                       'echo " 0x000000000000000e (SONAME) Library soname: [libaudiohalvendorextn.so]"\n')
                )
                (fake_bin / 'readelf').chmod(0o755)
                (fake_bin / 'bb').write_text(
                    '#!/bin/sh\n'
                    'case "$1" in\n'
                    '  umount|chcon) exit 0 ;;\n'
                    f'  mount) echo "$@" >> "{mounts_log}"; exit 0 ;;\n'
                    '  timeout) shift 2; exec "$@" ;;\n'
                    '  *) exec "$@" ;;\n'
                    'esac\n'
                )
                (fake_bin / 'bb').chmod(0o755)
                script = (
                    f'BB="{fake_bin}/bb"\n'
                    f'ROOTFS="{rootfs}"\n'
                    f'GUEST_SYSTEM_EXT="{sext}"\n'
                    f'STAGE="{stage}"\n'
                    f'ONEOS_GUEST_KEEP_QTI_AUDIO_EXT="{keep_opt}"\n'
                    + qve_block + '\n'
                )
                env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}'}
                res = subprocess.run(['sh', '-ec', script], env=env, check=True, capture_output=True, text=True)
                mounts = mounts_log.read_text().splitlines() if mounts_log.exists() else []
                disabled = stage / 'libaudiohalvendorextn_disabled.so'
                return res.stdout, mounts, (disabled.exists() and disabled.stat().st_size == 0)

        # 1) Exynos AIDL host (Galaxy A56): masks dlopen'd QTI libaudiohalvendorextn.so with 0-byte file.
        out, mounts, has_empty = run_qve('Samsung', 'running', True, False)
        self.assertTrue(has_empty)
        self.assertEqual(1, len(mounts))
        self.assertIn('libaudiohalvendorextn_disabled.so', mounts[0])
        self.assertIn('masked guest QTI', out)

        # 2) Qualcomm host (Galaxy S25): untouched.
        out, mounts, has_empty = run_qve('QTI', '', True, False)
        self.assertFalse(has_empty)
        self.assertEqual([], mounts)

        # 3) Exynos HIDL host (Galaxy S24 FE, no host IHalAdapterVendorExtension/default): untouched.
        out, mounts, has_empty = run_qve('Samsung', '', False, False)
        self.assertFalse(has_empty)
        self.assertEqual([], mounts)

        # 4) DT_NEEDED by audioserver/libaudio*: untouched to avoid linker failure.
        out, mounts, has_empty = run_qve('Samsung', 'running', True, True)
        self.assertFalse(has_empty)
        self.assertEqual([], mounts)
        self.assertIn('DT_NEEDED, left unmasked', out)

        # 5) Opt-out ONEOS_GUEST_KEEP_QTI_AUDIO_EXT=1: untouched.
        out, mounts, has_empty = run_qve('Samsung', 'running', True, False, keep_opt='1')
        self.assertFalse(has_empty)
        self.assertEqual([], mounts)

        # 6) Non-QTI payload without mangled/dotted QTI symbol or DT_NEEDED hint: untouched.
        out, mounts, has_empty = run_qve(
            'Samsung', 'running', True, False,
            payload=b'\x7fELF\x00some_other_vendor_ext\x00',
        )
        self.assertFalse(has_empty)
        self.assertEqual([], mounts)

    @unittest.skipIf(platform.system() == 'Windows', 'POSIX shell tests run in Linux/WSL')
    def test_exynos_aidl_software_a2dp_routing(self):
        prep_block = slice_block(
            GUEST_PREPARE,
            'case "$(getprop ro.soc.manufacturer)" in Samsung|S.LSI) _ex_sam=1 ;; *) _ex_sam=0 ;; esac\n',
            '\n# ims-ext-common.jar with a 60 s',
        )
        props_block = slice_block(
            GUEST_PROPS,
            '    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ -f "$STAGE/guest_bt_sw" ]; then\n',
            '\n    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$GUEST_OPLUS" = 0 ]; then',
        )
        switch_block = slice_block(
            ONEOS_SWITCH,
            '    for s in $AHAL; do setprop ctl.stop $s; done\n',
            '\n    AUDIO_COMP_RESTARTED=""',
        )
        ret_block = slice_block(
            RETURN_TO_ONEUI,
            'EX_A2DP_XML=$(cat $S/exynos_a2dp_sw_xml 2>/dev/null)\n',
            '\n# Put the host',
        )
        a2dp_watch_block = slice_block(
            GUEST_START,
            '    case "$(getprop ro.soc.manufacturer)" in Samsung|S.LSI) _a2dp_sam=1 ;; *) _a2dp_sam=0 ;; esac\n',
            '\n    ([ -f /data/oneos_audio_rt ]',
        )

        # Realistic Galaxy A56 primary_audio_policy_configuration_sec_on_gsi.xml fixture.
        sample_pri_xml = '''<?xml version="1.0" encoding="UTF-8"?>
<module name="primary" halVersion="3.0">
    <mixPorts>
        <mixPort name="primary output" role="source"/>
    </mixPorts>
    <devicePorts>
        <devicePort tagName="Earpiece" type="AUDIO_DEVICE_OUT_EARPIECE" role="sink">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_MONO"/>
        </devicePort>
        <devicePort tagName="Speaker" type="AUDIO_DEVICE_OUT_SPEAKER" role="sink">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="USB Host Out" type="AUDIO_DEVICE_OUT_USB_ACCESSORY" role="sink"/>
        <devicePort tagName="BT SCO" type="AUDIO_DEVICE_OUT_BLUETOOTH_SCO" role="sink">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="8000 16000 32000" channelMasks="AUDIO_CHANNEL_OUT_MONO AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="BT A2DP Out" type="AUDIO_DEVICE_OUT_BLUETOOTH_A2DP" role="sink"
            encodedFormats="AUDIO_FORMAT_AAC AUDIO_FORMAT_SBC">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT"
                samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="BT A2DP Headphones" type="AUDIO_DEVICE_OUT_BLUETOOTH_A2DP_HEADPHONES" role="sink"
            encodedFormats="AUDIO_FORMAT_AAC AUDIO_FORMAT_SBC">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT"
                samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="BT A2DP Speaker" type="AUDIO_DEVICE_OUT_BLUETOOTH_A2DP_SPEAKER" role="sink"
            encodedFormats="AUDIO_FORMAT_AAC AUDIO_FORMAT_SBC">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT"
                samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="BLE Speaker Out" type="AUDIO_DEVICE_OUT_BLE_SPEAKER" role="sink">
            <profile name="" format="AUDIO_FORMAT_PCM_16_BIT" samplingRates="48000" channelMasks="AUDIO_CHANNEL_OUT_STEREO"/>
        </devicePort>
        <devicePort tagName="Built-In Mic" type="AUDIO_DEVICE_IN_BUILTIN_MIC" role="source"/>
    </devicePorts>
    <routes>
        <route type="mix" sink="Earpiece" sources="primary output"/>
        <route type="mix" sink="Speaker" sources="primary output,fast output,deep_buffer"/>
        <route type="mix" sink="USB Host Out" sources="primary output"/>
        <route type="mix" sink="BT SCO"
               sources="primary output,fast output,deep_buffer, Telephony Rx"/>
        <route type="mix" sink="BT A2DP Out"
               sources="primary output, fast output, deep_buffer"/>
        <route type="mix" sink="BT A2DP Headphones"
               sources="primary output, fast output, deep_buffer"/>
        <route type="mix" sink="BT A2DP Speaker"
               sources="primary output, fast output, deep_buffer"/>
        <route type="mix" sink="BLE Speaker Out"
               sources="primary output,fast output,deep_buffer, Telephony Rx"/>
    </routes>
</module>
'''
        sample_gsi_xml = '''<?xml version="1.0" encoding="UTF-8"?>
<audioPolicyConfiguration version="7.0" xmlns:xi="http://www.w3.org/2001/XInclude">
    <modules>
        <xi:include href="primary_audio_policy_configuration_sec_on_gsi.xml"/>
        <xi:include href="bluetooth_audio_policy_configuration_7_0.xml"/>
    </modules>
</audioPolicyConfiguration>
'''
        sample_bt_xml = '''<module name="bluetooth" halVersion="2.0">
    <devicePorts>
        <devicePort tagName="BT A2DP Out" type="AUDIO_DEVICE_OUT_BLUETOOTH_A2DP" role="sink"/>
    </devicePorts>
</module>
'''

        def run_prep(soc='Samsung', bt_offload='0', has_bt_svc=True, has_bt_xml=True, awkward_awk=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                vetc = r / 'vendor_etc'
                vetc.mkdir()
                stage = r / 'stage'
                stage.mkdir()
                fake_bin = r / 'bin'
                fake_bin.mkdir()
                (vetc / 'audio_policy_configuration_sec_on_gsi.xml').write_text(sample_gsi_xml)
                (vetc / 'primary_audio_policy_configuration_sec_on_gsi.xml').write_text(sample_pri_xml)
                if has_bt_xml:
                    (vetc / 'bluetooth_audio_policy_configuration_7_0.xml').write_text(sample_bt_xml)
                (r / 'mountinfo').write_text('')
                (fake_bin / 'getprop').write_text(f'#!/bin/sh\n[ "$1" = ro.soc.manufacturer ] && echo "{soc}"\nexit 0\n')
                (fake_bin / 'getprop').chmod(0o755)
                (fake_bin / 'service').write_text(
                    '#!/bin/sh\n'
                    f'if [ "{1 if has_bt_svc else 0}" = 1 ]; then echo "Service $2: found"; else echo "Service $2: not found"; fi\n'
                )
                (fake_bin / 'service').chmod(0o755)
                awk_cmd = f'exec {awkward_awk} "$@"' if awkward_awk else 'exec awk "$@"'
                (fake_bin / 'bb').write_text(
                    '#!/bin/sh\n'
                    'case "$1" in\n'
                    '  umount|chcon) exit 0 ;;\n'
                    '  timeout) shift 2; exec "$@" ;;\n'
                    f'  awk) shift; {awk_cmd} ;;\n'
                    '  *) exec "$@" ;;\n'
                    'esac\n'
                )
                (fake_bin / 'bb').chmod(0o755)
                local_prep = (
                    prep_block
                    .replace('/vendor/etc/', f'{vetc}/')
                    .replace('/proc/self/mountinfo', str(r / 'mountinfo'))
                )
                script = (
                    f'BB="{fake_bin}/bb"\n'
                    f'STAGE="{stage}"\n'
                    f'ONEOS_GUEST_BT_OFFLOAD="{bt_offload}"\n'
                    + local_prep + '\n'
                )
                env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}'}
                res = subprocess.run(['sh', '-ec', script], env=env, check=True, capture_output=True, text=True)
                sw_xml = stage / 'oneos_primary_a2dp_sw.xml'
                bt_sw = stage / 'guest_bt_sw'
                bt_mod = stage / 'guest_bt_mod'
                return (
                    res.stdout,
                    sw_xml.read_text() if sw_xml.exists() else None,
                    bt_sw.read_text().strip() if bt_sw.exists() else None,
                    bt_mod.read_text().strip() if bt_mod.exists() else None,
                )

        # 1) Exynos AIDL host: filters primary XML, keeps valid XML & SCO/Speaker/USB/BLE, drops all BT A2DP.
        awk_variants = [None]
        if shutil.which('busybox'):
            awk_variants.append(f'{shutil.which("busybox")} awk')
        for variant in awk_variants:
            with self.subTest(awk=variant or 'default'):
                out, filtered, bt_sw, bt_mod = run_prep(awkward_awk=variant)
                self.assertEqual('exynos_aidl', bt_sw)
                self.assertEqual('exynos_aidl', bt_mod)
                self.assertIn('staged Exynos AIDL primary A2DP strip -> software A2DP', out)
                self.assertIsNotNone(filtered)
                self.assertNotIn('AUDIO_DEVICE_OUT_BLUETOOTH_A2DP', filtered)
                self.assertNotIn('sink="BT A2DP', filtered)
                root = ET.fromstring(filtered)
                dev_tags = [e.get('tagName') for e in root.findall('.//devicePort')]
                self.assertEqual(['Earpiece', 'Speaker', 'USB Host Out', 'BT SCO', 'BLE Speaker Out', 'Built-In Mic'], dev_tags)
                route_sinks = [e.get('sink') for e in root.findall('.//route')]
                self.assertEqual(['Earpiece', 'Speaker', 'USB Host Out', 'BT SCO', 'BLE Speaker Out'], route_sinks)

        # 2) Negative gates: QTI host, opt-out, HIDL Exynos (no IModule/bluetooth), or missing BT XML.
        for label, kw in [
            ('qti', {'soc': 'QTI'}),
            ('opt_out', {'bt_offload': '1'}),
            ('hidl_no_svc', {'has_bt_svc': False}),
            ('missing_bt_xml', {'has_bt_xml': False}),
        ]:
            with self.subTest(skip=label):
                out, filtered, bt_sw, bt_mod = run_prep(**kw)
                self.assertIsNone(filtered)
                self.assertIsNone(bt_sw)
                self.assertIsNone(bt_mod)
                self.assertEqual('', out)

        # 3) guest_props.sh sets software A2DP props, strips offload cap, and skips Exynos offload block.
        def run_props(host_keys, props_map, new_txt):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                stage.mkdir()
                (stage / 'guest_bt_sw').write_text('exynos_aidl\n')
                (stage / 'guest_bt_mod').write_text('exynos_aidl\n')
                store = r / 'props'
                store.mkdir()
                for k, v in props_map.items():
                    (store / k).write_text(v)
                host = r / 'host.txt'
                host.write_text('\n'.join(host_keys) + ('\n' if host_keys else ''))
                new = r / 'new.txt'
                new.write_text(new_txt)
                ovr = r / 'ovr.txt'
                ovr.write_text('')
                rp = r / 'rp'
                rp.write_text('#!/bin/sh\n[ "$1" = -n ] || exit 2\nprintf "%s" "$3" > "$PROPS/$2"\n')
                rp.chmod(0o755)
                prelude = (
                    f'export PROPS="{store}"\n'
                    f'STAGE="{stage}"\nHOST="{host}"\nNEW="{new}"\nOVR="{ovr}"\nRP="{rp}"\n'
                    'getprop() { [ -f "$PROPS/$1" ] && cat "$PROPS/$1"; return 0; }\n'
                )
                res = subprocess.run(['sh', '-ec', prelude + props_block], check=True, capture_output=True, text=True)
                now = {p.name: p.read_text() for p in store.iterdir()}
                return res.stdout, new.read_text().splitlines(), ovr.read_text().splitlines(), now

        # Case A: persist.bluetooth.a2dp_offload.disabled in HOST as empty (One UI) + supported absent from HOST
        out, new_lines, ovr_lines, now = run_props(
            ['persist.bluetooth.a2dp_offload.disabled'],
            {
                'persist.bluetooth.a2dp_offload.disabled': '',
                'persist.bluetooth.samsung.a2dp_offload.cap': 'sbc-aptx-ssc-hifi',
                'ro.soc.manufacturer': 'Samsung',
            },
            'ro.bluetooth.a2dp_offload.supported=true\npersist.bluetooth.a2dp_offload.cap=sbc-aac\n',
        )
        self.assertEqual('true', now['persist.bluetooth.a2dp_offload.disabled'])
        self.assertIn('persist.bluetooth.a2dp_offload.disabled=', ovr_lines)
        self.assertIn('ro.bluetooth.a2dp_offload.supported=false', new_lines)
        self.assertNotIn('ro.bluetooth.a2dp_offload.supported=true', new_lines)
        self.assertNotIn('persist.bluetooth.a2dp_offload.cap=sbc-aac', new_lines)
        self.assertNotIn('Exynos A2DP offload for the guest', out)

        # Case B: both in HOST (supported=true) -> RP overrides both to software mode and records originals in OVR
        out, new_lines, ovr_lines, now = run_props(
            ['persist.bluetooth.a2dp_offload.disabled', 'ro.bluetooth.a2dp_offload.supported'],
            {
                'persist.bluetooth.a2dp_offload.disabled': 'false',
                'ro.bluetooth.a2dp_offload.supported': 'true',
                'ro.soc.manufacturer': 'Samsung',
            },
            'ro.build.id=X\npersist.bluetooth.a2dp_offload.cap=sbc\n',
        )
        self.assertEqual('true', now['persist.bluetooth.a2dp_offload.disabled'])
        self.assertEqual('false', now['ro.bluetooth.a2dp_offload.supported'])
        self.assertIn('persist.bluetooth.a2dp_offload.disabled=false', ovr_lines)
        self.assertIn('ro.bluetooth.a2dp_offload.supported=true', ovr_lines)
        self.assertEqual(['ro.build.id=X'], new_lines)

        # 4) oneos_switch.sh binds A2DP-free XML between ctl.stop and ctl.start of AHAL, and return_to_oneui.sh restores it.
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            stage.mkdir()
            vetc = r / 'vendor_etc'
            vetc.mkdir()
            pri_xml = vetc / 'primary_audio_policy_configuration_sec_on_gsi.xml'
            pri_xml.write_text(sample_pri_xml)
            (stage / 'oneos_primary_a2dp_sw.xml').write_text('<module name="primary"/>\n')
            (stage / 'guest_bt_sw').write_text('exynos_aidl\n')
            fake_bin = r / 'bin'
            fake_bin.mkdir()
            events = r / 'events.log'
            (fake_bin / 'setprop').write_text(f'#!/bin/sh\necho "setprop:$*" >> "{events}"\n')
            (fake_bin / 'setprop').chmod(0o755)
            (fake_bin / 'sleep').write_text('#!/bin/sh\nexit 0\n')
            (fake_bin / 'sleep').chmod(0o755)
            (fake_bin / 'chcon').write_text('#!/bin/sh\nexit 0\n')
            (fake_bin / 'chcon').chmod(0o755)
            (fake_bin / 'bb').write_text(
                '#!/bin/sh\n'
                'case "$1" in\n'
                '  mount|umount) echo "bb:$*" >> "' + str(events) + '"; exit 0 ;;\n'
                '  *) exec "$@" ;;\n'
                'esac\n'
            )
            (fake_bin / 'bb').chmod(0o755)
            sw_local = switch_block.replace('/vendor/etc/', f'{vetc}/')
            sw_script = f'BB="{fake_bin}/bb"\nSTAGE="{stage}"\nAHAL="vendor.audio-hal-aidl"\n{sw_local}\n'
            env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}'}
            res = subprocess.run(['sh', '-ec', sw_script], env=env, check=True, capture_output=True, text=True)
            ev = events.read_text().splitlines()
            self.assertEqual([
                'setprop:ctl.stop vendor.audio-hal-aidl',
                f'bb:umount -l {pri_xml}',
                f'bb:mount -o bind,ro {stage}/oneos_primary_a2dp_sw.xml {pri_xml}',
                'setprop:ctl.start vendor.audio-hal-aidl',
            ], ev)
            self.assertEqual(str(pri_xml), (stage / 'exynos_a2dp_sw_xml').read_text().strip())
            self.assertIn('bound A2DP-free primary GSI config', res.stdout)

            # Return unmount: succeeds cleanly on first unmount
            mi = r / 'mountinfo'
            mi.write_text(f'1 1 0:1 / {pri_xml} rw - tmpfs tmpfs rw\n')
            umnt_calls = r / 'umnt_calls'
            ret_local = ret_block.replace('/proc/1/mountinfo', str(mi))
            ret_script = (
                f'S="{stage}"\nBB="bb"\nONEOS_RETURN_MODE=inplace\n'
                f'in_init_ns() {{ shift; if [ "$1" = umount ]; then echo "$*" >> "{umnt_calls}"; : > "{mi}"; fi; return 0; }}\n'
                + ret_local + '\n'
                'echo "MODE=$ONEOS_RETURN_MODE"\n'
            )
            res_ret = subprocess.run(['sh', '-ec', ret_script], env=env, check=True, capture_output=True, text=True)
            self.assertFalse((stage / 'exynos_a2dp_sw_xml').exists())
            self.assertFalse((stage / 'oneos_primary_a2dp_sw.xml').exists())
            self.assertIn('is the vendor\'s again', res_ret.stdout)
            self.assertIn('MODE=inplace', res_ret.stdout)

            # Return unmount failure triggers fail-safe reboot
            (stage / 'exynos_a2dp_sw_xml').write_text(f'{pri_xml}\n')
            mi.write_text(f'1 1 0:1 / {pri_xml} rw - tmpfs tmpfs rw\n')
            ret_fail_script = (
                f'S="{stage}"\nBB="bb"\nONEOS_RETURN_MODE=inplace\n'
                'in_init_ns() { return 0; }\n'
                + ret_local + '\n'
                'echo "MODE=$ONEOS_RETURN_MODE"\n'
            )
            res_fail = subprocess.run(['sh', '-ec', ret_fail_script], env=env, check=True, capture_output=True, text=True)
            self.assertIn('still bound; rebooting', res_fail.stdout)
            self.assertIn('MODE=reboot', res_fail.stdout)

        # Ensure return_to_oneui.sh restores EX_A2DP_XML before restarting host audio HALs.
        self.assertLess(
            RETURN_TO_ONEUI.index('EX_A2DP_XML=$(cat $S/exynos_a2dp_sw_xml 2>/dev/null)'),
            RETURN_TO_ONEUI.index('AHAL=$(cat $S/host_audio_hal_svcs 2>/dev/null)'),
        )

        # 5) guest_start.sh oneos_a2dp_watch with sam=1 aidl=1 sw=1 never invokes --exynos-module,
        # while still recovering disabled AHAL_StreamBluetooth with A2dpSuspended=false.
        inner = a2dp_watch_block.split("$BB sh -c '", 1)[1].split("' oneos_a2dp_watch", 1)[0]
        inner_mocked = inner.replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "$@" ||\n                    { [ $# -eq 1 ] && service call media.audio_flinger 18 i32 0 s16 "$1"; }',
            'echo "af:$*" >> "$AF_LOG"; echo "ok af:$*"',
        ).replace(
            '/system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam --exynos-module "$@"',
            'echo "exynos:$*" >> "$AF_LOG"; echo "ok exynos:$*"',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            af_log = r / 'af.log'
            fake_bin = r / 'bin'
            fake_bin.mkdir()
            (fake_bin / 'bb').write_text('#!/bin/sh\n[ "$1" = usleep ] && exit 0\nexec "$@"\n')
            (fake_bin / 'bb').chmod(0o755)
            log_lines = '\n'.join([
                'I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device',
                'D/AHAL_StreamBluetooth(1): transfer: stream state is disabled',
                'I/AHAL_BluetoothAudioPort(1): start: session_type=A2DP_SOFTWARE_ENCODING_DATAPATH STARTED',
            ])
            (fake_bin / 'logcat').write_text(f'#!/bin/sh\ncat <<\'EOF\'\n{log_lines}\nEOF\n')
            (fake_bin / 'logcat').chmod(0o755)
            (fake_bin / 'dumpsys').write_text('#!/bin/sh\necho "mCallState=0"\n')
            (fake_bin / 'dumpsys').chmod(0o755)
            env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}', 'AF_LOG': str(af_log)}
            out = subprocess.run(
                ['sh', '-ec', inner_mocked, 'oneos_a2dp_watch', str(fake_bin / 'bb'), '1', '1', '1'],
                env=env, check=True, capture_output=True, text=True,
            ).stdout
            self.assertEqual(['af:A2dpSuspended=false'], af_log.read_text().splitlines())
            self.assertIn('Bluetooth stream back:', out)

    def test_coloros17_aidl_volume_curve_patch(self):
        ahc_old = 'b056128f615cfea0e5b124b9038fe5871baf18230bd0119d0c1c2c07c3f5220d'
        ahc_new = '31604333cc8a25db683471fe96e8115ca3bd74434090cf0e4f56ceff9c8e0df6'
        block = slice_block(
            GUEST_PREPARE,
            f'AHC_OLD={ahc_old}\n',
            '\n# libcomposer_ext_patched.so (vivo OriginOS, MediaTek)',
        )
        self.assertIn(f'AHC_NEW={ahc_new}', block)
        self.assertIn('ONEOS_GUEST_AIDL_VOL_CURVE_PATCH:-1', block)
        self.assertIn('seek=1507344 count=376', block)

        if platform.system() == 'Windows':
            return

        # Synthesize a 1,668,760-byte mock libaudiohal@aidl.so with the exact original PHDR[2] and call site.
        synth_orig = bytearray(1668760)
        struct.pack_into('<QQ', synth_orig, 0xd0, 0x128010, 0x128010)
        struct.pack_into('<I', synth_orig, 0x13eea4, 0x9400c2f9)
        synth_old_sha = hashlib.sha256(synth_orig).hexdigest()

        hook_start_words = (0xd503233f, 0xa9b97bfd, 0x910003fd)
        hook_end_word = 0x17fffe41

        def compute_expected_hook_bytes():
            # Extract the octal printf body inside the block and materialize it with real sh.
            after_dd = block.split('count=4 conv=notrunc 2>/dev/null &&\n', 1)[1]
            printf_body = after_dd.split('{\n', 1)[1].split('\n                } | $BB dd', 1)[0]
            return subprocess.run(['sh', '-ec', f'BB=""\n{printf_body}\n'], check=True, capture_output=True).stdout

        hook_bytes = compute_expected_hook_bytes()
        self.assertEqual(376, len(hook_bytes))
        self.assertEqual(hook_start_words, struct.unpack_from('<3I', hook_bytes, 0))
        self.assertEqual(hook_end_word, struct.unpack_from('<I', hook_bytes, 372)[0])

        synth_patched = bytearray(synth_orig)
        struct.pack_into('<QQ', synth_patched, 0xd0, 0x128300, 0x128300)
        struct.pack_into('<I', synth_patched, 0x13eea4, 0x9400c45b)
        synth_patched[0x170010:0x170010 + 376] = hook_bytes
        synth_new_sha = hashlib.sha256(synth_patched).hexdigest()

        def run_volcurve(aidl_svc=True, aidl_vintf=False, opt='1', wrong_sha=False):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                rootfs = r / 'rootfs'
                sys_lib64 = rootfs / 'system/lib64'
                sys_lib64.mkdir(parents=True)
                stage = r / 'stage'
                stage.mkdir()
                vintf = r / 'vintf'
                vintf.mkdir()
                if aidl_vintf:
                    (vintf / 'audio.xml').write_text('<hal>android.hardware.audio.core</hal>\n')
                empty_vintf = r / 'empty_vintf'
                empty_vintf.mkdir()
                (r / 'mountinfo').write_text('')
                ahl = sys_lib64 / 'libaudiohal@aidl.so'
                data = bytearray(synth_orig)
                if wrong_sha:
                    data[0] = 0x7f
                ahl.write_bytes(data)

                mounts_log = r / 'mounts.log'
                fake_bin = r / 'bin'
                fake_bin.mkdir()
                (fake_bin / 'service').write_text(
                    '#!/bin/sh\n'
                    f'if [ "{1 if aidl_svc else 0}" = 1 ]; then echo "Service $2: found"; else echo "Service $2: not found"; fi\n'
                )
                (fake_bin / 'service').chmod(0o755)
                (fake_bin / 'bb').write_text(
                    '#!/bin/sh\n'
                    'case "$1" in\n'
                    '  umount|chcon) exit 0 ;;\n'
                    f'  mount) echo "$@" >> "{mounts_log}"; exit 0 ;;\n'
                    '  timeout) shift 2; exec "$@" ;;\n'
                    '  sha256sum)\n'
                    '    shift\n'
                    '    h=$(sha256sum "$1" | cut -c1-64)\n'
                    f'    if [ "$h" = "{synth_old_sha}" ]; then echo "{ahc_old}  $1";\n'
                    f'    elif [ "$h" = "{synth_new_sha}" ]; then echo "{ahc_new}  $1";\n'
                    '    else echo "$h  $1"; fi ;;\n'
                    '  *) exec "$@" ;;\n'
                    'esac\n'
                )
                (fake_bin / 'bb').chmod(0o755)

                local_blk = (
                    block
                    .replace('/vendor/etc/vintf/ /odm/etc/vintf/ /apex/*/etc/vintf/', f'{vintf}/ {empty_vintf}/')
                    .replace('/proc/self/mountinfo', str(r / 'mountinfo'))
                )
                script = (
                    f'BB="{fake_bin}/bb"\n'
                    f'ROOTFS="{rootfs}"\n'
                    f'STAGE="{stage}"\n'
                    f'AHL="{ahl}"\n'
                    f'ONEOS_GUEST_AIDL_VOL_CURVE_PATCH="{opt}"\n'
                    + local_blk + '\n'
                )
                env = {**os.environ, 'PATH': f'{fake_bin}:{os.environ.get("PATH", "")}'}
                out = subprocess.run(['sh', '-ec', script], env=env, check=True, capture_output=True, text=True).stdout
                ahc = stage / 'libaudiohal_aidl_volcurve.so'
                got = ahc.read_bytes() if ahc.exists() else None
                mounts = mounts_log.read_text().splitlines() if mounts_log.exists() else []
                return out, got, mounts

        # 1) AIDL host (service check : found), matching hash -> patches and bind-mounts.
        out, got, mounts = run_volcurve(aidl_svc=True, opt='1', wrong_sha=False)
        self.assertIsNotNone(got, msg=f'patch output: {out!r}')
        self.assertEqual(len(synth_patched), len(got))
        self.assertEqual((0x128300, 0x128300), struct.unpack_from('<QQ', got, 0xd0))
        self.assertEqual(0x9400c45b, struct.unpack_from('<I', got, 0x13eea4)[0])
        self.assertEqual(hook_bytes, got[0x170010:0x170010 + 376])
        self.assertEqual(1, len(mounts))
        self.assertIn('libaudiohal_aidl_volcurve.so', mounts[0])
        self.assertIn('Bound libaudiohal_aidl_volcurve.so', out)

        # 2) Opt-out ONEOS_GUEST_AIDL_VOL_CURVE_PATCH=0 -> untouched.
        out, got, mounts = run_volcurve(aidl_svc=True, opt='0')
        self.assertIsNone(got)
        self.assertEqual([], mounts)

        # 3) HIDL host (no android.hardware.audio.core in vintf or service) -> untouched.
        out, got, mounts = run_volcurve(aidl_svc=False, aidl_vintf=False, opt='1')
        self.assertIsNone(got)
        self.assertEqual([], mounts)

        # 4) Non-matching SHA-256 -> untouched.
        out, got, mounts = run_volcurve(aidl_svc=True, opt='1', wrong_sha=True)
        self.assertIsNone(got)
        self.assertEqual([], mounts)

    def test_0560_hybrid_merges_and_r21_freezer_fallback(self):
        r21_src = 'f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae'
        self.assertIn(f'{r21_src}:1:0)', GUEST_PREPARE)
        self.assertIn('7ff3b994ba194b457b6d712c55d2d9462f6f8ea772c7cfb0489cb327650570c6', GUEST_PREPARE)
        self.assertIn(f'{r21_src}:0:1)', GUEST_PREPARE)
        self.assertIn('9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305', GUEST_PREPARE)
        self.assertIn(f'{r21_src}:1:1)', GUEST_PREPARE)
        self.assertIn('74a986df75e9df6f53b55e6da54bc3a8265f13623b3906104d3b0a2275c1a072', GUEST_PREPARE)
        self.assertIn('coloros_face_enroll_expected()', GUEST_PREPARE)
        self.assertIn('5706321bcf2542cfbd86d976a3b4c49a21337a5aa8f1f8c14c318f2d64682902', GUEST_PREPARE)
        self.assertIn('mkdir -p /data/vendor_de/90/facedata /data/vendor_de/90/fpdata', GUEST_PREPARE)
        self.assertIn('if [ -z "$SRV_EXP_SHA" ] && [ "$SRV_DO_FOD" = 1 ] && [ "$SRV_DO_FRZ" = 1 ]; then', GUEST_PREPARE)
        self.assertIn('1ac8d5cbce34666ca67fc5ec669fe4fdfe527718c4a25ac8345cab52f4082e8d', GUEST_PREPARE)
        self.assertIn('063d53b8c71fbb155478f97d437449d9ea9a1026fa784e94a0bed7d0054c9b33', GUEST_PREPARE)
        self.assertIn('grep -Eo \'dolby_(enable|profile)=[0-9]*\'', ONEOS_SWITCH)
        self.assertIn('pidof dex2oat64 >/dev/null 2>&1 && warm=0', ONEOS_SWITCH)
        self.assertIn("warm=\\$(awk -v s=\\\"\\$sk\\\" -v l=\\$chl -v lb=\\$chbl 'BEGIN { print (s + 0 >= 40 || l > 0 || lb > 0) ? 1 : 0 }')", ONEOS_SWITCH)
        self.assertIn('[ "\\$(cat /sys/class/power_supply/usb/type 2>/dev/null)" != USB ]', ONEOS_SWITCH.replace('\\"', '"'))

        if platform.system() == 'Windows':
            return

        # Execute the hybrid Dolby selection block from guest_start.sh across host states.
        dolby_block = slice_block(
            GUEST_START,
            '            he=$(sed -n "s/.*dolby_enable=\\([0-9]*\\).*/\\1/p" /data/oneos_host_dolby 2>/dev/null | head -n 1)\n',
            '\n        fi\n        last=""',
        )
        self.assertIn('g_effect_dolby_volume_leveler=-1', dolby_block)
        self.assertIn('grep -q "^ro.build.version.oneui=" /system/build.prop', GUEST_START)

        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            host_dolby = r / 'host_dolby'
            param_log = r / 'params.log'
            dolby_conf = r / 'oneos_dolby.conf'
            user_sound_conf = r / 'oneos_sound.conf'
            local_blk = (
                dolby_block
                .replace('/data/oneos_host_dolby', str(host_dolby))
                .replace('/data/oneos_dolby.conf', str(dolby_conf))
                .replace('/data/user/0/com.fahadali.oneos.guest/files/oneos_sound.conf', str(user_sound_conf))
            )
            harness = (
                f'log() {{ :; }}\nparam() {{ echo "$1" >> "{param_log}"; }}\n'
                + local_blk + '\n'
            )
            host_dolby.write_text('dolby_enable=0 dolby_profile=5 \n')
            subprocess.run(['sh', '-ec', harness], check=True)
            self.assertEqual(['g_effect_dolby_enable=0', 'g_effect_dolby_profile=5'], param_log.read_text().splitlines())

            param_log.unlink()
            host_dolby.write_text('dolby_enable=1 dolby_profile=2 \n')
            subprocess.run(['sh', '-ec', harness], check=True)
            self.assertEqual([
                'g_effect_dolby_enable=1',
                'g_effect_dolby_profile=2',
                'g_effect_dolby_volume_leveler=-1',
            ], param_log.read_text().splitlines())

            param_log.unlink()
            host_dolby.unlink()
            subprocess.run(['sh', '-ec', harness], check=True)
            expected_default_profile = '2' if 'Auto as Music' in dolby_block else '0'
            self.assertEqual([
                'g_effect_dolby_enable=1',
                f'g_effect_dolby_profile={expected_default_profile}',
                'g_effect_dolby_volume_leveler=-1',
            ], param_log.read_text().splitlines())
            if 'Auto as Music' in dolby_block:
                self.assertIn('enable=1\nprofile=2\n', dolby_conf.read_text())



    def test_urcc_overflow_sehtouch_disarm_and_cfms_interface_version(self):
        ur_src = (PATCHES / 'OneOSUrccBridge.java').read_text(encoding='utf-8')
        st_src = (PATCHES / 'OneOSSehTouch.java').read_text(encoding='utf-8')
        cf_src = (PATCHES / 'OneOSCfmsStub.java').read_text(encoding='utf-8')
        self.assertIn('(long) start + (long) size', ur_src)
        self.assertIn('lastRecorderEventMs > 0L', ur_src)
        self.assertIn('RECHECK_LOCK', st_src)
        self.assertIn('if (data != null && data.dataAvail() > 0)', cf_src)
        self.assertIn('reply.writeNoException()', cf_src)


class M1RuntimeAndTrimRegressionTest(unittest.TestCase):
    def test_host_perfsdk_suppressor_stops_running_and_restarting_perfsdkserver(self):
        psdk_init = slice_block(
            ONEOS_SWITCH,
            'ZS2=0; [ -n "$(getprop init.svc.zygote_secondary)" ] && ZS2=1\n',
            '\n# Adaptive throttle',
        )
        self.assertIn('PSDK=0;', psdk_init)
        self.assertIn('init.svc.perfsdkserver', psdk_init)
        sup_line = slice_block(
            ONEOS_SWITCH,
            'nohup $BB sh -c "ticks=0; n=0; while true; do hit=0;',
            '\nsleep 1\nif [ "${ONEOS_GUEST_RESET_SAMSUNG_HYPER:-1}" = 1 ];',
        )
        self.assertIn('ctl.stop zygote', sup_line)
        self.assertIn('ctl.stop perfsdkserver', sup_line)
        self.assertIn('$STAGE/perfsdk_stopped', sup_line)
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')

        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            stage.mkdir()
            calls = r / 'calls.log'
            calls.write_text('')
            cmd_txt = sup_line.split('nohup $BB sh -c "', 1)[1].rsplit('" </dev/null', 1)[0]
            inner = (
                cmd_txt
                .replace('\\"', '"')
                .replace('\\$', '$')
                .replace('ticks=0; n=0;', 'ticks=150; n=5;')
            )
            test_inner = (
                f'STAGE="{stage}"; PSDK=1; ZS2=0\n'
                f'getprop() {{\n'
                f'  case "$1" in\n'
                f'    init.svc.perfsdkserver) echo "restarting" ;;\n'
                f'    *) echo "stopped" ;;\n'
                f'  esac\n'
                f'}}\n'
                f'setprop() {{ echo "$1=$2" >> "{calls}"; }}\n'
                f'sleep() {{ exit 0; }}\n'
                + inner
            )
            subprocess.run(['sh', '-c', test_inner], check=False, capture_output=True, text=True)
            self.assertIn('ctl.stop=perfsdkserver', calls.read_text().splitlines())
            self.assertTrue((stage / 'perfsdk_stopped').exists())

    def test_guest_qti_and_oplus_trim_behavior_on_non_qti_vs_qti(self):
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')
        trim_blk = slice_block(
            ONEOS_SWITCH,
            '            # QTI-only services inside ColorOS guests:',
            '\n            # ColorOS Settings Quick look',
        )
        all_qti = [
            'com.qti.dpmserviceapp', 'com.qualcomm.qti.xrcb', 'com.qualcomm.qti.xrvd.service',
            'com.qti.dcf', 'vendor.qti.data.ntnsatapp', 'com.qualcomm.qti.powersavemode',
            'vendor.qti.frameworks.utils', 'vendor.qti.imsdatachannel', 'com.qualcomm.wfd.service',
        ]
        safe_oplus = [
            'com.oplus.olc', 'com.oplus.sau', 'com.oplus.sauhelper',
            'com.oplus.romupdate', 'com.oplus.powermonitor',
        ]
        kept_oplus = [
            'com.oplus.athena', 'com.oplus.deepthinker', 'com.coloros.colorfulengine',
            'com.oplus.aiunit', 'com.oplus.metis', 'com.oplus.pantanal.ums',
            'com.oplus.obrain', 'com.oplus.cosa', 'com.qti.qualcomm.qcabt',
        ]
        heytap_opt = ['com.heytap.htms', 'com.heytap.cloud', 'com.heytap.accessory']
        pkgs_str = '\n'.join('package:' + p for p in (all_qti + safe_oplus + kept_oplus + heytap_opt))

        def run_trim(soc='S.LSI', guest_oplus=1, env_over=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                bin_dir = r / 'bin'
                bin_dir.mkdir()
                calls = r / 'pm_calls.log'
                calls.write_text('')
                (bin_dir / 'bb').write_text(
                    '#!/bin/sh\n'
                    '[ "$1" = "timeout" ] && shift 2\n'
                    '[ "$1" = "nsenter" ] && shift 4\n'
                    '[ "$1" = "/system/bin/sh" ] && shift 2\n'
                    'exec "$@"\n'
                )
                (bin_dir / 'fake_pm').write_text(f'#!/bin/sh\necho "pm $*" >> "{calls}"\n')
                (bin_dir / 'fake_am').write_text(f'#!/bin/sh\necho "am $*" >> "{calls}"\n')
                for p in (bin_dir / 'bb', bin_dir / 'fake_pm', bin_dir / 'fake_am'):
                    p.chmod(0o755)
                inner = trim_blk.replace('\\"', '"').replace('\\$', '$').replace('/system/bin/pm', 'fake_pm').replace('/system/bin/am', 'fake_am')
                harness = (
                    f'export PATH="{bin_dir}:{os.environ.get("PATH", "")}"\n'
                    f'BB=bb; PID=99; GUEST_OPLUS={guest_oplus}\n'
                    f'uia_pkgs={__import__("shlex").quote(pkgs_str)}\n'
                    f'getprop() {{ [ "$1" = "ro.soc.manufacturer" ] && echo "{soc}"; }}\n'
                    + inner + '\n'
                )
                env = {**os.environ, **(env_over or {})}
                subprocess.run(['sh', '-ec', harness], env=env, check=True, capture_output=True, text=True)
                return calls.read_text().splitlines()

        lines_non_qti = run_trim(soc='S.LSI', guest_oplus=1)
        for qp in all_qti:
            self.assertIn(f'pm disable-user --user 0 {qp}', lines_non_qti)
        self.assertIn('am force-stop com.qti.dpmserviceapp', lines_non_qti)
        for op in safe_oplus:
            self.assertIn(f'pm disable-user --user 0 {op}', lines_non_qti)
        for kp in kept_oplus + heytap_opt:
            self.assertFalse(any(kp in ln for ln in lines_non_qti), f'{kp} must stay enabled by default')

        lines_heytap = run_trim(soc='S.LSI', guest_oplus=1, env_over={'ONEOS_GUEST_TRIM_HEYTAP': '1'})
        for hp in heytap_opt:
            self.assertIn(f'pm disable-user --user 0 {hp}', lines_heytap)

        lines_qti = run_trim(soc='QTI', guest_oplus=1)
        for qp in all_qti:
            self.assertFalse(any(qp in ln for ln in lines_qti), f'{qp} must stay enabled on QTI host')

    def test_guest_props_non_qti_dpm_and_hwui_adpf_guards(self):
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')
        block = slice_block(
            GUEST_PROPS,
            '    # Non-QTI session hygiene: disable Qualcomm DPM feature bits (restored via OVR)\n',
            '\n    rm -f "$HOST" "$NEW"',
        )
        self.assertIn('persist.vendor.dpm.feature', block)
        self.assertIn('debug.hwui.use_hint_manager', block)
        self.assertIn('persist.vendor.dpm.feature', slice_block(GUEST_PROPS, 'function guest(k) {', '\n        function kept(k)'))

        def run_gp(soc='S.LSI'):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                host = r / 'host'
                ovr = r / 'ovr'
                added = r / 'added'
                calls = r / 'rp.log'
                host.write_text('persist.vendor.dpm.feature\ndebug.hwui.use_hint_manager\n')
                ovr.write_text('')
                added.write_text('')
                calls.write_text('')
                rp = r / 'rp'
                rp.write_text(f'#!/bin/sh\necho "$1 $2 $3" >> "{calls}"\n')
                rp.chmod(0o755)
                harness = (
                    f'HOST="{host}"; OVR="{ovr}"; ADDED="{added}"; RP="{rp}"\n'
                    f'getprop() {{\n'
                    f'  case "$1" in\n'
                    f'    ro.soc.manufacturer) echo "{soc}" ;;\n'
                    f'    persist.vendor.dpm.feature) echo "11" ;;\n'
                    f'    debug.hwui.use_hint_manager) echo "true" ;;\n'
                    f'  esac\n'
                    f'}}\n'
                    + block + '\n'
                )
                subprocess.run(['sh', '-ec', harness], check=True, capture_output=True, text=True)
                return ovr.read_text().splitlines(), calls.read_text().splitlines()

        ovr_exynos, calls_exynos = run_gp('S.LSI')
        self.assertEqual(['persist.vendor.dpm.feature=11', 'debug.hwui.use_hint_manager=true'], ovr_exynos)
        self.assertEqual(['-n persist.vendor.dpm.feature 0', '-n debug.hwui.use_hint_manager false'], calls_exynos)
        ovr_qti, calls_qti = run_gp('QTI')
        self.assertEqual([], ovr_qti)
        self.assertEqual([], calls_qti)

    def test_vintf_perf_hal_and_trafficstats_silence_and_dex_symbols(self):
        self.assertIn('OplusTrafficStats', ONEOS_SWITCH)
        self.assertIn('vendor.oplus.hardware.performance', ONEOS_SWITCH)
        self.assertIn('IPerformance/default', ONEOS_SWITCH)
        urcc_java = (ROOT / 'switcher/patches/OneOSUrccBridge.java').read_text()
        for tok in ('lastRecorderEventMs', 'lastDisplayPollMs', '6000L', '30000L', '5000L', 'req.eventId == 446'):
            self.assertIn(tok, urcc_java)

        dex_bytes = (ASSETS / 'OneOSEdmStub.dex').read_bytes()
        for needle in (
            b'--multi',
            b'--screenwatch',
            b'android.cotaservice.ICotaService',
            b'android.net.IOplusNetd',
            b'vendor.oplus.hardware.performance.IPerformance',
        ):
            self.assertIn(needle, dex_bytes, f'missing {needle!r} in OneOSEdmStub.dex')

        sdk = os.environ.get('ANDROID_HOME') or '/opt/android-sdk'
        ajs = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if not ajs:
            self.skipTest(f'no android.jar under {sdk}')
        aj = ajs[-1]
        harness = """
public class TestM1StubAbi {
    public static void main(String[] args) {
        if (!"CustomFrequencyManagerService".equals(OneOSCfmsStub.NAME_CFMS)) throw new AssertionError("cfms");
        if (!"vendor.oplus.hardware.performance.IPerformance/default".equals(OneOSCfmsStub.NAME_PERF)) throw new AssertionError("perf");
        if (!"cotaservice".equals(OneOSCfmsStub.NAME_COTA)) throw new AssertionError("cota");
        if (!"android.cotaservice.ICotaService".equals(OneOSCfmsStub.DESC_COTA)) throw new AssertionError("desc cota");
        if (!"oplusnetd".equals(OneOSCfmsStub.NAME_OPLUSNETD)) throw new AssertionError("netd");
        if (!"android.net.IOplusNetd".equals(OneOSCfmsStub.DESC_OPLUSNETD)) throw new AssertionError("desc netd");
    }
}
"""
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            (d / 'TestM1StubAbi.java').write_text(harness)
            srcs = [
                str(ROOT / 'switcher/patches/OneOSEdmStub.java'),
                str(ROOT / 'switcher/patches/OneOSCfmsStub.java'),
                str(ROOT / 'switcher/patches/OneOSCameraWorker.java'),
                str(ROOT / 'switcher/patches/OneOSSoundFx.java'),
                str(ROOT / 'switcher/patches/OneOSScreenWatch.java'),
                str(ROOT / 'switcher/patches/OneOSAudioParam.java'),
                str(ROOT / 'switcher/patches/OneOSNtColor.java'),
                str(ROOT / 'switcher/patches/OneOSUrccBridge.java'),
                str(ROOT / 'switcher/patches/OneOSAppFeatureSeed.java'),
                str(d / 'TestM1StubAbi.java'),
            ]
            if (ROOT / 'switcher/patches/OneOSWifiQrWatch.java').is_file():
                srcs.append(str(ROOT / 'switcher/patches/OneOSWifiQrWatch.java'))
            if (ROOT / 'switcher/patches/OneOSAppDataWatch.java').is_file():
                srcs.append(str(ROOT / 'switcher/patches/OneOSAppDataWatch.java'))
            if (ROOT / 'switcher/patches/OneOSTspOpt.java').is_file():
                srcs.append(str(ROOT / 'switcher/patches/OneOSTspOpt.java'))
            subprocess.run(['javac', '-nowarn', '--release', '17', '-cp', aj, '-d', td] + srcs, check=True)
            subprocess.run(['java', '-cp', td, 'TestM1StubAbi'], check=True)

    def test_multi_running_without_soundfx_or_screenwatch_launches_standalone_fallbacks(self):
        if not shutil.which('sh'):
            self.skipTest('sh not in PATH')
        multi_to_sw_raw = slice_block(
            ONEOS_SWITCH,
            '            MULTI_SFX=0\n',
            '\n            # HeyTap store kept off the CPU',
        )
        expanded = expand_sh_quoted(
            multi_to_sw_raw,
            {
                'ONEOS_GUEST_EDM_STUB': '1',
                'ONEOS_GUEST_CFMS_STUB': '1',
                'ONEOS_GUEST_PERF_STUB': '1',
                'ONEOS_GUEST_COTA_STUB': '1',
                'ONEOS_GUEST_OPLUSNETD_STUB': '1',
                'GUEST_OPLUS': '1',
                'GUEST_FOLD_FORM': '0',
                'ONEOS_GUEST_DOLBY': '1',
                'HOST_TAB_S9_FE': '0',
                'GUEST_ONEUI': '0',
                'ONEOS_GUEST_SCREEN_WATCH': '1',
                'ONEOS_GUEST_DISABLE_MUSICFX': '0',
                'ONEOS_GUEST_DISABLE_AUDIOX_RETRY': '0',
                'STAGE': '/tmp/nonexistent_stage',
                'BB': 'bb',
            },
        )

        def run_case(ps_out):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'rootfs/system_ext/framework').mkdir(parents=True)
                (stage / 'OneOSEdmStub.dex').write_text('dex')
                launches = r / 'launches.log'
                launches.write_text('')
                script = (
                    f'PID=99\n'
                    f'ps() {{ printf "%s\n" {subprocess.list2cmdline([ps_out])}; }}\n'
                    f'sleep() {{ :; }}\n'
                    f'pidof() {{ :; }}\n'
                    f'timeout() {{ shift 1; "$@"; }}\n'
                    f'service() {{ echo "Service $2: found"; return 0; }}\n'
                    f'bb() {{\n'
                    f'  [ "$1" = "nohup" ] && {{ echo "$*" >> "{launches}"; return 0; }}\n'
                    f'  exec "$@"\n'
                    f'}}\n'
                    + expanded.replace('/tmp/nonexistent_stage', str(stage)) + '\n'
                )
                subprocess.run(['sh', '-ec', script], check=True, capture_output=True, text=True)
                return launches.read_text().splitlines()

        # 1) --multi already running WITHOUT --soundfx or --screenwatch -> launches BOTH standalone fallbacks.
        l_neither = run_case('ARGS\napp_process /system/bin OneOSEdmStub --multi 99 --edm --cfms --perf --cota --netd --camera')
        self.assertFalse(any('OneOSEdmStub --multi' in ln for ln in l_neither))
        self.assertTrue(any('OneOSSoundFx 99' in ln for ln in l_neither), l_neither)
        self.assertTrue(any('OneOSScreenWatch 99' in ln for ln in l_neither), l_neither)

        # 2) --multi already running WITH --soundfx ONLY -> launches standalone OneOSScreenWatch ONLY.
        l_sfx_only = run_case('ARGS\napp_process /system/bin OneOSEdmStub --multi 99 --edm --cfms --soundfx')
        self.assertFalse(any('OneOSEdmStub --multi' in ln for ln in l_sfx_only))
        self.assertFalse(any('OneOSSoundFx' in ln for ln in l_sfx_only), l_sfx_only)
        self.assertTrue(any('OneOSScreenWatch 99' in ln for ln in l_sfx_only), l_sfx_only)

        # 3) --multi already running WITH both --soundfx and --screenwatch -> 0 launches.
        l_both = run_case('ARGS\napp_process /system/bin OneOSEdmStub --multi 99 --edm --soundfx --screenwatch')
        self.assertEqual([], l_both)

        # 4) Fresh start (no --multi running) -> launches --multi with --soundfx --screenwatch, 0 standalone fallbacks.
        l_fresh = run_case('ARGS')
        self.assertEqual(1, len(l_fresh), l_fresh)
        self.assertIn('OneOSEdmStub --multi 99', l_fresh[0])
        self.assertIn('--soundfx', l_fresh[0])
        self.assertIn('--screenwatch', l_fresh[0])


if __name__ == '__main__':
    unittest.main()
