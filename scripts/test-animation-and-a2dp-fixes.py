#!/usr/bin/env python3
"""Verify ColorOS 17 animation smoothness fixes and A56 Exynos AIDL A2DP recovery fix."""
from pathlib import Path
import glob
import os
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'
PATCHES = ROOT / 'switcher/patches'

GUEST_START_BYTES = (ASSETS / 'guest_start.sh').read_bytes()
GUEST_PREPARE_BYTES = (ASSETS / 'guest_prepare.sh').read_bytes()
GUEST_PROPS_BYTES = (ASSETS / 'guest_props.sh').read_bytes()
ONEOS_SWITCH_BYTES = (ASSETS / 'oneos_switch.sh').read_bytes()

GUEST_START = GUEST_START_BYTES.decode('utf-8')
GUEST_PREPARE = GUEST_PREPARE_BYTES.decode('utf-8')
GUEST_PROPS = GUEST_PROPS_BYTES.decode('utf-8')
ONEOS_SWITCH = ONEOS_SWITCH_BYTES.decode('utf-8')
URCC_JAVA = PATCHES / 'OneOSUrccBridge.java'


def find_sh():
    found = shutil.which('sh')
    if found:
        return found
    for cand in (r'C:\Program Files\Git\bin\sh.exe', r'C:\Program Files\Git\usr\bin\sh.exe'):
        if os.path.isfile(cand):
            return cand
    return None


def find_android_jar():
    sdk = os.environ.get('ANDROID_HOME') or os.path.join(os.environ.get('LOCALAPPDATA', '/opt'), 'Android', 'Sdk')
    jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
    if not jars:
        raise unittest.SkipTest(f'no android.jar under {sdk}')
    return jars[-1]


def slice_block(text, start, end):
    assert start in text, f'missing start anchor: {start!r}'
    after = text.split(start, 1)[1]
    assert end in after, f'missing end anchor: {end!r}'
    return start + after.split(end, 1)[0]


def to_posix_path(p):
    return str(p).replace('\\', '/')


class AnimationAndA2dpFixesTest(unittest.TestCase):
    def test_scripts_lf_only_and_syntax(self):
        oneos_switch_bytes = (ASSETS / 'oneos_switch.sh').read_bytes()
        for name, raw in (
            ('oneos_switch.sh', oneos_switch_bytes),
            ('guest_start.sh', GUEST_START_BYTES),
            ('guest_prepare.sh', GUEST_PREPARE_BYTES),
            ('guest_props.sh', GUEST_PROPS_BYTES),
        ):
            with self.subTest(script=name):
                self.assertNotIn(b'\r', raw, f'{name} must use LF line endings only')
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        for name in ('oneos_switch.sh', 'guest_start.sh', 'guest_prepare.sh', 'guest_props.sh'):
            p = to_posix_path(ASSETS / name)
            res = subprocess.run([sh, '-n', p], capture_output=True, text=True)
            self.assertEqual(0, res.returncode, f'{name} syntax error: {res.stderr}')

    def test_sf_cache_dir_available_in_guest_start(self):
        self.assertIn(
            'mkdir -p /data/misc/surfaceflinger && chown 1000:1000 /data/misc/surfaceflinger && chmod 0700 /data/misc/surfaceflinger\n'
            '[ "$(getprop service.sf.cache_dir_available)" = 1 ] || setprop service.sf.cache_dir_available 1 2>/dev/null || true',
            GUEST_START,
        )

    def test_a2dp_watch_integrity_and_exynos_sw_recovery(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        watch_blk = slice_block(
            GUEST_START,
            "        $BB sh -c 'bb=$1;",
            " >> /data/oneos_a2dp.log 2>&1 &",
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            cap = r / 'inner.sh'
            rp = to_posix_path(cap)
            cap_harness = (
                'BB_cap() { [ "$1" = sh ] && [ "$2" = -c ] || return 1; printf "%s" "$3" > "' + rp + '"; }\n'
                'BB=BB_cap; _a2dp_sam=1; _a2dp_aidl=1; _a2dp_sw=1; _a2dp_mtk_aidl=0\n'
                + watch_blk.replace('$BB sh -c', 'BB_cap sh -c')
                + '\n'
            )
            subprocess.run([sh, '-ec', cap_harness], check=True, capture_output=True, text=True)
            inner = cap.read_text(encoding='utf-8')
            subprocess.run([sh, '-n', rp], check=True, capture_output=True, text=True)

            # Verify ahal_pid works cleanly inside the captured inner script:
            # 1) aidl=0 falls back to ps
            # 2) aidl=1 prefers IModule/bluetooth == IModule/default PID even if ps names differ
            # 3) aidl=1 returns empty (watch all PIDs) when IModule/bluetooth != IModule/default
            ahal_fn = slice_block(inner, 'ahal_pid() {', '\n            run_watch() {')
            ps_test = (
                'bb=""; aidl=0\n'
                'ps() { printf "PID ARGS\\n4421 /vendor/bin/hw/android.hardware.audio.service\\n"; }\n'
                + ahal_fn.replace('$bb awk', 'awk')
                + '\nahal_pid\n'
            )
            res = subprocess.run([sh, '-ec', ps_test], check=True, capture_output=True, text=True)
            self.assertEqual('4421', res.stdout.strip())

            aidl_same_test = (
                'bb=""; aidl=1\n'
                'dumpsys() { echo "10579"; }\n'
                'ps() { printf "PID ARGS\\n9999 /vendor/bin/hw/something_else\\n"; }\n'
                + ahal_fn.replace('$bb awk', 'awk')
                + '\nahal_pid\n'
            )
            res = subprocess.run([sh, '-ec', aidl_same_test], check=True, capture_output=True, text=True)
            self.assertEqual('10579', res.stdout.strip())

            aidl_diff_test = (
                'bb=""; aidl=1\n'
                'dumpsys() { [ "$2" = "android.hardware.audio.core.IModule/bluetooth" ] && echo "10579" || echo "10580"; }\n'
                'ps() { printf "PID ARGS\\n4421 /vendor/bin/hw/android.hardware.audio.service\\n"; }\n'
                + ahal_fn.replace('$bb awk', 'awk')
                + '\nahal_pid\n'
            )
            res = subprocess.run([sh, '-ec', aidl_diff_test], check=True, capture_output=True, text=True)
            self.assertEqual('', res.stdout.strip())

            # Exercise run_watch with sam=1 aidl=1 sw=1 (A56 Exynos AIDL software A2DP):
            # primary "connected BT A2DP Out Device" is ignored on sw=1; arm/reset happens
            # on IModule/bluetooth port/patch events, and proactive arm never throttles an
            # immediate reactive recovery on "transfer: stream state is disabled".
            run_watch_fn = slice_block(inner, 'run_watch() {', '\n            while :; do')
            calls_log = r / 'calls.log'
            cp = to_posix_path(calls_log)
            bb_shim = r / 'bb_shim.sh'
            bp = to_posix_path(bb_shim)
            bb_shim.write_text(
                '#!/bin/sh\n'
                'cmd=$1; shift\n'
                'case "$cmd" in\n'
                '  usleep) echo "usleep $1" >> "' + cp + '" ;;\n'
                '  date) echo 100 ;;\n'
                '  grep) grep "$@" ;;\n'
                '  awk) awk "$@" ;;\n'
                '  *) "$cmd" "$@" ;;\n'
                'esac\n',
                encoding='utf-8',
            )
            bb_shim.chmod(0o755)
            sim = (
                f'bb="{bp}"; sam=1; aidl=1; sw=1; mtk_aidl=0\n'
                'last=0; fails=0; sent=0; a2dp_armed=0; skips=0\n'
                f'exynos_mod_param() {{ echo "EXYNOS_MOD $*" >> "{cp}"; }}\n'
                f'af_param() {{ echo "AF $*" >> "{cp}"; echo "OK"; }}\n'
                'dumpsys() { echo "mCallState=0"; }\n'
                'logcat() {\n'
                '  echo "I/audio_hw_proxy2(1): proxy-check_device_connection: connected BT A2DP Out Device"\n'
                '  echo "I/AHAL_BluetoothAudioPort: registerPort: session_type=A2DP_SOFTWARE_ENCODING_DATAPATH, cookie=0x100"\n'
                '  echo "W/AHAL_ModuleBluetooth: checkAudioPatchEndpointsMatch: insert handle 61 portId 9 A2DP_SOFTWARE_ENCODING_DATAPATH"\n'
                '  echo "W/AHAL_StreamBluetooth: transfer: stream state is disabled"\n'
                '  echo "I/AHAL_BluetoothAudioPort: unregisterPort: session_type=A2DP_SOFTWARE_ENCODING_DATAPATH, cookie=0 port unregistered"\n'
                '  echo "W/AHAL_ModuleBluetooth: checkAudioPatchEndpointsMatch: insert handle 61 portId 9 A2DP_SOFTWARE_ENCODING_DATAPATH"\n'
                '}\n'
                + run_watch_fn
                + '\nrun_watch 4421\n'
            )
            res = subprocess.run([sh, '-ec', sim], check=True, capture_output=True, text=True)
            calls = calls_log.read_text(encoding='utf-8').splitlines()
            self.assertEqual(
                ['usleep 300000', 'AF A2dpSuspended=false', 'AF A2dpSuspended=false', 'usleep 300000', 'AF A2dpSuspended=false'],
                calls,
                f'unexpected A2DP recovery sequence: {calls!r}',
            )
            self.assertNotIn('EXYNOS_MOD', '\n'.join(calls))
            self.assertEqual(3, res.stdout.count('A2DP recovery'))
            self.assertIn('AHAL_ModuleBluetooth:W', GUEST_START)

    def test_guest_prepare_dexopt_ui_fixes(self):
        blk = slice_block(
            GUEST_PREPARE,
            '        uikey=$(cat /system/framework/framework.jar',
            '\n    netout=',
        )
        self.assertIn('/system/system_ext/priv-app/SystemUI/SystemUI.apk', blk)
        self.assertIn('stat -c %s-%Y "$suif"', blk)
        self.assertIn('!= "$uikey ui7"', blk)
        self.assertIn('echo "$uikey ui7" > /data/oneos_dexopt_ui.done', blk)
        for pkg in (
            'com.android.systemui',
            'com.android.launcher',
            'com.coloros.smartsidebar',
            'com.oplus.blur',
            'com.oplus.pantanal.ums',
            'com.oplus.metis',
            'com.oplus.exsystemservice',
            'com.oplus.aod',
            'com.oplus.gesture',
            'com.heytap.colorfulengine',
            'com.oplus.uxdesign',
            'com.oplus.notificationmanager',
            'com.oplus.screenshot',
            'com.oplus.athena',
            'com.oplus.battery',
            'com.sec.android.app.camera',
            'com.coloros.weather2',
            'com.coloros.weather.service',
            'com.coloros.calculator',
            'com.coloros.note',
            'com.coloros.calendar',
            'com.coloros.gallery3d',
            'com.coloros.alarmclock',
            'com.coloros.filemanager',
            'com.coloros.soundrecorder',
            'com.coloros.phonemanager',
            'com.coloros.video',
            'com.oplus.screenrecorder',
        ):
            self.assertIn(pkg, blk, f'missing {pkg} in dexopt-ui allowlist')
        self.assertIn(r"grep -m1 'arm64: \[status=' | grep -q '\[status=speed\]'", blk)
        self.assertIn('already speed (skipped)', blk)
        self.assertIn('cmd package compile -m speed --secondary-dex "$p"', blk)
        self.assertIn('case " $compiled_pkgs " in *" $p "*)', blk)
        self.assertIn("mWakefulness=Awake", blk)
        self.assertIn("deferring com.android.systemui restart", blk)
        for restart_pkg in (
            'com.android.systemui',
            'com.coloros.smartsidebar',
            'com.oplus.blur',
            'com.oplus.pantanal.ums',
            'com.heytap.colorfulengine',
            'com.coloros.weather.service',
        ):
            self.assertIn(restart_pkg, blk.split('home=$(cmd package resolve-activity', 1)[1])

    def test_guest_props_coloros_sf_blur_and_latch(self):
        self.assertIn('ONEOS_GUEST_SF_LATCH_UNSIGNALED', GUEST_PROPS)
        self.assertIn('oplus.debug.sf.latch_unsignaled', GUEST_PROPS)
        self.assertNotIn('persist.renderengine.window_blur_kawase2_preallocate_buffers=true', GUEST_PROPS)
        self.assertIn('"$RP" -n "$pk" false', GUEST_PROPS)
        recover_blk = slice_block(GUEST_PROPS, '        function guest(k) {', '\n        }')
        self.assertIn('k == "persist.renderengine.window_blur_kawase2_preallocate_buffers"', recover_blk)

    def test_urcc_bridge_boosts_events_timeouts_and_thermals(self):
        javac = shutil.which('javac')
        java = shutil.which('java')
        if not javac or not java:
            self.skipTest('javac/java not on PATH')
        aj = find_android_jar()
        harness = r'''
public class TestUrccAnim {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
    private static int findRes(int[] list, int key) {
        if (list == null) return 0;
        for (int i = 0; i + 1 < list.length; i += 2) {
            if (list[i] == key) return list[i + 1];
        }
        return 0;
    }
    public static void main(String[] args) {
        int RES_CPU_MIN = 0x12001001;
        int RES_GPU_MIN = 0x20001001;
        int RES_BUS_MIN = 0x30001001;
        int RES_TA_BOOST = 0x41001003;

        // Newly mapped ColorOS 17 animation / VFX events -> TIER_ANIM (2)
        for (int ev : new int[] { 31, 64, 403, 407, 477 }) {
            check(OneOSUrccBridge.mapEventToTier(ev) == 2, "event " + ev + " should be TIER_ANIM");
        }
        // Generic touch / drag / scroll / fling events -> TIER_NONE (0) to avoid thermal churn
        for (int ev : new int[] { 6, 7, 37, 68 }) {
            check(OneOSUrccBridge.mapEventToTier(ev) == 0, "event " + ev + " should be TIER_NONE");
        }
        // Lightweight pre-warm / IME / icon edit events -> TIER_SCROLL (3)
        for (int ev : new int[] { 39, 137, 426, 486 }) {
            check(OneOSUrccBridge.mapEventToTier(ev) == 3, "event " + ev + " should be TIER_SCROLL");
        }
        // Scroll end / rate-limit events remain TIER_NONE (0)
        for (int ev : new int[] { 69, 413 }) {
            check(OneOSUrccBridge.mapEventToTier(ev) == 0, "event " + ev + " should be TIER_NONE");
        }

        // Timeout clamps
        check(OneOSUrccBridge.clampTimeout(1, 0) == 420, "launch default");
        check(OneOSUrccBridge.clampTimeout(1, 100) == 220, "launch min");
        check(OneOSUrccBridge.clampTimeout(1, 5000) == 750, "launch max");
        check(OneOSUrccBridge.clampTimeoutForRequest(1, 1, 2000) == 950, "cold launch max 950");
        check(OneOSUrccBridge.clampTimeoutForRequest(1, 85, 1000) == 950, "launcher open anim max 950");
        check(OneOSUrccBridge.clampTimeoutForRequest(1, 0, 2000) == 750, "generic launch max 750");
        check(OneOSUrccBridge.clampTimeout(2, 0) == 420, "anim default");
        check(OneOSUrccBridge.clampTimeout(2, 50) == 180, "anim min");
        check(OneOSUrccBridge.clampTimeout(2, 10000) == 850, "anim max");
        check(OneOSUrccBridge.clampTimeout(3, 0) == 200, "scroll default");
        check(OneOSUrccBridge.clampTimeout(3, 50) == 120, "scroll min");
        check(OneOSUrccBridge.clampTimeout(3, 2000) == 320, "scroll max");
        check(OneOSUrccBridge.clampTimeout(4, 0) == 300, "direct default");
        check(OneOSUrccBridge.clampTimeout(4, 50) == 120, "direct min");
        check(OneOSUrccBridge.clampTimeout(4, 2000) == 600, "direct max");

        // Thermal mitigation thresholds
        check(!OneOSUrccBridge.isThermalMitigationActive(2, 434), "anim 43.4 cool");
        check(OneOSUrccBridge.isThermalMitigationActive(2, 435), "anim 43.5 throttled");
        check(!OneOSUrccBridge.isThermalMitigationActive(1, 444), "launch 44.4 cool");
        check(OneOSUrccBridge.isThermalMitigationActive(1, 445), "launch 44.5 throttled");
        check(!OneOSUrccBridge.isThermalMitigationActive(3, 464), "scroll 46.4 active");
        check(OneOSUrccBridge.isThermalMitigationActive(3, 465), "scroll 46.5 paused");

        // Exynos frequency tables (ascending, 10 steps 10..100 for easy pct checks)
        int[] cpu = new int[] { 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000 };
        int[] gpu = new int[] { 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000 };
        int[] bus = new int[] { 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000 };

        // TIER_ANIM cool (<43.5C) includes CPU + GPU + BUS + TA_BOOST
        int[] animCool = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 390, cpu, gpu, bus, true);
        check(findRes(animCool, RES_CPU_MIN) >= 600, "anim cool CPU=" + findRes(animCool, RES_CPU_MIN));
        check(findRes(animCool, RES_GPU_MIN) >= 700, "anim cool GPU=" + findRes(animCool, RES_GPU_MIN));
        check(findRes(animCool, RES_BUS_MIN) >= 500, "anim cool BUS=" + findRes(animCool, RES_BUS_MIN));
        check(findRes(animCool, RES_TA_BOOST) == 1, "anim cool TA");

        // TIER_ANIM warm (>=43.5C) drops CPU & BUS and steps GPU down
        int[] animWarm = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 435, cpu, gpu, bus, true);
        check(findRes(animWarm, RES_CPU_MIN) == 0, "anim warm drops CPU");
        check(findRes(animWarm, RES_BUS_MIN) == 0, "anim warm drops BUS");
        check(findRes(animWarm, RES_GPU_MIN) == 600 && findRes(animWarm, RES_GPU_MIN) < findRes(animCool, RES_GPU_MIN),
                "anim warm GPU=" + findRes(animWarm, RES_GPU_MIN));
        check(findRes(animWarm, RES_TA_BOOST) == 1, "anim warm TA");

        // TIER_LAUNCH cool (<44.5C) vs warm (>=44.5C)
        int[] launchCool = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 400, cpu, gpu, bus, true);
        int[] launchWarm = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 445, cpu, gpu, bus, true);
        check(findRes(launchCool, RES_GPU_MIN) == 800, "launch cool GPU=" + findRes(launchCool, RES_GPU_MIN));
        check(findRes(launchCool, RES_CPU_MIN) == 800, "launch cool CPU=" + findRes(launchCool, RES_CPU_MIN));
        check(findRes(launchWarm, RES_CPU_MIN) == 0, "launch warm drops CPU");
        check(findRes(launchWarm, RES_GPU_MIN) == 600 && findRes(launchWarm, RES_GPU_MIN) < findRes(launchCool, RES_GPU_MIN),
                "launch warm GPU=" + findRes(launchWarm, RES_GPU_MIN));

        // TIER_SCROLL
        int[] scroll = OneOSUrccBridge.buildHyPerListFor(3, 200, null, 380, cpu, gpu, bus, true);
        check(findRes(scroll, RES_GPU_MIN) == 500, "scroll GPU=" + findRes(scroll, RES_GPU_MIN));
        check(findRes(scroll, RES_CPU_MIN) == 0, "scroll has no CPU floor");
        check(findRes(scroll, RES_TA_BOOST) == 0, "legacy scroll TA=0");

        // Thermal zone helpers (Skin / SoC die protection alongside battery temp)
        check(OneOSUrccBridge.parseThermalZoneDeciC(44000) == 440, "tz 44000 -> 440");
        check(OneOSUrccBridge.parseThermalZoneDeciC(499) == 499, "tz 499 -> 499");
        check(OneOSUrccBridge.parseThermalZoneDeciC(45) == 450, "tz 45 -> 450");
        check(OneOSUrccBridge.parseThermalZoneDeciC(0) == -1, "tz 0 -> -1");
        check(OneOSUrccBridge.parseThermalZoneDeciC(-50) == -1, "tz -50 -> -1");
        check(OneOSUrccBridge.classifyThermalZoneType("SKIN") == 1, "cls SKIN");
        check(OneOSUrccBridge.classifyThermalZoneType("quiet_therm") == 1, "cls quiet_therm");
        check(OneOSUrccBridge.classifyThermalZoneType("BIG") == 2, "cls BIG");
        check(OneOSUrccBridge.classifyThermalZoneType("G3D") == 2, "cls G3D");
        check(OneOSUrccBridge.classifyThermalZoneType("battery") == 0, "cls battery");
        check(OneOSUrccBridge.classifyThermalZoneType("MIDL") == 0, "cls MIDL");
        check(OneOSUrccBridge.effectiveThermalDeciC(336, -1, 440) == 336, "eff cool S24 FE");
        check(OneOSUrccBridge.effectiveThermalDeciC(398, 499, 672) == 465, "eff A56 SKIN CRITICAL");
        check(OneOSUrccBridge.effectiveThermalDeciC(370, -1, 680) == 435, "eff die warm");
        check(OneOSUrccBridge.effectiveThermalDeciC(370, -1, 750) == 445, "eff die hot");
        check(OneOSUrccBridge.effectiveThermalDeciC(370, -1, 850) == 465, "eff die critical");

        // TABoost & dynamic foreground uclamp scaling
        int RES_EMSTUNE_LEVEL = 0x60003001;
        check(OneOSUrccBridge.detectTaBoostScale("100\n") == 100, "scale 100");
        check(OneOSUrccBridge.detectTaBoostScale("max\n") == 100, "scale max");
        check(OneOSUrccBridge.detectTaBoostScale("1024") == 1024, "scale 1024");
        check(OneOSUrccBridge.detectTaBoostScale("999") == 1, "scale unknown");
        check(OneOSUrccBridge.detectTaBoostScale(null) == 1, "scale null");
        check(OneOSUrccBridge.taValueForTier(1, true, 100) == 45, "launch cool 100");
        check(OneOSUrccBridge.taValueForTier(1, false, 100) == 35, "launch warm 100");
        check(OneOSUrccBridge.taValueForTier(2, true, 100) == 25, "anim cool 100");
        check(OneOSUrccBridge.taValueForTier(2, false, 100) == 15, "anim warm 100");
        check(OneOSUrccBridge.taValueForTier(3, true, 100) == 0, "scroll cool 100");
        check(OneOSUrccBridge.taValueForTier(3, false, 100) == 0, "scroll warm 100");
        check(OneOSUrccBridge.taValueForTier(1, true, 1024) == 461, "launch cool 1024");
        check(OneOSUrccBridge.taValueForTier(2, true, 1024) == 256, "anim cool 1024");
        check(OneOSUrccBridge.taValueForTier(2, false, 1024) == 154, "anim warm 1024");
        check(OneOSUrccBridge.taValueForTier(3, true, 1024) == 0, "scroll cool 1024");
        check(OneOSUrccBridge.taValueForTier(1, true, 1) == 1, "legacy launch 1");
        check(OneOSUrccBridge.taValueForTier(2, false, 1) == 1, "legacy anim 1");
        check(OneOSUrccBridge.taValueForTier(3, true, 1) == 0, "legacy scroll 0");
        check(OneOSUrccBridge.fgUclampForTier(1, true, 100) == 45, "fg launch 100");
        check(OneOSUrccBridge.fgUclampForTier(2, true, 100) == 35, "fg anim cool 100");
        check(OneOSUrccBridge.fgUclampForTier(2, false, 100) == 18, "fg anim warm 100");
        check(OneOSUrccBridge.fgUclampForTier(3, true, 100) == 0, "fg scroll cool 100");
        check(OneOSUrccBridge.fgUclampForTier(3, false, 100) == 0, "fg scroll warm 100");
        check(OneOSUrccBridge.fgUclampForTier(1, true, 1024) == 461, "fg launch 1024");
        check(OneOSUrccBridge.fgUclampForTier(1, true, 1) == 0, "fg legacy 1");

        // 10-arg buildHyPerListFor with Exynos 100-scale TABoost and EMSTUNE_REQLEVEL
        int[] launchEx = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 390, cpu, gpu, bus, true, 100, true);
        check(findRes(launchEx, RES_TA_BOOST) == 45, "launchEx TA=" + findRes(launchEx, RES_TA_BOOST));
        check(findRes(launchEx, RES_EMSTUNE_LEVEL) == 2, "launchEx EMS=" + findRes(launchEx, RES_EMSTUNE_LEVEL));
        check(findRes(launchEx, RES_GPU_MIN) == 800, "launchEx GPU=" + findRes(launchEx, RES_GPU_MIN));
        check(findRes(launchEx, RES_CPU_MIN) == 800, "launchEx CPU=" + findRes(launchEx, RES_CPU_MIN));
        check(findRes(launchEx, RES_BUS_MIN) == 600, "launchEx BUS=" + findRes(launchEx, RES_BUS_MIN));
        int[] launchExWarm = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 445, cpu, gpu, bus, true, 100, true);
        check(findRes(launchExWarm, RES_CPU_MIN) == 0, "launchExWarm CPU=0");
        check(findRes(launchExWarm, RES_GPU_MIN) == 600, "launchExWarm GPU=" + findRes(launchExWarm, RES_GPU_MIN));
        check(findRes(launchExWarm, RES_TA_BOOST) == 35, "launchExWarm TA");
        check(findRes(launchExWarm, RES_EMSTUNE_LEVEL) == 1, "launchExWarm EMS=1");
        int[] animExCool = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 390, cpu, gpu, bus, true, 100, true);
        check(findRes(animExCool, RES_CPU_MIN) == 700, "animExCool CPU=" + findRes(animExCool, RES_CPU_MIN));
        check(findRes(animExCool, RES_GPU_MIN) == 700, "animExCool GPU=" + findRes(animExCool, RES_GPU_MIN));
        check(findRes(animExCool, RES_BUS_MIN) == 600, "animExCool BUS=" + findRes(animExCool, RES_BUS_MIN));
        check(findRes(animExCool, RES_TA_BOOST) == 25, "animExCool TA");
        check(findRes(animExCool, RES_EMSTUNE_LEVEL) == 2, "animExCool EMS=2");
        int[] animExWarm = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 435, cpu, gpu, bus, true, 100, true);
        check(findRes(animExWarm, RES_CPU_MIN) == 0, "animExWarm CPU=0");
        check(findRes(animExWarm, RES_BUS_MIN) == 0, "animExWarm BUS=0");
        check(findRes(animExWarm, RES_GPU_MIN) == 600, "animExWarm GPU=" + findRes(animExWarm, RES_GPU_MIN));
        check(findRes(animExWarm, RES_TA_BOOST) == 15, "animExWarm TA");
        check(findRes(animExWarm, RES_EMSTUNE_LEVEL) == 1, "animExWarm EMS=1");
        int[] animExHot = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 445, cpu, gpu, bus, true, 100, true);
        check(findRes(animExHot, RES_CPU_MIN) == 0, "animExHot CPU=0");
        check(findRes(animExHot, RES_GPU_MIN) == 600, "animExHot GPU=" + findRes(animExHot, RES_GPU_MIN));
        check(findRes(animExHot, RES_TA_BOOST) == 15, "animExHot TA");
        check(findRes(animExHot, RES_EMSTUNE_LEVEL) == 0, "animExHot EMS=0");
        int[] scrollExCool = OneOSUrccBridge.buildHyPerListFor(3, 200, null, 380, cpu, gpu, bus, true, 100, true);
        check(findRes(scrollExCool, RES_CPU_MIN) == 0, "scrollExCool CPU=0");
        check(findRes(scrollExCool, RES_GPU_MIN) == 500, "scrollExCool GPU=" + findRes(scrollExCool, RES_GPU_MIN));
        check(findRes(scrollExCool, RES_TA_BOOST) == 0, "scrollExCool TA=0");
        check(findRes(scrollExCool, RES_EMSTUNE_LEVEL) == 0, "scrollExCool EMS=0");
        int[] scrollExWarm = OneOSUrccBridge.buildHyPerListFor(3, 200, null, 435, cpu, gpu, bus, true, 100, true);
        check(findRes(scrollExWarm, RES_CPU_MIN) == 0, "scrollExWarm CPU=0");
        check(findRes(scrollExWarm, RES_GPU_MIN) == 500, "scrollExWarm GPU=" + findRes(scrollExWarm, RES_GPU_MIN));
        check(findRes(scrollExWarm, RES_TA_BOOST) == 0, "scrollExWarm TA=0");
        check(findRes(scrollExWarm, RES_EMSTUNE_LEVEL) == 0, "scrollExWarm EMS=0");

        // 11-arg buildHyPerListFor with RES_KERNEL_APP_START_NOTIFY_ZRAM (0x60030000)
        int RES_ZRAM_APP_LAUNCH = 0x60030000;
        int RES_UCLAMP_MIN_BOOST = 0x12004001;
        int RES_TID_LOW_LATENCY = 0x12004003;
        int RES_TID = -0xe00000;
        int RES_TIMEOUT = -0x1000000;
        int RES_UID = -0xf00000;
        int[] launchZramCool = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 390, cpu, gpu, bus, true, 100, true, true);
        check(findRes(launchZramCool, RES_ZRAM_APP_LAUNCH) == 1, "launch cool non-FOD emits zram app_launch=1");
        int[] launchZramHot = OneOSUrccBridge.buildHyPerListFor(1, 500, null, 445, cpu, gpu, bus, true, 100, true, true);
        check(findRes(launchZramHot, RES_ZRAM_APP_LAUNCH) == 0, "launch hot omits zram app_launch");
        int[] animZramCool = OneOSUrccBridge.buildHyPerListFor(2, 500, null, 390, cpu, gpu, bus, true, 100, true, true);
        check(findRes(animZramCool, RES_ZRAM_APP_LAUNCH) == 0, "anim omits zram app_launch");
        OneOSUrccBridge.ParsedRequest fodReq = new OneOSUrccBridge.ParsedRequest();
        fodReq.tier = 1;
        fodReq.isFodBoost = true;
        int[] fodZram = OneOSUrccBridge.buildHyPerListFor(1, 480, fodReq, 390, cpu, gpu, bus, true, 100, true, true);
        check(findRes(fodZram, RES_ZRAM_APP_LAUNCH) == 0, "FOD omits zram app_launch");

        // buildTidBoostList checks (dedup, cap=8, ordering, unsupported/empty -> null)
        check(OneOSUrccBridge.buildTidBoostList(null, 500, true, true, 250) == null, "null tids");
        check(OneOSUrccBridge.buildTidBoostList(new int[] { 0, -5 }, 500, true, true, 250) == null, "invalid tids");
        check(OneOSUrccBridge.buildTidBoostList(new int[] { 101 }, 0, true, true, 250) == null, "zero timeout");
        check(OneOSUrccBridge.buildTidBoostList(new int[] { 101 }, 500, false, false, 250) == null, "unsupported");
        check(OneOSUrccBridge.buildTidBoostList(new int[] { 101 }, 500, false, true, 0) == null, "uclamp=0 only");
        int[] tidList = OneOSUrccBridge.buildTidBoostList(
                new int[] { 10, 20, 10, 0, -1, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130, 140 }, 650, true, true, 250);
        check(tidList != null, "tidList non-null");
        check(findRes(tidList, RES_TID_LOW_LATENCY) == 1, "tidList low_latency=1");
        check(findRes(tidList, RES_UCLAMP_MIN_BOOST) == 250, "tidList uclamp_min=250");
        check(findRes(tidList, RES_TIMEOUT) == 650, "tidList timeout=650");
        check(findRes(tidList, RES_UID) == 1000, "tidList uid=1000");
        int tidCount = 0;
        for (int i = 0; i + 1 < tidList.length; i += 2) {
            if (tidList[i] == RES_TID) tidCount++;
        }
        check(tidCount == 12, "tidList capped/deduped to 12, got " + tidCount);
        check(tidList[4] == RES_TID && tidList[5] == 10, "first tid=10");
        check(tidList[6] == RES_TID && tidList[7] == 20, "second tid=20");
        check(tidList[8] == RES_TID && tidList[9] == 30, "deduped third tid=30");

        // SystemUI animation thread matching
        check(OneOSUrccBridge.isSystemUiAnimThread("wmshell.main"), "wmshell.main match");
        check(OneOSUrccBridge.isSystemUiAnimThread("wmshell.anim"), "wmshell.anim match");
        check(OneOSUrccBridge.isSystemUiAnimThread("RenderThread"), "RenderThread match");
        check(!OneOSUrccBridge.isSystemUiAnimThread("hwuiTask0"), "hwuiTask0 rejected");
        check(!OneOSUrccBridge.isSystemUiAnimThread("com.android.systemui"), "main proc rejected");
        check(!OneOSUrccBridge.isSystemUiAnimThread(""), "sysui empty rejected");
        check(!OneOSUrccBridge.isSystemUiAnimThread(null), "sysui null rejected");

        // SurfaceFlinger cmdline & UniRender thread matching
        check(OneOSUrccBridge.isSurfaceFlingerCmdline("/system/bin/surfaceflinger"), "sf full path");
        check(OneOSUrccBridge.isSurfaceFlingerCmdline("surfaceflinger"), "sf bare name");
        check(OneOSUrccBridge.isSurfaceFlingerCmdline("/vendor/bin/surfaceflinger"), "sf vendor path");
        check(!OneOSUrccBridge.isSurfaceFlingerCmdline("mysurfaceflinger"), "sf suffix rejected");
        check(!OneOSUrccBridge.isSurfaceFlingerCmdline("/system/bin/surfaceflinger2"), "sf2 rejected");
        check(!OneOSUrccBridge.isSurfaceFlingerCmdline(""), "sf empty rejected");
        check(!OneOSUrccBridge.isSurfaceFlingerCmdline(null), "sf null rejected");
        check(OneOSUrccBridge.isSfUniRenderThread("UniRenderEngine"), "UniRenderEngine match");
        check(OneOSUrccBridge.isSfUniRenderThread("UniRenderThread"), "UniRenderThread match");
        check(!OneOSUrccBridge.isSfUniRenderThread("RenderEngine"), "RenderEngine rejected");
        check(!OneOSUrccBridge.isSfUniRenderThread(""), "thread empty rejected");
        check(!OneOSUrccBridge.isSfUniRenderThread(null), "thread null rejected");

        System.out.println("URCC_ANIM_JAVA_OK");
    }
}
'''
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            cls_dir = d / 'cls'
            cls_dir.mkdir()
            hp = d / 'TestUrccAnim.java'
            hp.write_text(harness, encoding='utf-8')
            subprocess.run(
                [javac, '-nowarn', '--release', '17', '-cp', to_posix_path(aj), '-d', to_posix_path(cls_dir),
                 to_posix_path(URCC_JAVA), to_posix_path(hp)],
                check=True,
                capture_output=True,
                text=True,
            )
            cp_sep = ';' if java.lower().endswith('.exe') else os.pathsep
            res = subprocess.run(
                [java, '-cp', f'{to_posix_path(cls_dir)}{cp_sep}{to_posix_path(aj)}', 'TestUrccAnim'],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertIn('URCC_ANIM_JAVA_OK', res.stdout)

    def test_edm_stub_dex_has_urcc_scaling_symbols(self):
        dex = (ASSETS / 'OneOSEdmStub.dex').read_bytes()
        for sym in (
            b'detectTaBoostScale',
            b'taValueForTier',
            b'fgUclampForTier',
            b'foreground/uclamp_min',
            b'taScale=',
            b'emsLvl=',
            b'fgUclamp=',
            b'isSurfaceFlingerCmdline',
            b'UniRenderThread',
            b'isSystemUiAnimThread',
            b'systemui anim VIP priority',
            b'systemUiTaskRescanCount',
            b'launcherTaskRescanCount',
            b'refreshTidsNiceOnWorker',
        ):
            self.assertIn(sym, dex, f'missing {sym!r} in OneOSEdmStub.dex')

    def test_oneos_switch_cpuset_steady_and_perfsdk(self):
        sw = (ASSETS / 'oneos_switch.sh').read_text(encoding='utf-8')
        # 1. cpuset/sf accepts both 4-8 and 0-8 and sets 4-9
        perf_blk = slice_block(
            sw,
            'if [ "${ONEOS_GUEST_EXYNOS_PERF:-1}" = 1 ]; then\n',
            '\n# Launch takeover inside isolated mount namespace',
        )
        self.assertIn('4-8|0-8) ep_apply /dev/cpuset/sf/cpus 4-9 "$cur_sf" ;;', perf_blk)
        # 2. oneos_exynos_steady.sh keeps zero-idle-cost tunings and relaxes only top-app uclamp_min
        steady = slice_block(
            sw,
            "cat > \"$STAGE/oneos_exynos_steady.sh\" <<'EXSTEADY'\n",
            '\nEXSTEADY',
        ).split('\n', 1)[1]
        self.assertIn('*/kgsl-3d0/*) continue ;;', steady)
        # 3. UI Activator stops perfsdkserver after oneos_exynos_steady.sh
        self.assertIn(
            'setprop ctl.stop perfsdkserver 2>/dev/null || true',
            sw.split('oneos_exynos_steady.sh\\" \\"$STAGE\\" \\"\\$BB\\"', 1)[1][:400],
        )
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            rp = to_posix_path(r)
            # Test 0-8 -> 4-9 and 4-8 -> 4-9 in EXYNOS_PERF_BLOCK
            for orig_sf in ('0-8', '4-8'):
                sub = r / f'cpuset_{orig_sf.replace("-", "_")}'
                (sub / 'stage').mkdir(parents=True)
                present = sub / 'sys/devices/system/cpu/present'
                sf_cpus = sub / 'dev/cpuset/sf/cpus'
                boot_id = sub / 'proc/sys/kernel/random/boot_id'
                for p, txt in ((present, '0-9\n'), (sf_cpus, orig_sf + '\n'), (boot_id, 'boot-1\n')):
                    p.parent.mkdir(parents=True, exist_ok=True)
                    p.write_text(txt, encoding='utf-8')
                subp = to_posix_path(sub)
                patched_perf = (
                    perf_blk
                    .replace('/proc/sys/kernel/random/boot_id', f'{subp}/proc/sys/kernel/random/boot_id')
                    .replace('/sys/devices/system/cpu/present', f'{subp}/sys/devices/system/cpu/present')
                    .replace('/dev/cpuset/sf/cpus', f'{subp}/dev/cpuset/sf/cpus')
                    .replace('/vendor/lib64/egl/libGLES_mali.so', f'{subp}/no_mali')
                    .replace('/sys/class/kgsl/kgsl-3d0', f'{subp}/no_kgsl')
                    .replace('/sys/kernel/gpu/gpu_governor', f'{subp}/no_gov')
                    .replace('/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive', f'{subp}/no_lat')
                    .replace('/sys/kernel/ems/taskgroup/top-app/uclamp_max', f'{subp}/no_ems_max')
                    .replace('/proc/sys/vm/swappiness', f'{subp}/no_sw')
                    .replace('/sys/kernel/ems/emstune/aio_tuner', f'{subp}/no_aio')
                )
                subprocess.run([sh, '-ec', f'STAGE="{subp}/stage"\n' + patched_perf], check=True, capture_output=True, text=True)
                self.assertEqual('4-9', sf_cpus.read_text(encoding='utf-8').strip())
                before = (sub / 'stage/exynos_perf.before').read_text(encoding='utf-8')
                self.assertIn(f'dev/cpuset/sf/cpus\t{orig_sf}', before)

            # Test oneos_exynos_steady.sh preserves zero-idle-cost tunings and relaxes only ems top-app uclamp_min
            stage = r / 'steady_stage'
            stage.mkdir()
            (stage / 'exynos_perf.boot').write_text('boot-1\n', encoding='utf-8')
            (stage / 'urcc_bridge_vintf').write_text('', encoding='utf-8')
            (stage / 'urcc_bridge.log').write_text('READY vendor.oplus.hardware.urcc.IUrcc/default\n', encoding='utf-8')
            fake_boot = r / 'boot_id'
            fake_boot.write_text('boot-1\n', encoding='utf-8')
            targets = {
                'sys/kernel/gpu/gpu_governor': ('interactive', 'conservative'),
                'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/downstay_times': ('12 450000:32', '8 450000:32'),
                'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/max_thresholds': ('65 315000:72 500000:80 900000:90', '75 315000:80 500000:85 900000:95'),
                'sys/devices/platform/22200000.sgpu/devfreq/22200000.sgpu/interface/min_thresholds': ('0 315000:52 400000:58 900000:72', '0 315000:60 400000:65 900000:78'),
                'dev/cpuset/sf/cpus': ('4-9', '0-8'),
                'dev/cpuctl/top-app/cpu.uclamp.latency_sensitive': ('1', '0'),
                'sys/kernel/ems/taskgroup/top-app/uclamp_min': ('5', '0'),
                'proc/sys/vm/swappiness': ('40', '130'),
                'sys/kernel/ems/emstune/reset': ('keep', '0 0'),
                'sys/class/kgsl/kgsl-3d0/devfreq/min_freq': ('500000000', '295000000'),
            }
            before_rows = []
            for rel, (cur_v, orig_v) in targets.items():
                fp = r / rel
                fp.parent.mkdir(parents=True, exist_ok=True)
                fp.write_text(cur_v + '\n', encoding='utf-8')
                before_rows.append(f'{to_posix_path(fp)}\t{orig_v}')
            (stage / 'exynos_perf.before').write_text('\n'.join(before_rows) + '\n', encoding='utf-8')
            bb = r / 'bb.sh'
            bb.write_text('#!/bin/sh\nif [ "$1" = pgrep ]; then exit 0; fi\nexec "$@"\n', encoding='utf-8')
            bb.chmod(0o755)
            steady_patched = (
                steady
                .replace('/proc/sys/kernel/random/boot_id', to_posix_path(fake_boot))
                .replace('/sys/class/kgsl/kgsl-3d0/devfreq/min_freq', f'{rp}/sys/class/kgsl/kgsl-3d0/devfreq/min_freq')
            )
            steady_script = r / 'steady.sh'
            steady_script.write_text('timeout() { return 1; }\n' + steady_patched + '\n', encoding='utf-8')
            subprocess.run([sh, to_posix_path(steady_script), to_posix_path(stage), to_posix_path(bb)], check=True, capture_output=True, text=True)
            for rel, (cur_v, orig_v) in targets.items():
                actual = (r / rel).read_text(encoding='utf-8').strip()
                expected = orig_v if rel.endswith('ems/taskgroup/top-app/uclamp_min') else cur_v
                self.assertEqual(expected, actual, f'steady mismatch for {rel}: got {actual!r}, expected {expected!r}')

    def test_guest_props_coloros_adaptive_timers(self):
        blk = slice_block(
            GUEST_PROPS,
            '    # ColorOS on adaptive/OTI panels (S24 FE, A56):',
            "\n    # ColorOS's animation level.",
        )
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')

        def run_timers(has_oplus=True, adaptive=False, oti=True, idle='250', touch='300', cd='true', env_over=None):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / 'stage'
                (stage / 'data').mkdir(parents=True)
                if adaptive:
                    (stage / 'data/oneos_adaptive').write_text('', encoding='utf-8')
                if oti:
                    (stage / 'data/oneos_oti_enabled').write_text('', encoding='utf-8')
                rootfs = r / 'rootfs'
                (rootfs / 'system/framework').mkdir(parents=True)
                if has_oplus:
                    (rootfs / 'system/framework/oplus-services.jar').write_text('jar', encoding='utf-8')
                ovr = r / 'ovr'
                calls = r / 'calls'
                ovr.write_text('', encoding='utf-8')
                calls.write_text('', encoding='utf-8')
                rp = r / 'rp.sh'
                rp.write_text('#!/bin/sh\nprintf "%s %s %s\\n" "$1" "$2" "$3" >> "$CALL_LOG"\n', encoding='utf-8')
                rp.chmod(0o755)
                gp_fn = (
                    'getprop() {\n  case "$1" in\n'
                    f'    ro.surface_flinger.set_idle_timer_ms) echo "{idle}" ;;\n'
                    f'    ro.surface_flinger.set_touch_timer_ms) echo "{touch}" ;;\n'
                    f'    ro.surface_flinger.use_content_detection_for_refresh_rate) echo "{cd}" ;;\n'
                    '  esac\n}\n'
                )
                env = {
                    **os.environ,
                    'STAGE': to_posix_path(stage),
                    'ROOTFS': to_posix_path(rootfs),
                    'OVR': to_posix_path(ovr),
                    'RP': to_posix_path(rp),
                    'CALL_LOG': to_posix_path(calls),
                    **(env_over or {}),
                }
                subprocess.run([sh, '-ec', gp_fn + blk], env=env, check=True, capture_output=True, text=True)
                return calls.read_text(encoding='utf-8').splitlines(), ovr.read_text(encoding='utf-8').splitlines()

        self.assertEqual(
            (['-n ro.surface_flinger.set_idle_timer_ms 1000',
              '-n ro.surface_flinger.set_touch_timer_ms 1000',
              '-n ro.surface_flinger.use_content_detection_for_refresh_rate false'],
             ['ro.surface_flinger.set_idle_timer_ms=250',
              'ro.surface_flinger.set_touch_timer_ms=300',
              'ro.surface_flinger.use_content_detection_for_refresh_rate=true']),
            run_timers(has_oplus=True, oti=True, idle='250', touch='300', cd='true'),
        )
        self.assertEqual(
            (['-n ro.surface_flinger.use_content_detection_for_refresh_rate false'],
             ['ro.surface_flinger.use_content_detection_for_refresh_rate=1']),
            run_timers(has_oplus=True, adaptive=True, oti=False, idle='1200', touch='1500', cd='1'),
        )
        self.assertEqual(([], []), run_timers(has_oplus=True, adaptive=True, oti=False, idle='1200', touch='1500', cd='false'))
        self.assertEqual(
            ([], []),
            run_timers(has_oplus=True, oti=True, env_over={
                'ONEOS_GUEST_COLOROS_IDLE_TIMER_MIN': '0',
                'ONEOS_GUEST_COLOROS_TOUCH_TIMER_MIN': '0',
                'ONEOS_GUEST_COLOROS_CONTENT_DETECT': '1',
            }),
        )
        self.assertEqual(([], []), run_timers(has_oplus=False, adaptive=True, oti=True))
        self.assertEqual(([], []), run_timers(has_oplus=True, adaptive=False, oti=False))

    def test_guest_prepare_late_secondary_dex(self):
        blk = slice_block(
            GUEST_PREPARE,
            '    if [ $up -eq 42 ] && [ ! -f /data/oneos_dexopt_ui.disable ] &&',
            '\n    netout=',
        )
        self.assertIn('SeedlingSdk.apk', blk)
        self.assertIn('PantanalCardGroupSdk.apk', blk)
        self.assertIn('/data/oneos_dexopt_sec.done', blk)
        self.assertIn('cmd package compile -m speed --secondary-dex "$p"', blk)
        self.assertNotIn('kill ', blk)

    def test_guest_start_boot_profile_dedups_bcp_basenames(self):
        self.assertEqual(0, GUEST_START_BYTES.count(b'\r'), 'guest_start.sh must use LF-only line endings')
        text = GUEST_START
        start_anchor = '        PA=""\n        _bp_seen=":"'
        blk = start_anchor + slice_block(
            GUEST_START,
            start_anchor,
            '\n        if [ -n "$BOUND" ]; then',
        )
        self.assertIn('_bp_bn=${j##*/}', blk)
        self.assertIn('case "$_bp_seen" in *":$_bp_bn:"*) continue ;; esac', blk)
        self.assertIn('_bp_seen="$_bp_seen$_bp_bn:"', blk)
        self.assertIn('PA="$PA --apk=$j --dex-location=$j"', blk)
        self.assertIn('_bp_min=$((bpn * 95 / 100))', text)
        self.assertIn('[ "${bpr:-0}" -ge "$_bp_min" ] && [ "${bpr:-0}" -gt "${bpo:-0}" ]', text)
        # Ensure dedup block appears before profman --create-profile-from uses $PA
        self.assertLess(text.index('_bp_seen=":"'), text.index('--create-profile-from=/data/oneos_boot-image.txt $PA'))

        if os.name != 'posix':
            return
        sh = shutil.which('sh') or '/bin/sh'
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jars = [
                root / 'system/framework/framework.jar',
                root / 'system/framework/framework-nfc.jar',
                root / 'system/framework/oplus-framework.jar',
                root / 'apex/com.android.nfcservices/javalib/framework-nfc.jar',
                root / 'apex/com.android.adservices/javalib/framework-adservices.jar',
            ]
            for j in jars:
                j.parent.mkdir(parents=True, exist_ok=True)
                j.write_bytes(b'')
            bcpj = ' '.join(str(j) for j in jars)
            script = f'BCPJ="{bcpj}"\n{blk}\nprintf "%s\\n" "$PA"\n'
            res = subprocess.run([sh, '-ec', script], check=True, capture_output=True, text=True)
            out = res.stdout.strip()
            sys_nfc = str(root / 'system/framework/framework-nfc.jar')
            apex_nfc = str(root / 'apex/com.android.nfcservices/javalib/framework-nfc.jar')
            self.assertEqual(1, out.count(f'--apk={sys_nfc} --dex-location={sys_nfc}'))
            self.assertNotIn(apex_nfc, out)
            for j in (
                root / 'system/framework/framework.jar',
                root / 'system/framework/oplus-framework.jar',
                root / 'apex/com.android.adservices/javalib/framework-adservices.jar',
            ):
                self.assertIn(f'--apk={j} --dex-location={j}', out)

    def test_guest_props_coloros_xclipse_vulkan_keeps_kawase2_prealloc_off(self):
        self.assertEqual(0, GUEST_PROPS_BYTES.count(b'\r'), 'guest_props.sh must use LF-only line endings')
        re_blk = slice_block(
            GUEST_PROPS,
            '    elif grep -q \'"image": "coloros\' "$STAGE/.oneos_stage" 2>/dev/null; then\n',
            '\n    REV=${ONEOS_GUEST_RE_BACKEND-$REV}',
        )
        self.assertIn('REV=skiavkthreaded', re_blk)
        self.assertIn('libGLES_mali.so', re_blk)
        self.assertIn('/sys/class/kgsl/kgsl-3d0/gpu_model', re_blk)
        self.assertNotIn('persist.renderengine.window_blur_kawase2_preallocate_buffers=true', GUEST_PROPS)
        self.assertIn('"$RP" -n "$pk" false', GUEST_PROPS)

    def test_oneos_switch_repairs_stale_screenrec_60hz_setting(self):
        self.assertEqual(0, ONEOS_SWITCH_BYTES.count(b'\r'), 'oneos_switch.sh must use LF-only line endings')
        start_anchor = (
            '            if [ $GUEST_OPLUS = 1 ] && ! grep -qF '
            '\'name=\\"oplus.software.display.multi_device_decrease_refresh_rate\\"\' '
            '$STAGE/oplus_features_config.xml 2>/dev/null; then'
        )
        raw_blk = slice_block(
            ONEOS_SWITCH,
            start_anchor,
            '\n            # 0.5.37 (owner, A36 ColorOS: lag on and off',
        )
        self.assertIn('virtual:com.oplus.screenrecorder,2', raw_blk)
        self.assertIn('virtual:com.oplus.screenrecorder,3', raw_blk)

        if os.name != 'posix':
            return
        sh = shutil.which('sh') or '/bin/sh'
        for has_feat, init_val, expect_put in [
            (False, 'wifi:,2,virtual:com.coloros.sharescreen,2,virtual:com.oplus.screenrecorder,2',
             'wifi:,2,virtual:com.coloros.sharescreen,2,virtual:com.oplus.screenrecorder,3'),
            (False, 'wifi:,2,virtual:com.coloros.sharescreen,2,virtual:com.oplus.screenrecorder,3', None),
            (True, 'wifi:,2,virtual:com.coloros.sharescreen,2,virtual:com.oplus.screenrecorder,2', None),
        ]:
            with self.subTest(has_feat=has_feat, init_val=init_val), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage = root / 'stage'
                stage.mkdir()
                feat_xml = (
                    '<oplus-config>\n'
                    + ('    <oplus-feature name="oplus.software.display.multi_device_decrease_refresh_rate"/>\n' if has_feat else '')
                    + '</oplus-config>\n'
                )
                (stage / 'oplus_features_config.xml').write_text(feat_xml)
                cmd_log = root / 'cmds.log'
                cmd_log.write_text('')
                bb = root / 'bb'
                bb.write_text(
                    '#!/bin/sh\n'
                    'if [ "$1" = nsenter ]; then\n'
                    '  shift 6\n'
                    '  cmd=$1; shift\n'
                    '  printf "%s %s\\n" "$cmd" "$*" >> "$CMD_LOG"\n'
                    '  if [ "$cmd:$*" = "/system/bin/settings:get system multi_device_reduce_refresh_rate" ]; then\n'
                    '    printf "%s\\n" "$MDRR_VAL"\n'
                    '  fi\n'
                    '  exit 0\n'
                    'fi\n'
                    'exec "$@"\n'
                )
                bb.chmod(0o755)
                expand_script = (
                    f'GUEST_OPLUS=1\nSTAGE="{stage}"\nBB="{bb}"\n'
                    f'_EXPANDED="\n{raw_blk}\n"\nprintf "%s\\n" "$_EXPANDED"\n'
                )
                expanded = subprocess.run([sh, '-ec', expand_script], check=True, capture_output=True, text=True).stdout
                subprocess.run([sh, '-n'], input=expanded, check=True, capture_output=True, text=True)
                env = {**os.environ, 'CMD_LOG': str(cmd_log), 'MDRR_VAL': init_val}
                res = subprocess.run([sh, '-ec', f'PID=99\n{expanded}'], env=env, check=True, capture_output=True, text=True)
                calls = cmd_log.read_text().splitlines()
                puts = [c for c in calls if 'put system multi_device_reduce_refresh_rate' in c]
                if expect_put is None:
                    self.assertEqual([], puts)
                else:
                    self.assertEqual([f'/system/bin/settings put system multi_device_reduce_refresh_rate {expect_put}'], puts)
                    self.assertIn('restored virtual:com.oplus.screenrecorder,3 (uncapped)', res.stdout)

    def test_guest_start_creates_unirender_cache_dir(self):
        self.assertIn(
            'mkdir -p /data/misc/surfaceflinger/unirender_cache && chown 1000:1000 /data/misc/surfaceflinger/unirender_cache && chmod 0700 /data/misc/surfaceflinger/unirender_cache',
            GUEST_START,
        )

    def test_guest_prepare_unirender_sf_patch_and_xml(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        sf_blk = slice_block(
            GUEST_PREPARE,
            'rm -f "$STAGE/.unirender_sf_ready"',
            '\n# Pixel Fold\'s device state policy',
        )
        sf_blk = (
            sf_blk.replace('/vendor/lib64/egl/libGLES_mali.so', '$MALI')
            .replace('/sys/class/kgsl/kgsl-3d0/gpu_model', '$KGSL')
        )
        old_pat = bytes.fromhex('00608152e80300910000a27201008012e2031f2ae3031f2a')
        new_pat = bytes.fromhex('00608152e80300911f2003d501008012e2031f2ae3031f2a')
        fast_off = 4654204

        def make_env(root, platform='s5e9945', hw='s5e9945', mfr='Samsung', mali=False, kgsl=False, coloros=True, extra_env=None):
            stage = root / 'stage'
            rootfs = root / 'rootfs'
            (rootfs / 'system/bin').mkdir(parents=True, exist_ok=True)
            (rootfs / 'system/bin/surfaceflinger').write_bytes(b'ORIG_ROOTFS_SF')
            if coloros:
                (rootfs / 'my_product/etc').mkdir(parents=True, exist_ok=True)
            stage.mkdir(exist_ok=True)
            mali_p = root / 'libGLES_mali.so'
            kgsl_p = root / 'gpu_model'
            if mali:
                mali_p.write_text('')
            if kgsl:
                kgsl_p.write_text('Adreno')
            mount_log = root / 'mounts.log'
            mount_log.write_text('')
            bb = root / 'bb.sh'
            bb.write_text(
                '#!/bin/sh\n'
                'cmd=$1; shift\n'
                'case "$cmd" in\n'
                '  umount) echo "umount $*" >> "$MOUNT_LOG"; exit 0 ;;\n'
                '  mount)\n'
                '    echo "mount $*" >> "$MOUNT_LOG"\n'
                '    if [ "$1" = --bind ]; then rm -f "$3" && ln -f "$2" "$3"; fi\n'
                '    exit 0 ;;\n'
                '  chcon) exit 0 ;;\n'
                '  *) exec "$cmd" "$@" ;;\n'
                'esac\n',
                encoding='utf-8',
            )
            bb.chmod(0o755)
            props = {
                'ro.board.platform': platform,
                'ro.hardware': hw,
                'ro.soc.manufacturer': mfr,
            }
            prop_dir = root / 'props'
            prop_dir.mkdir(exist_ok=True)
            for k, v in props.items():
                (prop_dir / k).write_text(v)
            prefix = 'getprop() { [ -f "$PROPS/$1" ] && cat "$PROPS/$1"; }\n'
            env = {
                **os.environ,
                'STAGE': to_posix_path(stage),
                'ROOTFS': to_posix_path(rootfs),
                'BB': to_posix_path(bb),
                'MALI': to_posix_path(mali_p),
                'KGSL': to_posix_path(kgsl_p),
                'PROPS': to_posix_path(prop_dir),
                'MOUNT_LOG': to_posix_path(mount_log),
                **(extra_env or {}),
            }
            return stage, rootfs, mount_log, prefix + sf_blk, env

        # 1) Fast-path patch at 4654204 + cache hit on second run (explicit opt-in)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            stage, rootfs, _, script, env = make_env(root, extra_env={'ONEOS_GUEST_UNIRENDER': '1'})
            buf = bytearray(fast_off + 64)
            buf[fast_off:fast_off + 24] = old_pat
            src = stage / 'surfaceflinger_patched'
            src.write_bytes(buf)
            orig_bytes = bytes(buf)
            r1 = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
            self.assertIn('Bound surfaceflinger_unirender', r1.stdout)
            self.assertTrue((stage / '.unirender_sf_ready').is_file())
            self.assertEqual(orig_bytes, src.read_bytes())
            uni = stage / 'surfaceflinger_unirender'
            expected = bytearray(orig_bytes)
            expected[fast_off:fast_off + 24] = new_pat
            self.assertEqual(bytes(expected), uni.read_bytes())
            self.assertEqual(os.stat(uni).st_ino, os.stat(rootfs / 'system/bin/surfaceflinger').st_ino)
            mtime1 = uni.stat().st_mtime_ns
            r2 = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
            self.assertIn('Bound surfaceflinger_unirender', r2.stdout)
            self.assertTrue((stage / '.unirender_sf_ready').is_file())
            self.assertEqual(mtime1, uni.stat().st_mtime_ns)

        # 2) Fallback scan when pattern moved to 4096 (explicit opt-in)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            stage, _, _, script, env = make_env(root, extra_env={'ONEOS_GUEST_UNIRENDER': '1'})
            buf = bytearray(16384)
            buf[4096:4096 + 24] = old_pat
            (stage / 'surfaceflinger_patched').write_bytes(buf)
            r = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
            self.assertIn('Bound surfaceflinger_unirender', r.stdout)
            self.assertTrue((stage / '.unirender_sf_ready').is_file())
            expected = bytearray(buf)
            expected[4096:4096 + 24] = new_pat
            self.assertEqual(bytes(expected), (stage / 'surfaceflinger_unirender').read_bytes())

        # 3) Missing or duplicated pattern -> safe fallback, no .unirender_sf_ready (explicit opt-in)
        for case, offsets in (('missing', []), ('duplicate', [1024, 4096])):
            with self.subTest(pattern=case), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage, rootfs, _, script, env = make_env(root, extra_env={'ONEOS_GUEST_UNIRENDER': '1'})
                buf = bytearray(16384)
                for off in offsets:
                    buf[off:off + 24] = old_pat
                src = stage / 'surfaceflinger_patched'
                src.write_bytes(buf)
                r = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
                self.assertIn('not uniquely matched', r.stdout)
                self.assertFalse((stage / '.unirender_sf_ready').exists())
                self.assertEqual(os.stat(src).st_ino, os.stat(rootfs / 'system/bin/surfaceflinger').st_ino)

        # 4) Skip by default on Xclipse, and on Mali Exynos, MediaTek, Qualcomm, and ONEOS_GUEST_UNIRENDER=0
        skip_cases = (
            ('default_opt_out', {}),
            ('mali', dict(mali=True, extra_env={'ONEOS_GUEST_UNIRENDER': '1'})),
            ('mediatek', dict(platform='mt6877', hw='mt6877', mfr='Mediatek', extra_env={'ONEOS_GUEST_UNIRENDER': '1'})),
            ('qti', dict(platform='taro', hw='qcom', mfr='QTI', kgsl=True, extra_env={'ONEOS_GUEST_UNIRENDER': '1'})),
            ('opt_out', dict(extra_env={'ONEOS_GUEST_UNIRENDER': '0'})),
        )
        for name, kw in skip_cases:
            with self.subTest(skip=name), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage, rootfs, _, script, env = make_env(root, **kw)
                buf = bytearray(16384)
                buf[4096:4096 + 24] = old_pat
                src = stage / 'surfaceflinger_patched'
                src.write_bytes(buf)
                r = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
                self.assertIn('Bound surfaceflinger_patched', r.stdout)
                self.assertFalse((stage / '.unirender_sf_ready').exists())
                self.assertFalse((stage / 'surfaceflinger_unirender').exists())
                self.assertEqual(os.stat(src).st_ino, os.stat(rootfs / 'system/bin/surfaceflinger').st_ino)

        # 5) sys_global_uni_render_list.xml branch (enabled vs disabled)
        xml_blk = slice_block(
            GUEST_PREPARE,
            '    if [ -f "$STAGE/.unirender_sf_ready" ]; then',
            '\n    # ColorOS About device Exynos processor entries:',
        )
        for ready in (True, False):
            with self.subTest(xml_ready=ready), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage, rootfs, mount_log, _, env = make_env(root)
                xml = rootfs / 'my_product/etc/sys_global_uni_render_list.xml'
                xml.write_text('<filter-conf><func_switch value="1"/></filter-conf>\n')
                cloud_dir = stage / 'data/oplus/os/config'
                cloud_dir.mkdir(parents=True)
                cloud = cloud_dir / 'sys_global_uni_render_list.xml'
                cloud.write_text('<filter-conf><func_switch value="0"/></filter-conf>\n')
                if ready:
                    (stage / '.unirender_sf_ready').write_text('1\n')
                prefix = 'getprop() { [ -f "$PROPS/$1" ] && cat "$PROPS/$1"; }\n'
                r = subprocess.run([sh, '-ec', prefix + xml_blk], env=env, check=True, capture_output=True, text=True)
                self.assertFalse(cloud.exists())
                if ready:
                    self.assertIn('ColorOS UniRender: enabled', r.stdout)
                    self.assertIn('<func_switch value="1"/>', xml.read_text())
                    self.assertIn('umount -l', mount_log.read_text())
                else:
                    self.assertIn('ColorOS UniRender: off', r.stdout)
                    self.assertIn('<func_switch value="0"/>', xml.read_text())

    def test_guest_props_unirender_branch(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        prop_blk = slice_block(
            GUEST_PROPS,
            '    if [ -f "$STAGE/.unirender_sf_ready" ] && [ "${ONEOS_GUEST_UNIRENDER:-0}" = 1 ] && [ -d "$ROOTFS/my_product" ]; then',
            '\n    # Video thumbnail extraction on non-Qualcomm GPUs',
        )
        helpers = (
            'getprop() { [ -f "$PROPS/$1" ] && cat "$PROPS/$1"; }\n'
            'drop_new() { grep -vxF "$1=true" "$NEW" | grep -vxF "$1=false" | grep -vxF "$1=1" | grep -vxF "$1=0" > "$NEW.tmp" || true; mv -f "$NEW.tmp" "$NEW"; }\n'
        )

        def run_case(mfr='Samsung', ready=False, host_props=None, new_lines=None, extra_env=None):
            with tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage = root / 'stage'
                rootfs = root / 'rootfs'
                stage.mkdir()
                (rootfs / 'my_product').mkdir(parents=True)
                pdir = root / 'props'
                pdir.mkdir()
                (pdir / 'ro.soc.manufacturer').write_text(mfr)
                hp = host_props or {}
                for k, v in hp.items():
                    (pdir / k).write_text(v)
                host_file = root / 'host'
                host_file.write_text(''.join(k + '\n' for k in ['ro.soc.manufacturer', *hp.keys()]))
                new_file = root / 'new'
                new_file.write_text(''.join(l + '\n' for l in (new_lines or [])))
                ovr_file = root / 'ovr'
                if ready:
                    (stage / '.unirender_sf_ready').write_text('1\n')
                rp = root / 'rp.sh'
                rp.write_text('#!/bin/sh\n[ "$1" = -n ] || exit 2\nprintf "%s" "$3" > "$PROPS/$2"\n')
                rp.chmod(0o755)
                env = {
                    **os.environ,
                    'STAGE': to_posix_path(stage),
                    'ROOTFS': to_posix_path(rootfs),
                    'PROPS': to_posix_path(pdir),
                    'HOST': to_posix_path(host_file),
                    'NEW': to_posix_path(new_file),
                    'OVR': to_posix_path(ovr_file),
                    'RP': to_posix_path(rp),
                    **(extra_env or {}),
                }
                res = subprocess.run([sh, '-ec', helpers + prop_blk], env=env, check=True, capture_output=True, text=True)
                out_props = {p.name: p.read_text() for p in pdir.iterdir()}
                out_new = new_file.read_text().splitlines()
                out_ovr = ovr_file.read_text().splitlines() if ovr_file.exists() else []
                return res.stdout, out_props, out_new, out_ovr

        # Ready on Xclipse with explicit opt-in: keep ro=1, override stale host persist=false -> true, drop persist.altair=false from NEW
        out, props, new, ovr = run_case(
            ready=True,
            host_props={'persist.sys.unirender.composeuni.enable': 'false'},
            new_lines=['ro.oplus.sys.unirender.composeuni.enable=1', 'persist.sys.altair.composeuni.enable=false'],
            extra_env={'ONEOS_GUEST_UNIRENDER': '1'},
        )
        self.assertIn('compose-uni enabled', out)
        self.assertEqual('true', props['persist.sys.unirender.composeuni.enable'])
        self.assertEqual(['persist.sys.unirender.composeuni.enable=false'], ovr)
        self.assertEqual(['ro.oplus.sys.unirender.composeuni.enable=1'], new)

        # Not ready, default (no opt-in), or opt-out on non-QTI: disable both
        for name, kw in (
            ('unpatched_exynos', dict(ready=False)),
            ('default_even_if_ready', dict(ready=True)),
            ('opt_out_even_if_ready', dict(ready=True, extra_env={'ONEOS_GUEST_UNIRENDER': '0'})),
            ('mediatek', dict(mfr='Mediatek', ready=False)),
        ):
            with self.subTest(case=name):
                _, _, new, _ = run_case(**kw)
                self.assertIn('ro.oplus.sys.unirender.composeuni.enable=false', new)
                self.assertIn('persist.sys.unirender.composeuni.enable=false', new)

        # QTI left untouched
        out, _, new, ovr = run_case(mfr='QTI', ready=False, new_lines=['ro.oplus.sys.unirender.composeuni.enable=1'])
        self.assertEqual('', out)
        self.assertEqual(['ro.oplus.sys.unirender.composeuni.enable=1'], new)
        self.assertEqual([], ovr)

    def test_guest_prepare_forwards_coloros_vibration_ringtone_features(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        mpf_blk = slice_block(
            GUEST_PREPARE,
            '        MPF=""\n',
            '        # Wireless charging & reverse wireless charging',
        )
        vib_feats = [
            'oplus.software.vibration_ringtone',
            'oplus.software.vibration_ring_mute',
            'oplus.software.vibration_alarm_clock',
        ]
        cases = (
            ('coloros_phone_enabled', True, True, 'phone', None, vib_feats),
            ('ohaptics_off', True, True, 'phone', {'ONEOS_GUEST_OHAPTICS': '0'}, []),
            ('tablet', True, True, 'tablet', None, []),
            ('no_guard', True, False, 'phone', None, []),
            ('non_coloros_xml', False, True, 'phone', None, []),
        )
        for name, declare_xml, has_guard, form, extra_env, expected in cases:
            with self.subTest(case=name), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                stage = root / 'stage'
                perm_dir = root / 'rootfs' / 'my_product' / 'etc' / 'permissions'
                stage.mkdir(parents=True)
                perm_dir.mkdir(parents=True)
                if has_guard:
                    (stage / 'guards.txt').write_text('# 0.5.62: oplus-services_patched.jar + O-Haptics (OneOSLinearHaptics)\n')
                xml_body = (
                    '<permissions>\n'
                    + (''.join(f'    <feature name="{f}"/>\n' for f in vib_feats) if declare_xml else '    <feature name="other.feature"/>\n')
                    + '</permissions>\n'
                )
                (perm_dir / 'com.oplus.android-features.xml').write_text(xml_body)
                env = {
                    **os.environ,
                    'STAGE': to_posix_path(stage),
                    'ROOTFS': to_posix_path(root / 'rootfs'),
                    'ONEOS_GUEST_FORM': form,
                    **(extra_env or {}),
                }
                if extra_env is None or 'ONEOS_GUEST_OHAPTICS' not in extra_env:
                    env.pop('ONEOS_GUEST_OHAPTICS', None)
                script = f'{mpf_blk}\nprintf "%s\\n" "$MPF"\n'
                res = subprocess.run([sh, '-ec', script], env=env, check=True, capture_output=True, text=True)
                got = res.stdout.split()
                self.assertEqual(expected, got)


if __name__ == '__main__':
    unittest.main()
