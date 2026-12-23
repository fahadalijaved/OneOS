#!/usr/bin/env python3
"""Regression tests for storage-leak, battery-drain, guest wireless ADB, cold-launch, and DT2W fixes."""
from pathlib import Path
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'
PATCHES = ROOT / 'switcher/patches'
ROOT_SH = ROOT / 'app-android/app/src/full/assets/root/oneos_root.sh'

ONEOS_SWITCH = (ASSETS / 'oneos_switch.sh').read_text(encoding='utf-8')
GUEST_PREPARE = (ASSETS / 'guest_prepare.sh').read_text(encoding='utf-8')
GUEST_PROPS = (ASSETS / 'guest_props.sh').read_text(encoding='utf-8')
GUEST_START = (ASSETS / 'guest_start.sh').read_text(encoding='utf-8')
RETURN_ONEUI = (ASSETS / 'return_to_oneui.sh').read_text(encoding='utf-8')


def find_sh():
    found = shutil.which('sh')
    if found:
        return found
    for cand in (r'C:\Program Files\Git\bin\sh.exe', r'C:\Program Files\Git\usr\bin\sh.exe'):
        if os.path.isfile(cand):
            return cand
    return None


def to_posix(p):
    return str(p).replace('\\', '/')


def slice_block(text, start, end):
    assert start in text, f'missing start anchor: {start!r}'
    after = text.split(start, 1)[1]
    assert end in after, f'missing end anchor: {end!r}'
    return start + after.split(end, 1)[0]


class StorageDt2wLaunchFixesTest(unittest.TestCase):
    def test_shell_scripts_lf_and_syntax(self):
        sh = find_sh()
        for p in (
            ASSETS / 'oneos_switch.sh',
            ASSETS / 'guest_prepare.sh',
            ASSETS / 'guest_props.sh',
            ASSETS / 'guest_start.sh',
            ASSETS / 'return_to_oneui.sh',
            ROOT_SH,
        ):
            raw = p.read_bytes()
            self.assertNotIn(b'\r', raw, f'{p.name} contains CRLF')
            if sh:
                res = subprocess.run([sh, '-n', to_posix(p)], capture_output=True, text=True)
                self.assertEqual(0, res.returncode, f'{p.name} syntax error: {res.stderr}')

    def test_oneos_switch_runtime_cache_allowlist_and_attic_pruner(self):
        self.assertIn('oneos_Settings_patched.apk|oneos_ColorPanoramicSystemUI_patched.apk|oneos_Wallpapers_patched.apk', ONEOS_SWITCH)
        self.assertIn('rf_patch_*.so|rf_patch_*.so.src', ONEOS_SWITCH)
        self.assertIn('[ ! -L "$f" ] && root_only "$f" || refuse', ONEOS_SWITCH)

        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        blk = slice_block(
            ONEOS_SWITCH,
            'if [ "${ONEOS_ATTIC_PRUNE:-1}" = 1 ] && [ -d "$STAGE/attic" ]',
            '\n# The gap splash (below):',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            stage = r / 'stage'
            attic = stage / 'attic'
            attic.mkdir(parents=True)
            for name in ('100', '200', '300', '400', '500', 'non_numeric'):
                (attic / name).mkdir()
            # Dir with system.raw must be preserved even if old.
            (attic / '100' / 'system.raw').write_text('raw')
            # Dir with data must be preserved even if old.
            (attic / '200' / 'data').mkdir()
            # Dir 300 is safe and older than 2 newest (400, 500) -> pruned.
            # Add a mounted path fake via mountinfo replacement.
            (attic / '250').mkdir()
            mountinfo = r / 'mountinfo'
            mountinfo.write_text(f'1 0 1:1 / {to_posix(attic)}/250 rw - tmpfs tmpfs\n')
            local = blk.replace('/proc/1/mountinfo', to_posix(mountinfo))
            local = local.replace('/sys/block/loop*/loop/backing_file', to_posix(r / 'no_loops'))
            res = subprocess.run([sh, '-ec', f'STAGE="{to_posix(stage)}"\n{local}\n'], capture_output=True, text=True)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertFalse((attic / '300').exists(), 'safe old epoch dir 300 should be pruned')
            self.assertTrue((attic / '400').exists(), 'newest #2 dir 400 must be kept')
            self.assertTrue((attic / '500').exists(), 'newest #1 dir 500 must be kept')
            self.assertTrue((attic / '100').exists(), 'dir with system.raw must be kept')
            self.assertTrue((attic / '200').exists(), 'dir with data must be kept')
            self.assertTrue((attic / '250').exists(), 'mounted dir 250 must be kept')
            self.assertTrue((attic / 'non_numeric').exists(), 'non-numeric dir must be kept')

    def test_colormode_screen_off_backoff_and_boot_retry(self):
        cm = slice_block(
            ONEOS_SWITCH,
            "    cat > \"$STAGE/oneos_colormode.sh\" <<'COLORMODEEOF'\n",
            '\nCOLORMODEEOF\n',
        )
        sh = find_sh()
        if sh:
            body = cm.split("<<'COLORMODEEOF'\n", 1)[1]
            subprocess.run([sh, '-n'], input=body, check=True, capture_output=True, text=True)
        self.assertIn('bl_on()', cm)
        self.assertIn('sleep 30', cm)
        self.assertIn('sleep 5', cm)
        self.assertIn('guest_sf_pid()', cm)
        self.assertIn('retries" -lt 24', cm)
        self.assertNotIn('sleep 3\n', cm)
        self.assertNotIn('[ $((n % 20)) = 0 ] && apply', cm)

    def test_heat_cap_screen_off_sleep_45(self):
        hc = slice_block(
            ONEOS_SWITCH,
            '        chg_now=0\n',
            '\n    done\n" </dev/null >/dev/null 2>&1 &',
        )
        self.assertIn('_hc_slp=45', hc)
        self.assertIn('sleep \\"\\$_hc_slp\\"', hc)
        self.assertIn('[ \\"\\$on\\" = 0 ] && [ \\"\\$lvl\\" = 0 ] && [ \\"\\${chg_now:-0}\\" = 0 ]', hc)

    def test_wdog_feeder_v3_and_return_stops_it(self):
        wdog = slice_block(
            GUEST_PREPARE,
            "    cat > \"$STAGE/oneos_wdog_feeder.sh\" <<'WDOG'\n",
            '\nWDOG\n',
        )
        self.assertIn('# oneos_wdog_v3', wdog)
        self.assertIn('start_ts=$(date +%s', wdog)
        self.assertIn('return_inplace.done', wdog)
        self.assertIn('exiting (One UI restored in place)', wdog)
        self.assertIn("grep -q '^# oneos_wdog_v3$'", GUEST_PREPARE)
        self.assertIn("pkill -f 'oneos_wdog_feeder.sh'", RETURN_ONEUI)
        self.assertIn('oneos_prox_ed_mode', RETURN_ONEUI)
        self.assertIn('oneos_dt2w_ed_paused', RETURN_ONEUI)

    def test_app_storage_loop_stat_cache_and_screen_off_sleep(self):
        al = slice_block(
            GUEST_PREPARE,
            'cat > "$STAGE/data/local/tmp/app_storage_loop.sh" <<\'APPLOOP\'\n',
            '\nAPPLOOP\n',
        )
        sh = find_sh()
        if sh:
            body = al.split("<<'APPLOOP'\n", 1)[1]
            subprocess.run([sh, '-n'], input=body, check=True, capture_output=True, text=True)
        self.assertIn("pkg_st=$(stat -c '%Y:%s' /data/system/packages.list", al)
        self.assertIn('"$pkg_st" != "$last_pkg_st"', al)
        self.assertIn('slp=30', al)
        self.assertIn('step_inc=3', al)

    def test_guest_props_wifi_fulldump_adb_wifi_and_usap(self):
        blk = slice_block(
            GUEST_PROPS,
            '    # Disable ColorOS Wi-Fi debug fulldump logging props',
            '\n    ;;\nremove)',
        )
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        subprocess.run([sh, '-n'], input=blk, check=True, capture_output=True, text=True)

        def run_block(env_over=None, props=None, mem_total_kb=8192000):
            props = props or {
                'persist.sys.oplus.wifi.fulldump.enable': '1',
                'sys.oplus.wifi.dump.enable': '1',
                'sys.oplus.wifi.dump.needupload': '1',
                'persist.adb.tls_server.enable': '1',
                'dalvik.vm.usap_pool_enabled': 'false',
                'dalvik.vm.usap_pool_size_max': '3',
                'dalvik.vm.usap_pool_size_min': '1',
                'dalvik.vm.usap_refill_threshold': '1',
                'dalvik.vm.usap_pool_refill_delay_ms': '3000',
            }
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                ovr = r / 'ovr'
                added = r / 'added'
                calls = r / 'calls'
                meminfo = r / 'meminfo'
                meminfo.write_text(f'MemTotal:       {mem_total_kb} kB\n')
                for f in (ovr, added, calls):
                    f.write_text('')
                rp = r / 'rp'
                rp.write_text('#!/bin/sh\nprintf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALLS"\n')
                rp.chmod(0o755)
                cases = '\n'.join(f'    {k}) echo "{v}" ;;' for k, v in props.items())
                prelude = f'GUEST_OPLUS=1\nOVR="{to_posix(ovr)}"\nADDED="{to_posix(added)}"\nRP="{to_posix(rp)}"\nexport CALLS="{to_posix(calls)}"\ngetprop() {{\n  case "$1" in\n{cases}\n  esac\n}}\n'
                local_blk = blk.replace('/proc/meminfo', to_posix(meminfo))
                env = dict(os.environ, **(env_over or {}))
                res = subprocess.run([sh, '-ec', prelude + local_blk], env=env, capture_output=True, text=True)
                self.assertEqual(0, res.returncode, f'stdout={res.stdout!r} stderr={res.stderr!r}')
                return calls.read_text().splitlines(), ovr.read_text().splitlines(), added.read_text().splitlines()

        calls, ovr, added = run_block(mem_total_kb=8192000)
        self.assertIn('-n persist.sys.oplus.wifi.fulldump.enable 0', calls)
        self.assertIn('-n sys.oplus.wifi.dump.enable 0', calls)
        self.assertIn('-n sys.oplus.wifi.dump.needupload 0', calls)
        self.assertIn('-n persist.adb.tls_server.enable 0', calls)
        self.assertIn('-n dalvik.vm.usap_pool_enabled true', calls)
        self.assertIn('-n sys.usap.enable true', calls)
        self.assertIn('-n dalvik.vm.usap_pool_size_max 6', calls)
        self.assertIn('-n dalvik.vm.usap_pool_size_min 2', calls)
        self.assertIn('-n dalvik.vm.usap_refill_threshold 2', calls)
        self.assertIn('-n dalvik.vm.usap_pool_refill_delay_ms 500', calls)
        self.assertIn('persist.adb.tls_server.enable=1', ovr)
        self.assertIn('dalvik.vm.usap_pool_enabled=false', ovr)
        self.assertIn('dalvik.vm.usap_pool_size_max=3', ovr)
        self.assertIn('dalvik.vm.usap_pool_size_min=1', ovr)
        self.assertIn('dalvik.vm.usap_refill_threshold=1', ovr)
        self.assertIn('dalvik.vm.usap_pool_refill_delay_ms=3000', ovr)
        self.assertIn('sys.usap.enable', added)

        # Low-RAM (<5.5 GB): enable USAP flags without increasing pool sizing props.
        calls_low, ovr_low, _ = run_block(mem_total_kb=4096000)
        self.assertIn('-n dalvik.vm.usap_pool_enabled true', calls_low)
        self.assertIn('-n sys.usap.enable true', calls_low)
        self.assertFalse(any('usap_pool_size' in c or 'usap_refill' in c for c in calls_low), calls_low)
        self.assertFalse(any('usap_pool_size' in o or 'usap_refill' in o for o in ovr_low), ovr_low)

        # Opt-outs honored.
        calls_opt, _, _ = run_block(env_over={
            'ONEOS_GUEST_WIFI_FULLDUMP': '1',
            'ONEOS_GUEST_KEEP_ADB_WIFI': '1',
            'ONEOS_GUEST_USAP_POOL': '0',
        })
        self.assertEqual([], calls_opt)

    def test_oneos_switch_post_boot_hygiene_after_perf_props(self):
        perf_marker = '[ -z \\"\\$enf\\" ] || echo \\"[UI Activator] ColorOS perf props enforced:\\$enf\\"'
        hyg_marker = '[UI Activator] ColorOS post-boot hygiene enforced:'
        self.assertIn(perf_marker, ONEOS_SWITCH)
        self.assertIn(hyg_marker, ONEOS_SWITCH)
        perf_idx = ONEOS_SWITCH.index(perf_marker)
        hyg_idx = ONEOS_SWITCH.index(hyg_marker)
        self.assertGreater(hyg_idx, perf_idx)
        blk = ONEOS_SWITCH[perf_idx:hyg_idx + len(hyg_marker) + 40]
        for k in (
            'persist.sys.oplus.wifi.fulldump.enable',
            'sys.oplus.wifi.dump.enable',
            'sys.oplus.wifi.dump.needupload',
            'sys.usap.enable',
        ):
            self.assertIn(k, blk)
        self.assertIn('ONEOS_GUEST_WIFI_FULLDUMP:-0', blk)
        self.assertIn('ONEOS_GUEST_USAP_POOL:-1', blk)
        # Ensure runtime variables inside ui_activator double-quoted heredoc stay escaped.
        hyg_start = ONEOS_SWITCH.index('hyg=\\"\\"', perf_idx)
        hyg_raw = ONEOS_SWITCH[hyg_start:hyg_idx + len(hyg_marker) + 2]
        self.assertIn(r'\"$(getprop \$k)\"'.replace(r'\"$(', r'\"\$(', 1), hyg_raw)
        self.assertIn(r'\"$RP\" -n sys.usap.enable true', hyg_raw)

    def test_fix_app_dirs_disables_adb_wifi_only_without_keep_flag(self):
        self.assertIn('ONEOS_GUEST_KEEP_ADB_WIFI:-0', GUEST_PREPARE)
        self.assertIn('oneos_keep_adb_wifi', GUEST_PREPARE)
        fx = slice_block(
            GUEST_PREPARE,
            'if [ ! -f /data/oneos_keep_adb_wifi ]; then\n',
            '\n# Record system services that failed to start',
        )
        self.assertIn('settings put global adb_wifi_enabled 0', fx)
        self.assertIn('setprop persist.adb.tls_server.enable 0', fx)

    def test_dt2w_keeper_single_quote_integrity_and_fixes(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        # Extract the exact single-quoted body passed to ONEOS_BB="$BB" $BB sh -c '...' inside DT2W block.
        dt2w_pos = GUEST_START.index('if [ "$DT2W" = 1 ]')
        start_m = "    ONEOS_BB=\"$BB\" $BB sh -c '\n"
        end_m = "\n    ' </dev/null >> /data/dt2w.log 2>&1 &"
        i = GUEST_START.index(start_m, dt2w_pos) + len(start_m)
        j = GUEST_START.index(end_m, i)
        body = GUEST_START[i:j]
        # Zero embedded single quotes inside the single-quoted sh -c '...' payload!
        self.assertNotIn("'", body, 'embedded single quote inside dt2w sh -c body breaks quoting!')
        subprocess.run([sh, '-n'], input=body, check=True, capture_output=True, text=True)
        self.assertIn('printf "%s\\n" "$_tc" > "$1/cmd"', body)
        self.assertIn('ear_detect_enable,0', body)
        self.assertIn('ear_detect_enable,$_edm', body)
        self.assertIn('/data/oneos_dt2w_trigger', body)
        self.assertIn('/data/oneos_dt2w_trigger.pid', body)
        self.assertIn('fast wake via ScreenWatch', body)
        self.assertIn('oneos_dt2w_trigger', RETURN_ONEUI)
        self.assertIn('ONEOS_GUEST_COLOROS_QUIET_LOGS', GUEST_PROPS)
        self.assertIn('if [ $USE_WF = 1 ] && [ $busy = 0 ]; then', body)
        self.assertNotIn('&& [ $any_on = 0 ]; then', body)
        self.assertIn('oneos_prox_ed_mode', ONEOS_SWITCH)


if __name__ == '__main__':
    unittest.main()
