#!/usr/bin/env python3
"""Unit tests for scripts/coloros-services-fod-wake-patch.py and guest_prepare.sh wiring."""

import hashlib
import importlib.util
from io import BytesIO
from pathlib import Path
import struct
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
        self.assertIn("26132857dfab871519d490fdc96216b2255756c93be7b929d290609eda192cd0", sh)
        self.assertIn("9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305", sh)
        self.assertIn("edd8ec3ecfcebafd586fb8a622c4367207f2f54535e7ce7176df958ab18b1005", sh)
        self.assertIn("mkdir -p /data/vendor_de/90/facedata /data/vendor_de/90/fpdata", sh)
        self.assertIn("face_vendor_data_file", sh)

    def test_synthetic_jar_patch_r21_variant_and_combined_mode(self):
        # Synthetic r21 classes2.dex (uses "/sys/class/backlight", armLoop, OneOSSehTouch)
        strings = [
            "/sys/class/backlight",                                                  # 0
            "/sys/class/lcd/panel/local_hbm",                                        # 1
            "0",                                                                     # 2
            "1",                                                                     # 3
            "2",                                                                     # 4
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;", # 5
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;",# 6
            "Ljava/lang/String;",                                                    # 7
            "Ljava/lang/Thread;",                                                    # 8
            "arm",                                                                   # 9
            "backlight",                                                             # 10
            "brightness",                                                            # 11
            "equals",                                                                # 12
            "hold",                                                                  # 13
            "off",                                                                   # 14
            "on",                                                                    # 15
            "oplusTouch",                                                            # 16
            "read",                                                                  # 17
            "release",                                                               # 18
            "repaint",                                                               # 19
            "scanning",                                                              # 20
            "seh",                                                                   # 21
            "sleep",                                                                 # 22
            "spot",                                                                  # 23
            "write",                                                                 # 24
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
        struct.pack_into("<I", dex2, type_ids_off + 0, 5)   # 0: OneOSFpTouch
        struct.pack_into("<I", dex2, type_ids_off + 4, 6)   # 1: OneOSSehTouch
        struct.pack_into("<I", dex2, type_ids_off + 8, 7)   # 2: String
        struct.pack_into("<I", dex2, type_ids_off + 12, 8)  # 3: Thread
        method_ids_off = 1500
        methods = [
            (0, 10),  # 0: OneOSFpTouch.backlight
            (0, 13),  # 1: OneOSFpTouch.hold
            (0, 14),  # 2: OneOSFpTouch.off
            (0, 16),  # 3: OneOSFpTouch.oplusTouch
            (0, 18),  # 4: OneOSFpTouch.release
            (0, 19),  # 5: OneOSFpTouch.repaint
            (0, 20),  # 6: OneOSFpTouch.scanning
            (0, 23),  # 7: OneOSFpTouch.spot
            (3, 22),  # 8: Thread.sleep
            (1, 9),   # 9: OneOSSehTouch.arm
            (1, 15),  # 10: OneOSSehTouch.on
            (1, 17),  # 11: OneOSSehTouch.read
            (1, 24),  # 12: OneOSSehTouch.write
            (1, 11),  # 13: OneOSSehTouch.brightness
            (1, 21),  # 14: OneOSSehTouch.seh
            (2, 12),  # 15: String.equals
        ]
        for idx, (tid, sid) in enumerate(methods):
            struct.pack_into("<HHI", dex2, method_ids_off + idx * 8, tid, 0, sid)
        struct.pack_into("<I", dex2, 32, len(dex2))
        struct.pack_into("<II", dex2, 56, len(strings), string_ids_off)
        struct.pack_into("<II", dex2, 64, 4, type_ids_off)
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
            + mod.pack_units(0x345C, 0x055A)
        )
        dex2[c_h:c_h + len(hold_prolog)] = hold_prolog

        # backlight at 2400 (152 units)
        c_bl = 2400
        struct.pack_into("<HHHHII", dex2, c_bl - 16, 12, 2, 3, 2, 0, 152)
        dex2[c_bl + 2 * 2:c_bl + 4 * 2] = mod.insn_const_string(1, 0)  # "/sys/class/backlight"
        struct.pack_into("<HHH", dex2, c_bl + 0x54 * 2, 0x06DA, 0x0606, 0x06DB)
        struct.pack_into("<H", dex2, c_bl + 0x75 * 2, 0x000E)

        # event at 3000 (205 units)
        c_ev = 3000
        struct.pack_into("<HHHHII", dex2, c_ev - 16, 13, 4, 4, 0, 0, 205)
        ev_fail = (
            mod.insn_if_nez(11, 0x0E)
            + mod.insn_invoke_direct_2(1, 9, 2)
            + mod.insn_invoke_direct_1(2, 9)
            + mod.pack_units(0x9A59, 0x055C, 0x000E)
        )
        dex2[c_ev + 0xBE * 2:c_ev + 0xBE * 2 + len(ev_fail)] = ev_fail

        # armLoop at 3600 (61 units)
        c_al = 3600
        struct.pack_into("<HHHHII", dex2, c_al - 16, 8, 1, 2, 2, 0, 61)
        dex2[c_al:c_al + 14] = (
            mod.insn_const_string(0, 1)
            + mod.insn_const_wide16(1, 300)
            + mod.insn_invoke_static_2(8, 1, 2)
        )

        # OneOSSehTouch.arm at 4000 (15 units)
        c_sa = 4000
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

        # OneOSSehTouch.down at 4400 (71 units)
        c_sd = 4400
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

        # OneOSSehTouch.up at 4800 (30 units)
        c_su = 4800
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
        jar = bio.getvalue()

        for mode_name in ("fod", "freezer", "both"):
            patched_m, _ = mod.patch(jar, mode=mode_name)
            with zipfile.ZipFile(BytesIO(patched_m)) as zf:
                self.assertIsNone(zf.testzip())
                md1 = zf.read("classes.dex")
                # Face 5 s sleep applied in every mode (fod, freezer, both)
                self.assertEqual(struct.unpack_from("<5H", md1, c_face + 0x20 * 2), (0x0416, 5000, 0x2071, 1, 0x0054))
                self.assertEqual(struct.unpack_from("<4H", md1, c_face + 0x2B * 2), (0x0412, 0x3072, 0x0077, 0x0463))

        patched, _ = mod.patch(jar, mode="both")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            pd1 = zf.read("classes.dex")
            pd2 = zf.read("classes2.dex")
        self.assertEqual(pd1[1000:1026], b"\x00" * 26)
        self.assertEqual(struct.unpack_from("<3H", pd2, c_h + 2 * 2), (0x2070, 0, 0x0043))       # hold: backlight first
        self.assertEqual(struct.unpack_from("<3H", pd2, c_bl + 0x61 * 2), (0x2070, 3, 0x00BA))   # backlight: oplusTouch(true) on dark screen
        self.assertEqual(struct.unpack_from("<2H", pd2, c_bl + 0x68 * 2), (0x0B36, 3))           # backlight loop: if-gt v11, v0
        self.assertEqual(struct.unpack_from("<2H", pd2, c_al), (0x000E, 0x0000))                  # armLoop disabled
        self.assertEqual(struct.unpack_from("<2H", pd2, c_sa), (0x000E, 0x0000))                  # OneOSSehTouch.arm disabled
        self.assertEqual(struct.unpack_from("<2H", pd2, c_sd + 0x19 * 2), (0x0039, 0x0029))      # OneOSSehTouch.down fast path
        self.assertEqual(struct.unpack_from("<5H", pd2, c_su + 0x18 * 2), (0x011A, 2, 0x2071, 12, 0x0010))  # OneOSSehTouch.up -> "0"
        self.assertEqual(struct.unpack_from("<5H", pd2, c_ev + (0xBE + 5) * 2), (0x1070, 4, 0x0009, 0x0000, 0x0000))


if __name__ == "__main__":
    unittest.main()
