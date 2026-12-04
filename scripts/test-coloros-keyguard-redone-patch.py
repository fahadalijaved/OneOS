#!/usr/bin/env python3
"""Unit tests for ColorOS KeyguardPersonalityClocks Red "1" clock style DEX patch."""

import hashlib
import importlib.util
from io import BytesIO
from pathlib import Path
import re
import struct
import unittest
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
PATCH_SCRIPT = ROOT / "scripts" / "coloros-keyguard-redone-patch.py"
GUEST_PREPARE = ROOT / "switcher" / "assets" / "guest_prepare.sh"

spec = importlib.util.spec_from_file_location("kpc_redone_patch", PATCH_SCRIPT)
kpc_patch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kpc_patch)


def make_dex(chunks):
    body = bytearray(256)
    offsets = []
    for chunk in chunks:
        offsets.append(112 + len(body))
        body.extend(chunk)
        body.extend(b"\x00" * 32)

    dex_size = 112 + len(body)
    dex = bytearray(112)
    dex[0:8] = b"dex\n039\x00"
    struct.pack_into("<I", dex, 32, dex_size)
    struct.pack_into("<I", dex, 36, 112)
    dex.extend(body)
    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))
    return bytes(dex), offsets


def build_synthetic_apk(
    base_obs=kpc_patch.ORIG_BASE_OBSERVER,
    dig_obs=kpc_patch.ORIG_DIGITAL_OBSERVER,
    hour_mask=kpc_patch.ORIG_HOUR_MASK,
    red_layer=kpc_patch.ORIG_RED_LAYER,
    compress_type=zipfile.ZIP_STORED,
):
    dex1, [off_base] = make_dex([base_obs])
    dex2, [off_dig, off_mask, off_layer] = make_dex([dig_obs, hour_mask, red_layer])

    buf = BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr("classes.dex", dex1, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes2.dex", dex2, compress_type=compress_type)
    raw = buf.getvalue()

    eocd = raw.rfind(b"PK\x05\x06")
    cd_off = struct.unpack_from("<I", raw, eocd + 16)[0]
    sig_payload = b"OPPO_KEYGUARD_CLOCKS_TEST_BLOCK_"
    blk_size = len(sig_payload) + 24
    sig_block = (
        struct.pack("<Q", blk_size)
        + sig_payload
        + struct.pack("<Q", blk_size)
        + b"APK Sig Block 42"
    )
    eocd_patched = bytearray(raw[eocd:])
    struct.pack_into("<I", eocd_patched, 16, cd_off + len(sig_block))
    apk = raw[:cd_off] + sig_block + raw[cd_off:eocd] + bytes(eocd_patched)
    return apk, (off_base, off_dig, off_mask, off_layer), (cd_off, sig_block)


class ColorOSKeyguardRedOnePatchTest(unittest.TestCase):
    def test_patch_rewrites_all_four_sites_and_preserves_signing_block(self):
        apk, (off_base, off_dig, off_mask, off_layer), (sig_off, sig_block) = build_synthetic_apk()
        patched, edits = kpc_patch.patch(apk)

        self.assertEqual(len(apk), len(patched))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        self.assertEqual(10, len(edits))

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex1 = zf.read("classes.dex")
            dex2 = zf.read("classes2.dex")

        for dex in (dex1, dex2):
            self.assertEqual(hashlib.sha1(dex[32:]).digest(), dex[12:32])
            self.assertEqual(zlib.adler32(dex[12:]), struct.unpack_from("<I", dex, 8)[0])

        self.assertEqual(kpc_patch.NOP_2U, dex1[off_base + 4:off_base + 8])
        self.assertEqual(kpc_patch.NOP_2U, dex2[off_dig + 4:off_dig + 8])
        self.assertEqual(kpc_patch.NOP_2U, dex2[off_mask + 16:off_mask + 20])
        self.assertEqual(kpc_patch.NOP_2U, dex2[off_layer + 12:off_layer + 16])

    def test_rejects_compressed_or_missing_sites(self):
        apk_deflated, _, _ = build_synthetic_apk(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaisesRegex(ValueError, "stored classes2.dex"):
            kpc_patch.patch(apk_deflated)

        apk_missing, _, _ = build_synthetic_apk(red_layer=b"\x00" * 26)
        with self.assertRaisesRegex(ValueError, "resolveUseOnePlusRedLayer"):
            kpc_patch.patch(apk_missing)

    def test_guest_prepare_shell_wiring_and_octal_payloads(self):
        gp_bytes = GUEST_PREPARE.read_bytes()
        self.assertNotIn(b"\r", gp_bytes, "guest_prepare.sh must use LF line endings")
        gp = gp_bytes.decode("utf-8")

        self.assertIn("coloros_keyguard_redone_expected()", gp)
        self.assertIn("coloros_keyguard_redone_patch()", gp)
        self.assertIn("6c2866c3c665ebc227ce6a58fc2dc0ffbe5e5bb6b7b99a3bed3467d61f7804ed)", gp)
        self.assertIn("expected=f1c6f39e446889f611090afc86a95a05316c72efef88604313c15fd1d8fa1a69", gp)
        self.assertIn('[ "${ONEOS_GUEST_RED_ONE:-1}" = 1 ]', gp)
        self.assertIn('$BB umount -l "$KPC_APK" 2>/dev/null || true', gp)
        self.assertIn(r'ColorOS KeyguardPersonalityClocks: Red \"1\" clock style unlocked', gp)

        fn_block = gp.split("coloros_keyguard_redone_patch()", 1)[1].split("    )\n", 1)[0]
        dd_matches = re.findall(
            r"printf '((?:\\[0-7]{3})+)' \| \$BB dd of=\"\$2\" bs=1 seek=(\d+) conv=notrunc",
            fn_block,
        )
        self.assertEqual(10, len(dd_matches))

        decoded_payloads = [
            bytes(int(m, 8) for m in oct_str.split("\\")[1:])
            for oct_str, _ in dd_matches
        ]
        self.assertEqual(decoded_payloads[0], decoded_payloads[8])
        self.assertEqual(decoded_payloads[3], decoded_payloads[9])
        for code_idx in (2, 5, 6, 7):
            self.assertEqual(kpc_patch.NOP_2U, decoded_payloads[code_idx])


if __name__ == "__main__":
    unittest.main()
