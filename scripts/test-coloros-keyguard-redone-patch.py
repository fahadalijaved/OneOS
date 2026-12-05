#!/usr/bin/env python3
"""Unit tests for ColorOS KeyguardPersonalityClocks Red "1" clock style DEX patch."""

import hashlib
import importlib.util
from io import BytesIO
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile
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
    comment=b"",
):
    dex1, [off_base] = make_dex([base_obs])
    dex2, [off_dig, off_mask, off_layer] = make_dex([dig_obs, hour_mask, red_layer])

    buf = BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        if comment:
            zf.comment = comment
        zf.writestr("classes.dex", dex1, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes2.dex", dex2, compress_type=compress_type)
    raw = buf.getvalue()

    eocd = len(raw) - 22 - len(comment)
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

    def test_locate_stored_dex_in_apk_and_zip_comment_preservation(self):
        comment = b"OneOS-ZIP-comment-tail"
        apk, (off_base, off_dig, off_mask, off_layer), (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with zipfile.ZipFile(BytesIO(apk)) as zf:
            for dex_name in ("classes.dex", "classes2.dex"):
                entry = zf.getinfo(dex_name)
                local, dex_start, central = kpc_patch.locate_stored_dex_in_apk(apk, entry)
                self.assertEqual(b"PK\x03\x04", apk[local:local + 4])
                self.assertEqual(b"dex\n", apk[dex_start:dex_start + 4])
                self.assertEqual(b"PK\x01\x02", apk[central:central + 4])

            entry1 = zf.getinfo("classes.dex")
            with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
                kpc_patch.locate_stored_dex_in_apk(apk[:10], entry1)
            bad_bounds = bytearray(apk)
            eocd = len(bad_bounds) - 22 - len(comment)
            struct.pack_into("<I", bad_bounds, eocd + 12, 0x7FFF0000)
            with self.assertRaisesRegex(ValueError, "central directory bounds"):
                kpc_patch.locate_stored_dex_in_apk(bytes(bad_bounds), entry1)
            bad_zip64 = bytearray(apk)
            struct.pack_into("<H", bad_zip64, eocd + 10, 0xFFFF)
            with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
                kpc_patch.locate_stored_dex_in_apk(bytes(bad_zip64), entry1)

        patched, edits = kpc_patch.patch(apk)
        self.assertEqual(len(apk), len(patched))
        self.assertEqual(10, len(edits))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)
            self.assertEqual(kpc_patch.NOP_2U, zf.read("classes.dex")[off_base + 4:off_base + 8])
            self.assertEqual(kpc_patch.NOP_2U, zf.read("classes2.dex")[off_dig + 4:off_dig + 8])
            self.assertEqual(kpc_patch.NOP_2U, zf.read("classes2.dex")[off_mask + 16:off_mask + 20])
            self.assertEqual(kpc_patch.NOP_2U, zf.read("classes2.dex")[off_layer + 12:off_layer + 16])

    def test_cli_roundtrip_and_error_paths_without_traceback(self):
        self.assertEqual(0, PATCH_SCRIPT.read_bytes().count(b"\r"))
        self.assertEqual(0, Path(__file__).read_bytes().count(b"\r"))

        comment = b"cli-zip-comment"
        apk, _, (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with tempfile.TemporaryDirectory(prefix="t_kpc_") as td:
            t = Path(td)
            in_apk = t / "in.apk"
            out_apk = t / "out.apk"
            in_apk.write_bytes(apk)

            res_ok = subprocess.run([sys.executable, str(PATCH_SCRIPT), str(in_apk), str(out_apk)], capture_output=True, text=True)
            self.assertEqual(0, res_ok.returncode, res_ok.stdout + res_ok.stderr)
            self.assertEqual(sig_block, out_apk.read_bytes()[sig_off:sig_off + len(sig_block)])
            with zipfile.ZipFile(out_apk) as zf:
                self.assertIsNone(zf.testzip())
                self.assertEqual(comment, zf.comment)

            res_sh = subprocess.run([sys.executable, str(PATCH_SCRIPT), str(in_apk), "--shell"], capture_output=True, text=True)
            self.assertEqual(0, res_sh.returncode, res_sh.stdout + res_sh.stderr)
            self.assertIn('dd of="$2"', res_sh.stdout)

            non_zip = t / "nonzip.apk"
            non_zip.write_bytes(b"NOT_A_ZIP_ARCHIVE")
            trunc = t / "trunc.apk"
            trunc.write_bytes(b"PK\x05\x06\x00")
            deflate_apk, _, _ = build_synthetic_apk(compress_type=zipfile.ZIP_DEFLATED)
            raw_def = bytearray(deflate_apk)
            idx2 = raw_def.find(b"PK\x03\x04", raw_def.find(b"PK\x03\x04") + 4)
            nlen, elen = struct.unpack_from("<HH", raw_def, idx2 + 26)
            doff = idx2 + 30 + nlen + elen
            raw_def[doff] ^= 0xFF
            corrupt_def = t / "corrupt_deflate.apk"
            corrupt_def.write_bytes(bytes(raw_def))
            missing_dex = t / "missing_dex.apk"
            with zipfile.ZipFile(missing_dex, "w") as zf:
                zf.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 104, compress_type=zipfile.ZIP_STORED)

            for cli_args in (
                [],
                [str(in_apk)],
                [str(t / "does_not_exist.apk"), str(out_apk)],
                [str(non_zip), str(out_apk)],
                [str(trunc), str(out_apk)],
                [str(corrupt_def), str(out_apk)],
                [str(missing_dex), str(out_apk)],
            ):
                res = subprocess.run([sys.executable, str(PATCH_SCRIPT), *cli_args], capture_output=True, text=True)
                self.assertEqual(1, res.returncode, f"args={cli_args} out={res.stdout} err={res.stderr}")
                self.assertIn("coloros-keyguard-redone-patch:", res.stderr, f"args={cli_args}")
                self.assertNotIn("Traceback", res.stdout + res.stderr, f"args={cli_args}")


if __name__ == "__main__":
    unittest.main()
