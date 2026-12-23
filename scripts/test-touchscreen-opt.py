#!/usr/bin/env python3
"""Unit and script tests for OneOSTspOpt Samsung touchscreen optimization."""
from pathlib import Path
import glob
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'
PATCHES = ROOT / 'switcher/patches'

ONEOS_SWITCH = (ASSETS / 'oneos_switch.sh').read_text(encoding='utf-8')
GUEST_START = (ASSETS / 'guest_start.sh').read_text(encoding='utf-8')
RETURN_ONEUI = (ASSETS / 'return_to_oneui.sh').read_text(encoding='utf-8')
EDM_DEX = ASSETS / 'OneOSEdmStub.dex'

EXISTING_CLASSES = (
    b'LOneOSAon;',
    b'LOneOSAppDataWatch;',
    b'LOneOSAppFeatureSeed;',
    b'LOneOSAudioParam;',
    b'LOneOSCameraWorker;',
    b'LOneOSCfmsStub;',
    b'LOneOSEdmStub;',
    b'LOneOSMicMode;',
    b'LOneOSNtColor;',
    b'LOneOSScreenWatch;',
    b'LOneOSSoundFx;',
    b'LOneOSTspOpt;',
    b'LOneOSUrccBridge;',
    b'LOneOSWifiQrWatch;',
)


def find_sh():
    found = shutil.which('sh')
    if found:
        return found
    for cand in (r'C:\Program Files\Git\bin\sh.exe', r'C:\Program Files\Git\usr\bin\sh.exe'):
        if os.path.isfile(cand):
            return cand
    return None


def find_jdk_tool(name):
    found = shutil.which(name)
    if found:
        return found
    java_home = os.environ.get('JAVA_HOME') or r'C:\Program Files\Java\jdk-21'
    for suffix in ('.exe', ''):
        cand = os.path.join(java_home, 'bin', name + suffix)
        if os.path.isfile(cand):
            return cand
    return None


def find_android_jar():
    sdk = os.environ.get('ANDROID_HOME') or os.path.join(os.environ.get('LOCALAPPDATA', '/opt'), 'Android', 'Sdk')
    jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
    if not jars:
        raise unittest.SkipTest(f'no android.jar under {sdk}')
    return jars[-1]


def to_posix_path(p):
    return str(p).replace('\\', '/')


class TouchscreenOptTest(unittest.TestCase):
    def test_dex_contains_all_classes_and_symbols(self):
        dex = EDM_DEX.read_bytes()
        for cls in EXISTING_CLASSES:
            self.assertIn(cls, dex, f'missing class {cls!r} in OneOSEdmStub.dex')
        for sym in (
            b'computeRefreshRateMode',
            b'computeGameMode',
            b'buildDesiredCommands',
            b'isLpwgAsleep',
            b'applyCommandsToDir',
            b'debug_gamemode_value',
            b'oplus_customize_screen_refresh_rate',
            b'/data/oneos_tsp_desired',
            b'--tsp-opt',
        ):
            self.assertIn(sym, dex, f'missing symbol {sym!r} in OneOSEdmStub.dex')

    def test_java_helpers_runtime(self):
        javac = find_jdk_tool('javac')
        java = find_jdk_tool('java')
        if not javac or not java:
            self.skipTest('javac/java not available')
        aj = find_android_jar()

        uri_shadow = r'''
package android.net;
public final class Uri {
    private final String s;
    private Uri(String s) { this.s = s; }
    public static Uri parse(String s) { return new Uri(s); }
    public String toString() { return s; }
    public String getLastPathSegment() {
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }
}
'''
        os_shadow = r'''
package android.system;
public final class Os {
    public static void chmod(String path, int mode) {}
}
'''
        sw_shadow = r'''
public final class OneOSScreenWatch {
    static boolean isScreenAwake() { return true; }
}
'''
        harness = r'''
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class TestTouchscreenOpt {
    private static void eq(Object a, Object b, String msg) {
        if (!java.util.Objects.equals(a, b)) {
            throw new AssertionError(msg + ": expected=" + a + " actual=" + b);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        // computeRefreshRateMode
        eq(0, OneOSTspOpt.computeRefreshRateMode(false, false, "3", "1", "120.0"), "60Hz host always 0");
        eq(0, OneOSTspOpt.computeRefreshRateMode(true, true, "3", "1", "120.0"), "powerSave forces 0");
        eq(0, OneOSTspOpt.computeRefreshRateMode(true, false, "2", null, "120.0"), "ColorOS 60Hz");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, "0", null, "60.0"), "ColorOS auto");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, "1", null, "60.0"), "ColorOS 90Hz");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, "3", null, "60.0"), "ColorOS 120Hz");
        eq(0, OneOSTspOpt.computeRefreshRateMode(true, false, "null", "0", "120.0"), "One UI guest 60Hz");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, null, "1", "60.0"), "One UI guest adaptive");
        eq(0, OneOSTspOpt.computeRefreshRateMode(true, false, null, "", "60.0"), "AOSP peak 60");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, null, null, "120.0"), "AOSP peak 120");
        eq(1, OneOSTspOpt.computeRefreshRateMode(true, false, null, null, null), "unset high-RR fallback");

        // computeGloveMode
        eq(0, OneOSTspOpt.computeGloveMode(1, "0"), "ColorOS glove=0 overrides host 1");
        eq(1, OneOSTspOpt.computeGloveMode(0, "1"), "ColorOS glove=1 overrides host 0");
        eq(1, OneOSTspOpt.computeGloveMode(1, null), "unset ColorOS glove falls back to host 1");
        eq(0, OneOSTspOpt.computeGloveMode(0, "null"), "null ColorOS glove falls back to host 0");

        // computeGameMode
        eq(1, OneOSTspOpt.computeGameMode(false, "1", "0"), "debug game mode on");
        eq(1, OneOSTspOpt.computeGameMode(false, "0", "1"), "mini game mode on");
        eq(0, OneOSTspOpt.computeGameMode(false, "0", "0"), "game mode off");
        eq(0, OneOSTspOpt.computeGameMode(false, null, "null"), "game mode null");
        eq(0, OneOSTspOpt.computeGameMode(true, "1", "1"), "powerSave disables game mode");

        // buildDesiredCommands
        List<String> desired = OneOSTspOpt.buildDesiredCommands(1, 1, 1);
        eq(Arrays.asList(
            "low_sensitivity_mode_enable,0",
            "glove_mode,1",
            "refresh_rate_mode,1",
            "set_game_mode,1",
            "set_fast_response,1"
        ), desired, "desired cmds");

        File tmp = Files.createTempDirectory("oneos_tsp_test").toFile();
        try {
            // isLpwgAsleep
            File aod = new File(tmp, "oneos_dt2w_aod");
            eq(true, OneOSTspOpt.isLpwgAsleep(aod, false), "screen asleep");
            eq(false, OneOSTspOpt.isLpwgAsleep(aod, true), "no flag and awake");
            Files.writeString(aod.toPath(), "1\n", StandardCharsets.UTF_8);
            eq(true, OneOSTspOpt.isLpwgAsleep(aod, true), "LPWG flag 1");
            Files.writeString(aod.toPath(), "0\n", StandardCharsets.UTF_8);
            eq(false, OneOSTspOpt.isLpwgAsleep(aod, true), "flag 0");
            Files.writeString(aod.toPath(), "2\n", StandardCharsets.UTF_8);
            eq(false, OneOSTspOpt.isLpwgAsleep(aod, true), "flag 2 live touch");

            // parseCmdList + applyCommandsToDir capability gating & dedup
            File tspDir = new File(tmp, "tsp");
            check(tspDir.mkdirs(), "mkdir tsp");
            File cmdList = new File(tspDir, "cmd_list");
            Files.writeString(cmdList.toPath(),
                "++factory command list++\n"
                + "refresh_rate_mode\n"
                + "glove_mode\n"
                + "set_game_mode\n"
                + "low_sensitivity_mode_enable\n",
                StandardCharsets.UTF_8);
            Set<String> parsed = OneOSTspOpt.parseCmdList(cmdList);
            check(!parsed.contains("++factory command list++"), "header skipped");
            check(parsed.contains("refresh_rate_mode"), "refresh_rate_mode parsed");
            check(!parsed.contains("set_fast_response"), "set_fast_response absent");

            File cmdFile = new File(tspDir, "cmd");
            Files.writeString(cmdFile.toPath(), "", StandardCharsets.UTF_8);
            Map<String, String> lastSent = new HashMap<>();
            List<String> first = OneOSTspOpt.applyCommandsToDir(tspDir, desired, lastSent);
            eq(Arrays.asList(
                "low_sensitivity_mode_enable,0",
                "glove_mode,1",
                "refresh_rate_mode,1",
                "set_game_mode,1"
            ), first, "only supported commands written");
            eq("set_game_mode,1\n", Files.readString(cmdFile.toPath(), StandardCharsets.UTF_8),
                "last command written was set_game_mode,1, not set_fast_response");

            // Second call with identical desired list writes nothing (dedup).
            List<String> second = OneOSTspOpt.applyCommandsToDir(tspDir, desired, lastSent);
            eq(0, second.size(), "dedup skips unchanged cmds");

            // writeDesiredFile + parseKeyValueFile round-trip
            File desiredFile = new File(tmp, "oneos_tsp_desired");
            check(OneOSTspOpt.writeDesiredFile(desiredFile, desired), "writeDesiredFile ok");
            eq(String.join("\n", desired) + "\n",
                Files.readString(desiredFile.toPath(), StandardCharsets.UTF_8), "desired file content");

            File kvFile = new File(tmp, "oneos_tsp_host_state");
            Files.writeString(kvFile.toPath(), "high_rr=1\nglove=1\nrefresh=0\n", StandardCharsets.UTF_8);
            Map<String, String> kv = OneOSTspOpt.parseKeyValueFile(kvFile);
            eq("1", kv.get("high_rr"), "kv high_rr");
            eq("1", kv.get("glove"), "kv glove");
            eq("0", kv.get("refresh"), "kv refresh");

            System.out.println("JAVA_TSP_OPT_OK");
        } finally {
            deleteTree(tmp);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) {
            for (File c : ch) deleteTree(c);
        }
        f.delete();
    }
}
'''
        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            (t / 'android/net').mkdir(parents=True)
            (t / 'android/system').mkdir(parents=True)
            (t / 'stubs').mkdir()
            (t / 'cls').mkdir()
            (t / 'android/net/Uri.java').write_text(uri_shadow, encoding='utf-8')
            (t / 'android/system/Os.java').write_text(os_shadow, encoding='utf-8')
            (t / 'OneOSScreenWatch.java').write_text(sw_shadow, encoding='utf-8')
            (t / 'TestTouchscreenOpt.java').write_text(harness, encoding='utf-8')

            subprocess.check_call([
                javac, '--release', '17', '-d', str(t / 'stubs'),
                str(t / 'android/net/Uri.java'),
                str(t / 'android/system/Os.java'),
            ])
            subprocess.check_call([
                javac, '--release', '17',
                '-cp', os.pathsep.join([str(t / 'stubs'), aj]),
                '-d', str(t / 'cls'),
                str(t / 'OneOSScreenWatch.java'),
                str(PATCHES / 'OneOSTspOpt.java'),
                str(t / 'TestTouchscreenOpt.java'),
            ])
            out = subprocess.check_output([
                java,
                '-cp', os.pathsep.join([str(t / 'cls'), str(t / 'stubs'), aj]),
                'TestTouchscreenOpt',
            ], text=True)
            self.assertIn('JAVA_TSP_OPT_OK', out)

    def test_shell_scripts_syntax_and_lf(self):
        sh = find_sh()
        for name in ('oneos_switch.sh', 'guest_start.sh', 'return_to_oneui.sh'):
            p = ASSETS / name
            raw = p.read_bytes()
            self.assertNotIn(b'\r', raw, f'{name} contains CRLF line endings')
            if sh:
                subprocess.check_call([sh, '-n', to_posix_path(p)])

    def test_oneos_switch_snapshot_init_and_flag(self):
        snap_idx = ONEOS_SWITCH.find('settings get system auto_adjust_touch')
        stop_idx = ONEOS_SWITCH.find('setprop ctl.stop zygote')
        self.assertGreater(snap_idx, 0, 'missing auto_adjust_touch snapshot')
        self.assertGreater(stop_idx, snap_idx, 'TSP snapshot must run before ctl.stop zygote')
        self.assertIn('settings get secure refresh_rate_mode', ONEOS_SWITCH[:stop_idx])
        self.assertIn('ONEOS_GUEST_TSP_OPT:-1', ONEOS_SWITCH)
        self.assertIn('"$STAGE/host_tsp_state"', ONEOS_SWITCH)
        self.assertIn('"$STAGE/data/oneos_tsp_host_state"', ONEOS_SWITCH)
        self.assertIn('"$STAGE/data/oneos_tsp_desired"', ONEOS_SWITCH)
        self.assertIn('grep -qxF "${_tc%%,*}" "$d/cmd_list"', ONEOS_SWITCH)
        self.assertIn('MULTI_FLAGS=\\"\\$MULTI_FLAGS --tsp-opt\\"', ONEOS_SWITCH)

    def test_guest_start_restore_allowlist_and_behavior(self):
        m = re.search(r'(        restore_tsp_opt\(\) \{.*?        \})', GUEST_START, re.S)
        self.assertIsNotNone(m, 'missing restore_tsp_opt in guest_start.sh')
        fn = m.group(1)
        for forbidden in ('fod_enable', 'fod_lp_mode', 'set_fod_rect', 'ear_detect', 'aot_enable'):
            self.assertNotIn(forbidden, fn, f'restore_tsp_opt must never reference {forbidden}')
        self.assertIn('grep -qxF "${_tc%%,*}" "$1/cmd_list"', fn)
        wake_m = re.search(r'        wake_tsp\(\) \{.*?        \}', GUEST_START, re.S)
        self.assertIsNotNone(wake_m, 'missing wake_tsp in guest_start.sh')
        self.assertIn('restore_tsp_opt "$T"', wake_m.group(0))
        self.assertIn('if [ "$restored" = 1 ]; then', wake_m.group(0))

        sh = find_sh()
        if not sh:
            return
        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            tsp = t / 'tsp'
            tsp.mkdir()
            (tsp / 'cmd_list').write_text(
                '++factory command list++\n'
                'refresh_rate_mode\n'
                'glove_mode\n'
                'set_game_mode\n'
                'low_sensitivity_mode_enable\n'
                'fod_enable\n'
                'ear_detect_enable\n',
                encoding='utf-8',
            )
            log_file = t / 'writes.log'
            desired = t / 'oneos_tsp_desired'
            desired.write_text(
                'fod_enable,0\n'
                'ear_detect_enable,1\n'
                'low_sensitivity_mode_enable,0\n'
                'glove_mode,1\n'
                'refresh_rate_mode,1\n'
                'set_game_mode,1\n'
                'set_fast_response,1\n',
                encoding='utf-8',
            )
            (tsp / 'cmd').write_text('', encoding='utf-8')
            # Run function replacing /data/oneos_tsp_desired and capturing every write line.
            patched_fn = fn.replace('/data/oneos_tsp_desired', to_posix_path(desired))
            patched_fn = patched_fn.replace('printf "%s\\n" "$_tc" > "$1/cmd"',
                                            f'printf \'%s\\n\' "$_tc" >> "{to_posix_path(log_file)}"')
            script = f'{patched_fn}\nrestore_tsp_opt "{to_posix_path(tsp)}"\n'
            subprocess.check_call([sh, '-c', script])
            written = log_file.read_text(encoding='utf-8').splitlines()
            self.assertEqual(written, [
                'low_sensitivity_mode_enable,0',
                'glove_mode,1',
                'refresh_rate_mode,1',
                'set_game_mode,1',
            ])

    def test_return_to_oneui_restores_and_cleans_up(self):
        self.assertIn('host_tsp_state', RETURN_ONEUI)
        self.assertIn('set_game_mode,0', RETURN_ONEUI)
        self.assertIn('set_fast_response,0', RETURN_ONEUI)
        self.assertIn('low_sensitivity_mode_enable,0', RETURN_ONEUI)
        self.assertIn('glove_mode,%s', RETURN_ONEUI)
        self.assertIn('refresh_rate_mode,%s', RETURN_ONEUI)
        self.assertIn('grep -qxF "${c%%,*}" "$t/cmd_list"', RETURN_ONEUI)
        self.assertIn('rm -f "$S/host_tsp_state" "$S/data/oneos_tsp_desired" "$S/data/oneos_tsp_host_state"', RETURN_ONEUI)


if __name__ == '__main__':
    unittest.main()
