#!/usr/bin/env python3
"""Verify OneOSCfmsStub IPerformance ABI/CPU loading and OneOSUrccBridge GPU state."""
from pathlib import Path
import glob
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PATCHES = ROOT / 'switcher/patches'
ASSETS = ROOT / 'switcher/assets'


def find_android_jar():
    sdk = os.environ.get('ANDROID_HOME') or '/opt/android-sdk'
    jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
    if not jars:
        raise unittest.SkipTest(f'no android.jar under {sdk}')
    return jars[-1]


class TrinityCpuGpuTest(unittest.TestCase):
    def test_java_helpers_and_abi_reflection(self):
        if not shutil.which('javac') or not shutil.which('java'):
            self.skipTest('javac/java not available')
        aj = find_android_jar()

        harness = r"""
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;

public class TestTrinityCpuGpu {
    public static void main(String[] args) throws Exception {
        // 1. Real S24 FE /proc/stat snapshots -> 20%
        String s1 = "cpu  305091 43463 389371 2701268 17422 54530 23985 0 0 0";
        String s2 = "cpu  305122 43463 389395 2701515 17422 54536 23987 0 0 0";
        long[] p1 = OneOSCfmsStub.parseProcStatCpuLine(s1);
        long[] p2 = OneOSCfmsStub.parseProcStatCpuLine(s2);
        if (p1 == null || p2 == null) throw new AssertionError("parse failed");
        int pct = OneOSCfmsStub.computeCpuPercent(p1[0], p1[1], p2[0], p2[1]);
        if (pct != 20) throw new AssertionError("expected 20, got " + pct);
        String formatted = OneOSCfmsStub.formatHiCpuLoading(pct);
        if (!"cur_cpuloading: 20\n".equals(formatted)) {
            throw new AssertionError("unexpected format: " + formatted);
        }

        // Verify PhoneManager SuperComputingForVViewModel.getCPUPercentage parser
        String[] pmParts = formatted.split("cur_cpuloading:");
        String pmNum = pmParts[1].trim().split("[^0-9]")[0];
        if (Float.parseFloat(pmNum) != 20.0f) throw new AssertionError("pm parser: " + pmNum);

        // Verify oplus-wifi-service OwmBaseUtils.getValueFromProcContent parser
        String[] owmParts = formatted.trim().split("\\s+");
        if (Integer.parseInt(owmParts[1].trim()) != 20) throw new AssertionError("owm parser: " + owmParts[1]);

        // Edge cases for /proc/stat parser & compute
        if (OneOSCfmsStub.parseProcStatCpuLine(null) != null) throw new AssertionError("null line");
        if (OneOSCfmsStub.parseProcStatCpuLine("cpu 1 2 3") != null) throw new AssertionError("short line");
        if (OneOSCfmsStub.parseProcStatCpuLine("cpu0 1 2 3 4") != null) throw new AssertionError("cpu0 line");
        if (OneOSCfmsStub.parseProcStatCpuLine("cpu a 2 3 4") != null) throw new AssertionError("non-num");
        if (OneOSCfmsStub.computeCpuPercent(100, 50, 100, 50) != -1) throw new AssertionError("zero delta");
        if (OneOSCfmsStub.computeCpuPercent(100, 100, 200, 50) != 100) throw new AssertionError("clamp 100");
        if (OneOSCfmsStub.computeCpuPercent(100, 50, 200, 160) != 0) throw new AssertionError("clamp 0");

        // 2. Static ColorOS 17 V5 fallback ABI (no vendor.oplus.hardware.performance in classpath)
        OneOSCfmsStub.PerfAbi fb = OneOSCfmsStub.resolvePerfAbi();
        if (fb.version != 5) throw new AssertionError("fb version " + fb.version);
        if (!"ae5dbae1f1d35dcb2c795c46ea9d9950f813e739".equals(fb.hash)) throw new AssertionError("fb hash " + fb.hash);
        if (fb.kindFor(36) != OneOSCfmsStub.RET_HI_CPU_LOADING) throw new AssertionError("tx 36");
        if (fb.kindFor(34) != OneOSCfmsStub.RET_PROC_REQ_HAL) throw new AssertionError("tx 34");
        for (int c = 37; c <= 46; c++) {
            if (fb.kindFor(c) != OneOSCfmsStub.RET_PROC_REQ_HAL) throw new AssertionError("tx " + c);
        }
        if (fb.kindFor(95) != OneOSCfmsStub.RET_PROC_MEM_STAT || fb.kindFor(96) != OneOSCfmsStub.RET_PROC_MEM_STAT) {
            throw new AssertionError("tx 95/96");
        }
        if (fb.kindFor(101) != OneOSCfmsStub.RET_OSVELTE_VER) throw new AssertionError("tx 101");
        if (fb.kindFor(171) != OneOSCfmsStub.RET_NULL_OBJ) throw new AssertionError("tx 171");
        if (fb.kindFor(24) != OneOSCfmsStub.RET_LONG || fb.kindFor(26) != OneOSCfmsStub.RET_LONG) {
            throw new AssertionError("tx 24/26");
        }
        if (fb.kindFor(115) != OneOSCfmsStub.RET_STRING) throw new AssertionError("tx 115");
        if (fb.kindFor(5) != OneOSCfmsStub.RET_VOID || fb.kindFor(148) != OneOSCfmsStub.RET_VOID) {
            throw new AssertionError("tx void");
        }
        if (fb.kindFor(1) != OneOSCfmsStub.RET_INT) throw new AssertionError("tx 1");

        // 3. Synthetic V5 & V4 reflection via custom URLClassLoaders
        File v5Dir = new File(args[0]);
        File v4Dir = new File(args[1]);
        try (URLClassLoader v5cl = new URLClassLoader(new URL[] { v5Dir.toURI().toURL() }, OneOSCfmsStub.class.getClassLoader());
             URLClassLoader v4cl = new URLClassLoader(new URL[] { v4Dir.toURI().toURL() }, OneOSCfmsStub.class.getClassLoader())) {
            OneOSCfmsStub.PerfAbi a5 = OneOSCfmsStub.resolvePerfAbi(v5cl);
            if (a5.version != 5 || !"v5-hash".equals(a5.hash)) throw new AssertionError("v5 header");
            if (a5.kindFor(36) != OneOSCfmsStub.RET_HI_CPU_LOADING) throw new AssertionError("v5 36");
            if (a5.kindFor(34) != OneOSCfmsStub.RET_PROC_REQ_HAL) throw new AssertionError("v5 34");
            if (a5.kindFor(95) != OneOSCfmsStub.RET_PROC_MEM_STAT) throw new AssertionError("v5 95");
            if (a5.kindFor(101) != OneOSCfmsStub.RET_OSVELTE_VER) throw new AssertionError("v5 101");
            if (a5.kindFor(171) != OneOSCfmsStub.RET_NULL_OBJ) throw new AssertionError("v5 171");
            if (a5.kindFor(24) != OneOSCfmsStub.RET_LONG) throw new AssertionError("v5 24");
            if (a5.kindFor(115) != OneOSCfmsStub.RET_STRING) throw new AssertionError("v5 115");
            if (a5.kindFor(148) != OneOSCfmsStub.RET_VOID) throw new AssertionError("v5 148");
            if (a5.kindFor(1) != OneOSCfmsStub.RET_INT) throw new AssertionError("v5 1");

            OneOSCfmsStub.PerfAbi a4 = OneOSCfmsStub.resolvePerfAbi(v4cl);
            if (a4.version != 4 || !"v4-hash".equals(a4.hash)) throw new AssertionError("v4 header");
            if (a4.kindFor(35) != OneOSCfmsStub.RET_HI_CPU_LOADING) throw new AssertionError("v4 35");
        }

        // 4. OneOSUrccBridge GPU busy parser & UAH constants
        if (OneOSUrccBridge.UAH_RES_GPU_BUSY_PERCENTAGE != 0x01020220) throw new AssertionError("gpu busy id");
        if (OneOSUrccBridge.UAH_RES_GPU_MEASURE_LOADING != 0x01020240) throw new AssertionError("gpu measure id");
        if (OneOSUrccBridge.parseGpuBusyText("3\n") != 3) throw new AssertionError("gpu 3");
        if (OneOSUrccBridge.parseGpuBusyText(" 12 %\n") != 12) throw new AssertionError("gpu 12");
        if (OneOSUrccBridge.parseGpuBusyText("0") != 0) throw new AssertionError("gpu 0");
        if (OneOSUrccBridge.parseGpuBusyText("100%") != 100) throw new AssertionError("gpu 100");
        if (OneOSUrccBridge.parseGpuBusyText("145") != 100) throw new AssertionError("gpu clamp");
        if (OneOSUrccBridge.parseGpuBusyText("") != -1) throw new AssertionError("gpu empty");
        if (OneOSUrccBridge.parseGpuBusyText(null) != -1) throw new AssertionError("gpu null");
        if (OneOSUrccBridge.parseGpuBusyText("busy") != -1) throw new AssertionError("gpu non-num");

        // 5. ICharger getChgConfig(type=2) wattage and URCC PM/feature state reply helpers
        if (!"0".equals(OneOSUrccBridge.handleChargerGetChgConfig(2, "", 2, 2350, 4700, OneOSUrccBridge.SamsungChargeInfo.NONE))) {
            throw new AssertionError("charger type 2 none");
        }
        if (!"25".equals(OneOSUrccBridge.handleChargerGetChgConfig(2, "", 2, 2350, 4700, new OneOSUrccBridge.SamsungChargeInfo(2, 25, 25, 1, 1, 25, 1)))) {
            throw new AssertionError("charger type 2 25W");
        }
        if (OneOSUrccBridge.URCC_PARCEL_TYPE_GET_PM_STATUS != 13) throw new AssertionError("pm parcelType");
        if (OneOSUrccBridge.URCC_PARCEL_TYPE_GET_FEATURE_STATUS != 17) throw new AssertionError("feature parcelType");
        if (!"0".equals(OneOSUrccBridge.resolveStateReplyValue(13, 2, 0, -1))) throw new AssertionError("pm 2 inactive");
        if (!"1".equals(OneOSUrccBridge.resolveStateReplyValue(13, 2, 2, -1))) throw new AssertionError("pm 2 active");
        if (!"1".equals(OneOSUrccBridge.resolveStateReplyValue(13, 4, 4, -1))) throw new AssertionError("pm 4 active");
        if (!"0".equals(OneOSUrccBridge.resolveStateReplyValue(17, 1, 0, -1))) throw new AssertionError("feature status");
        if (!"17".equals(OneOSUrccBridge.resolveStateReplyValue(0, OneOSUrccBridge.UAH_RES_GPU_BUSY_PERCENTAGE, 0, 17))) {
            throw new AssertionError("gpu busy reply");
        }
        if (OneOSUrccBridge.resolveStateReplyValue(0, OneOSUrccBridge.UAH_RES_GPU_BUSY_PERCENTAGE, 0, -1) != null) {
            throw new AssertionError("gpu busy unavailable");
        }
        if (OneOSUrccBridge.resolveStateReplyValue(0, 0x12345678, 0, 17) != null) {
            throw new AssertionError("unknown resId");
        }

        System.out.println("ALL_JAVA_CHECKS_OK");
    }
}
"""

        v5_java = r"""
package vendor.oplus.hardware.performance;
class ProcReqHal {}
class ProcMemStatRet {}
class OsvelteVersionRet {}
class TaskWakeInfo {}
public interface IPerformance {
    int VERSION = 5;
    String HASH = "v5-hash";
    int addAcmDirName(String s);
    long getAcmDirFlag(String s);
    ProcReqHal getHIAllocWait();
    String getHICpuLoading();
    ProcMemStatRet readMemoryByPids(int[] pids);
    OsvelteVersionRet readOsvelteVersion();
    String readVersion();
    void writeSchedInfoThreshold();
    TaskWakeInfo getWakeThreadsAffinityOrdered();
    abstract class Stub {
        static final int TRANSACTION_addAcmDirName = 1;
        static final int TRANSACTION_getAcmDirFlag = 24;
        static final int TRANSACTION_getHIAllocWait = 34;
        static final int TRANSACTION_getHICpuLoading = 36;
        static final int TRANSACTION_readMemoryByPids = 95;
        static final int TRANSACTION_readOsvelteVersion = 101;
        static final int TRANSACTION_readVersion = 115;
        static final int TRANSACTION_writeSchedInfoThreshold = 148;
        static final int TRANSACTION_getWakeThreadsAffinityOrdered = 171;
    }
}
"""

        v4_java = r"""
package vendor.oplus.hardware.performance;
public interface IPerformance {
    int VERSION = 4;
    String HASH = "v4-hash";
    String getHICpuLoading();
    abstract class Stub {
        static final int TRANSACTION_getHICpuLoading = 35;
    }
}
"""

        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            main_cls = d / 'main_cls'
            v5_src = d / 'v5_src/vendor/oplus/hardware/performance'
            v4_src = d / 'v4_src/vendor/oplus/hardware/performance'
            v5_cls = d / 'v5_cls'
            v4_cls = d / 'v4_cls'
            for p in (main_cls, v5_src, v4_src, v5_cls, v4_cls):
                p.mkdir(parents=True)

            (v5_src / 'IPerformance.java').write_text(v5_java, encoding='utf-8')
            (v4_src / 'IPerformance.java').write_text(v4_java, encoding='utf-8')
            subprocess.run(['javac', '-nowarn', '--release', '17', '-d', str(v5_cls), str(v5_src / 'IPerformance.java')], check=True)
            subprocess.run(['javac', '-nowarn', '--release', '17', '-d', str(v4_cls), str(v4_src / 'IPerformance.java')], check=True)

            (d / 'TestTrinityCpuGpu.java').write_text(harness, encoding='utf-8')
            subprocess.run([
                'javac', '-nowarn', '--release', '17', '-cp', aj, '-d', str(main_cls),
                str(PATCHES / 'OneOSCfmsStub.java'),
                str(PATCHES / 'OneOSUrccBridge.java'),
                str(d / 'TestTrinityCpuGpu.java'),
            ], check=True)

            res = subprocess.run([
                'java', '-cp', f'{main_cls}{os.pathsep}{aj}', 'TestTrinityCpuGpu', str(v5_cls), str(v4_cls)
            ], capture_output=True, text=True)
            self.assertEqual(0, res.returncode, res.stdout + '\n' + res.stderr)
            self.assertIn('ALL_JAVA_CHECKS_OK', res.stdout)

    def test_python_parser_cross_check_on_s24fe_sample(self):
        # Directly cross-check PhoneManager Kotlin regex & OwmBaseUtils whitespace split on format
        formatted = 'cur_cpuloading: 20\n'
        pm_val = re.split(r'[^0-9]', formatted.split('cur_cpuloading:')[1].strip())[0]
        self.assertEqual(20.0, float(pm_val))
        owm_val = formatted.strip().split()[1].strip()
        self.assertEqual(20, int(owm_val))

    def test_dex_contains_expected_strings(self):
        dex_bytes = (ASSETS / 'OneOSEdmStub.dex').read_bytes()
        for needle in (
            b'cur_cpuloading:',
            b'/proc/stat',
            b'/sys/kernel/gpu/gpu_busy',
            b'gpu_busy_percentage',
            b'getHICpuLoading',
        ):
            self.assertIn(needle, dex_bytes, f'missing {needle!r} in OneOSEdmStub.dex')


if __name__ == '__main__':
    unittest.main()
