#!/usr/bin/env python3
"""Unit tests for scripts/coloros-services-fod-wake-patch.py and guest_prepare.sh wiring."""

import glob
import hashlib
import importlib.util
from io import BytesIO
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
MOD_PATH = ROOT / "scripts" / "coloros-services-fod-wake-patch.py"
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"

spec = importlib.util.spec_from_file_location("srv_fod_wake_patch", MOD_PATH)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)


def encode_uleb128(val: int) -> bytes:
    out = bytearray()
    while True:
        b = val & 0x7F
        val >>= 7
        if val:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def build_synthetic_services_jar() -> bytes:
    # Sorted UTF-8 string table
    strings = [
        "2",
        "Landroid/os/SystemClock;",
        "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;",
        "Ljava/lang/Thread;",
        "backlight",
        "hold",
        "off",
        "oplusTouch",
        "persist.oneos.fp_backlight_boost",
        "propTrue",
        "release",
        "repaint",
        "scanning",
        "sleep",
        "spot",
        "uptimeMillis",
    ]
    dex2 = bytearray(8192)
    dex2[:8] = b"dex\n039\x00"

    s_offs = []
    cur = 256
    for s in strings:
        raw = s.encode("utf-8")
        uleb = encode_uleb128(len(s))
        s_offs.append(cur)
        dex2[cur:cur + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
        cur += len(uleb) + len(raw) + 1

    string_ids_off = 640
    for i, soff in enumerate(s_offs):
        struct.pack_into("<I", dex2, string_ids_off + i * 4, soff)

    type_ids_off = 760
    struct.pack_into("<I", dex2, type_ids_off + 0, 1)  # tid=0: SystemClock
    struct.pack_into("<I", dex2, type_ids_off + 4, 2)  # tid=1: OneOSFpTouch
    struct.pack_into("<I", dex2, type_ids_off + 8, 3)  # tid=2: Thread

    method_ids_off = 800
    methods = [
        (1, 4),   # mid=0: OneOSFpTouch.backlight
        (1, 5),   # mid=1: OneOSFpTouch.hold
        (1, 6),   # mid=2: OneOSFpTouch.off
        (1, 7),   # mid=3: OneOSFpTouch.oplusTouch
        (1, 9),   # mid=4: OneOSFpTouch.propTrue
        (1, 10),  # mid=5: OneOSFpTouch.release
        (1, 11),  # mid=6: OneOSFpTouch.repaint
        (1, 12),  # mid=7: OneOSFpTouch.scanning
        (1, 14),  # mid=8: OneOSFpTouch.spot
        (2, 13),  # mid=9: Thread.sleep
        (0, 13),  # mid=10: SystemClock.sleep
        (0, 15),  # mid=11: SystemClock.uptimeMillis
    ]
    for idx, (tid, sid) in enumerate(methods):
        struct.pack_into("<HHI", dex2, method_ids_off + idx * 8, tid, 0, sid)

    struct.pack_into("<I", dex2, 32, len(dex2))
    struct.pack_into("<II", dex2, 56, len(strings), string_ids_off)
    struct.pack_into("<II", dex2, 64, 3, type_ids_off)
    struct.pack_into("<II", dex2, 88, len(methods), method_ids_off)

    # OneOSFpTouch.backlight at 1200 (165 units)
    c_bl = 1200
    struct.pack_into("<HHHHII", dex2, c_bl - 16, 12, 2, 3, 2, 0, 165)
    bl_prolog = (
        mod.insn_if_eqz(11, 0x0D)
        + mod.insn_const_string(0, 8)  # persist.oneos.fp_backlight_boost
        + mod.insn_invoke_static_1(4, 0)
        + mod.pack_units(0x000A, 0x0039, 4, 0x0029, 0x0077)
    )
    dex2[c_bl:c_bl + len(bl_prolog)] = bl_prolog
    struct.pack_into("<HHH", dex2, c_bl + 0x61 * 2, 0x06DA, 0x0606, 0x06DB)
    struct.pack_into("<H", dex2, c_bl + 0x82 * 2, 0x000E)

    # OneOSFpTouch.event at 2000 (293 units)
    c_ev = 2000
    struct.pack_into("<HHHHII", dex2, c_ev - 16, 20, 4, 4, 0, 0, 293)
    ev_scan = (
        mod.insn_invoke_direct_1(7, 0)
        + mod.insn_move_result(3)
        + mod.insn_if_nez(3, 0x32)
        + mod.pack_units(0x0071, 11, 0x0000)
        + mod.pack_units(0x030B)
    )
    dex2[c_ev + 0xB2 * 2:c_ev + 0xB2 * 2 + len(ev_scan)] = ev_scan
    dex2[c_ev + 0xBC * 2:c_ev + 0xBC * 2 + 4] = mod.insn_iget(5, 0, 0x056A)
    dex2[c_ev + 0xE3 * 2:c_ev + 0xE3 * 2 + 4] = mod.insn_iput(1, 0, 0x055F)
    ev_fail = (
        mod.insn_const4(5, 0)
        + mod.insn_invoke_direct_2(1, 0, 5)
        + mod.insn_invoke_direct_1(2, 0)
        + mod.insn_iput(1, 0, 0x055F)
        + mod.insn_return_void()
    )
    dex2[c_ev + 0x108 * 2:c_ev + 0x108 * 2 + len(ev_fail)] = ev_fail

    # OneOSFpTouch.hold at 3000 (59 units)
    c_h = 3000
    struct.pack_into("<HHHHII", dex2, c_h - 16, 5, 2, 3, 1, 0, 59)
    hold_prolog = (
        mod.insn_if_eqz(4, 0x25)
        + mod.insn_const_string(4, 0)  # "2"
        + mod.insn_invoke_static_1(8, 4)
        + mod.insn_const4(4, 1)
        + mod.insn_invoke_direct_2(0, 3, 4)
        + mod.pack_units(0x0071, 6, 0x0000)
        + mod.pack_units(0x345C, 0x055D)
    )
    dex2[c_h:c_h + len(hold_prolog)] = hold_prolog

    # OneOSFpTouch.pointer duplicate oplusTouch(true) site at 4000
    c_ptr = 4000
    ptr_dup = mod.insn_if_eqz(11, 5) + mod.insn_invoke_direct_2(3, 10, 6)
    dex2[c_ptr:c_ptr + len(ptr_dup)] = ptr_dup

    dex2[12:32] = hashlib.sha1(dex2[32:]).digest()
    struct.pack_into("<I", dex2, 8, zlib.adler32(dex2[12:]))

    # Synthetic classes.dex with 2 ICachedAppOptimizerExt.checkFreezeProc() guard blocks
    dex1 = bytearray(4096)
    dex1[:8] = b"dex\n039\x00"
    s1 = [
        "Lcom/android/server/am/ICachedAppOptimizerExt;",
        "checkFreezeProc",
    ]
    cur1 = 256
    s1_offs = []
    for s in s1:
        raw = s.encode("utf-8")
        uleb = encode_uleb128(len(s))
        s1_offs.append(cur1)
        dex1[cur1:cur1 + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
        cur1 += len(uleb) + len(raw) + 1
    s1_ids_off = 512
    for i, soff in enumerate(s1_offs):
        struct.pack_into("<I", dex1, s1_ids_off + i * 4, soff)
    t1_ids_off = 544
    struct.pack_into("<I", dex1, t1_ids_off, 0)  # tid=0: ICachedAppOptimizerExt
    m1_ids_off = 560
    struct.pack_into("<HHI", dex1, m1_ids_off, 0, 0, 1)  # mid=0: checkFreezeProc
    struct.pack_into("<I", dex1, 32, len(dex1))
    struct.pack_into("<II", dex1, 56, len(s1), s1_ids_off)
    struct.pack_into("<II", dex1, 64, 1, t1_ids_off)
    struct.pack_into("<II", dex1, 88, 1, m1_ids_off)

    guard_block = (
        mod.pack_units(0x8154, 0x1234)
        + mod.insn_if_eqz(1, 0x0B)
        + mod.pack_units(0x8154, 0x1234)
        + mod.pack_units(0x2072, 0, 0x0091)
        + mod.insn_move_result(1)
        + mod.insn_if_nez(1, 3)
        + mod.insn_return_void()
    )
    assert len(guard_block) == 26
    dex1[1000:1000 + 26] = guard_block
    dex1[1000 + 0x70 * 2:1000 + 0x70 * 2 + 26] = guard_block
    dex1[12:32] = hashlib.sha1(dex1[32:]).digest()
    struct.pack_into("<I", dex1, 8, zlib.adler32(dex1[12:]))

    bio = BytesIO()
    with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("classes.dex", bytes(dex1))
        zf.writestr("classes2.dex", bytes(dex2))
    return bio.getvalue()


class ColorOSServicesFodWakePatchTest(unittest.TestCase):
    def test_synthetic_jar_patch_preserves_size_and_updates_fptouch_methods(self):
        jar = build_synthetic_services_jar()
        patched, edits = mod.patch(jar, mode="fod")
        self.assertEqual(len(patched), len(jar))
        self.assertEqual(len(edits), 9)

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            d2 = zf.read("classes2.dex")

        self.assertEqual(d2[12:32], hashlib.sha1(d2[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", d2, 8)[0], zlib.adler32(d2[12:]))

        # Verify hold(true): oplusTouch(true) -> backlight(true) -> spot("2")
        hu = struct.unpack_from("<12H", d2, 3000 + 2 * 2)
        self.assertEqual(hu[0:3], (0x2070, 3, 0x0043))
        self.assertEqual(hu[3:6], (0x2070, 0, 0x0043))
        self.assertEqual(hu[6:8], (0x001A, 0))
        self.assertEqual(hu[8:11], (0x1071, 8, 0x0000))
        self.assertEqual(hu[11], 0x0000)

        # Verify backlight(true): skips when !high or mHold, loops up to 24 * 15 ms when brightness <= 0
        bh = struct.unpack_from("<13H", d2, 1200)
        self.assertEqual(bh[0:2], (0x0B38, 0x000A))
        self.assertEqual(bh[2:4], (0xA055, 0x055D))
        self.assertEqual(bh[7:9], (0x0B13, 24))
        bt = struct.unpack_from("<17H", d2, 1200 + 0x61 * 2)
        self.assertEqual(bt[0:3], (0x023D, 4, 0x000E))       # if-lez v2, +4; return-void
        self.assertEqual(bt[10:15], (0x0016, 15, 0x2071, 9, 0x0010))  # Thread.sleep(15L)
        self.assertEqual(bt[15:17], (0x0212, 0xDF28))        # const/4 v2, 0; goto -33

        # Verify event(): active 10 x 20 ms SystemClock.sleep poll and release() without mIgnored trap
        ew = struct.unpack_from("<25H", d2, 2000 + 0xB6 * 2)
        self.assertEqual(ew[0:2], (0x0339, 0x0032))          # if-nez v3, 0xe8
        self.assertEqual(ew[13:15], (0x0613, 10))            # const/16 v6, 10
        self.assertEqual(ew[15:20], (0x0416, 20, 0x2071, 10, 0x0054))  # SystemClock.sleep(20L)
        ef = struct.unpack_from("<5H", d2, 2000 + 0x10C * 2)
        self.assertEqual(ef, (0x1070, 5, 0x0000, 0x0000, 0x0000))  # release(); nop; nop

        # Verify pointer(): duplicate oplusTouch(true) NOPed
        pd = struct.unpack_from("<5H", d2, 4000)
        self.assertEqual(pd, (0, 0, 0, 0, 0))

    def test_synthetic_jar_freezer_and_combined_modes(self):
        jar = build_synthetic_services_jar()
        frz_jar, frz_edits = mod.patch(jar, mode="freezer")
        self.assertEqual(len(frz_jar), len(jar))
        self.assertEqual(len(frz_edits), 5)
        with zipfile.ZipFile(BytesIO(frz_jar)) as zf:
            self.assertIsNone(zf.testzip())
            d1 = zf.read("classes.dex")
            d2 = zf.read("classes2.dex")
        self.assertEqual(d1[12:32], hashlib.sha1(d1[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", d1, 8)[0], zlib.adler32(d1[12:]))
        self.assertEqual(d1[1000:1026], b"\x00" * 26)
        self.assertEqual(d1[1000 + 0x70 * 2:1000 + 0x70 * 2 + 26], b"\x00" * 26)
        # classes2.dex untouched in freezer-only mode
        self.assertNotEqual(struct.unpack_from("<5H", d2, 4000), (0, 0, 0, 0, 0))

        both_jar, both_edits = mod.patch(jar, mode="both")
        self.assertEqual(len(both_jar), len(jar))
        self.assertEqual(len(both_edits), 14)
        with zipfile.ZipFile(BytesIO(both_jar)) as zf:
            self.assertIsNone(zf.testzip())
            bd1 = zf.read("classes.dex")
            bd2 = zf.read("classes2.dex")
        self.assertEqual(bd1, d1)
        self.assertEqual(struct.unpack_from("<5H", bd2, 4000), (0, 0, 0, 0, 0))

    def test_guest_prepare_wires_services_fod_wake_and_freezer_patch_hashes(self):
        sh = PREPARE_SH.read_text(encoding="utf-8")
        self.assertIn("coloros_services_fod_wake_expected()", sh)
        self.assertIn("coloros_services_fod_wake_patch()", sh)
        self.assertIn("coloros_services_freezer_patch()", sh)
        self.assertIn("091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9", sh)
        self.assertIn("6fee4640e0721af72761b94d28bbd308d87e4143b5b644dcba382ffd38ef5d3a", sh)
        self.assertIn("ac39e3758a8d2c3fd43b0db096cd6448e2ef03ce0a8fed6164a8361ea5448877", sh)
        self.assertIn("8b8f1462337da7e92ec84d2e7767fb2dbc696c5dd31e7feabc1297624daac3df", sh)
        self.assertIn("f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae", sh)
        self.assertIn("7ff3b994ba194b457b6d712c55d2d9462f6f8ea772c7cfb0489cb327650570c6", sh)
        self.assertIn("9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305", sh)
        self.assertIn("74a986df75e9df6f53b55e6da54bc3a8265f13623b3906104d3b0a2275c1a072", sh)
        self.assertIn("coloros_face_enroll_expected()", sh)
        self.assertIn("coloros_face_enroll_patch()", sh)
        self.assertIn("cac7331e6933fce7335d85fad156987739623ce197c1a69102718bf461572722", sh)
        self.assertIn("6133bddff7068800e6214361545993bac67bc8b769e4fafec17c9076decc11fa", sh)
        self.assertIn("5f36fb7d1beb512b5e5c1e63b68be059f5c26cc7e6e3cf228f110df61374003d", sh)
        self.assertIn("5706321bcf2542cfbd86d976a3b4c49a21337a5aa8f1f8c14c318f2d64682902", sh)

        self.assertIn("mkdir -p /data/vendor_de/90/facedata /data/vendor_de/90/fpdata", sh)
        self.assertIn("face_vendor_data_file", sh)

    def test_guest_prepare_wires_r28_fod_wake_and_face_hashes(self):
        sh = PREPARE_SH.read_text(encoding="utf-8")
        # r28 (0ed2a45e): FOD wake/speed fix, freezer, both, and face enrollment hint hashes
        for h in (
            "0ed2a45edb2a1e314dc326f71b5dd81fca542faf8dcdd997b2287644b839e476",
            "3f3280d932cdf4d480deff1cb865b4c27549f41b2f67ebca2ed451fb06ca0aa2",
            "1394e5614fb287f42902e63c8511dbe6d12e7a9d10ff14619aa0beab7869fba5",
            "f8fca5d60ec77abdda29e36e17cb9070a16b395b9463216efac24238153a504a",
            "c69d0cb87c86d729a1ede1779d45bf0c6931d9fb9e6cb357c92327e16ce1b7f7",
            "87559205ecdf362c81a977f2187ce606784803bcc7eba64aba28785271737160",
            "e92ae0d5a3ae58a3a2cf3d0f1685ce19ddd3cf3747623ea0ccc55235c118a8c5",
        ):
            self.assertIn(h, sh)
        self.assertNotIn('[ "$(getprop sys.hans.enable)" != true ] && [ ! -e /dev/hans ] && SRV_DO_FRZ=1', sh)
        self.assertIn("[ ! -e /dev/hans ] && SRV_DO_FRZ=1", sh)

    def test_guest_prepare_wires_r31_fod_wake_and_face_hashes(self):
        sh = PREPARE_SH.read_text(encoding="utf-8")
        # r31 (344ab9c7): FOD wake/speed fix, freezer, both, and face enrollment hint hashes
        for h in (
            "344ab9c7efa814adb7fcc8b88960de1ac90073b88a41699957ba8277a73387ad",
            "3a23f2e73d5e120d9fde9a3bde4a916c6fee81e6f0f2d67820642bebf09c053e",
            "189c6759ddf1403235480d395c3dd1060e18c28bac8c24bdef3b472ce54daa8f",
            "8091303e10183ee346fb61823856c5b45e312322f3eb464d6bfb69cae07ef5c6",
            "805b9b09bc2a5162eacfd9ab3b7466efae710a8f389cdc4a34d191ee8daacaa8",
            "9df0e9a414a5ee66329601b8f0d85301d73a1eaba0cbab63ad459358b47b0dc2",
            "58a909a47bd4ec95beef5daab883242f899772178a48a1e6e58620c07ca1fbf4",
            "ffe751683d6864a76783415354118f8b88c001c506f2a73004f7120b31fcb5c7",
        ):
            self.assertIn(h, sh)

    def test_guest_prepare_m4_dd_span_parity_and_hook_a_chaining_in_sh(self):
        import re
        import shutil
        sh_bin = shutil.which("sh")
        if not sh_bin:
            self.skipTest("No POSIX sh available")
        gp = PREPARE_SH.read_text(encoding="utf-8")
        s = gp.index("coloros_services_fod_wake_expected() {")
        e = gp.index('if [ -f "$guarded_services" ]; then', s)
        srv_block = gp[s:e]

        fod_fn_s = srv_block.index("coloros_services_fod_wake_patch()")
        fod_fn_e = srv_block.index("coloros_services_freezer_patch()")
        fod_fn = srv_block[fod_fn_s:fod_fn_e]
        r21_arm_s = fod_fn.index("f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae)")
        r21_arm = fod_fn[r21_arm_s:fod_fn.index(";;", r21_arm_s)]
        dd_seeks = [int(m) for m in re.findall(r"seek=(\d+)", r21_arm)]
        self.assertEqual(19, len(dd_seeks))
        self.assertEqual(
            [4438, 4501, 11446701, 12173375, 12173437, 17928125, 17928289, 17928457, 17928629,
             17929061, 17929197, 17929209, 17929361, 17930393, 17932881, 17933287, 17934193,
             44782871, 44782952],
            dd_seeks,
        )

        cases = [
            ("1", "1", "1", "5706321bcf2542cfbd86d976a3b4c49a21337a5aa8f1f8c14c318f2d64682902"),
            ("1", "0", "1", "6133bddff7068800e6214361545993bac67bc8b769e4fafec17c9076decc11fa"),
            ("0", "1", "1", "5f36fb7d1beb512b5e5c1e63b68be059f5c26cc7e6e3cf228f110df61374003d"),
            ("0", "0", "1", "cac7331e6933fce7335d85fad156987739623ce197c1a69102718bf461572722"),
            ("1", "1", "0", "74a986df75e9df6f53b55e6da54bc3a8265f13623b3906104d3b0a2275c1a072"),
        ]
        r21_src_sha = "f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae"
        for do_fod, do_frz, do_face, exp_sha in cases:
            with tempfile.TemporaryDirectory() as td:
                st = Path(td)
                (st / "data/dalvik-cache/arm64").mkdir(parents=True)
                (st / "data/dalvik-cache/arm64/system@framework@services.jar@classes.dex").write_text("stale")
                src_jar = st / "services_patched.jar"
                src_jar.write_bytes(b"r21-src")
                mock_bin = st / "bin"
                mock_bin.mkdir()
                bb = mock_bin / "bb"
                bb.write_text(
                    "#!/bin/sh\n"
                    'cmd="$1"; shift\n'
                    'case "$cmd" in\n'
                    "  sha256sum)\n"
                    '    data=$(cat "$1")\n'
                    '    case "$data" in\n'
                    f'      r21-src) echo {r21_src_sha}  "$1" ;;\n'
                    '      r21-src+fod) echo 7ff3b994ba194b457b6d712c55d2d9462f6f8ea772c7cfb0489cb327650570c6  "$1" ;;\n'
                    '      r21-src+frz) echo 9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305  "$1" ;;\n'
                    '      r21-src+fod+frz) echo 74a986df75e9df6f53b55e6da54bc3a8265f13623b3906104d3b0a2275c1a072  "$1" ;;\n'
                    '      r21-src+face) echo cac7331e6933fce7335d85fad156987739623ce197c1a69102718bf461572722  "$1" ;;\n'
                    '      r21-src+fod+face) echo 6133bddff7068800e6214361545993bac67bc8b769e4fafec17c9076decc11fa  "$1" ;;\n'
                    '      r21-src+frz+face) echo 5f36fb7d1beb512b5e5c1e63b68be059f5c26cc7e6e3cf228f110df61374003d  "$1" ;;\n'
                    '      r21-src+fod+frz+face) echo 5706321bcf2542cfbd86d976a3b4c49a21337a5aa8f1f8c14c318f2d64682902  "$1" ;;\n'
                    '      *) echo 0000000000000000000000000000000000000000000000000000000000000000  "$1" ;;\n'
                    "    esac ;;\n"
                    '  mktemp) mktemp "$1" ;;\n'
                    "  chcon) exit 0 ;;\n"
                    "esac\n"
                )
                bb.chmod(0o755)
                tail = srv_block[srv_block.index("SRV_DO_FOD=0"):]
                tail = tail.replace("[ -f /sys/class/lcd/panel/local_hbm ]", "true")
                prelude = (
                    f'STAGE="{st.as_posix()}"\n'
                    f'BB="{bb.as_posix()}"\n'
                    f'guarded_services="{src_jar.as_posix()}"\n'
                    f"ONEOS_GUEST_FOD_WAKE={do_fod}\n"
                    f"ONEOS_GUEST_AOSP_FREEZER={do_frz}\n"
                    f"ONEOS_GUEST_FACE_ENROLL_FIX={do_face}\n"
                    "getprop() { echo false; }\n"
                    + srv_block[:srv_block.index("SRV_DO_FOD=0")]
                )
                stubs = (
                    'coloros_services_fod_wake_patch() { printf "%s+fod" "$(cat "$1")" > "$2"; }\n'
                    'coloros_services_freezer_patch() { printf "%s+frz" "$(cat "$2")" > "$2.t" && mv "$2.t" "$2"; }\n'
                    'coloros_face_enroll_patch() { printf "%s+face" "$(cat "$1")" > "$2.t" && mv "$2.t" "$2"; }\n'
                )
                script = prelude + stubs + tail + '\nprintf "OUT=%s|GUARDED=%s" "$guarded_services" "$($BB sha256sum "$guarded_services" | cut -d" " -f1)"\n'
                res = subprocess.run([sh_bin, "-e", "-c", script], capture_output=True, text=True, check=True)
                self.assertIn(f"OUT={(st / 'oneos_services_patched.jar').as_posix()}|GUARDED={exp_sha}", res.stdout)
                self.assertEqual(b"r21-src", src_jar.read_bytes())
                self.assertFalse((st / "data/dalvik-cache/arm64/system@framework@services.jar@classes.dex").exists())

    def _build_synthetic_r21_services_jar(self) -> tuple[bytes, dict[str, int]]:
        # Synthetic r21 classes2.dex matching all OneOSFpTouch & OneOSSehTouch anchors
        strings = [
            "/sys/class/backlight",                                                  # 0
            "/sys/class/lcd/panel/local_hbm",                                        # 1
            "0",                                                                     # 2
            "1",                                                                     # 3
            "2",                                                                     # 4
            "Landroid/os/SystemClock;",                                              # 5
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;", # 6
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;",# 7
            "Ljava/lang/String;",                                                    # 8
            "Ljava/lang/Thread;",                                                    # 9
            "arm",                                                                   # 10
            "backlight",                                                             # 11
            "brightness",                                                            # 12
            "equals",                                                                # 13
            "hold",                                                                  # 14
            "line",                                                                  # 15
            "off",                                                                   # 16
            "on",                                                                    # 17
            "oplusTouch",                                                            # 18
            "pointer",                                                               # 19
            "read",                                                                  # 20
            "release",                                                               # 21
            "repaint",                                                               # 22
            "scanning",                                                              # 23
            "seh",                                                                   # 24
            "sehAt",                                                                 # 25
            "sleep",                                                                 # 26
            "spot",                                                                  # 27
            "write",                                                                 # 28
        ]
        dex2 = bytearray(16384)
        dex2[:8] = b"dex\n039\x00"
        s_offs = []
        cur = 256
        for s in strings:
            raw = s.encode("utf-8")
            uleb = encode_uleb128(len(s))
            s_offs.append(cur)
            dex2[cur:cur + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
            cur += len(uleb) + len(raw) + 1
        string_ids_off = 1200
        for i, soff in enumerate(s_offs):
            struct.pack_into("<I", dex2, string_ids_off + i * 4, soff)
        type_ids_off = 1400
        struct.pack_into("<I", dex2, type_ids_off + 0, 6)   # 0: OneOSFpTouch
        struct.pack_into("<I", dex2, type_ids_off + 4, 7)   # 1: OneOSSehTouch
        struct.pack_into("<I", dex2, type_ids_off + 8, 8)   # 2: String
        struct.pack_into("<I", dex2, type_ids_off + 12, 9)  # 3: Thread
        struct.pack_into("<I", dex2, type_ids_off + 16, 5)  # 4: SystemClock
        method_ids_off = 1500
        methods = [
            (0, 11),  # 0: OneOSFpTouch.backlight
            (0, 14),  # 1: OneOSFpTouch.hold
            (0, 16),  # 2: OneOSFpTouch.off
            (0, 18),  # 3: OneOSFpTouch.oplusTouch
            (0, 21),  # 4: OneOSFpTouch.release
            (0, 22),  # 5: OneOSFpTouch.repaint
            (0, 23),  # 6: OneOSFpTouch.scanning
            (0, 27),  # 7: OneOSFpTouch.spot
            (3, 26),  # 8: Thread.sleep
            (1, 10),  # 9: OneOSSehTouch.arm
            (1, 17),  # 10: OneOSSehTouch.on
            (1, 20),  # 11: OneOSSehTouch.read
            (1, 28),  # 12: OneOSSehTouch.write
            (1, 12),  # 13: OneOSSehTouch.brightness
            (1, 24),  # 14: OneOSSehTouch.seh
            (2, 13),  # 15: String.equals
            (0, 19),  # 16: OneOSFpTouch.pointer
            (0, 15),  # 17: OneOSFpTouch.line
            (0, 25),  # 18: OneOSFpTouch.sehAt
            (4, 26),  # 19: SystemClock.sleep
        ]
        for idx, (tid, sid) in enumerate(methods):
            struct.pack_into("<HHI", dex2, method_ids_off + idx * 8, tid, 0, sid)
        struct.pack_into("<I", dex2, 32, len(dex2))
        struct.pack_into("<II", dex2, 56, len(strings), string_ids_off)
        struct.pack_into("<II", dex2, 64, 5, type_ids_off)
        struct.pack_into("<II", dex2, 88, len(methods), method_ids_off)

        # hold at 2000 (59 units)
        c_h = 2000
        struct.pack_into("<HHHHII", dex2, c_h - 16, 5, 2, 3, 1, 0, 59)
        hold_prolog = (
            mod.insn_if_eqz(4, 0x25)
            + mod.insn_const_string(4, 4)  # "2"
            + mod.insn_invoke_static_1(7, 4)
            + mod.insn_const4(4, 1)
            + mod.insn_invoke_direct_2(0, 3, 4)
            + mod.pack_units(0x0071, 5, 0x0000)
            + mod.pack_units(0x345C, 0x055A)  # mHold at 0x0e
        )
        dex2[c_h:c_h + len(hold_prolog)] = hold_prolog
        dex2[c_h + 0x1F * 2:c_h + 0x1F * 2 + 4] = mod.pack_units(0x305B, 0x055D)  # mKeeper at 0x1f

        # backlight at 2400 (152 units)
        c_bl = 2400
        struct.pack_into("<HHHHII", dex2, c_bl - 16, 12, 2, 3, 2, 0, 152)
        dex2[c_bl + 2 * 2:c_bl + 4 * 2] = mod.insn_const_string(1, 0)  # "/sys/class/backlight"
        struct.pack_into("<HHH", dex2, c_bl + 0x54 * 2, 0x06DA, 0x0606, 0x06DB)
        struct.pack_into("<H", dex2, c_bl + 0x75 * 2, 0x000E)

        # event at 3000 (205 units)
        c_ev = 3000
        struct.pack_into("<HHHHII", dex2, c_ev - 16, 13, 4, 4, 0, 0, 205)
        ev_fields = {
            0x10: (0x9C59, 0x0564),  # mSlot
            0x17: (0x9A54, 0x0566),  # mX
            0x22: (0x9A54, 0x0567),  # mY
            0x2D: (0x9A54, 0x055B),  # mId
            0x3A: (0x9A55, 0x0558),  # mDown
            0x40: (0x9B52, 0x0559),  # mDownSlot
            0x55: (0x9A52, 0x055C),  # mIgnored
            0x62: (0x9A52, 0x0560),  # mR
            0x7D: (0x9352, 0x0562),  # mScaleX
            0x81: (0x9052, 0x0555),  # mCx
            0x8A: (0x9552, 0x0563),  # mScaleY
            0x8E: (0x9052, 0x0556),  # mCy
        }
        for u_off, (op_val, fid_val) in ev_fields.items():
            dex2[c_ev + u_off * 2:c_ev + u_off * 2 + 4] = mod.pack_units(op_val, fid_val)
        ev_fail = (
            mod.insn_if_nez(11, 0x0E)
            + mod.insn_invoke_direct_2(1, 9, 2)
            + mod.insn_invoke_direct_1(2, 9)
            + mod.pack_units(0x9A59, 0x055C, 0x000E)
        )
        dex2[c_ev + 0xBE * 2:c_ev + 0xBE * 2 + len(ev_fail)] = ev_fail

        # keep at 3600 (75 units, regs=7, ins=1, outs=2, tries=2)
        c_k = 3600
        struct.pack_into("<HHHHII", dex2, c_k - 16, 7, 1, 2, 2, 0, 75)
        keep_anchor = (
            mod.insn_rem_int_lit8(4, 2, 5)
            + mod.insn_if_nez(4, 0x0E)
            + mod.insn_invoke_direct_1(6, 6)
            + mod.insn_move_result(4)
            + mod.insn_if_nez(4, 0x08)
            + mod.insn_iput_bool(1, 6, 0x055A)
            + mod.insn_invoke_direct_1(2, 6)
            + mod.insn_return_void()
        )
        dex2[c_k + 0x0F * 2:c_k + 0x0F * 2 + len(keep_anchor)] = keep_anchor
        dex2[c_k + 0x4A * 2:c_k + 0x4A * 2 + 2] = mod.insn_return_void()
        struct.pack_into("<IHH", dex2, c_k + 152, 0x000F, 0x001A, 0x0011)
        struct.pack_into("<IHH", dex2, c_k + 160, 0x002F, 0x001A, 0x0011)

        # pointer at 4000 (588 units, regs=23, ins=4, outs=4, tries=2)
        c_ptr = 4000
        struct.pack_into("<HHHHII", dex2, c_ptr - 16, 23, 4, 4, 2, 0, 588)
        ptr_anchor = (
            mod.insn_if_eqz(20, 0x58)
            + mod.insn_invoke_direct_2(3, 1, 6)
            + mod.insn_invoke_static_1(18, 0)
            + mod.pack_units(0x100B)
        )
        dex2[c_ptr + 0x120 * 2:c_ptr + 0x120 * 2 + len(ptr_anchor)] = ptr_anchor
        dex2[c_ptr + 0x177 * 2:c_ptr + 0x177 * 2 + 2] = mod.pack_units(0x100F)
        dex2[c_ptr + 0x1CD * 2:c_ptr + 0x1CD * 2 + 4] = mod.pack_units(0x1054, 0x055F)

        # armLoop at 5400 (61 units)
        c_al = 5400
        struct.pack_into("<HHHHII", dex2, c_al - 16, 8, 1, 2, 2, 0, 61)
        dex2[c_al:c_al + 14] = (
            mod.insn_const_string(0, 1)
            + mod.insn_const_wide16(1, 300)
            + mod.insn_invoke_static_2(8, 1, 2)
        )

        # OneOSSehTouch.arm at 5700 (15 units)
        c_sa = 5700
        struct.pack_into("<HHHHII", dex2, c_sa - 16, 2, 0, 2, 0, 0, 15)
        dex2[c_sa:c_sa + 30] = (
            mod.pack_units(0x0071, 10, 0x0000)
            + mod.insn_move_result(0)
            + mod.insn_if_nez(0, 3)
            + mod.insn_return_void()
            + mod.insn_const_string(0, 1)
            + mod.insn_const_string(1, 3)
            + mod.insn_invoke_static_2(12, 0, 1)
            + mod.insn_return_void()
        )

        # OneOSSehTouch.down at 6000 (71 units)
        c_sd = 6000
        struct.pack_into("<HHHHII", dex2, c_sd - 16, 4, 0, 2, 2, 0, 71)
        dex2[c_sd + 0x0D * 2:c_sd + 0x0D * 2 + 42] = (
            mod.pack_units(0x0015, 0x3F80)
            + mod.insn_invoke_static_1(13, 0)
            + mod.insn_const_string(0, 2)
            + mod.insn_const_string(1, 1)
            + mod.insn_invoke_static_1(11, 1)
            + mod.pack_units(0x020C)
            + mod.pack_units(0x206E, 15, 0x0020)
            + mod.insn_move_result(0)
            + mod.insn_const_wide16(2, 40)
            + mod.insn_if_eqz(0, 0x12)
        )
        dex2[c_sd + 0x22 * 2:c_sd + 0x24 * 2] = mod.insn_const_string(0, 3)
        dex2[c_sd + 0x42 * 2:c_sd + 0x46 * 2] = mod.insn_const4(0, 2) + mod.insn_invoke_static_1(14, 0)

        # OneOSSehTouch.up at 6400 (30 units)
        c_su = 6400
        struct.pack_into("<HHHHII", dex2, c_su - 16, 2, 0, 2, 0, 0, 30)
        dex2[c_su + 0x11 * 2:c_su + 0x1E * 2] = (
            mod.insn_const_string(0, 1)
            + mod.insn_const_string(1, 3)
            + mod.insn_invoke_static_2(12, 0, 1)
            + mod.pack_units(0x0015, 0x7FC0)
            + mod.insn_invoke_static_1(13, 0)
            + mod.insn_return_void()
        )
        dex2[12:32] = hashlib.sha1(dex2[32:]).digest()
        struct.pack_into("<I", dex2, 8, zlib.adler32(dex2[12:]))

        # Synthetic r21 classes.dex with BOTH checkFreezeProc guards AND 0.5.58 FaceStartUserClient null-session guard
        dex1 = bytearray(6144)
        dex1[:8] = b"dex\n039\x00"
        s1 = [
            "FaceStartUserClient",                                     # 0
            "Landroid/os/SystemClock;",                                # 1
            "Lcom/android/server/am/ICachedAppOptimizerExt;",          # 2
            "OneOS: the face HAL gave no session; face unlock is off", # 3
            "checkFreezeProc",                                         # 4
            "sleep",                                                   # 5
        ]
        cur1 = 256
        s1_offs = []
        for s in s1:
            raw = s.encode("utf-8")
            uleb = encode_uleb128(len(s))
            s1_offs.append(cur1)
            dex1[cur1:cur1 + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
            cur1 += len(uleb) + len(raw) + 1
        s1_ids_off = 640
        for i, soff in enumerate(s1_offs):
            struct.pack_into("<I", dex1, s1_ids_off + i * 4, soff)
        t1_ids_off = 704
        struct.pack_into("<I", dex1, t1_ids_off + 0, 2)  # 0: ICachedAppOptimizerExt
        struct.pack_into("<I", dex1, t1_ids_off + 4, 1)  # 1: SystemClock
        m1_ids_off = 736
        struct.pack_into("<HHI", dex1, m1_ids_off + 0, 0, 0, 4)  # 0: checkFreezeProc
        struct.pack_into("<HHI", dex1, m1_ids_off + 8, 1, 0, 5)  # 1: SystemClock.sleep
        struct.pack_into("<I", dex1, 32, len(dex1))
        struct.pack_into("<II", dex1, 56, len(s1), s1_ids_off)
        struct.pack_into("<II", dex1, 64, 2, t1_ids_off)
        struct.pack_into("<II", dex1, 88, 2, m1_ids_off)

        guard_block = (
            mod.pack_units(0x8154, 0x1234)
            + mod.insn_if_eqz(1, 0x0B)
            + mod.pack_units(0x8154, 0x1234)
            + mod.pack_units(0x2072, 0, 0x0091)
            + mod.insn_move_result(1)
            + mod.insn_if_nez(1, 3)
            + mod.insn_return_void()
        )
        dex1[1000:1026] = guard_block
        dex1[1000 + 0x70 * 2:1000 + 0x70 * 2 + 26] = guard_block

        c_face = 2000
        struct.pack_into("<HHHHII", dex1, c_face - 16, 7, 1, 4, 1, 0, 97)
        face_blk = (
            mod.insn_if_nez(3, 0x12)
            + mod.insn_const_string(3, 0)
            + mod.insn_const_string(0, 3)
            + mod.pack_units(0x2071, 0x0099, 0x0003)   # Slog.w
            + mod.pack_units(0x106E, 0x0088, 0x0006)   # getCallback()
            + mod.pack_units(0x030C)
            + mod.pack_units(0x0012)
            + mod.pack_units(0x3072, 0x0077, 0x0063)   # onClientFinished
            + mod.insn_return_void()
        )
        dex1[c_face + 0x1E * 2:c_face + 0x1E * 2 + len(face_blk)] = face_blk
        dex1[12:32] = hashlib.sha1(dex1[32:]).digest()
        struct.pack_into("<I", dex1, 8, zlib.adler32(dex1[12:]))

        bio = BytesIO()
        with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_STORED) as zf:
            zf.writestr("classes.dex", bytes(dex1))
            zf.writestr("classes2.dex", bytes(dex2))
        offsets = {
            "c_h": c_h,
            "c_bl": c_bl,
            "c_ev": c_ev,
            "c_k": c_k,
            "c_ptr": c_ptr,
            "c_al": c_al,
            "c_sa": c_sa,
            "c_sd": c_sd,
            "c_su": c_su,
            "c_face": c_face,
        }
        return bio.getvalue(), offsets

    def test_synthetic_jar_patch_r21_variant_and_combined_mode(self):
        jar, off = self._build_synthetic_r21_services_jar()
        c_h = off["c_h"]
        c_bl = off["c_bl"]
        c_ev = off["c_ev"]
        c_k = off["c_k"]
        c_ptr = off["c_ptr"]
        c_al = off["c_al"]
        c_sa = off["c_sa"]
        c_sd = off["c_sd"]
        c_su = off["c_su"]
        c_face = off["c_face"]

        for mode_name in ("fod", "freezer", "both"):
            patched_m, _ = mod.patch(jar, mode=mode_name)
            self.assertEqual(len(patched_m), len(jar))
            with zipfile.ZipFile(BytesIO(patched_m)) as zf:
                self.assertIsNone(zf.testzip())
                md1 = zf.read("classes.dex")
                self.assertEqual(md1[12:32], hashlib.sha1(md1[32:]).digest())
                self.assertEqual(struct.unpack_from("<I", md1, 8)[0], zlib.adler32(md1[12:]))
                # Face 5 s sleep applied in every mode (fod, freezer, both)
                self.assertEqual(struct.unpack_from("<5H", md1, c_face + 0x20 * 2), (0x0416, 5000, 0x2071, 1, 0x0054))
                self.assertEqual(struct.unpack_from("<4H", md1, c_face + 0x2B * 2), (0x0412, 0x3072, 0x0077, 0x0463))

        patched, _ = mod.patch(jar, mode="both")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            pd1 = zf.read("classes.dex")
            pd2 = zf.read("classes2.dex")
        self.assertEqual(pd2[12:32], hashlib.sha1(pd2[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", pd2, 8)[0], zlib.adler32(pd2[12:]))
        self.assertEqual(pd1[1000:1026], b"\x00" * 26)

        # hold(Z): oplusTouch(true) -> backlight(true) -> spot("2")
        self.assertEqual(struct.unpack_from("<3H", pd2, c_h + 2 * 2), (0x2070, 3, 0x0043))
        self.assertEqual(struct.unpack_from("<3H", pd2, c_h + 5 * 2), (0x2070, 0, 0x0043))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_h + 8 * 2), (0x001A, 4))
        self.assertEqual(struct.unpack_from("<3H", pd2, c_h + 0x0A * 2), (0x1071, 7, 0x0000))

        # backlight(Z): head fast-exits on !high || mHold and non-blocking wake; TRY[1] removes oplusTouch/sleep loop
        self.assertEqual(struct.unpack_from("<8H", pd2, c_bl), (0x0B38, 0x0006, 0xA055, 0x055A, 0x0038, 0x0003, 0x000E, 0x000E))
        self.assertEqual(struct.unpack_from("<H", pd2, c_bl + 0x5E * 2)[0], 0x000E)

        # pointer(ZFF)Z: bypasses duplicate oplusTouch(true) + 60 ms mViaOppo polling loop at u=0x122..0x177
        self.assertEqual(struct.unpack_from("<4H", pd2, c_ptr + 0x122 * 2), (0x1002, 0x0006, 0x0029, 0x01CD - 0x0124))
        self.assertEqual(pd2[c_ptr + 0x126 * 2:c_ptr + 0x178 * 2], b"\x00" * (82 * 2))

        # event(III)V: EV_ABS shared tail, if-ltz v10 at 0x3c, cached v6/v7 pointer args, 10x20ms sleep, !mHold cleanup
        self.assertEqual(struct.unpack_from("<5H", pd2, c_ev + 0x27 * 2), (0x9952, 0x0564, 0x0C4B, 0x090A, 0x000E))
        self.assertEqual(struct.unpack_from("<4H", pd2, c_ev + 0x30 * 2), (0x9A55, 0x0558, 0x0A38, 0x000D))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_ev + 0x36 * 2), (0x0B3A, 0x0016))
        self.assertEqual(struct.unpack_from("<3H", pd2, c_ev + 0x3C * 2), (0x0A3A, 0x0010, 0x000E))  # if-ltz v10, 0x4c; return-void
        self.assertEqual(struct.unpack_from("<H", pd2, c_ev + 0x65 * 2)[0], 0x0001 | (6 << 8))     # move v6, v0
        self.assertEqual(struct.unpack_from("<H", pd2, c_ev + 0x72 * 2)[0], 0x0001 | (7 << 8))     # move v7, v0
        self.assertEqual(struct.unpack_from("<5H", pd2, c_ev + 0x7C * 2), (0x9B55, 0x0558, 0x0B38, 0x0005, 0x9A59))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_ev + 0x83 * 2), (0x0513, 11))
        self.assertEqual(struct.unpack_from("<5H", pd2, c_ev + 0x8F * 2), (0x0316, 20, 0x2071, 19, 0x0043))
        self.assertEqual(struct.unpack_from("<3H", pd2, c_ev + 0xA1 * 2), (0x4070, 16, 0x76B9))      # pointer(v9,v11,v6,v7)
        self.assertEqual(struct.unpack_from("<4H", pd2, c_ev + 0xA9 * 2), (0x2070, 1, 0x0029, 0x1070))
        self.assertEqual(
            struct.unpack_from("<26H", pd2, c_ev + 0xB3 * 2),
            (
                0x9A55, 0x0558, 0x0A38, 0x0017,  # if (!mDown) -> 0xcc
                0x9A55, 0x055A, 0x0A38, 0x000D,  # if (!mHold) -> 0xc6
                0x9A52, 0x0559, 0x0A3A, 0x0005,  # if (mDownSlot < 0) -> 0xc2
                0xCA12, 0x9A59, 0x0559,          # mDownSlot = -4
                0x9A55, 0x055A, 0x0A39, 0x0008,  # re-read mHold; if (mHold) -> 0xcc
                0x925C, 0x0558,                  # mDown = false
                0xFA12, 0x9A59, 0x0559,          # mDownSlot = -1
                0xDE28, 0x000E,                  # goto 0xa9 (hold(false); release()); return-void
            ),
        )

        # keep()V: outs bumped 2->4, try ranges updated, !scanning() mHold/mKeeper/mDownSlot<0 check, commit_lift
        self.assertEqual(struct.unpack_from("<H", pd2, c_k - 12)[0], 4)
        self.assertEqual(struct.unpack_from("<IHH", pd2, c_k + 152), (0x000E, 0x001F, 0x0011))
        self.assertEqual(struct.unpack_from("<IHH", pd2, c_k + 160), (0x002D, 0x0009, 0x0011))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_k), (0x051A, 4))                         # const-string v5, "2"
        self.assertEqual(
            struct.unpack_from("<12H", pd2, c_k + 0x1E * 2),
            (
                0x615C, 0x055A,                  # mHold = false
                0x615B, 0x055D,                  # mKeeper = null
                0x6352, 0x0559,                  # v3 = mDownSlot
                0x033A, 0x001D,                  # if (v3 < 0) -> 0x41 (commit_lift)
                0x1070, 2, 0x0006,               # off()
                0x000E,                          # return-void
            ),
        )
        self.assertEqual(struct.unpack_from("<3H", pd2, c_k + 0x2A * 2), (0x1071, 7, 0x0005))       # spot(v5)
        self.assertEqual(struct.unpack_from("<3H", pd2, c_k + 0x32 * 2), (0x2071, 8, 0x0043))       # Thread.sleep(16L)
        self.assertEqual(struct.unpack_from("<3H", pd2, c_k + 0x47 * 2), (0x4070, 16, 0x1116))      # pointer(false,0,0)

        # armLoop + OneOSSehTouch
        self.assertEqual(struct.unpack_from("<2H", pd2, c_al), (0x000E, 0x0000))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_sa), (0x000E, 0x0000))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_sd + 0x19 * 2), (0x0039, 0x0029))
        self.assertEqual(struct.unpack_from("<5H", pd2, c_su + 0x18 * 2), (0x011A, 2, 0x2071, 12, 0x0010))

    def test_r21_shell_roundtrip_and_check_dex(self):
        jar, _ = self._build_synthetic_r21_services_jar()
        patched, edits = mod.patch(jar, mode="both")
        with tempfile.TemporaryDirectory() as td:
            src_p = Path(td) / "src.jar"
            out_p = Path(td) / "shell_out.jar"
            src_p.write_bytes(jar)
            res = subprocess.run(
                [sys.executable, str(MOD_PATH), "--mode", "both", "--shell", str(src_p)],
                capture_output=True,
                text=True,
                check=True,
            )
            shell_txt = res.stdout
            self.assertIn(mod.sha256(jar), shell_txt)
            self.assertIn(f"expected={mod.sha256(patched)}", shell_txt)
            buf = bytearray(jar)
            for off, repl in edits:
                buf[off:off + len(repl)] = repl
            out_p.write_bytes(bytes(buf))
            self.assertEqual(out_p.read_bytes(), patched)

            # Verify fail-closed on truncated ZIP and unmatched DEX
            with self.assertRaises((ValueError, zipfile.BadZipFile)):
                mod.patch(jar[:100], mode="both")
            bad_bio = BytesIO()
            with zipfile.ZipFile(bad_bio, "w", compression=zipfile.ZIP_STORED) as bz:
                bz.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 128)
                bz.writestr("classes2.dex", b"dex\n039\x00" + b"\x00" * 128)
            with self.assertRaises(ValueError):
                mod.patch(bad_bio.getvalue(), mode="both")

            # Verify check-dex if SDK dexdump is present: rejects synthetic mock DEX without full header
            # and passes on the real compiled OneOSEdmStub.dex (which ships OneOSFpTouch/OneOSSehTouch).
            sdk = os.environ.get("ANDROID_HOME", "/opt/android-sdk")
            dexdumps = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump*")))
            if dexdumps:
                chk_mock = subprocess.run(
                    [sys.executable, str(ROOT / "scripts" / "check-dex.py"), str(out_p)],
                    capture_output=True,
                    text=True,
                )
                self.assertNotEqual(chk_mock.returncode, 0, chk_mock.stdout + chk_mock.stderr)
                self.assertIn("dexdump failed", chk_mock.stderr)

                edm_jar = Path(td) / "edm_check.jar"
                with zipfile.ZipFile(edm_jar, "w", compression=zipfile.ZIP_STORED) as zf:
                    zf.write(ROOT / "switcher" / "assets" / "OneOSEdmStub.dex", "classes.dex")
                chk_real = subprocess.run(
                    [sys.executable, str(ROOT / "scripts" / "check-dex.py"), str(edm_jar)],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(chk_real.returncode, 0, chk_real.stdout + chk_real.stderr)


    def test_malformed_30_byte_dex_cli_and_no_face_sleep_flag(self):
        with tempfile.TemporaryDirectory() as td:
            bad = Path(td) / "short.dex"
            bad.write_bytes(b"dex\n039\x00" + b"\x00" * 22)
            out = Path(td) / "out.jar"
            res = subprocess.run(
                [sys.executable, str(MOD_PATH), str(bad), str(out)],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertNotIn("Traceback", res.stderr + res.stdout)
            self.assertIn("coloros-services-fod-wake-patch:", res.stderr + res.stdout)

    def test_find_string_id_mutf8_and_surrogate_order(self):
        entries = [b"", b"\xc0\x80sentinel", b"2", "\U0001F600".encode("utf-8"), "\ufffd".encode("utf-8")]
        entries_sorted = sorted(entries, key=mod._mutf8_sort_key)
        dex = bytearray(4096)
        dex[:8] = b"dex\n039\x00"
        cur = 256
        offs = []
        for raw in entries_sorted:
            u = encode_uleb128(1)
            offs.append(cur)
            dex[cur:cur + len(u) + len(raw) + 1] = u + raw + b"\x00"
            cur += len(u) + len(raw) + 1
        sid_off = (cur + 3) & ~3
        for i, soff in enumerate(offs):
            struct.pack_into("<I", dex, sid_off + i * 4, soff)
        struct.pack_into("<I", dex, 32, len(dex))
        struct.pack_into("<II", dex, 56, len(entries_sorted), sid_off)
        self.assertEqual(mod.find_string_id(bytes(dex), "2"), entries_sorted.index(b"2"))
        self.assertEqual(mod.find_string_id(bytes(dex), "\U0001F600"), entries_sorted.index("\U0001F600".encode("utf-8")))
        self.assertEqual(mod.find_string_id(bytes(dex), "\ufffd"), entries_sorted.index("\ufffd".encode("utf-8")))


    def test_zip_comment_bounds_zip64_and_cli_argparser(self):
        jar, _ = self._build_synthetic_r21_services_jar()
        comment = b"fod-wake-zip-comment"
        eocd_orig = len(jar) - 22
        jar_c = bytearray(jar)
        struct.pack_into("<H", jar_c, eocd_orig + 20, len(comment))
        jar_commented = bytes(jar_c) + comment

        patched, _ = mod.patch(jar_commented, mode="both")
        self.assertEqual(len(jar_commented), len(patched))
        with zipfile.ZipFile(BytesIO(jar_commented)) as zf_in:
            entry = zf_in.getinfo("classes2.dex")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)

        with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
            mod.locate_stored_dex_in_zip(jar_commented[:10], entry)
        bad_bounds = bytearray(jar_commented)
        struct.pack_into("<I", bad_bounds, eocd_orig + 12, 0x7FFF0000)
        with self.assertRaisesRegex(ValueError, "central directory bounds"):
            mod.locate_stored_dex_in_zip(bytes(bad_bounds), entry)
        bad_zip64 = bytearray(jar_commented)
        struct.pack_into("<H", bad_zip64, eocd_orig + 10, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
            mod.locate_stored_dex_in_zip(bytes(bad_zip64), entry)

        res = subprocess.run([sys.executable, str(MOD_PATH)], capture_output=True, text=True)
        self.assertEqual(1, res.returncode)
        self.assertIn("coloros-services-fod-wake-patch:", res.stderr)
        self.assertNotIn("Traceback", res.stdout + res.stderr)

    def test_r28_armloop_and_seh_down_synthetic_and_shell_dispatch(self):
        lhbm_path = "/sys/class/lcd/panel/local_hbm"
        green_path = "/sys/class/lcd/panel/fp_green_circle"
        strings = [
            lhbm_path,                                                                # 0
            green_path,                                                               # 1
            "0",                                                                      # 2
            "1",                                                                      # 3
            "2",                                                                      # 4
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;",  # 5
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;", # 6
            "Ljava/lang/String;",                                                     # 7
            "Ljava/lang/Thread;",                                                     # 8
            "Ljava/lang/Object;",                                                     # 9
            "Ljava/lang/InterruptedException;",                                       # 10
            "Z", "V", "J",                                                            # 11..13
            "arm", "backlight", "brightness", "circle", "currentThread", "disarm",    # 14..19
            "equals", "green", "hold", "interrupt", "level", "off", "on",             # 20..26
            "oplusTouch", "read", "release", "repaint", "scanning", "seh", "sleep",   # 27..33
            "spot", "state", "write",                                                 # 34..36
        ]
        fp = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;"
        seh = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;"
        # Order MUST match test_r21 find_method_id calls: keep method names unique per class.
        methods = [
            (fp, "spot", ("V", ["Ljava/lang/String;"])),          # 0
            (fp, "backlight", ("V", ["Z"])),                      # 1
            (fp, "oplusTouch", ("V", ["Z"])),                     # 2
            (fp, "repaint", ("V", [])),                           # 3
            (fp, "scanning", ("Z", [])),                          # 4
            (fp, "hold", ("V", ["Z"])),                           # 5
            (fp, "off", ("V", [])),                               # 6
            (fp, "release", ("V", [])),                           # 7
            ("Ljava/lang/Thread;", "sleep", ("V", ["J"])),        # 8
            ("Ljava/lang/Thread;", "currentThread", ("Ljava/lang/Thread;", [])),  # 9
            ("Ljava/lang/Thread;", "interrupt", ("V", [])),       # 10
            (seh, "arm", ("V", [])),                              # 11
            (seh, "disarm", ("V", [])),                           # 12
            (seh, "green", ("Z", [])),                            # 13
            (seh, "read", ("Ljava/lang/String;", ["Ljava/lang/String;"])),        # 14
            (seh, "write", ("Z", ["Ljava/lang/String;", "Ljava/lang/String;"])),  # 15
            ("Ljava/lang/String;", "equals", ("Z", ["Ljava/lang/Object;"])),      # 16
            (seh, "brightness", ("V", ["F"])),                    # 17
            (seh, "circle", ("V", ["Z"])),                        # 18
            (seh, "level", ("F", ["F"])),                         # 19
            (seh, "on", ("Z", [])),                               # 20
            (seh, "seh", ("V", ["I"])),                           # 21
            (seh, "state", ("V", ["Z"])),                         # 22
        ]
        m_spot = 0
        m_sleep, m_cur, m_int = 8, 9, 10
        m_green, m_read, m_write, m_eq = 13, 14, 15, 16
        m_bright, m_circle, m_level, m_on, m_seh, m_state = 17, 18, 19, 20, 21, 22

        # Assemble minimal synthetic classes2.dex string/type/method tables first
        buf = bytearray(16384)
        buf[:8] = b"dex\n039\x00"
        s_off = 0x100
        s_table = []
        s_cur = 0x700
        for s in sorted(strings):
            raw_s = s.encode("utf-8")
            u = encode_uleb128(len(raw_s))
            s_table.append((s, s_cur))
            buf[s_cur:s_cur + len(u) + len(raw_s) + 1] = u + raw_s + b"\x00"
            s_cur += len(u) + len(raw_s) + 1
        sid_lookup = {s: idx for idx, (s, _) in enumerate(s_table)}
        for idx, (_, off) in enumerate(s_table):
            struct.pack_into("<I", buf, s_off + idx * 4, off)
        t_list = sorted({fp, seh, "Ljava/lang/String;", "Ljava/lang/Thread;", "Ljava/lang/Object;", "Ljava/lang/InterruptedException;", "Z", "V", "J"}, key=lambda t: sid_lookup[t])
        t_off = (s_off + len(strings) * 4 + 3) & ~3
        tid_lookup = {}
        for idx, t in enumerate(t_list):
            tid_lookup[t] = idx
            struct.pack_into("<I", buf, t_off + idx * 4, sid_lookup[t])
        m_off = t_off + len(t_list) * 4
        for idx, (c_name, m_name, _) in enumerate(methods):
            struct.pack_into("<HHI", buf, m_off + idx * 8, tid_lookup[c_name], 0, sid_lookup[m_name])

        sid_lhbm = sid_lookup[lhbm_path]
        sid_green = sid_lookup[green_path]
        sid_0, sid_1, sid_2 = sid_lookup["0"], sid_lookup["1"], sid_lookup["2"]

        # 1. Exact 61-unit OneOSFpTouch.armLoop()V code_item
        arm_insns = bytearray(61 * 2)
        arm_prolog = (
            mod.insn_const_string(0, sid_lhbm)
            + mod.insn_const_wide16(1, 300)
            + mod.insn_invoke_static_2(m_sleep, 1, 2)
        )
        arm_insns[0:len(arm_prolog)] = arm_prolog
        arm_insns[0x26 * 2:0x29 * 2] = mod.insn_invoke_static_1(m_spot, 4)
        arm_insns[0x38 * 2:0x3B * 2] = mod.insn_invoke_static_1(m_spot, 5)
        arm_hdr = struct.pack("<HHHHII", 8, 1, 3, 2, 0, 61)

        # 2. Exact 37-unit OneOSSehTouch.arm()V code_item
        seharm_insns = bytearray(37 * 2)
        seharm_insns[0:6] = mod.pack_units(0x0062, 0x0001, 0x001D)
        seharm_insns[0x0A * 2:0x22 * 2] = (
            mod.insn_invoke_static_0(m_on)
            + mod.insn_move_result(0)
            + mod.insn_if_nez(0, 3)
            + mod.insn_goto8(0x11)
            + mod.insn_invoke_static_1(m_state, 1)
            + mod.insn_invoke_static_0(m_green)
            + mod.insn_move_result(0)
            + mod.insn_if_nez(0, 9)
            + mod.insn_const_string(0, sid_lhbm)
            + mod.insn_const_string(1, sid_1)
            + mod.insn_invoke_static_2(m_write, 0, 1)
            + mod.insn_return_void()
        )
        seharm_hdr = struct.pack("<HHHHII", 3, 0, 2, 2, 0, 37)

        # 3. Exact 67-unit OneOSSehTouch.up()V code_item
        sehup_insns = bytearray(67 * 2)
        sehup_insns[0x0D * 2:0x15 * 2] = (
            mod.insn_const4(0, 1)
            + mod.insn_invoke_static_1(m_seh, 0)
            + mod.insn_const4(0, 0)
            + mod.insn_invoke_static_1(m_circle, 0)
        )
        sehup_insns[0x19 * 2:0x1B * 2] = mod.insn_const_string(3, sid_0)
        sehup_insns[0x1D * 2:0x22 * 2] = mod.insn_const_string(1, sid_green) + mod.insn_invoke_static_2(m_write, 1, 3)
        sehup_insns[0x2E * 2:0x39 * 2] = (
            mod.pack_units(0x0163, 0x057A)
            + mod.insn_if_eqz(1, 4)
            + mod.insn_const_string(3, sid_1)
            + mod.insn_const_string(1, sid_lhbm)
            + mod.insn_invoke_static_2(m_write, 1, 3)
        )
        sehup_hdr = struct.pack("<HHHHII", 4, 0, 2, 0, 0, 67)

        # 4. Exact 130-unit OneOSSehTouch.down()V code_item
        down_insns = bytearray(130 * 2)
        down_sleep = (
            mod.insn_invoke_static_2(m_sleep, 2, 3)
            + mod.insn_goto8(8)
            + mod.insn_invoke_static_0(m_cur)
            + mod.insn_move_result_object(0)
            + mod.pack_units(0x106E, m_int, 0x0000)
        )
        down_insns[0x0D * 2:0x40 * 2] = (
            mod.insn_const_string(0, sid_0)
            + mod.insn_const_string(1, sid_lhbm)
            + mod.insn_invoke_static_1(m_read, 1)
            + mod.insn_move_result_object(2)
            + mod.pack_units(0x206E, m_eq, 0x0020)
            + mod.insn_move_result(0)
            + mod.insn_const_wide16(2, 40)
            + mod.insn_const_string(4, sid_1)
            + mod.insn_if_eqz(0, 0x10)
            + mod.insn_invoke_static_2(m_write, 1, 4)
            + down_sleep
            + mod.insn_invoke_static_0(m_green)
            + mod.insn_move_result(0)
            + mod.insn_const4(5, 0)
            + mod.insn_const4(6, 1)
            + mod.insn_if_nez(0, 0x0C)
            + mod.insn_const_string(0, sid_2)
            + mod.insn_invoke_static_2(m_write, 1, 0)
            + mod.insn_move_result(0)
            + mod.insn_if_eqz(0, 4)
            + mod.pack_units(0x6001)
            + mod.insn_goto8(2)
            + mod.pack_units(0x5001)
        )
        down_insns[0x40 * 2:0x4E * 2] = (
            mod.insn_invoke_static_0(m_green)
            + mod.insn_move_result(1)
            + mod.insn_if_eqz(1, 0x0C)
            + mod.insn_const_string(0, sid_green)
            + mod.insn_invoke_static_2(m_write, 0, 4)
            + mod.insn_move_result(0)
            + mod.pack_units(0x006A, 0x0580)
        )
        down_insns[0x60 * 2:0x6B * 2] = (
            mod.insn_invoke_static_1(m_level, 0)
            + mod.insn_move_result(0)
            + mod.pack_units(0x012D, 0x0100)
            + mod.insn_if_lez(1, 3)
            + mod.pack_units(0x6501)
            + mod.pack_units(0x056A, 0x057B)
        )
        down_insns[0x6F * 2:0x82 * 2] = (
            mod.insn_invoke_static_1(m_bright, 0)
            + down_sleep
            + mod.insn_const4(0, 2)
            + mod.insn_invoke_static_1(m_seh, 0)
            + mod.insn_return_void()
        )
        down_hdr = struct.pack("<HHHHII", 7, 0, 2, 2, 0, 130)

        c_arm = (s_cur + 3) & ~3
        buf[c_arm:c_arm + 16 + len(arm_insns)] = arm_hdr + arm_insns
        c_seharm = (c_arm + 16 + len(arm_insns) + 3) & ~3
        buf[c_seharm:c_seharm + 16 + len(seharm_insns)] = seharm_hdr + seharm_insns
        c_sehup = (c_seharm + 16 + len(seharm_insns) + 3) & ~3
        buf[c_sehup:c_sehup + 16 + len(sehup_insns)] = sehup_hdr + sehup_insns
        c_down = (c_sehup + 16 + len(sehup_insns) + 3) & ~3
        buf[c_down:c_down + 16 + len(down_insns)] = down_hdr + down_insns
        dex_size = (c_down + 16 + len(down_insns) + 3) & ~3
        dex = bytearray(buf[:dex_size])
        struct.pack_into("<I", dex, 32, dex_size)
        struct.pack_into("<IIIIIII", dex, 56, len(strings), s_off, len(t_list), t_off, 0, 0, 0)
        struct.pack_into("<II", dex, 88, len(methods), m_off)
        dex[12:32] = hashlib.sha1(dex[32:]).digest()
        struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]) & 0xffffffff)

        bio = BytesIO()
        with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_STORED) as zf:
            zf.writestr("classes2.dex", bytes(dex))
        patched, _ = mod.patch(bio.getvalue(), mode="fod")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            pd2 = zf.read("classes2.dex")
        self.assertEqual(struct.unpack_from("<2H", pd2, c_arm + 16), (0x000E, 0x0000))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_seharm + 16), (0x000E, 0x0000))
        self.assertEqual(pd2[c_sehup + 16 + 0x2E * 2:c_sehup + 16 + 0x34 * 2], b"\x00" * 12)
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x1D * 2), (0x0216, 20))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x1F * 2), (0x0613, 15))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x33 * 2), (0x0039, 0x7D - 0x33))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x35 * 2), (0x4532, 9))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x48 * 2), (0x063C, (0x22 - 0x48) & 0xFFFF))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x57 * 2), (0x0216, 40))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x68 * 2), (0x013C, 5))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x6A * 2), (0x056A, 0x057B))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_down + 16 + 0x6D * 2), (0x066A, 0x057B))


if __name__ == "__main__":
    unittest.main()
