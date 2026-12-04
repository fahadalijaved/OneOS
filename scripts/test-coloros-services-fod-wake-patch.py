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
        self.assertIn("f6a83fb6a94e2f58f7bec6b3a64572f5a198325b178259d2315c2329813acd57", sh)
        self.assertIn("7c360b2ee3fc83e86a0be06b7acff41d911059258d95026ef4c3699e9d64343e", sh)
        self.assertIn("be2d70b2dfcbc075a5f01fa249ed23b2844e02446202951d6b6153d6654618ca", sh)

    def test_synthetic_jar_patch_r21_variant_and_combined_mode(self):
        # Synthetic r21 classes2.dex (no persist.oneos.fp_backlight_boost string, uses sehAt + "/sys/class/backlight")
        strings = [
            "/sys/class/backlight",
            "2",
            "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;",
            "Ljava/lang/Thread;",
            "backlight",
            "hold",
            "off",
            "oplusTouch",
            "release",
            "repaint",
            "scanning",
            "sehAt",
            "sleep",
            "spot",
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
        struct.pack_into("<I", dex2, type_ids_off + 0, 2)  # OneOSFpTouch
        struct.pack_into("<I", dex2, type_ids_off + 4, 3)  # Thread
        method_ids_off = 800
        methods = [
            (0, 4),   # 0: backlight
            (0, 5),   # 1: hold
            (0, 6),   # 2: off
            (0, 7),   # 3: oplusTouch
            (0, 8),   # 4: release
            (0, 9),   # 5: repaint
            (0, 10),  # 6: scanning
            (0, 11),  # 7: sehAt
            (0, 13),  # 8: spot
            (1, 12),  # 9: Thread.sleep
        ]
        for idx, (tid, sid) in enumerate(methods):
            struct.pack_into("<HHI", dex2, method_ids_off + idx * 8, tid, 0, sid)
        struct.pack_into("<I", dex2, 32, len(dex2))
        struct.pack_into("<II", dex2, 56, len(strings), string_ids_off)
        struct.pack_into("<II", dex2, 64, 2, type_ids_off)
        struct.pack_into("<II", dex2, 88, len(methods), method_ids_off)

        # hold at 1200 (59 units)
        c_h = 1200
        struct.pack_into("<HHHHII", dex2, c_h - 16, 5, 2, 3, 1, 0, 59)
        hold_prolog = (
            mod.insn_if_eqz(4, 0x25)
            + mod.insn_const_string(4, 1)  # "2"
            + mod.insn_invoke_static_1(8, 4)
            + mod.insn_const4(4, 1)
            + mod.insn_invoke_direct_2(0, 3, 4)
            + mod.pack_units(0x0071, 5, 0x0000)
            + mod.pack_units(0x345C, 0x055A)
        )
        dex2[c_h:c_h + len(hold_prolog)] = hold_prolog

        # backlight at 1500 (152 units)
        c_bl = 1500
        struct.pack_into("<HHHHII", dex2, c_bl - 16, 12, 2, 3, 2, 0, 152)
        dex2[c_bl + 2 * 2:c_bl + 4 * 2] = mod.insn_const_string(1, 0)  # "/sys/class/backlight"
        struct.pack_into("<HHH", dex2, c_bl + 0x54 * 2, 0x06DA, 0x0606, 0x06DB)
        struct.pack_into("<H", dex2, c_bl + 0x75 * 2, 0x000E)

        # pointer anchor at 2200
        c_ptr = 2200
        ptr_blk = (
            mod.pack_units(0x1438, 0x0058)
            + mod.insn_invoke_direct_2(3, 1, 6)
            + mod.insn_invoke_static_1(7, 0)
            + mod.pack_units(0x100B, 0x0331, 0x0B10, 0x033A, 0x0004, 0x6301, 0x0228, 0x4301)
            + mod.pack_units(0x135C, 0x0565)
        )
        dex2[c_ptr:c_ptr + len(ptr_blk)] = ptr_blk

        # event at 2600 (205 units)
        c_ev = 2600
        struct.pack_into("<HHHHII", dex2, c_ev - 16, 13, 4, 4, 0, 0, 205)
        ev_fail = (
            mod.insn_if_nez(11, 0x0E)
            + mod.insn_invoke_direct_2(1, 9, 2)
            + mod.insn_invoke_direct_1(2, 9)
            + mod.pack_units(0x9A59, 0x055C, 0x000E)
        )
        dex2[c_ev + 0xBE * 2:c_ev + 0xBE * 2 + len(ev_fail)] = ev_fail
        dex2[12:32] = hashlib.sha1(dex2[32:]).digest()
        struct.pack_into("<I", dex2, 8, zlib.adler32(dex2[12:]))

        # Build ZIP with r13 classes.dex + r21 classes2.dex
        r13_jar = build_synthetic_services_jar()
        with zipfile.ZipFile(BytesIO(r13_jar)) as zf:
            d1 = zf.read("classes.dex")
        bio = BytesIO()
        with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_STORED) as zf:
            zf.writestr("classes.dex", d1)
            zf.writestr("classes2.dex", bytes(dex2))
        jar = bio.getvalue()

        patched, edits = mod.patch(jar, mode="both")
        self.assertEqual(len(patched), len(jar))
        self.assertEqual(len(edits), 12)
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            pd2 = zf.read("classes2.dex")
        self.assertEqual(struct.unpack_from("<2H", pd2, c_bl + 0x65 * 2), (0x0B36, 3))
        self.assertEqual(struct.unpack_from("<5H", pd2, c_ev + (0xBE + 5) * 2), (0x1070, 4, 0x0009, 0x0000, 0x0000))
        self.assertEqual(struct.unpack_from("<2H", pd2, c_ptr + 2 * 2), (0x1016, 450))


if __name__ == "__main__":
    unittest.main()
