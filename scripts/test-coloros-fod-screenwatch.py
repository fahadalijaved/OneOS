#!/usr/bin/env python3
"""Regression tests for Milestone M4: OneOSScreenWatch SYNTH_SLOT 9 handoff, OneOSEdmStub.dex, and oneos_switch.sh."""

import glob
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]
SCREENWATCH_JAVA = ROOT / "switcher" / "patches" / "OneOSScreenWatch.java"
EDMSTUB_JAVA = ROOT / "switcher" / "patches" / "OneOSEdmStub.java"
FPTOUCH_JAVA = ROOT / "switcher" / "patches" / "OneOSFpTouch.java"
EDM_DEX = ROOT / "switcher" / "assets" / "OneOSEdmStub.dex"
SWITCH_SH = ROOT / "switcher" / "assets" / "oneos_switch.sh"
CHECK_DEX = ROOT / "scripts" / "check-dex.py"

M4_TEXT_FILES = [
    SCREENWATCH_JAVA,
    FPTOUCH_JAVA,
    ROOT / "scripts" / "coloros-services-fod-wake-patch.py",
    SWITCH_SH,
    ROOT / "scripts" / "test-coloros-services-fod-wake-patch.py",
    ROOT / "scripts" / "test-coloros-fod-screenwatch.py",
]


def _find_android_jar() -> Path | None:
    sdk = os.environ.get("ANDROID_HOME", "/opt/android-sdk")
    matches = sorted(glob.glob(os.path.join(sdk, "platforms", "*", "android.jar")))
    return Path(matches[-1]) if matches else None


def _find_dexdump() -> Path | None:
    sdk = os.environ.get("ANDROID_HOME", "/opt/android-sdk")
    matches = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump*")))
    return Path(matches[-1]) if matches else None


HARNESS_JAVA = r"""
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class FodScreenWatchHarness {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static byte[] ev(int type, int code, int val) {
        byte[] b = new byte[24];
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(16, (short) type);
        bb.putShort(18, (short) code);
        bb.putInt(20, val);
        return b;
    }

    private static void feed(OneOSScreenWatch.EvdevSlotTracker tr, int type, int code, int val) {
        tr.feedPacket(ev(type, code, val), 0);
    }

    private static OneOSScreenWatch.EvdevSlotTracker.SynResult syn(
            OneOSScreenWatch.EvdevSlotTracker tr) {
        return tr.feedPacket(ev(0, 0, 0), 0);
    }

    public static void main(String[] args) throws Exception {
        // 1. Verify buildSynthDownPacket restores ABS_MT_SLOT 0 before EV_SYN
        byte[] pkt = OneOSScreenWatch.buildSynthDownPacket(65001, 2049, 3647);
        check(pkt.length == 24 * 6, "expected 6 input_event structs (144B), got " + pkt.length);
        ByteBuffer bb = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        int[][] expected = {
            {3, 0x2f, 9},
            {3, 0x39, 65001},
            {3, 0x35, 2049},
            {3, 0x36, 3647},
            {3, 0x2f, 0},
            {0, 0, 0},
        };
        for (int i = 0; i < expected.length; i++) {
            int off = i * 24;
            int t = bb.getShort(off + 16) & 0xffff;
            int c = bb.getShort(off + 18) & 0xffff;
            int v = bb.getInt(off + 20);
            check(t == expected[i][0] && c == expected[i][1] && v == expected[i][2],
                "pkt[" + i + "] mismatch: " + t + "," + c + "," + v);
        }

        // 2. EvdevSlotTracker ignores slot 9 and tracks real slot 0..8
        float sx = 1080.0f / 4096.0f;
        float sy = 2340.0f / 4096.0f;
        OneOSScreenWatch.EvdevSlotTracker tr = new OneOSScreenWatch.EvdevSlotTracker(sx, sy, 540, 2083, 113);
        feed(tr, 3, 0x2f, 9);
        feed(tr, 3, 0x39, 65001);
        feed(tr, 3, 0x35, 2049);
        feed(tr, 3, 0x36, 3647);
        OneOSScreenWatch.EvdevSlotTracker.SynResult r0 = syn(tr);
        check(r0 != null && r0.realCount == 0 && r0.inFodCount == 0 && !r0.movedOutOfFod,
            "slot 9 must be ignored as real touch");

        // 3. Premature-awake hold + real touch bounce (18 ms) + real lift (60 ms debounce)
        OneOSScreenWatch.SynthFodState st = new OneOSScreenWatch.SynthFodState();
        st.onSynthDown(1000L);
        check(st.evaluateReleaseReason(true, true, false, 1030L) == null,
            "must NOT release at premature isInteractive=true while panelDark=true");
        check(st.evaluateReleaseReason(true, false, false, 1220L) == null,
            "must NOT release immediately when panel turns on");
        check(st.evaluateReleaseReason(true, false, false, 1800L) == null,
            "must stay down within 800 ms panel-on grace");

        // Real slot 0 lands in FOD at t=1250
        feed(tr, 3, 0x2f, 0);
        feed(tr, 3, 0x39, 42);
        feed(tr, 3, 0x35, 2049);
        feed(tr, 3, 0x36, 3647);
        OneOSScreenWatch.EvdevSlotTracker.SynResult r1 = syn(tr);
        check(r1.realCount == 1 && r1.inFodCount == 1 && !r1.movedOutOfFod, "slot 0 in FOD");
        st.onSynReport(r1, true, false, 1250L);
        check(st.isRealFodSeen() && st.isRealFodActive(), "real FOD seen/active");

        // Brief 18 ms TSP 1,0->2,1 slot reset bounce at t=1300..1318
        feed(tr, 3, 0x39, -1);
        st.onSynReport(syn(tr), true, false, 1300L);
        check(st.evaluateReleaseReason(true, false, false, 1318L) == null,
            "18 ms bounce must be debounced");
        feed(tr, 3, 0x39, 43);
        feed(tr, 3, 0x35, 2050);
        feed(tr, 3, 0x36, 3648);
        st.onSynReport(syn(tr), true, false, 1320L);
        check(st.evaluateReleaseReason(true, false, false, 1500L) == null,
            "recovered real touch must keep synth slot 9 down");

        // Sustained real lift at t=1600 -> releases at t=1660 (60 ms)
        feed(tr, 3, 0x39, -1);
        st.onSynReport(syn(tr), true, false, 1600L);
        check(st.evaluateReleaseReason(true, false, false, 1659L) == null, "59 ms < 60 ms");
        check("real-lift".equals(st.evaluateReleaseReason(true, false, false, 1660L)),
            "expected real-lift at 60 ms");

        // 4. Real drag outside FOD -> real-move-out
        tr.reset();
        st.onSynthDown(2000L);
        feed(tr, 3, 0x2f, 0);
        feed(tr, 3, 0x39, 50);
        feed(tr, 3, 0x35, 2049);
        feed(tr, 3, 0x36, 3647);
        st.onSynReport(syn(tr), true, false, 2200L);
        feed(tr, 3, 0x35, 2049);
        feed(tr, 3, 0x36, 1500);  // far above FOD
        st.onSynReport(syn(tr), true, false, 2250L);
        check("real-move-out".equals(st.evaluateReleaseReason(true, false, false, 2250L)),
            "expected real-move-out");

        // 5. GESTURE=16/17 + panel-on-grace (800 ms) + timeout (3000 ms) + justSlept
        st.onSynthDown(3000L);
        check(st.shouldReleaseOnGesture("16", false, true, false), "LPWG GESTURE=16 releases");
        check(st.shouldReleaseOnGesture("17", false, true, false), "LPWG GESTURE=17 releases");
        check(!st.shouldReleaseOnGesture("16", true, false, true),
            "GESTURE=16 during awake+panelDark transition ignored");
        check(st.evaluateReleaseReason(true, false, false, 3200L) == null, "panelOnAt=3200");
        check(st.evaluateReleaseReason(true, false, false, 3999L) == null, "before 800 ms grace");
        check("panel-on-grace".equals(st.evaluateReleaseReason(true, false, false, 4000L)),
            "expected panel-on-grace at +800 ms");

        // Stuck dark panel timeout at 3000 ms (both awake and asleep)
        st.onSynthDown(5000L);
        check(st.evaluateReleaseReason(true, true, false, 7999L) == null, "awake dark < 3000 ms");
        check("timeout".equals(st.evaluateReleaseReason(true, true, false, 8000L)),
            "awake timeout at 3000 ms");
        st.onSynthDown(9000L);
        check("timeout".equals(st.evaluateReleaseReason(false, false, false, 12000L)),
            "asleep timeout at 3000 ms");
        check("slept".equals(st.evaluateReleaseReason(false, false, true, 9500L)),
            "justSlept resets synth slot");

        // 6. OneOSScreenWatch releaseSynthFod generation-guard behavior
        java.io.File devFile = java.io.File.createTempFile("oneos_sw_gen_", ".bin");
        devFile.deleteOnExit();
        java.lang.reflect.Constructor<OneOSScreenWatch> ctor = OneOSScreenWatch.class.getDeclaredConstructor(
            String.class, float.class, float.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class);
        ctor.setAccessible(true);
        OneOSScreenWatch sw = ctor.newInstance(devFile.getAbsolutePath(), sx, sy, 1080, 2340, 540, 2083, 113, 2049, 3647);
        java.lang.reflect.Field fSynthDown = OneOSScreenWatch.class.getDeclaredField("sSynthDown");
        java.lang.reflect.Field fSynthGen = OneOSScreenWatch.class.getDeclaredField("sSynthGen");
        java.lang.reflect.Field fSynthState = OneOSScreenWatch.class.getDeclaredField("sSynthState");
        fSynthDown.setAccessible(true);
        fSynthGen.setAccessible(true);
        fSynthState.setAccessible(true);
        fSynthDown.setBoolean(null, true);
        fSynthGen.setInt(null, 2);
        ((OneOSScreenWatch.SynthFodState) fSynthState.get(null)).onSynthDown(1000L);

        check(!sw.releaseSynthFod("stale-watch", 1), "stale expectedGen=1 must NOT release sSynthGen=2");
        check(fSynthDown.getBoolean(null), "sSynthDown must remain true after stale release");
        check(fSynthGen.getInt(null) == 2, "sSynthGen must remain 2 after stale release");
        check(devFile.length() == 0L, "devFile must remain empty after stale release");

        check(sw.releaseSynthFod("real-lift", 2), "matching expectedGen=2 must release");
        check(!fSynthDown.getBoolean(null), "sSynthDown must be false after matching release");
        check(fSynthGen.getInt(null) == 3, "sSynthGen must increment to 3 on release");
        check(devFile.length() == 24L * 4L, "expected 96-byte synth-up packet, got " + devFile.length());
        fSynthGen.setInt(null, 0);

        // 7. Fast DT2W trigger gating (interactive, call, debounce)
        check(OneOSScreenWatch.shouldTriggerFastWake(false, false, 1000L, 0L), "first wake allowed");
        check(!OneOSScreenWatch.shouldTriggerFastWake(true, false, 1000L, 0L), "interactive blocked");
        check(!OneOSScreenWatch.shouldTriggerFastWake(false, true, 1000L, 0L), "in-call blocked");
        check(!OneOSScreenWatch.shouldTriggerFastWake(false, false, 1349L, 1000L), "debounce <350ms blocked");
        check(OneOSScreenWatch.shouldTriggerFastWake(false, false, 1350L, 1000L), "debounce >=350ms allowed");

        System.out.println("HARNESS_OK");
    }
}
"""

FP_STUBS_AND_HARNESS = {
    "android/os/SystemClock.java": """package android.os;
public final class SystemClock {
    private static final long BASE = System.nanoTime() / 1_000_000L;
    public static long uptimeMillis() {
        return Math.max(1L, (System.nanoTime() / 1_000_000L) - BASE + 1000L);
    }
    public static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
""",
    "android/util/Log.java": """package android.util;
public final class Log {
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int w(String tag, String msg, Throwable tr) { return 0; }
}
""",
    "android/os/IBinder.java": """package android.os;
public interface IBinder {
    boolean transact(int code, Parcel data, Parcel reply, int flags);
}
""",
    "android/os/Parcel.java": """package android.os;
public final class Parcel {
    public static Parcel obtain() { return new Parcel(); }
    public void writeInterfaceToken(String interfaceName) {}
    public void recycle() {}
}
""",
    "android/hardware/biometrics/fingerprint/PointerContext.java": """package android.hardware.biometrics.fingerprint;
public class PointerContext {
    public int pointerId;
    public float x;
    public float y;
    public float minor;
    public float major;
    public long time;
}
""",
    "com/android/server/biometrics/sensors/fingerprint/Udfps.java": """package com.android.server.biometrics.sensors.fingerprint;
public interface Udfps {}
""",
    "com/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch.java": """package com.android.server.biometrics.sensors.fingerprint.aidl;
public final class OneOSSehTouch {
    public static volatile int upCalls = 0;
    public static void up() { upCalls++; }
}
""",
    "com/android/server/biometrics/sensors/fingerprint/aidl/FpTouchHarness.java": """package com.android.server.biometrics.sensors.fingerprint.aidl;

import android.hardware.biometrics.fingerprint.PointerContext;
import com.android.server.biometrics.sensors.fingerprint.Udfps;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class FpTouchHarness {
    public static final class FakeUdfpsClient implements Udfps {
        public long getRequestId() { return 77L; }
    }
    public static final class FakeScheduler {
        public volatile Object currentClient;
        public Object getCurrentClient() { return currentClient; }
    }
    public static final class FakeSensor {
        public final FakeScheduler scheduler = new FakeScheduler();
        public FakeScheduler getScheduler() { return scheduler; }
    }
    public static final class FakeSensors {
        public final FakeSensor sensor = new FakeSensor();
        public int size() { return 1; }
        public int keyAt(int i) { return 0; }
        public Object valueAt(int i) { return sensor; }
    }
    public static final class FakeExt {
        public volatile int downCount = 0;
        public volatile int upCount = 0;
        public void dispatchTouchDown() { downCount++; }
        public void dispatchTouchUp() { upCount++; }
    }
    public static final class FakeProvider {
        public final FakeSensors mFingerprintSensors = new FakeSensors();
        public static FakeExt mFingerprintProviderExt = new FakeExt();
        public volatile int pointerDownCount = 0;
        public volatile int pointerUpCount = 0;
        public void onPointerDown(long reqId, int sensorId, PointerContext pc) { pointerDownCount++; }
        public void onPointerUp(long reqId, int sensorId, PointerContext pc) { pointerUpCount++; }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void syn(Method ev, OneOSFpTouch fp, int slot, int tid, int x, int y) throws Exception {
        if (slot >= 0) {
            ev.invoke(fp, 3, 0x2f, slot);
            if (tid != Integer.MIN_VALUE) ev.invoke(fp, 3, 0x39, tid);
            if (x >= 0) ev.invoke(fp, 3, 0x35, x);
            if (y >= 0) ev.invoke(fp, 3, 0x36, y);
        }
        ev.invoke(fp, 0, 0, 0);
    }

    private static void waitUntilNotDown(Field fDown, Field fHold, Field fKeeper, OneOSFpTouch fp, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!fDown.getBoolean(fp) && !fHold.getBoolean(fp) && fKeeper.get(fp) == null) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Timed out waiting for !mDown && !mHold && mKeeper==null (mDown="
            + fDown.getBoolean(fp) + ", mHold=" + fHold.getBoolean(fp) + ")");
    }

    private static void waitUntilNotHold(Field fHold, Field fKeeper, OneOSFpTouch fp, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!fHold.getBoolean(fp) && fKeeper.get(fp) == null) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Timed out waiting for !mHold && mKeeper==null");
    }

    public static void main(String[] args) throws Exception {
        FakeProvider provider = new FakeProvider();
        FakeExt ext = FakeProvider.mFingerprintProviderExt;
        FakeScheduler sched = provider.mFingerprintSensors.sensor.scheduler;
        FakeUdfpsClient client = new FakeUdfpsClient();

        float sx = 1080.0f / 4096.0f;
        float sy = 2340.0f / 4096.0f;
        Constructor<OneOSFpTouch> ctor = OneOSFpTouch.class.getDeclaredConstructor(
            Object.class, String.class, float.class, float.class, int.class, int.class, int.class);
        ctor.setAccessible(true);
        OneOSFpTouch fp = ctor.newInstance(provider, "/dev/null", sx, sy, 540, 2083, 113);

        Method ev = OneOSFpTouch.class.getDeclaredMethod("event", int.class, int.class, int.class);
        ev.setAccessible(true);
        Field fDown = OneOSFpTouch.class.getDeclaredField("mDown");
        Field fHold = OneOSFpTouch.class.getDeclaredField("mHold");
        Field fDownSlot = OneOSFpTouch.class.getDeclaredField("mDownSlot");
        Field fLiftAt = OneOSFpTouch.class.getDeclaredField("mLiftAt");
        Field fKeeper = OneOSFpTouch.class.getDeclaredField("mKeeper");
        fDown.setAccessible(true);
        fHold.setAccessible(true);
        fDownSlot.setAccessible(true);
        fLiftAt.setAccessible(true);
        fKeeper.setAccessible(true);

        // 1. SYNTH_SLOT 9 -> slot 0 handoff + <=50 ms TSP bounce + genuine lift
        sched.currentClient = client;
        syn(ev, fp, 9, 65001, 2049, 3647);
        check(provider.pointerDownCount == 1 && ext.downCount == 1, "initial synth 9 down failed");
        check(fDown.getBoolean(fp) && fHold.getBoolean(fp) && fDownSlot.getInt(fp) == 9, "expected mDownSlot=9");

        ev.invoke(fp, 3, 0x2f, 9);
        ev.invoke(fp, 3, 0x39, -1);
        ev.invoke(fp, 3, 0x2f, 0);
        ev.invoke(fp, 3, 0x39, 100);
        ev.invoke(fp, 3, 0x35, 2049);
        ev.invoke(fp, 3, 0x36, 3647);
        ev.invoke(fp, 0, 0, 0);
        check(provider.pointerDownCount == 1 && provider.pointerUpCount == 0, "handoff must not duplicate or lift");
        check(fDown.getBoolean(fp) && fDownSlot.getInt(fp) == 0, "expected handoff to slot 0");

        // <=50 ms TSP slot reset bounce
        syn(ev, fp, 0, -1, -1, -1);
        Thread.sleep(20);
        syn(ev, fp, 0, 101, 2049, 3647);
        Thread.sleep(80);
        check(provider.pointerUpCount == 0 && fDown.getBoolean(fp), "brief bounce must be debounced");

        // Genuine lift
        syn(ev, fp, 0, -1, -1, -1);
        waitUntilNotDown(fDown, fHold, fKeeper, fp, 1000L);
        check(provider.pointerUpCount == 1 && ext.upCount == 1, "genuine lift failed");

        // 2. scanning() 10 x 20 ms wake retry
        sched.currentClient = null;
        Thread starter = new Thread(() -> {
            try { Thread.sleep(60); } catch (InterruptedException ignored) {}
            sched.currentClient = client;
        });
        starter.start();
        syn(ev, fp, 0, 102, 2049, 3647);
        starter.join(1000L);
        check(provider.pointerDownCount == 2 && ext.downCount == 2 && fDown.getBoolean(fp),
            "scanning() 10x20ms wake retry failed");
        syn(ev, fp, 0, -1, -1, -1);
        waitUntilNotDown(fDown, fHold, fKeeper, fp, 1000L);
        check(provider.pointerUpCount == 2 && ext.upCount == 2, "retry lift failed");

        // 3. Normal unlock lifecycle: touch -> match (scanning()=false) -> keep() exits -> resting finger
        // does NOT re-trigger -> finger lifts -> mDown becomes false -> second touch re-triggers!
        sched.currentClient = client;
        syn(ev, fp, 0, 200, 2049, 3647);
        check(provider.pointerDownCount == 3 && ext.downCount == 3 && fDown.getBoolean(fp) && fHold.getBoolean(fp),
            "unlock touch failed");
        sched.currentClient = null;  // biometric match while finger still resting
        waitUntilNotHold(fHold, fKeeper, fp, 1000L);
        check(fDown.getBoolean(fp), "mDown should stay true while finger rests after unlock");

        // Resting finger moves slightly on unlocked screen: must NOT re-trigger
        syn(ev, fp, 0, 200, 2050, 3648);
        check(fDown.getBoolean(fp) && ext.downCount == 3 && provider.pointerDownCount == 3,
            "resting finger must not re-trigger");

        // Now finger lifts: event() must immediately clear mDown and clean up without dead keeper
        syn(ev, fp, 0, -1, -1, -1);
        check(!fDown.getBoolean(fp) && !fHold.getBoolean(fp) && fLiftAt.getLong(fp) == 0L,
            "lift after !scanning() must immediately clear mDown");
        check(ext.upCount == 3 && OneOSSehTouch.upCalls >= 1, "post-unlock lift must release oplusTouch & OneOSSehTouch");

        // Second lock-screen touch: must call hold(true) and onPointerDown again!
        sched.currentClient = client;
        syn(ev, fp, 0, 201, 2049, 3647);
        check(provider.pointerDownCount == 4 && ext.downCount == 4 && fDown.getBoolean(fp) && fHold.getBoolean(fp),
            "second lock-screen touch failed after unlock");
        syn(ev, fp, 0, -1, -1, -1);
        waitUntilNotDown(fDown, fHold, fKeeper, fp, 1000L);
        check(provider.pointerUpCount == 3 && ext.upCount == 4, "second touch lift failed");

        System.out.println("FPTOUCH_HARNESS_OK");
    }
}
"""
}


class ColorOSFodScreenWatchTest(unittest.TestCase):
    def test_strict_lf_line_endings_on_m4_files(self):
        for path in M4_TEXT_FILES:
            raw = path.read_bytes()
            self.assertNotIn(b"\r", raw, f"CR byte found in {path}")

    def test_oneos_edm_stub_multi_and_dex_compatibility(self):
        sw_src = SCREENWATCH_JAVA.read_text(encoding="utf-8")
        edm_src = EDMSTUB_JAVA.read_text(encoding="utf-8")
        self.assertIn("OneOSScreenWatch.main(new String[]", edm_src)
        self.assertIn("swThread.setDaemon(true);", edm_src)
        self.assertIn("sSynthState.reset();", sw_src)
        self.assertNotIn("System.exit(", sw_src)
        self.assertNotIn("Looper.prepareMainLooper(", sw_src)

        dex_bytes = EDM_DEX.read_bytes()
        self.assertIn(b"LOneOSScreenWatch;", dex_bytes)
        self.assertIn(b"LOneOSScreenWatch$SynthFodState;", dex_bytes)
        self.assertIn(b"LOneOSScreenWatch$EvdevSlotTracker;", dex_bytes)
        self.assertIn(b"/data/oneos_dt2w_trigger", dex_bytes)
        self.assertIn(b"shouldTriggerFastWake", dex_bytes)

    def test_oneos_edm_stub_dex_check_dex(self):
        dexdump = _find_dexdump()
        if dexdump is None:
            self.skipTest("dexdump not available under ANDROID_HOME")
        with tempfile.TemporaryDirectory() as td:
            wrap = Path(td) / "edm_wrap.jar"
            with zipfile.ZipFile(wrap, "w") as zf:
                zf.write(EDM_DEX, "classes.dex")
            res = subprocess.run(
                [sys.executable, str(CHECK_DEX), str(wrap)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(res.returncode, 0, res.stdout + res.stderr)

    def test_screenwatch_synth_fod_state_machine_and_fptouch_compile(self):
        aj = _find_android_jar()
        javac = shutil.which("javac")
        java = shutil.which("java")
        if aj is None or javac is None or java is None:
            self.skipTest("JDK / Android SDK not installed in this environment")

        with tempfile.TemporaryDirectory() as td:
            tdir = Path(td)
            classes = tdir / "classes"
            classes.mkdir()
            harness = tdir / "FodScreenWatchHarness.java"
            harness.write_text(HARNESS_JAVA, encoding="utf-8", newline="\n")

            cp_compile = subprocess.run(
                [
                    javac,
                    "-nowarn",
                    "--release",
                    "17",
                    "-classpath",
                    str(aj),
                    "-d",
                    str(classes),
                    *[
                        str(p)
                        for p in (
                            ROOT / "switcher" / "patches" / "OneOSEdmStub.java",
                            SCREENWATCH_JAVA,
                            ROOT / "switcher" / "patches" / "OneOSCameraWorker.java",
                            ROOT / "switcher" / "patches" / "OneOSSoundFx.java",
                            ROOT / "switcher" / "patches" / "OneOSAudioParam.java",
                            ROOT / "switcher" / "patches" / "OneOSNtColor.java",
                            ROOT / "switcher" / "patches" / "OneOSCfmsStub.java",
                            ROOT / "switcher" / "patches" / "OneOSUrccBridge.java",
                            ROOT / "switcher" / "patches" / "OneOSAppFeatureSeed.java",
                            ROOT / "switcher" / "patches" / "OneOSWifiQrWatch.java",
                            ROOT / "switcher" / "patches" / "OneOSAppDataWatch.java",
                            ROOT / "switcher" / "patches" / "OneOSTspOpt.java",
                            FPTOUCH_JAVA,
                            harness,
                        )
                        if p.is_file()
                    ],
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(cp_compile.returncode, 0, cp_compile.stdout + cp_compile.stderr)

            run = subprocess.run(
                [java, "-cp", f"{classes}{os.pathsep}{aj}", "FodScreenWatchHarness"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn("HARNESS_OK", run.stdout)

            # Behavioral OneOSFpTouch runtime state-machine test (with real SystemClock/Provider stubs)
            fp_src = tdir / "fp_src"
            fp_cls = tdir / "fp_cls"
            fp_cls.mkdir()
            stub_files = []
            for rel, code in FP_STUBS_AND_HARNESS.items():
                dst = fp_src / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                dst.write_text(code, encoding="utf-8", newline="\n")
                stub_files.append(str(dst))
            fp_compile = subprocess.run(
                [javac, "-nowarn", "--release", "17", "-d", str(fp_cls), str(FPTOUCH_JAVA), *stub_files],
                capture_output=True,
                text=True,
            )
            self.assertEqual(fp_compile.returncode, 0, fp_compile.stdout + fp_compile.stderr)
            fp_run = subprocess.run(
                [
                    java,
                    "-cp",
                    str(fp_cls),
                    "com.android.server.biometrics.sensors.fingerprint.aidl.FpTouchHarness",
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(fp_run.returncode, 0, fp_run.stdout + fp_run.stderr)
            self.assertIn("FPTOUCH_HARNESS_OK", fp_run.stdout)

    def test_oneos_switch_offscreen_fod_marker_path(self):
        sh_bin = shutil.which("sh")
        if sh_bin is None or os.name == "nt":
            self.skipTest("POSIX sh required for shell slice test")

        syn = subprocess.run([sh_bin, "-n", str(SWITCH_SH)], capture_output=True, text=True)
        self.assertEqual(syn.returncode, 0, syn.stderr)

        sh_txt = SWITCH_SH.read_text(encoding="utf-8")
        self.assertIn("[ -f $STAGE/data/system/oneos_fp_lhbm ]", sh_txt)
        self.assertNotIn("[ -f $STAGE/data/oneos_fp_lhbm ]", sh_txt)

        start = sh_txt.index(r'            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_FOD_MOVE:-1}\" = 1 ] &&')
        end = sh_txt.index("            # One UI's screen mode on every panel", start)
        block = sh_txt[start:end].replace(r'\"', '"').replace(r'\$', '$')

        def run_slice(has_sys_lhbm: bool, has_legacy_lhbm: bool, has_marker: bool, fod_move: str = "1") -> tuple[str, bool]:
            with tempfile.TemporaryDirectory() as td:
                td_p = Path(td)
                stage = td_p / "stage"
                (stage / "data" / "system" / "users" / "0").mkdir(parents=True)
                (stage / "data" / "system" / "users" / "0" / "settings_fingerprint.xml").write_text(
                    "<fingerprints><fingerprint name=\"f1\"/></fingerprints>\n",
                    encoding="utf-8",
                )
                if has_sys_lhbm:
                    (stage / "data" / "system" / "oneos_fp_lhbm").write_text("", encoding="utf-8")
                if has_legacy_lhbm:
                    (stage / "data" / "oneos_fp_lhbm").write_text("", encoding="utf-8")
                if has_marker:
                    (stage / "data" / "oneos_fod_offscreen_default").mkdir(parents=True)

                bin_dir = td_p / "bin"
                bin_dir.mkdir()
                log_file = td_p / "calls.log"
                (bin_dir / "timeout").write_text(
                    f'#!/bin/sh\nshift\n"$@"\n',
                    encoding="utf-8",
                )
                (bin_dir / "bb").write_text(
                    f'#!/bin/sh\nif [ "$1" = "nsenter" ]; then shift 4; fi\n'
                    f'echo "$*" >> "{log_file}"\n',
                    encoding="utf-8",
                )
                os.chmod(bin_dir / "timeout", 0o755)
                os.chmod(bin_dir / "bb", 0o755)

                script = (
                    f'#!/bin/sh\nPATH="{bin_dir}:$PATH"\n'
                    f'STAGE="{stage}"\nGUEST_OPLUS=1\nPID=1234\n'
                    f'BB="{bin_dir}/bb"\nONEOS_GUEST_FOD_MOVE="{fod_move}"\n'
                    + block
                )
                sp = td_p / "run_slice.sh"
                sp.write_text(script, encoding="utf-8")
                res = subprocess.run([sh_bin, str(sp)], capture_output=True, text=True, check=True)
                calls = log_file.read_text(encoding="utf-8") if log_file.exists() else ""
                marker_exists = (stage / "data" / "oneos_fod_offscreen_default").is_dir()
                return res.stdout + calls, marker_exists

        out_ok, mk_ok = run_slice(True, False, False, "1")
        self.assertIn("show_fingerprint_when_screen_off 1", out_ok)
        self.assertTrue(mk_ok)

        out_legacy, mk_legacy = run_slice(False, True, False, "1")
        self.assertNotIn("show_fingerprint_when_screen_off 1", out_legacy)
        self.assertFalse(mk_legacy)

        out_done, _ = run_slice(True, False, True, "1")
        self.assertNotIn("show_fingerprint_when_screen_off 1", out_done)

        out_off, mk_off = run_slice(True, False, False, "0")
        self.assertNotIn("show_fingerprint_when_screen_off 1", out_off)
        self.assertFalse(mk_off)


    def test_panel_dark_discovers_non_panel0_and_redark_resets_panel_on_at(self):
        sw_src = (ROOT / "switcher" / "patches" / "OneOSScreenWatch.java").read_text(encoding="utf-8")
        self.assertRegex(sw_src, r"else\s*\{\s*mPanelOnAt\s*=\s*0L;")
        self.assertIn("/sys/class/backlight", sw_src)
        self.assertIn("sBlNode", sw_src)

    def test_udfps_smali_files_match_java_sha256_and_lf(self):
        import hashlib
        import re
        for name in ("OneOSUdfps", "OneOSFpTouch", "OneOSSehTouch"):
            java_raw = (ROOT / "switcher" / "patches" / f"{name}.java").read_bytes()
            smali_raw = (ROOT / "switcher" / "patches" / f"{name}.smali").read_bytes()
            self.assertNotIn(b"\r", java_raw, f"CR in {name}.java")
            self.assertNotIn(b"\r", smali_raw, f"CR in {name}.smali")
            want_sha = hashlib.sha256(java_raw).hexdigest()
            m = re.search(rf"# from {name}\.java \(sha256 ([0-9a-f]{{64}})\);", smali_raw.decode("utf-8"))
            self.assertIsNotNone(m, f"Missing sha256 header in {name}.smali")
            self.assertEqual(m.group(1), want_sha, f"{name}.smali stale vs {name}.java")
            if name == "OneOSFpTouch":
                self.assertNotIn(b"mViaOppo", smali_raw)
                self.assertIn(b"LIFT_DEBOUNCE_MS", smali_raw)
            elif name == "OneOSSehTouch":
                self.assertIn(b"RECHECK_LOCK", smali_raw)
                self.assertIn(b"sRecheckRemaining", smali_raw)


if __name__ == "__main__":
    unittest.main()
