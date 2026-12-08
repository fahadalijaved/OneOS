#!/usr/bin/env python3
"""Unit tests for ColorOS Wallpapers online, Flux, and Red "1" DEX patch."""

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
PATCH_SCRIPT = ROOT / "scripts" / "coloros-wallpapers-flux-patch.py"
GUEST_PREPARE = ROOT / "switcher" / "assets" / "guest_prepare.sh"

spec = importlib.util.spec_from_file_location("wp_flux_patch", PATCH_SCRIPT)
wp_flux_patch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(wp_flux_patch)


def make_dex(chunks):
    body = bytearray(256)
    offsets = []
    for data, write_insns_len in chunks:
        if write_insns_len is not None:
            body.extend(struct.pack("<I", write_insns_len))
        else:
            body.extend(b"\x00" * 4)
        offsets.append(112 + len(body))
        body.extend(data)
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
    cached_api=wp_flux_patch.ORIG_CACHED_FIRST_API,
    get_brand=wp_flux_patch.ORIG_GET_BRAND,
    util_api=wp_flux_patch.ORIG_UTIL_FIRST_API,
    search_wp=wp_flux_patch.ORIG_SEARCH_WALLPAPERS,
    search_personal=wp_flux_patch.ORIG_SEARCH_PERSONAL,
    more_filter=wp_flux_patch.ORIG_MORE_RED_ONE_FILTER,
    compress_type=zipfile.ZIP_STORED,
    bad_insns=False,
    comment=b"",
):
    dex4, [off_search_wp] = make_dex([(search_wp, None)])
    dex5, [off_search_personal, off_more_filter] = make_dex([
        (search_personal, None),
        (more_filter, None),
    ])
    m1_insns = (len(cached_api) // 2) + (1 if bad_insns else 0)
    dex6, [off_cached, off_brand, off_util] = make_dex([
        (cached_api, m1_insns),
        (get_brand, len(get_brand) // 2),
        (util_api, len(util_api) // 2),
    ])

    buf = BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        if comment:
            zf.comment = comment
        zf.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 104, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes4.dex", dex4, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes5.dex", dex5, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes6.dex", dex6, compress_type=compress_type)
    raw = buf.getvalue()

    eocd = len(raw) - 22 - len(comment)
    cd_size, cd_off = struct.unpack_from("<II", raw, eocd + 12)
    sig_payload = b"OPPO_WALLPAPERS_CERT_TEST_BLOCK_"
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
    return (
        apk,
        (off_search_wp, off_search_personal, off_more_filter, off_cached, off_brand, off_util),
        (cd_off, sig_block),
    )


class ColorOSWallpapersFluxPatchTest(unittest.TestCase):
    def test_patch_rewrites_all_six_sites_and_preserves_signing_block(self):
        apk, (off_swp, off_sp, off_more, off_cached, off_brand, off_util), (sig_off, sig_block) = build_synthetic_apk()
        patched, edits = wp_flux_patch.patch(apk)

        self.assertEqual(len(apk), len(patched))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        self.assertEqual(15, len(edits))

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex4 = zf.read("classes4.dex")
            dex5 = zf.read("classes5.dex")
            dex6 = zf.read("classes6.dex")

        for dex in (dex4, dex5, dex6):
            self.assertEqual(hashlib.sha1(dex[32:]).digest(), dex[12:32])
            self.assertEqual(zlib.adler32(dex[12:]), struct.unpack_from("<I", dex, 8)[0])

        self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, dex4[off_swp + 8:off_swp + 12])
        self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, dex5[off_sp + 8:off_sp + 12])
        self.assertEqual(wp_flux_patch.NEW_MORE_RED_ONE_GOTO, dex5[off_more + 8:off_more + 12])
        self.assertEqual(
            wp_flux_patch.NEW_CACHED_FIRST_API,
            dex6[off_cached:off_cached + len(wp_flux_patch.NEW_CACHED_FIRST_API)],
        )
        self.assertEqual(
            wp_flux_patch.NEW_GET_BRAND,
            dex6[off_brand:off_brand + len(wp_flux_patch.NEW_GET_BRAND)],
        )
        self.assertEqual(
            wp_flux_patch.NEW_UTIL_FIRST_API,
            dex6[off_util:off_util + len(wp_flux_patch.NEW_UTIL_FIRST_API)],
        )

    def test_rejects_compressed_or_mismatched_dex(self):
        apk_deflated, _, _ = build_synthetic_apk(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaisesRegex(ValueError, "stored classes6.dex"):
            wp_flux_patch.patch(apk_deflated)

        apk_bad_len, _, _ = build_synthetic_apk(bad_insns=True)
        with self.assertRaisesRegex(ValueError, "insns_size mismatch"):
            wp_flux_patch.patch(apk_bad_len)

        apk_missing, _, _ = build_synthetic_apk(get_brand=b"\x00" * 52)
        with self.assertRaisesRegex(ValueError, "Expected exactly one match"):
            wp_flux_patch.patch(apk_missing)

        apk_missing_redone, _, _ = build_synthetic_apk(more_filter=b"\x00" * 24)
        with self.assertRaisesRegex(ValueError, "MoreNewPersonalViewModel Red-One"):
            wp_flux_patch.patch(apk_missing_redone)

    def test_guest_prepare_shell_wiring_and_octal_payloads(self):
        gp_bytes = GUEST_PREPARE.read_bytes()
        self.assertNotIn(b"\r", gp_bytes, "guest_prepare.sh must use LF line endings")
        gp = gp_bytes.decode("utf-8")

        self.assertIn("coloros_wallpapers_flux_patch()", gp)
        self.assertIn("be2c955007dea75d31db5ecac94e6b4d9895b172240b2aa3ff329a6f9aa534d9)", gp)
        self.assertIn("expected=6a9203d909b94581e762a335fb2f507a46714fcee6c8ff8858d09730c12f5ee5", gp)
        self.assertIn('[ "${ONEOS_GUEST_WALLPAPERS_FLUX:-1}" = 1 ]', gp)
        self.assertIn('$BB umount -l "$WP_APK" 2>/dev/null || true', gp)
        self.assertIn("ColorOS Wallpapers: online & Mountain Flux themes unlocked", gp)

        fn_block = gp.split("coloros_wallpapers_flux_patch()", 1)[1].split("    )\n", 1)[0]
        dd_matches = re.findall(
            r"printf '((?:\\[0-7]{3})+)' \| \$BB dd of=\"\$2\" bs=1 seek=(\d+) conv=notrunc",
            fn_block,
        )
        self.assertEqual(15, len(dd_matches))

        decoded_payloads = [
            bytes(int(m, 8) for m in oct_str.split("\\")[1:])
            for oct_str, _ in dd_matches
        ]
        self.assertEqual(decoded_payloads[0], decoded_payloads[12])
        self.assertEqual(decoded_payloads[3], decoded_payloads[13])
        self.assertEqual(decoded_payloads[7], decoded_payloads[14])
        self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, decoded_payloads[2])
        self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, decoded_payloads[5])
        self.assertEqual(wp_flux_patch.NEW_MORE_RED_ONE_GOTO, decoded_payloads[6])
        self.assertEqual(wp_flux_patch.NEW_CACHED_FIRST_API, decoded_payloads[9])
        self.assertEqual(wp_flux_patch.NEW_GET_BRAND, decoded_payloads[10])
        self.assertEqual(wp_flux_patch.NEW_UTIL_FIRST_API, decoded_payloads[11])

    def test_locate_stored_dex_in_apk_and_zip_comment_preservation(self):
        comment = b"OneOS-WP-comment-tail"
        apk, (off_swp, off_sp, off_more, off_cached, off_brand, off_util), (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with zipfile.ZipFile(BytesIO(apk)) as zf:
            for dex_name in ("classes4.dex", "classes5.dex", "classes6.dex"):
                entry = zf.getinfo(dex_name)
                local, dex_start, central = wp_flux_patch.locate_stored_dex_in_apk(apk, entry)
                self.assertEqual(b"PK\x03\x04", apk[local:local + 4])
                self.assertEqual(b"dex\n", apk[dex_start:dex_start + 4])
                self.assertEqual(b"PK\x01\x02", apk[central:central + 4])

            entry4 = zf.getinfo("classes4.dex")
            with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
                wp_flux_patch.locate_stored_dex_in_apk(apk[:10], entry4)
            bad_bounds = bytearray(apk)
            eocd = len(bad_bounds) - 22 - len(comment)
            struct.pack_into("<I", bad_bounds, eocd + 12, 0x7FFF0000)
            with self.assertRaisesRegex(ValueError, "central directory bounds"):
                wp_flux_patch.locate_stored_dex_in_apk(bytes(bad_bounds), entry4)
            bad_zip64 = bytearray(apk)
            struct.pack_into("<H", bad_zip64, eocd + 10, 0xFFFF)
            with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
                wp_flux_patch.locate_stored_dex_in_apk(bytes(bad_zip64), entry4)

        patched, edits = wp_flux_patch.patch(apk)
        self.assertEqual(len(apk), len(patched))
        self.assertEqual(15, len(edits))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)
            self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, zf.read("classes4.dex")[off_swp + 8:off_swp + 12])
            self.assertEqual(wp_flux_patch.NEW_RED_ONE_NOP, zf.read("classes5.dex")[off_sp + 8:off_sp + 12])
            self.assertEqual(wp_flux_patch.NEW_MORE_RED_ONE_GOTO, zf.read("classes5.dex")[off_more + 8:off_more + 12])
            self.assertEqual(wp_flux_patch.NEW_CACHED_FIRST_API, zf.read("classes6.dex")[off_cached:off_cached + len(wp_flux_patch.NEW_CACHED_FIRST_API)])
            self.assertEqual(wp_flux_patch.NEW_GET_BRAND, zf.read("classes6.dex")[off_brand:off_brand + len(wp_flux_patch.NEW_GET_BRAND)])
            self.assertEqual(wp_flux_patch.NEW_UTIL_FIRST_API, zf.read("classes6.dex")[off_util:off_util + len(wp_flux_patch.NEW_UTIL_FIRST_API)])

    def test_cli_roundtrip_and_error_paths_without_traceback(self):
        self.assertEqual(0, PATCH_SCRIPT.read_bytes().count(b"\r"))
        self.assertEqual(0, Path(__file__).read_bytes().count(b"\r"))

        comment = b"wp-cli-comment"
        apk, _, (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with tempfile.TemporaryDirectory(prefix="t_wpflux_") as td:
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

            non_zip = t / "nonzip.apk"
            non_zip.write_bytes(b"NOT_A_ZIP_ARCHIVE")
            trunc = t / "trunc.apk"
            trunc.write_bytes(b"PK\x05\x06\x00")
            deflate_apk, _, _ = build_synthetic_apk(compress_type=zipfile.ZIP_DEFLATED)
            raw_def = bytearray(deflate_apk)
            pos = 0
            for _ in range(4):
                pos = raw_def.find(b"PK\x03\x04", pos) + 4
            idx6 = pos - 4
            nlen, elen = struct.unpack_from("<HH", raw_def, idx6 + 26)
            doff = idx6 + 30 + nlen + elen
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
                self.assertIn("coloros-wallpapers-flux-patch:", res.stderr, f"args={cli_args}")
                self.assertNotIn("Traceback", res.stdout + res.stderr, f"args={cli_args}")


if __name__ == "__main__":
    unittest.main()
