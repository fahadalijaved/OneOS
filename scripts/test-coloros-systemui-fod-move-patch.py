#!/usr/bin/env python3
"""Unit tests for scripts/coloros-systemui-fod-move-patch.py and guest_prepare.sh wiring."""

import hashlib
import importlib.util
from io import BytesIO
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
MOD_PATH = ROOT / "scripts" / "coloros-systemui-fod-move-patch.py"
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"

spec = importlib.util.spec_from_file_location("fod_move_patch", MOD_PATH)
fod_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fod_mod)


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


def build_minimal_APK_for_fod_patch(duplicate_doze: bool = False) -> bytes:
    """Build a valid ZIP-stored classes.dex + classes2.dex + classes3.dex + classes7.dex APK with Signing Block."""
    # 1. Synthetic classes.dex with DozeService.setDozeScreenState(I)V at 512 (68 or 80 units)
    dex1 = bytearray(2048)
    dex1[:8] = b"dex\n039\x00"
    struct.pack_into("<I", dex1, 32, len(dex1))
    d_code = 512
    struct.pack_into("<HHHHII", dex1, d_code - 16, 4, 2, 3, 0, 0, 80 if duplicate_doze else 68)
    doze_unit = (
        fod_mod.insn_const4(0, 3)
        + fod_mod.pack_units(0x0332, 5)
        + fod_mod.insn_const4(0, 4)
        + fod_mod.pack_units(0x0333, 8)
        + fod_mod.pack_units(0x0014, 0xC28F, 0x3DF5)
        + fod_mod.insn_invoke_super_2(0x0A97, 2, 0)
    )
    doze_insns = doze_unit * (2 if duplicate_doze else 1)
    dex1[d_code:d_code + len(doze_insns)] = doze_insns
    dex1[12:32] = hashlib.sha1(dex1[32:]).digest()
    struct.pack_into("<I", dex1, 8, zlib.adler32(dex1[12:]))

    # 1b. Synthetic classes2.dex with Clock.onAttachedToWindow (at 256) and onDetachedFromWindow (at 512)
    dex2 = bytearray(2048)
    dex2[:8] = b"dex\n039\x00"
    struct.pack_into("<I", dex2, 32, len(dex2))
    dex2[256:256 + len(fod_mod.CLOCK_ATTACH_RED_ONE_TAIL)] = fod_mod.CLOCK_ATTACH_RED_ONE_TAIL
    dex2[512:512 + len(fod_mod.CLOCK_DETACH_RED_ONE_TAIL)] = fod_mod.CLOCK_DETACH_RED_ONE_TAIL
    dex2[12:32] = hashlib.sha1(dex2[32:]).digest()
    struct.pack_into("<I", dex2, 8, zlib.adler32(dex2[12:]))

    # 2. Synthetic classes3.dex with OplusWakeUpController, updateFpIconAlpha$1, OnScreenFpSwitchHelper
    # Keep string table sorted in UTF-8 order for binary search!
    strings = [
        "continue_using_fp_while_screen_off",
        "getDefaultSensor",
        "getMotionSensorType",
        "notifyWakeUpCallback",
        "registerAMDSensor",
        "registerProximitySensor",
        "setHideAlarm",
        "unregisterAMDSensor",
        "unregisterProximitySensor",
    ]
    dex3 = bytearray(12288)
    dex3[:8] = b"dex\n039\x00"

    s_offs = []
    cur = 256
    for s in strings:
        raw = s.encode("utf-8")
        uleb = encode_uleb128(len(s))
        s_offs.append(cur)
        dex3[cur:cur + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
        cur += len(uleb) + len(raw) + 1

    string_ids_off = 560
    for i, soff in enumerate(s_offs):
        struct.pack_into("<I", dex3, string_ids_off + i * 4, soff)

    method_ids_off = 640
    struct.pack_into("<HHI", dex3, method_ids_off + 0, 3, 1, 1)   # mid=0: SensorManager.getDefaultSensor
    struct.pack_into("<HHI", dex3, method_ids_off + 8, 7, 2, 2)   # mid=1: getMotionSensorType
    struct.pack_into("<HHI", dex3, method_ids_off + 16, 7, 3, 3)  # mid=2: notifyWakeUpCallback
    struct.pack_into("<HHI", dex3, method_ids_off + 24, 7, 4, 4)  # mid=3: registerAMDSensor
    struct.pack_into("<HHI", dex3, method_ids_off + 32, 7, 5, 5)  # mid=4: registerProximitySensor
    struct.pack_into("<HHI", dex3, method_ids_off + 40, 7, 6, 6)  # mid=5: setHideAlarm
    struct.pack_into("<HHI", dex3, method_ids_off + 48, 7, 7, 7)  # mid=6: unregisterAMDSensor
    struct.pack_into("<HHI", dex3, method_ids_off + 56, 7, 8, 8)  # mid=7: unregisterProximitySensor

    struct.pack_into("<I", dex3, 32, len(dex3))
    struct.pack_into("<II", dex3, 56, len(strings), string_ids_off)
    struct.pack_into("<II", dex3, 88, 8, method_ids_off)

    # amdSensorListener.onSensorChanged at 900
    c1 = 900
    struct.pack_into("<HHHHII", dex3, c1 - 16, 10, 2, 4, 0, 0, 294)
    struct.pack_into("<HH", dex3, c1 + 25 * 2, 0x8854, 0x1234)
    struct.pack_into("<HHH", dex3, c1 + 27 * 2, 0x206E, 0x0002, 0x0048)
    struct.pack_into("<HHHH", dex3, c1 + 260 * 2, 0x0015, 0x4000, 0x092E, 0x0009)
    struct.pack_into("<HH", dex3, c1 + 279 * 2, 0x895C, 0x5678)
    struct.pack_into("<H", dex3, c1 + 284 * 2, 0x000E)

    # getMotionSensorType at 1800
    c2 = 1800
    struct.pack_into("<HHHHII", dex3, c2 - 16, 5, 1, 3, 1, 0, 73)
    tail_motion = (
        fod_mod.pack_units(0x0414, 65612 & 0xFFFF, 65612 >> 16)
        + fod_mod.insn_return(4)
        + fod_mod.pack_units(0x0414, 33171026 & 0xFFFF, 33171026 >> 16)
        + fod_mod.insn_return(4)
    )
    dex3[c2 + 65 * 2:c2 + 73 * 2] = tail_motion

    # registerAMDSensor at 2200
    c3 = 2200
    struct.pack_into("<HHHHII", dex3, c3 - 16, 7, 1, 5, 0, 0, 34)
    reg_amd = fod_mod.pack_units(
        0x6054, 0x2468,         # u=10: iget-object v0, v6, sensorManager (0x2468)
        0x1112,                 # u=12: const/4 v1, 1
        0x0038, 18,             # u=13: if-eqz v0, +18
        0x6254, 0x1357,         # u=15: iget-object v2, v6, amdSensorListener
        0x1070, 0x0001, 0x0006, # u=17: invoke-direct {v6}, getMotionSensorType (mid=1)
        0x030A,                 # u=20: move-result v3
        0x306E, 0x0000, 0x0130, # u=21: invoke-virtual {v0, v3, v1}, getDefaultSensor (mid=0)
    )
    dex3[c3 + 10 * 2:c3 + 10 * 2 + len(reg_amd)] = reg_amd

    # registerWakeUpMonitor at 2600 (374 units)
    c4 = 2600
    struct.pack_into("<HHHHII", dex3, c4 - 16, 11, 1, 5, 0, 0, 374)
    struct.pack_into("<H", dex3, c4 + 0x6F * 2, 0x0162)
    pat_reg = (
        fod_mod.insn_goto8(4)
        + fod_mod.insn_invoke_virtual_1(3, 10)
        + fod_mod.insn_invoke_virtual_1(4, 10)
    )
    dex3[c4 + 0xA8 * 2:c4 + 0xA8 * 2 + len(pat_reg)] = pat_reg

    # unregisterWakeUpMonitor at 3600 (153 units)
    c5 = 3600
    struct.pack_into("<HHHHII", dex3, c5 - 16, 8, 1, 5, 0, 0, 153)
    struct.pack_into("<H", dex3, c5 + 0x45 * 2, 0x0262)
    pat_unreg = (
        fod_mod.insn_goto8(4)
        + fod_mod.insn_invoke_virtual_1(6, 7)
        + fod_mod.insn_invoke_virtual_1(7, 7)
    )
    dex3[c5 + 0x5A * 2:c5 + 0x5A * 2 + len(pat_unreg)] = pat_unreg

    # updateFpIconAlpha$1.run at 4200 (1316 units)
    c6 = 4200
    struct.pack_into("<HHHHII", dex3, c6 - 16, 17, 1, 5, 0, 0, 1316)
    pat_auth = fod_mod.pack_units(0x0639, 12, 0x0B38, 4, 0x0838, 8, 0x0A39, 6, 0x0739, 4, 0x0938, 112)
    dex3[c6 + 0x1BE * 2:c6 + 0x1BE * 2 + len(pat_auth)] = pat_auth

    # OnScreenFpSwitchHelper.<init> at 7200 (475 units, tries=1)
    c7 = 7200
    struct.pack_into("<HHHHII", dex3, c7 - 16, 23, 2, 6, 1, 0, 475)
    struct.pack_into("<HH", dex3, c7 + 0x12B * 2, 0x041A, 0)  # string@0 = continue_using_fp_while_screen_off
    cont_tail = fod_mod.pack_units(0x0438, 3, 0x0328, 0x3401, 0x0228, 0x2401, 0x145C)
    dex3[c7 + 0x13B * 2:c7 + 0x13B * 2 + len(cont_tail)] = cont_tail

    dex3[12:32] = hashlib.sha1(dex3[32:]).digest()
    struct.pack_into("<I", dex3, 8, zlib.adler32(dex3[12:]))

    # 3. Synthetic classes7.dex with BiometricAuthIconViewModel.getCoexIconViewAsset at 512 (47 units)
    dex7 = bytearray(2048)
    dex7[:8] = b"dex\n039\x00"
    struct.pack_into("<I", dex7, 32, len(dex7))
    c_coex = 512
    struct.pack_into("<HHHHII", dex7, c_coex - 16, 6, 6, 1, 0, 0, 47)
    coex_tail = fod_mod.pack_units(
        0x0014, 0x0061, 0x7F12,
        0x0338, 7,
        0x0138, 5,
        0x0014, 0x005E, 0x7F12,
        0x000F,
    )
    dex7[c_coex + 0x24 * 2:c_coex + 0x24 * 2 + len(coex_tail)] = coex_tail
    dex7[12:32] = hashlib.sha1(dex7[32:]).digest()
    struct.pack_into("<I", dex7, 8, zlib.adler32(dex7[12:]))

    bio = BytesIO()
    with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("AndroidManifest.xml", b"manifest")
        zf.writestr("classes.dex", bytes(dex1))
        zf.writestr("classes2.dex", bytes(dex2))
        zf.writestr("classes3.dex", bytes(dex3))
        zf.writestr("classes7.dex", bytes(dex7))
    raw_zip = bio.getvalue()

    eocd = len(raw_zip) - 22
    cd_off = struct.unpack_from("<I", raw_zip, eocd + 16)[0]
    sig_block = b"APK Sig Block 42" * 4
    out = bytearray()
    out += raw_zip[:cd_off]
    out += sig_block
    out += raw_zip[cd_off:eocd]
    new_eocd = bytearray(raw_zip[eocd:])
    struct.pack_into("<I", new_eocd, 16, cd_off + len(sig_block))
    out += new_eocd
    return bytes(out)


class ColorOSSystemUiFodMovePatchTest(unittest.TestCase):
    def test_synthetic_apk_patch_preserves_size_and_signing_block_and_updates_opcodes(self):
        apk = build_minimal_APK_for_fod_patch()
        patched, edits = fod_mod.patch(apk)
        self.assertEqual(len(patched), len(apk))
        self.assertEqual(len(edits), 23)
        self.assertIn(b"APK Sig Block 42" * 4, patched)

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex1 = zf.read("classes.dex")
            dex2 = zf.read("classes2.dex")
            dex3 = zf.read("classes3.dex")
            dex7 = zf.read("classes7.dex")

        for d in (dex1, dex2, dex3, dex7):
            self.assertEqual(d[12:32], hashlib.sha1(d[32:]).digest())
            self.assertEqual(struct.unpack_from("<I", d, 8)[0], zlib.adler32(d[12:]))

        # Verify Clock.onAttachedToWindow & onDetachedFromWindow Red-One gates are NOP'd
        self.assertEqual(dex2[256 + 18:256 + 22], b"\x00\x00\x00\x00")
        self.assertEqual(dex2[512 + 18:512 + 22], b"\x00\x00\x00\x00")

        # Verify DozeService.setDozeScreenState u=6..11 maps 3/4 -> Display.STATE_DOZE (3) with 0.121f
        du = struct.unpack_from("<6H", dex1, 512 + 6 * 2)
        self.assertEqual(du[0:2], (0x0015, 0x3DF8))
        self.assertEqual(du[2:5], (0x206F, 0x0A97, 0x0002))
        self.assertEqual(du[5], 0x3312)

        # Verify getMotionSensorType queries Wake Up Motion 65590 with fallback to Tilt Detector 22
        mh = struct.unpack_from("<15H", dex3, 1800)
        self.assertEqual(mh[0:3], (0x106E, 5, 4))          # setHideAlarm()
        self.assertEqual(mh[3:5], (0x4054, 0x2468))        # iget-object v0, v4, sensorManager
        self.assertEqual(mh[5:8], (0x0114, 0x0036, 0x0001))# const v1, 65590
        self.assertEqual(mh[8], 0x1212)                    # const/4 v2, 1
        self.assertEqual(mh[9:12], (0x306E, 0, 0x0210))    # getDefaultSensor(v1, v2)
        self.assertEqual(mh[12], 0x000C)                   # move-result-object v0
        mt = struct.unpack_from("<8H", dex3, 1800 + 65 * 2)
        self.assertEqual(mt[0:3], (0x0413, 22, 0x040F))    # fallback 22
        self.assertEqual(mt[5], 0x010F)                    # return 65590

        # Verify registerWakeUpMonitor u=0x6f jumps straight to u=0xa9 (registerAMDSensor)
        self.assertEqual(struct.unpack_from("<2H", dex3, 2600 + 0x6F * 2), (0x3A28, 0x0000))
        # Verify unregisterWakeUpMonitor u=0x45 jumps straight to u=0x5b (unregisterAMDSensor)
        self.assertEqual(struct.unpack_from("<2H", dex3, 3600 + 0x45 * 2), (0x1628, 0x0000))
        # Verify updateFpIconAlpha$1.run u=0x1c6 (authWhileOff) is NOP'd
        self.assertEqual(struct.unpack_from("<2H", dex3, 4200 + 0x1C6 * 2), (0x0000, 0x0000))
        # Verify OnScreenFpSwitchHelper.<init> u=0x13e forces continueUsingFp = true (move v4, v2)
        self.assertEqual(struct.unpack_from("<H", dex3, 7200 + 0x13E * 2)[0], 0x2401)

        # Verify BiometricAuthIconViewModel.getCoexIconViewAsset returns -1 (const/4 v0, -1; return v0)
        cu = struct.unpack_from("<3H", dex7, 512)
        self.assertEqual(cu, (0xF012, 0x000F, 0x0000))

    def test_duplicate_doze_prologue_r21_variant(self):
        apk = build_minimal_APK_for_fod_patch(duplicate_doze=True)
        patched, edits = fod_mod.patch(apk)
        self.assertEqual(len(patched), len(apk))
        self.assertEqual(len(edits), 24)
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex1 = zf.read("classes.dex")
        du = struct.unpack_from("<6H", dex1, 512 + 6 * 2)
        self.assertEqual(du[0:2], (0x0015, 0x3DF8))
        self.assertEqual(du[2:5], (0x206F, 0x0A97, 0x0002))
        self.assertEqual(du[5], 0x3312)
        self.assertEqual(dex1[512 + 12 * 2:512 + 24 * 2], b"\x00" * 24)

    def test_guest_prepare_wires_fod_move_patch_hashes(self):
        sh = PREPARE_SH.read_text(encoding="utf-8")
        self.assertIn("coloros_systemui_fod_move_expected()", sh)
        self.assertIn("coloros_systemui_fod_move_patch()", sh)
        self.assertIn("1e687ff8046235ab08fed2d74c26827c42e5ea43386c506c42dd9a363da785f6", sh)
        self.assertIn("3815c3c03467499d1aeca909f4769c6c1728c29e362864459e83f2e6a0c6f91c", sh)
        self.assertIn("1ac8d5cbce34666ca67fc5ec669fe4fdfe527718c4a25ac8345cab52f4082e8d", sh)
        self.assertIn("063d53b8c71fbb155478f97d437449d9ea9a1026fa784e94a0bed7d0054c9b33", sh)
        # x9u-in-1105-sultra r24: the fingerprint wave with oneosWakeShow on the optical UI thread
        self.assertIn("b710adc4ac16c285ef9b36ffc5ee9e36ad8e8a19c2f8de8e827dada02af53db0", sh)
        self.assertIn("e40db8e7b5deeb78ccd85837054455cfdb629dcc3df5863186ad0c321b43c8b7", sh)
        # x9u-in-1105-sultra r31 (0.5.77/0.5.78): PR #535 fingerprint wave fix (no final mDuration write)
        self.assertIn("f5d9f23bdb7c92fd04d6ff20158b69159124936c0e861e77ef3c4d2c74cbd7db", sh)
        self.assertIn("c39706eace0e9ccb66bcbdb1ef295719289f816d5d34163567f8e66adf2bb0e3", sh)
        self.assertIn("ColorOS wallpaper AOD: on (Bound ColorPanoramicSystemUI.apk -> $PAPK)", sh)


    def test_find_string_id_mutf8_and_surrogate_order(self):
        entries = [b"", b"\xc0\x80sentinel", b"2", "\U0001F600".encode("utf-8"), "\ufffd".encode("utf-8")]
        entries_sorted = sorted(entries, key=fod_mod._mutf8_sort_key)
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
        self.assertEqual(fod_mod.find_string_id(bytes(dex), "2"), entries_sorted.index(b"2"))
        self.assertEqual(fod_mod.find_string_id(bytes(dex), "\U0001F600"), entries_sorted.index("\U0001F600".encode("utf-8")))
        self.assertEqual(fod_mod.find_string_id(bytes(dex), "\ufffd"), entries_sorted.index("\ufffd".encode("utf-8")))


    def test_zip_comment_bounds_zip64_and_cli_argparser(self):
        apk = build_minimal_APK_for_fod_patch()
        comment = b"systemui-zip-comment"
        eocd_orig = len(apk) - 22
        apk_c = bytearray(apk)
        struct.pack_into("<H", apk_c, eocd_orig + 20, len(comment))
        apk_commented = bytes(apk_c) + comment

        patched, _ = fod_mod.patch(apk_commented)
        self.assertEqual(len(apk_commented), len(patched))
        self.assertIn(b"APK Sig Block 42" * 4, patched)
        with zipfile.ZipFile(BytesIO(apk_commented)) as zf_in:
            entry = zf_in.getinfo("classes3.dex")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)

        with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
            fod_mod.locate_stored_dex_in_apk(apk_commented[:10], entry)
        bad_bounds = bytearray(apk_commented)
        struct.pack_into("<I", bad_bounds, eocd_orig + 12, 0x7FFF0000)
        with self.assertRaisesRegex(ValueError, "central directory bounds"):
            fod_mod.locate_stored_dex_in_apk(bytes(bad_bounds), entry)
        bad_zip64 = bytearray(apk_commented)
        struct.pack_into("<H", bad_zip64, eocd_orig + 10, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
            fod_mod.locate_stored_dex_in_apk(bytes(bad_zip64), entry)

        res = subprocess.run([sys.executable, str(MOD_PATH)], capture_output=True, text=True)
        self.assertEqual(1, res.returncode)
        self.assertIn("coloros-systemui-fod-move-patch:", res.stderr)
        self.assertNotIn("Traceback", res.stdout + res.stderr)


if __name__ == "__main__":
    unittest.main()
