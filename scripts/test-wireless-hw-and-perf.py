#!/usr/bin/env python3
"""Regression tests for hardware wireless charging detection, IPerformance ProcMemStat, and UrccBridge thermal counter."""

import glob
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / 'switcher' / 'assets'
PATCHES = ROOT / 'switcher' / 'patches'
GUEST_PREPARE = ASSETS / 'guest_prepare.sh'
GUEST_START = ASSETS / 'guest_start.sh'
EDM_DEX = ASSETS / 'OneOSEdmStub.dex'
CFMS_JAVA = PATCHES / 'OneOSCfmsStub.java'
URCC_JAVA = PATCHES / 'OneOSUrccBridge.java'


def slice_block(text: str, start: str, end: str) -> str:
    i = text.find(start)
    if i < 0:
        raise AssertionError(f'missing start marker: {start!r}')
    j = text.find(end, i + len(start))
    if j < 0:
        raise AssertionError(f'missing end marker: {end!r}')
    return text[i:j]


def find_android_jar() -> Path | None:
    candidates = [
        os.environ.get('ANDROID_HOME', ''),
        os.environ.get('ANDROID_SDK_ROOT', ''),
    ]
    local_app = os.environ.get('LOCALAPPDATA', '')
    if local_app:
        candidates.append(os.path.join(local_app, 'Android', 'Sdk'))
    candidates.extend([
        os.path.expanduser('~/AppData/Local/Android/Sdk'),
        '/opt/android-sdk',
        os.path.expanduser('~/Android/Sdk'),
    ])
    for sdk in candidates:
        if not sdk:
            continue
        jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if jars:
            return Path(jars[-1])
    return None


def find_java_tools() -> tuple[str, str] | None:
    javac = shutil.which('javac')
    java = shutil.which('java')
    if javac and java:
        return javac, java
    for base_glob in (
        'C:/Program Files/Java/jdk-*/bin',
        '/mnt/c/Program Files/Java/jdk-*/bin',
    ):
        for bindir in sorted(glob.glob(base_glob), reverse=True):
            for ext in ('', '.exe'):
                jc = os.path.join(bindir, 'javac' + ext)
                jv = os.path.join(bindir, 'java' + ext)
                if os.path.isfile(jc) and os.path.isfile(jv):
                    return jc, jv
    return None


def to_tool_path(p: Path | str, tool: str) -> str:
    s = str(p)
    if tool.lower().endswith('.exe') and os.name != 'nt':
        res = subprocess.run(['wslpath', '-w', s], check=True, capture_output=True, text=True)
        return res.stdout.strip()
    return s


MOCK_TOOLS_BIN = {
    'getprop': r"""#!/bin/sh
case "$1" in
    service.bootanim.exit) echo 1 ;;
    *) echo "" ;;
esac
""",
    'timeout': r"""#!/bin/sh
shift
exec "$@"
""",
    'am': r"""#!/bin/sh
echo "am $*" >> "$MOCK_LOG"
""",
    'settings': r"""#!/bin/sh
echo "settings $*" >> "$MOCK_LOG"
if [ "$1" = get ] && [ "$2" = system ]; then
    python3 -c '
import json, os, sys
st = json.load(open(os.environ["MOCK_STATE"]))
print(st["settings"].get(sys.argv[1], "null"))
' "$3"
elif [ "$1" = put ] && [ "$2" = system ]; then
    python3 -c '
import json, os, sys
p = os.environ["MOCK_STATE"]
st = json.load(open(p))
st["settings"][sys.argv[1]] = sys.argv[2]
json.dump(st, open(p, "w"))
' "$3" "$4"
fi
""",
    'content': r"""#!/bin/sh
python3 - "$@" <<'PY'
import json, os, sys
p = os.environ['MOCK_STATE']
log = os.environ['MOCK_LOG']
st = json.load(open(p))
cmd = sys.argv[1] if len(sys.argv) > 1 else ''
args = sys.argv[2:]

def opt_val(flag):
    if flag in args:
        i = args.index(flag)
        if i + 1 < len(args):
            return args[i + 1]
    return ''

if cmd == 'query':
    where = opt_val('--where')
    # Expect featurename="foo"
    fn = where.split('=', 1)[1].strip('"') if '=' in where else ''
    if fn in st['app_features']:
        print(f"Row: 0 featurename={fn}, parameters={st['app_features'][fn]}")
elif cmd == 'delete':
    where = opt_val('--where')
    fn = where.split('=', 1)[1].strip('"') if '=' in where else ''
    st['app_features'].pop(fn, None)
    json.dump(st, open(p, 'w'))
    open(log, 'a').write(f"content delete {fn}\n")
elif cmd == 'insert':
    vals = {}
    i = 0
    while i < len(args):
        if args[i] == '--bind' and i + 1 < len(args):
            spec = args[i + 1]
            k, _, rest = spec.partition(':')
            _, _, v = rest.partition(':')
            vals[k] = v.replace('\\:', ':')
            i += 2
        else:
            i += 1
    fn = vals.get('featurename', '')
    fp = vals.get('parameters', '')
    if fn:
        st['app_features'][fn] = fp
        json.dump(st, open(p, 'w'))
        open(log, 'a').write(f"content insert {fn}={fp}\n")
PY
""",
}


class WirelessHwAndPerfTest(unittest.TestCase):
    def _setup_sysfs_probe_script(self, root: Path, has_wireless_nodes: dict, extra_ps: list[str],
                                  dt_name: str | None = None, chip_ids: dict[str, str] | None = None,
                                  floating_xml: str = '<SecFloatingFeatureSet></SecFloatingFeatureSet>') -> tuple[Path, Path]:
        sys_ps = root / 'sys' / 'class' / 'power_supply'
        batt = sys_ps / 'battery'
        batt.mkdir(parents=True, exist_ok=True)
        for k, v in has_wireless_nodes.items():
            p = batt / k
            p.write_text(v + '\n', encoding='utf-8')
            p.chmod(0o644)
        for ps in extra_ps:
            (sys_ps / ps).mkdir(parents=True, exist_ok=True)
        dt_dir = root / 'proc' / 'device-tree' / 'battery'
        dt_dir.mkdir(parents=True, exist_ok=True)
        if dt_name is not None:
            (dt_dir / 'battery,wireless_charger_name').write_bytes(dt_name.encode('utf-8') + b'\x00')
        if chip_ids:
            for k, v in chip_ids.items():
                (batt / k).write_text(v + '\n', encoding='utf-8')
        ff_dir = root / 'vendor' / 'etc'
        ff_dir.mkdir(parents=True, exist_ok=True)
        ff = ff_dir / 'floating_feature.xml'
        ff.write_text(floating_xml, encoding='utf-8')
        sys_ff_dir = root / 'system' / 'etc'
        sys_ff_dir.mkdir(parents=True, exist_ok=True)
        (sys_ff_dir / 'floating_feature.xml').write_text('<SecFloatingFeatureSet></SecFloatingFeatureSet>', encoding='utf-8')
        return root, ff

    def _run_prepare_wls_snippet(self, root: Path) -> tuple[int, str, str]:
        gp = GUEST_PREPARE.read_text(encoding='utf-8')
        block = slice_block(
            gp,
            '        host_has_wireless_hw() {\n',
            '        if [ -n "$MPF" ]; then\n',
        )
        # Re-root sysfs/proc/etc paths to the temp tree
        patched = (
            block.replace('/sys/class/power_supply', str(root / 'sys' / 'class' / 'power_supply'))
            .replace('/proc/device-tree', str(root / 'proc' / 'device-tree'))
            .replace('/system/etc/floating_feature.xml', str(root / 'system' / 'etc' / 'floating_feature.xml'))
            .replace('/vendor/etc/floating_feature.xml', str(root / 'vendor' / 'etc' / 'floating_feature.xml'))
        )
        stage = root / 'stage'
        (stage / 'data').mkdir(parents=True, exist_ok=True)
        rootfs = root / 'rootfs'
        (rootfs / 'system' / 'framework').mkdir(parents=True, exist_ok=True)
        (rootfs / 'system' / 'framework' / 'oplus-services.jar').write_text('', encoding='utf-8')
        wrapper = (
            f'#!/bin/sh\n'
            f'STAGE={stage}\n'
            f'ROOTFS={rootfs}\n'
            f'MPF=""\n'
            f'{patched}\n'
            f'echo "HOST_WLS_HW=$HOST_WLS_HW"\n'
            f'echo "MPF=$MPF"\n'
        )
        proc = subprocess.run(['/bin/sh', '-c', wrapper], capture_output=True, text=True)
        hw_file = (stage / 'data' / 'oneos_host_wireless').read_text(encoding='utf-8').strip()
        return proc.returncode, proc.stdout, hw_file

    def _run_charging_bridge_init(self, root: Path, ps_nodes: dict, extra_ps: list[str],
                                  init_app_features: dict, wls_hw_flag: str) -> tuple[subprocess.CompletedProcess, dict, list[str], str]:
        gs = GUEST_START.read_text(encoding='utf-8')
        probe_block = slice_block(
            gs,
            'WLS_HW=0\n',
            'if { [ "${ONEOS_GUEST_REVERSE_WIRELESS:-1}" = 1 ]',
        )
        bridge_body = slice_block(
            gs,
            "cat > /data/oneos_charging_bridge.sh <<'CHGBR'\n",
            '\nwhile :; do\n    last_on_ts=0',
        ).replace("cat > /data/oneos_charging_bridge.sh <<'CHGBR'\n", '', 1)

        sys_ps = root / 'sys' / 'class' / 'power_supply'
        batt = sys_ps / 'battery'
        batt.mkdir(parents=True, exist_ok=True)
        for k, v in ps_nodes.items():
            p = batt / k
            p.write_text(v + '\n', encoding='utf-8')
            p.chmod(0o644)
        for ps in extra_ps:
            (sys_ps / ps).mkdir(parents=True, exist_ok=True)

        data_dir = root / 'data'
        data_dir.mkdir(parents=True, exist_ok=True)
        (data_dir / 'oneos_host_wireless').write_text(wls_hw_flag + '\n', encoding='utf-8')
        (data_dir / 'oneos_battery_soh').write_text('97\n', encoding='utf-8')

        mockbin = root / 'mockbin'
        mockbin.mkdir(parents=True, exist_ok=True)
        for name, body in MOCK_TOOLS_BIN.items():
            tp = mockbin / name
            tp.write_text(body, encoding='utf-8')
            tp.chmod(0o755)

        state_file = root / 'mock_state.json'
        state_file.write_text(json.dumps({
            'app_features': dict(init_app_features),
            'settings': {},
        }), encoding='utf-8')
        log_file = root / 'mock_ops.log'
        log_file.write_text('', encoding='utf-8')

        full_probe = (
            probe_block.replace('/data/oneos_host_wireless', str(data_dir / 'oneos_host_wireless'))
            .replace('/sys/class/power_supply', str(sys_ps))
            .replace('/proc/device-tree', str(root / 'proc' / 'device-tree'))
        )
        full_bridge = (
            bridge_body.replace('/sys/class/power_supply', str(sys_ps))
            .replace('/data/', str(data_dir) + '/')
            .replace('sleep 5', 'sleep 0')
        )
        script = root / 'run_bridge.sh'
        script.write_text(
            f'#!/bin/sh\n{full_probe}\nexport ONEOS_WLS_HW="$WLS_HW"\nexport ONEOS_RW_EN=1\nexport ONEOS_CB_EN=1\n{full_bridge}\n',
            encoding='utf-8',
        )
        script.chmod(0o755)

        env = os.environ.copy()
        env['PATH'] = f'{mockbin}:{env.get("PATH", "")}'
        env['MOCK_STATE'] = str(state_file)
        env['MOCK_LOG'] = str(log_file)
        proc = subprocess.run(['/bin/sh', str(script)], capture_output=True, text=True, env=env)
        st = json.loads(state_file.read_text(encoding='utf-8'))
        ops = [ln for ln in log_file.read_text(encoding='utf-8').splitlines() if ln.strip()]
        bridge_log = (data_dir / 'oneos_reverse_wireless.log').read_text(encoding='utf-8') if (data_dir / 'oneos_reverse_wireless.log').exists() else ''
        return proc, st, ops, bridge_log

    def test_a56_vs_s24fe_and_generic_wireless_hw_detection(self):
        if os.name == 'nt' or not shutil.which('sh'):
            self.skipTest('POSIX /bin/sh runtime tests require Linux/WSL')

        # 1. Galaxy A56-style mock: battery exposes wc_tx_en / batt_hv_wireless_pad_ctrl / pass_through
        # statically, wc_ic_chip_id=0, NO mfc-charger/wpc, NO DT property, NO floating_feature tag.
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._setup_sysfs_probe_script(
                root,
                has_wireless_nodes={'wc_tx_en': '0', 'batt_hv_wireless_pad_ctrl': '0', 'wc_enable': '0', 'pass_through': '0'},
                extra_ps=['usb', 'ac'],
                chip_ids={'wc_ic_chip_id': '0', 'mfc_fw_ver': '0x00'},
            )
            rc, out, hw_file = self._run_prepare_wls_snippet(root)
            self.assertEqual(rc, 0, out)
            self.assertEqual(hw_file, '0')
            self.assertIn('HOST_WLS_HW=0', out)
            self.assertNotIn('oplus.power.onwirelesscharger.support', out)
            self.assertIn('skipped (no host wireless charging IC)', out)

            # Also verify guest_start bridge cleans stale wireless AppFeatures and keeps Bypass Charging + SOH.
            proc, st, ops, blog = self._run_charging_bridge_init(
                root,
                ps_nodes={'wc_tx_en': '0', 'batt_hv_wireless_pad_ctrl': '0', 'wc_enable': '0', 'pass_through': '0', 'capacity': '60'},
                extra_ps=['usb'],
                init_app_features={
                    'oplus.power.onwirelesscharger.support': 'boolean:true',
                    'oplus.power.wirelesschgwhenwired.support': 'boolean:true',
                    'os.charge.settings.wirelesscharge.support': 'boolean:true',
                    'os.charge.settings.wirelesscharging.power': 'int:15',
                    'os.charge.settings.wirelesschargingcoil.position': 'float:0.5',
                },
                wls_hw_flag='0',
            )
            self.assertEqual(proc.returncode, 0, proc.stderr + blog)
            self.assertNotIn('oplus.power.onwirelesscharger.support', st['app_features'])
            self.assertNotIn('os.charge.settings.wirelesscharge.support', st['app_features'])
            self.assertNotIn('os.charge.settings.wirelesschargingcoil.position', st['app_features'])
            self.assertEqual(st['app_features'].get('com.oplus.fullscene_plc_charge.support'), 'boolean:true')
            self.assertEqual(st['settings'].get('battery_health_current_data'), '97')
            self.assertIn('wls_hw=0', blog)

        # 2. Galaxy S24 FE mock: mfc-charger power_supply present -> enabled cleanly.
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._setup_sysfs_probe_script(
                root,
                has_wireless_nodes={'wc_tx_en': '0', 'batt_hv_wireless_pad_ctrl': '0', 'pass_through': '0'},
                extra_ps=['mfc-charger', 'usb'],
            )
            rc, out, hw_file = self._run_prepare_wls_snippet(root)
            self.assertEqual(rc, 0, out)
            self.assertEqual(hw_file, '1')
            self.assertIn('HOST_WLS_HW=1', out)
            self.assertIn('oplus.power.onwirelesscharger.support', out)
            self.assertIn('oplus.power.wirelesschgwhenwired.support', out)

            proc, st, ops, blog = self._run_charging_bridge_init(
                root,
                ps_nodes={'wc_tx_en': '0', 'batt_hv_wireless_pad_ctrl': '0', 'pass_through': '0', 'capacity': '80'},
                extra_ps=['mfc-charger', 'usb'],
                init_app_features={},
                wls_hw_flag='1',
            )
            self.assertEqual(proc.returncode, 0, proc.stderr + blog)
            self.assertEqual(st['app_features'].get('oplus.power.onwirelesscharger.support'), 'boolean:true')
            self.assertEqual(st['app_features'].get('os.charge.settings.wirelesscharge.support'), 'boolean:true')
            self.assertEqual(st['app_features'].get('os.charge.settings.wirelesschargingcoil.position'), 'float:0.5')
            self.assertIn('wls_hw=1', blog)

        # 3. Generic DT wireless charger name (e.g. s2mwc06-charger)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._setup_sysfs_probe_script(
                root,
                has_wireless_nodes={'wc_tx_en': '0'},
                extra_ps=['s2mwc06-charger'],
                dt_name='s2mwc06-charger',
            )
            rc, out, hw_file = self._run_prepare_wls_snippet(root)
            self.assertEqual(rc, 0, out)
            self.assertEqual(hw_file, '1')

        # 4. Non-zero hex IC chip ID vs invalid -1 / 0x0
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._setup_sysfs_probe_script(
                root,
                has_wireless_nodes={'wc_enable': '0'},
                extra_ps=[],
                chip_ids={'wc_ic_chip_id': '0x9320'},
            )
            rc, out, hw_file = self._run_prepare_wls_snippet(root)
            self.assertEqual(rc, 0, out)
            self.assertEqual(hw_file, '1')

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._setup_sysfs_probe_script(
                root,
                has_wireless_nodes={'wc_enable': '0'},
                extra_ps=[],
                chip_ids={'wc_ic_chip_id': '-1', 'mfc_fw_ver': 'x'},
            )
            rc, out, hw_file = self._run_prepare_wls_snippet(root)
            self.assertEqual(rc, 0, out)
            self.assertEqual(hw_file, '0')

    def test_procmemstat_thermal_counter_and_dex(self):
        dex = EDM_DEX.read_bytes()
        for sym in (
            b'readProcMemStat',
            b'collectProcMemByPids',
            b'collectProcMemByUids',
            b'writeProcMemStatRet',
            b'oplus_customize_thermal_control_optimization_number',
            b'isThermalMitigationActive',
            b'shouldIncrementThermalCounter',
        ):
            self.assertIn(sym, dex, f'missing {sym!r} in OneOSEdmStub.dex')

        aj = find_android_jar()
        jt = find_java_tools()
        if aj is None or jt is None:
            self.skipTest('JDK / Android SDK not found for Java unit harness')
        javac, java = jt

        harness = r"""
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class TestProcMemAndThermal {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void writeText(File f, String s) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writeElf(File f, boolean is32) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[] { 0x7f, 'E', 'L', 'F', (byte) (is32 ? 1 : 2), 1, 1, 0 });
        }
    }

    public static void main(String[] args) throws Exception {
        File procRoot = new File(args[0]);

        // Process 1001 (64-bit, uid 10234, with smaps_rollup and 3 open FDs)
        File p1 = new File(procRoot, "1001");
        p1.mkdirs();
        new File(p1, "fd").mkdirs();
        writeText(new File(p1, "fd/0"), "");
        writeText(new File(p1, "fd/1"), "");
        writeText(new File(p1, "fd/2"), "");
        writeText(new File(p1, "oom_score_adj"), "900\n");
        writeText(new File(p1, "status"),
                "Name:\tcom.example.foo\n"
                + "Pid:\t1001\n"
                + "PPid:\t500\n"
                + "Uid:\t10234\t10234\t10234\t10234\n"
                + "FDSize:\t64\n"
                + "VmSize:\t  204800 kB\n"
                + "RssAnon:\t   12340 kB\n"
                + "RssFile:\t    4000 kB\n"
                + "RssShmem:\t     200 kB\n"
                + "VmSwap:\t    1024 kB\n");
        writeText(new File(p1, "smaps_rollup"),
                "00000000-ffffffff ---p 00000000 00:00 0 [rollup]\n"
                + "Pss:               15000 kB\n"
                + "SwapPss:             800 kB\n");
        writeElf(new File(p1, "exe"), false);

        // Process 1002 (32-bit, uid 10999, no smaps_rollup -> falls back to RSS sum & VmSwap)
        File p2 = new File(procRoot, "1002");
        p2.mkdirs();
        writeText(new File(p2, "oom_score_adj"), "-500\n");
        writeText(new File(p2, "status"),
                "Name:\tlegacy32\n"
                + "Pid:\t1002\n"
                + "PPid:\t1\n"
                + "Uid:\t10999\t10999\t10999\t10999\n"
                + "FDSize:\t32\n"
                + "VmSize:\t   90000 kB\n"
                + "RssAnon:\t    3000 kB\n"
                + "RssFile:\t    1000 kB\n"
                + "RssShmem:\t     100 kB\n"
                + "VmSwap:\t     500 kB\n");
        writeElf(new File(p2, "exe"), true);

        OneOSCfmsStub.ProcMemStatData s1 = OneOSCfmsStub.readProcMemStat(procRoot, 1001);
        check(s1 != null, "s1 non-null");
        check("com.example.foo".equals(s1.comm), "comm");
        check(!s1.is32bit, "64bit");
        check(s1.oomScoreAdj == 900, "oom 900");
        check(s1.nrFds == 3, "nrFds 3");
        check(s1.uid == 10234 && s1.pid == 1001 && s1.ppid == 500, "ids");
        check(s1.anon == 12340 && s1.file == 4000 && s1.shmem == 200 && s1.swap == 1024, "rss/swap");
        check(s1.vss == 204800 && s1.pss == 15000 && s1.swapRss == 800, "vss/pss/swappss");

        OneOSCfmsStub.ProcMemStatData s2 = OneOSCfmsStub.readProcMemStat(procRoot, 1002);
        check(s2 != null && s2.is32bit, "32bit");
        check(s2.nrFds == 32, "fdSize fallback");
        check(s2.pss == 4100 && s2.swapRss == 500, "pss fallback");

        List<OneOSCfmsStub.ProcMemStatData> byPids = OneOSCfmsStub.collectProcMemByPids(procRoot, new int[] { 1001, 1001, 9999, -1 });
        check(byPids.size() == 1 && byPids.get(0).pid == 1001, "byPids dedup");

        List<OneOSCfmsStub.ProcMemStatData> byUids = OneOSCfmsStub.collectProcMemByUids(procRoot, new int[] { 10999 });
        check(byUids.size() == 1 && byUids.get(0).pid == 1002, "byUids");

        OneOSCfmsStub.PerfAbi fb = OneOSCfmsStub.resolvePerfAbi();
        check(fb.isReadMemByUids(96), "tx 96 uids");
        check(!fb.isReadMemByUids(95), "tx 95 pids");

        // UrccBridge thermal mitigation & counter helpers (aligned with Exynos heat_cap 45/47 C skin)
        check(!OneOSUrccBridge.isThermalMitigationActive(1, 444), "launch 44.4C cool");
        check(OneOSUrccBridge.isThermalMitigationActive(1, 445), "launch 44.5C hot");
        check(!OneOSUrccBridge.isThermalMitigationActive(2, 434), "anim 43.4C cool");
        check(OneOSUrccBridge.isThermalMitigationActive(2, 435), "anim 43.5C warm");
        check(!OneOSUrccBridge.isThermalMitigationActive(3, 445), "scroll 44.5C ok");
        check(OneOSUrccBridge.isThermalMitigationActive(3, 465), "scroll 46.5C paused");
        check(OneOSUrccBridge.isThermalMitigationActive(4, 445), "direct 44.5C hot");

        check(OneOSUrccBridge.shouldIncrementThermalCounter(1000L, 0L, 300000L), "first increment");
        check(!OneOSUrccBridge.shouldIncrementThermalCounter(100000L, 1000L, 300000L), "cooldown blocks");
        check(OneOSUrccBridge.shouldIncrementThermalCounter(301000L, 1000L, 300000L), "cooldown elapsed");

        check(OneOSUrccBridge.parseThermalCounter(null) == 0, "null");
        check(OneOSUrccBridge.parseThermalCounter("null\n") == 0, "literal null");
        check(OneOSUrccBridge.parseThermalCounter("-3") == 0, "neg");
        check(OneOSUrccBridge.parseThermalCounter(" 14 ") == 14, "valid 14");

        System.out.println("JAVA_PROCMEM_THERMAL_OK");
    }
}
"""
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            cls_dir = d / 'cls'
            cls_dir.mkdir()
            proc_dir = d / 'mock_proc'
            proc_dir.mkdir()
            hp = d / 'TestProcMemAndThermal.java'
            hp.write_text(harness, encoding='utf-8')
            srcs = [
                to_tool_path(CFMS_JAVA, javac),
                to_tool_path(URCC_JAVA, javac),
                to_tool_path(hp, javac),
            ]
            subprocess.run(
                [javac, '-nowarn', '--release', '17', '-cp', to_tool_path(aj, javac), '-d', to_tool_path(cls_dir, javac)] + srcs,
                check=True,
                capture_output=True,
                text=True,
            )
            cp_sep = ';' if java.lower().endswith('.exe') else os.pathsep
            res = subprocess.run(
                [java, '-cp', f'{to_tool_path(cls_dir, java)}{cp_sep}{to_tool_path(aj, java)}', 'TestProcMemAndThermal', to_tool_path(proc_dir, java)],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertIn('JAVA_PROCMEM_THERMAL_OK', res.stdout)


if __name__ == '__main__':
    unittest.main()
