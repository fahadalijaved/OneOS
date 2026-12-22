#!/usr/bin/env python3
"""Unit tests for HyperOS CN biometric fixes:
- switcher/patches/guest_face_feature_guard.py (R8 Boolean.TRUE and D8 Boolean.valueOf shapes)
- switcher/patches/OneOSGuestFp.java / .smali (faceFrame 70% lower-head hint sent once)
- switcher/assets/guest_props.sh (persist.sys.frontcamera_type=2 for HyperOS folds)
- scripts/make-overlays.sh (HyperOS ONEOS_GUEST_FP_CHAIN uses hyperos_face_own)
"""

import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
FEATURE_GUARD = ROOT / "switcher" / "patches" / "guest_face_feature_guard.py"
GUEST_FP_JAVA = ROOT / "switcher" / "patches" / "OneOSGuestFp.java"
GUEST_FP_SMALI = ROOT / "switcher" / "patches" / "OneOSGuestFp.smali"
GUEST_PROPS = ROOT / "switcher" / "assets" / "guest_props.sh"
MAKE_OVERLAYS = ROOT / "scripts" / "make-overlays.sh"
FACE_GET_REL = Path(
    "smali_classes2/com/android/server/biometrics/sensors/face/aidl/FaceGetFeatureClient.smali"
)


class GuestFaceFeatureGuardTest(unittest.TestCase):
    @staticmethod
    def run_patcher(root: Path) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, "-I", str(FEATURE_GUARD), str(root)],
            capture_output=True,
            text=True,
        )

    def test_patches_r8_boolean_true_shape_and_is_idempotent(self):
        smali = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceGetFeatureClient;\n"
            ".method public onFeatureGet(Z[B)V\n"
            "    .locals 5\n"
            "    invoke-static {v2}, Lcom/android/server/biometrics/sensors/face/aidl/AidlConversionUtils;->convertAidlToFrameworkFeature(B)I\n"
            "    move-result v2\n"
            "    invoke-static {v2}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;\n"
            "    move-result-object v2\n"
            "    sget-object v3, Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;\n"
            "    invoke-virtual {v0, v2, v3}, Ljava/util/HashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;\n"
            "    return-void\n"
            ".end method\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            p = root / FACE_GET_REL
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(smali, encoding="utf-8")

            r1 = self.run_patcher(root)
            self.assertEqual(0, r1.returncode, r1.stderr)
            self.assertEqual("smali_classes2", r1.stdout.strip())
            patched = p.read_text(encoding="utf-8")
            self.assertIn("Ljava/util/HashMap;->containsKey(Ljava/lang/Object;)Z", patched)
            self.assertIn("if-eqz v3, :oneos_feature_skip", patched)
            self.assertIn("    :oneos_feature_skip\n", patched)

            r2 = self.run_patcher(root)
            self.assertEqual(0, r2.returncode, r2.stderr)
            self.assertEqual("", r2.stdout.strip())
            self.assertEqual(patched, p.read_text(encoding="utf-8"))

    def test_patches_hyperos_boolean_value_of_shape_with_blank_lines(self):
        smali = (
            ".class public Lcom/android/server/biometrics/sensors/face/aidl/FaceGetFeatureClient;\n"
            ".method public onFeatureGet(Z[B)V\n"
            "    .locals 8\n"
            "    invoke-static {v4}, Lcom/android/server/biometrics/sensors/face/aidl/AidlConversionUtils;->convertAidlToFrameworkFeature(B)I\n\n"
            "    move-result v4\n\n"
            "    invoke-static {v4}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;\n\n"
            "    move-result-object v4\n\n"
            "    invoke-static {v7}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;\n\n"
            "    move-result-object v5\n\n"
            "    invoke-virtual {v0, v4, v5}, Ljava/util/HashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;\n"
            "    return-void\n"
            ".end method\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            p = root / FACE_GET_REL
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(smali, encoding="utf-8")

            r1 = self.run_patcher(root)
            self.assertEqual(0, r1.returncode, r1.stderr)
            self.assertEqual("smali_classes2", r1.stdout.strip())
            patched = p.read_text(encoding="utf-8")
            self.assertIn(
                "invoke-virtual {v0, v4}, Ljava/util/HashMap;->containsKey(Ljava/lang/Object;)Z",
                patched,
            )
            self.assertIn("move-result v5", patched)
            self.assertIn("if-eqz v5, :oneos_feature_skip", patched)
            self.assertLess(
                patched.index("containsKey"),
                patched.index("Boolean;->valueOf(Z)Ljava/lang/Boolean;"),
            )
            self.assertLess(
                patched.index("HashMap;->put("),
                patched.index("    :oneos_feature_skip\n"),
            )


class OneOSGuestFpFaceHintTest(unittest.TestCase):
    def test_smali_header_matches_java_sha256(self):
        java_sha = hashlib.sha256(GUEST_FP_JAVA.read_bytes()).hexdigest()
        smali_head = GUEST_FP_SMALI.read_text(encoding="utf-8")[:1000]
        self.assertIn(
            f"(sha256 {java_sha})",
            smali_head,
            "OneOSGuestFp.smali is stale; run scripts/build-guest-fp-smali.sh",
        )

    def test_face_frame_lower_head_hint_sent_once_then_keep_in_frame(self):
        driver = r"""
import com.android.server.locksettings.OneOSGuestFp;
import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

public class Driver {
    public static class Data {
        public int acquiredInfo = 23; // HAL_ACQUIRED_VENDOR
        public int vendorCode = 1051;
    }
    public static class Frame {
        public Data data = new Data();
    }
    public static class Handler {
        public List<Integer> codes = new ArrayList<>();
        public void onAcquired(int info, int vendor) {
            codes.add(vendor);
        }
    }

    static void setStaticLong(String name, long v) throws Exception {
        Field f = OneOSGuestFp.class.getDeclaredField(name);
        f.setAccessible(true);
        f.setLong(null, v);
    }

    static void setStaticObj(String name, Object v) throws Exception {
        Field f = OneOSGuestFp.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, v);
    }

    static void setStaticBool(String name, boolean v) throws Exception {
        Field f = OneOSGuestFp.class.getDeclaredField(name);
        f.setAccessible(true);
        f.setBoolean(null, v);
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        new File(dir, "oneos_guest_fp_own").createNewFile();
        new File(dir, "oneos_guest_face_own").createNewFile();
        setStaticObj("sDir", dir);
        setStaticBool("sChecked", false);
        setStaticBool("sFaceChecked", false);

        Handler h = new Handler();
        Frame vf = new Frame();

        // Phase 1 (<30%): vendor frame -> 33 (keep in frame)
        OneOSGuestFp.faceProgress(h, 92); // progress 8 -> stage 19
        h.codes.clear();
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        if (!h.codes.equals(List.of(33))) throw new AssertionError("phase1: " + h.codes);

        // Phase 2 (30..70%): -> 18 (raise head)
        OneOSGuestFp.faceProgress(h, 70); // progress 30 -> stage 19
        h.codes.clear();
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        if (!h.codes.equals(List.of(18))) throw new AssertionError("phase2: " + h.codes);

        // Phase 3 (>=70%): first vendor frame -> 16 (lower head once), second -> 33 (keep in frame)
        OneOSGuestFp.faceProgress(h, 30); // progress 70 -> stage 19
        h.codes.clear();
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        if (!h.codes.equals(List.of(16, 33, 33))) throw new AssertionError("phase3: " + h.codes);

        // Reset on remaining == 0 -> next enrolment gets 16 once again at >=70%
        OneOSGuestFp.faceProgress(h, 0);
        OneOSGuestFp.faceProgress(h, 30);
        h.codes.clear();
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        setStaticLong("sFaceHintAt", 0L);
        OneOSGuestFp.faceFrame(h, vf);
        if (!h.codes.equals(List.of(16, 33))) throw new AssertionError("reset: " + h.codes);

        System.out.println("DRIVER_OK");
    }
}
"""
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            # Minimal Android stubs so OneOSGuestFp.java compiles on host JVM without android.jar
            stubs = {
                "android/os/IBinder.java": "package android.os; public interface IBinder { boolean transact(int c, Parcel d, Parcel r, int f) throws RemoteException; }",
                "android/os/Parcel.java": "package android.os; public class Parcel { public static Parcel obtain() { return new Parcel(); } public void writeInterfaceToken(String s) {} public void writeInt(int i) {} public void writeByteArray(byte[] b) {} public void writeLong(long l) {} public void readException() {} public int readInt() { return 0; } public byte[] createByteArray() { return null; } public void readByteArray(byte[] b) {} public void recycle() {} }",
                "android/os/RemoteException.java": "package android.os; public class RemoteException extends Exception {}",
                "android/util/Log.java": "package android.util; public class Log { public static int i(String t, String m) { return 0; } public static int w(String t, String m) { return 0; } public static int w(String t, String m, Throwable e) { return 0; } public static int e(String t, String m) { return 0; } public static int e(String t, String m, Throwable e) { return 0; } }",
                "android/util/Slog.java": "package android.util; public class Slog { public static int i(String t, String m) { return 0; } public static int w(String t, String m) { return 0; } public static int w(String t, String m, Throwable e) { return 0; } public static int e(String t, String m) { return 0; } public static int e(String t, String m, Throwable e) { return 0; } }",
            }
            src_dir = t / "src"
            cls_dir = t / "cls"
            flag_dir = t / "flags"
            cls_dir.mkdir()
            flag_dir.mkdir()
            files = []
            for rel, code in stubs.items():
                p = src_dir / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(code, encoding="utf-8")
                files.append(str(p))
            fp_copy = src_dir / "com/android/server/locksettings/OneOSGuestFp.java"
            fp_copy.parent.mkdir(parents=True, exist_ok=True)
            fp_copy.write_text(GUEST_FP_JAVA.read_text(encoding="utf-8"), encoding="utf-8")
            files.append(str(fp_copy))
            drv = src_dir / "Driver.java"
            drv.write_text(driver, encoding="utf-8")
            files.append(str(drv))

            c = subprocess.run(
                ["javac", "--release", "17", "-d", str(cls_dir), *files],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, c.returncode, c.stderr)
            r = subprocess.run(
                ["java", "-cp", str(cls_dir), "Driver", str(flag_dir)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertIn("DRIVER_OK", r.stdout)


class HyperOSFoldPropAndOverlayTest(unittest.TestCase):
    def test_guest_props_sets_frontcamera_type_for_hyperos_fold(self):
        text = GUEST_PROPS.read_text(encoding="utf-8")
        m = re.search(
            r"MDT=persist\.sys\.muiltdisplay_type.*?^    fi\s*$",
            text,
            re.M | re.S,
        )
        self.assertIsNotNone(m, "HyperOS fold MDT block not found in guest_props.sh")
        block = m.group(0)
        self.assertIn("FCT=persist.sys.frontcamera_type", block)
        self.assertIn('grep -qxF "$FCT" "$HOST"', block)
        self.assertIn('echo "$FCT=2" >> "$NEW"', block)

    def test_guest_props_sets_sidecap_not_fod_for_side_fp_sensor(self):
        text = GUEST_PROPS.read_text(encoding="utf-8")
        # Side-key sensors (NF < 6 or *side*/*powerkey*) must get ro.hardware.fp.sideCap=true,
        # never ro.hardware.fp.fod=1 or persist.oneos.fp_bright=1.
        self.assertIn("NF >= 6 && $1 + 0 > 0", text)
        self.assertIn("k=ro.hardware.fp.sideCap", text)
        self.assertIn('echo "$k=true" >> "$NEW"', text)
        self.assertIn("*ultrasonic*|*side*|*powerkey*|*capacitive*", text)
        self.assertIn("persist.sys.mi_shadow_supported=true", text)

        # Exercise the awk position parser directly on Fold8 (3 fields) vs S25 Ultra (8 fields).
        awk_cmd = 'NF >= 6 && $1 + 0 > 0 { printf "%.2f", $1 + $4 / 2 }'
        r_side = subprocess.run(
            ["awk", "-F,", awk_cmd],
            input="65.09,13.38,65.16\n",
            capture_output=True,
            text=True,
            check=True,
        )
        self.assertEqual("", r_side.stdout)
        r_udfps = subprocess.run(
            ["awk", "-F,", awk_cmd],
            input="13.77,0.00,14.50,14.50,14.50,2.00,0.00,0.00\n",
            capture_output=True,
            text=True,
            check=True,
        )
        self.assertEqual("21.02", r_udfps.stdout)

    def test_make_overlays_hyperos_fp_chain_uses_hyperos_face_own(self):
        text = MAKE_OVERLAYS.read_text(encoding="utf-8")
        self.assertIn(
            "for g in guest_fp_own_cleanup hyperos_face_own hyperos_fp_finger_codes guest_prox_hover; do",
            text,
        )
        self.assertIn(
            "patches/hyperos_face_own.py, patches/hyperos_fp_finger_codes.py",
            text,
        )

    def test_hyperos_no_cam_circle_rro_and_fold_statusbar(self):
        sw = (ROOT / "switcher" / "assets" / "oneos_switch.sh").read_text(encoding="utf-8")
        gp = (ROOT / "switcher" / "assets" / "guest_prepare.sh").read_text(encoding="utf-8")
        rro_apk = ROOT / "switcher" / "assets" / "OneOSHyperNoCamCircle.apk"
        rro_manifest = (
            ROOT / "switcher" / "overlays" / "hyperos_no_cam_circle" / "AndroidManifest.xml"
        ).read_text(encoding="utf-8")
        self.assertTrue(rro_apk.is_file() and rro_apk.stat().st_size > 1000)
        self.assertIn('android:targetPackage="com.miui.rom"', rro_manifest)
        self.assertIn('android:isStatic="true"', rro_manifest)
        self.assertIn("OneOSHyperNoCamCircle.apk", gp)
        self.assertIn("MiuiDefaultConfigOverlay.apk", gp)
        self.assertIn("hyperos-nocamcircle-product-overlay", gp)
        self.assertNotIn("OneOSNoCamCircle", sw)
        self.assertIn("HyperOS fold status bar:", sw)
        self.assertIn("status_bar_padding_bottom=0", sw)
        self.assertIn("rounded_corner_content_padding_left=36", sw)
        self.assertIn("rounded_corner_radius_top_left=", sw)
        self.assertIn("secondary_rounded_corner_radius_top_right=", sw)
        self.assertIn("com.miui.home restarted for corner radius", sw)

        # Exercise the host_holes cover parser against Z Fold8 Ultra's captured line.
        sample = (
            "cover local:4630946379103915412 1080 505,0:575,108 505,19:575,89|"
            "M -35,0 L -35,108 L 35,108 L 35,0 Z|"
            "M 0,19 a 35,35 0 1,0 0,70 a 35,35 0 1,0 0,-70 Z|505,0:575,108 at 1080\n"
        )
        fh = subprocess.check_output(
            ["awk", '{ split($4, a, "[,:]"); if (a[4] + 0 > 0) print a[4] + 0 }'],
            input=sample,
            text=True,
        ).strip()
        fcy = subprocess.check_output(
            ["awk", '-F|', '{ print $1 }'],
            input=sample,
            text=True,
        )
        fcy = subprocess.check_output(
            ["awk", '{ split($5, a, "[,:]"); if (a[4] + 0 > a[2] + 0) printf "%d", (a[2] + a[4]) / 2 }'],
            input=fcy,
            text=True,
        ).strip()
        self.assertEqual("108", fh)
        self.assertEqual("54", fcy)
        self.assertEqual(24, 2 * int(fcy) - int(fh) + 24)


if __name__ == "__main__":
    unittest.main()
