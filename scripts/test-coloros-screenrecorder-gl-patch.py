#!/usr/bin/env python3
"""Unit tests for ColorOS OplusScreenRecorder 30/60 FPS RenderGLTask patch."""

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
PATCH_SCRIPT = ROOT / "scripts" / "coloros-screenrecorder-gl-patch.py"
GUEST_PREPARE = ROOT / "switcher" / "assets" / "guest_prepare.sh"

spec = importlib.util.spec_from_file_location("sr_gl_patch", PATCH_SCRIPT)
sr_gl_patch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sr_gl_patch)


def build_synthetic_apk(
    gate=sr_gl_patch.ORIG_USE_GL_GATE,
    create_tex=sr_gl_patch.ORIG_CREATE_OES_TEX,
    draw_slice=sr_gl_patch.ORIG_DRAW_BIND_SLICE,
    compress_type=zipfile.ZIP_STORED,
    bad_gate_insns=False,
    comment=b"",
):
    body = bytearray(256)
    # Method 1: h.l()Z with 4-byte insns_size header preceding code
    gate_insns = (len(gate) // 2) + (1 if bad_gate_insns else 0)
    body.extend(struct.pack("<I", gate_insns))
    off_gate = 112 + len(body)
    body.extend(gate)
    body.extend(b"\x00" * 32)

    # Method 2: Li6/a.a draw slice inside larger method
    body.extend(struct.pack("<I", 108))
    body.extend(b"\x00" * (0x23 * 2))
    off_draw = 112 + len(body)
    body.extend(draw_slice)
    body.extend(b"\x00" * 40)

    # Method 3: Li6/b.b with 4-byte insns_size header preceding code
    body.extend(struct.pack("<I", len(create_tex) // 2))
    off_create = 112 + len(body)
    body.extend(create_tex)
    body.extend(b"\x00" * 32)

    dex_size = 112 + len(body)
    dex = bytearray(112)
    dex[0:8] = b"dex\n039\x00"
    struct.pack_into("<I", dex, 32, dex_size)
    struct.pack_into("<I", dex, 36, 112)
    dex.extend(body)
    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))

    buf = BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        if comment:
            zf.comment = comment
        zf.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 104, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes2.dex", bytes(dex), compress_type=compress_type)
    raw = buf.getvalue()

    # Splice a synthetic APK Signing Block right before Central Directory to verify offset preservation
    eocd = len(raw) - 22 - len(comment)
    cd_size, cd_off = struct.unpack_from("<II", raw, eocd + 12)
    sig_payload = b"OPPO_PLATFORM_CERT_TEST_PAYLOAD_"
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
    return apk, (off_gate, off_draw, off_create), (cd_off, sig_block)


class ColorOSScreenRecorderGlPatchTest(unittest.TestCase):
    def test_patch_rewrites_all_three_sites_and_preserves_signing_block(self):
        apk, (off_gate, off_draw, off_create), (sig_off, sig_block) = build_synthetic_apk()
        patched, edits = sr_gl_patch.patch(apk)

        self.assertEqual(len(apk), len(patched))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        self.assertEqual(6, len(edits))

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex = zf.read("classes2.dex")

        # Verify DEX header SHA-1 and Adler32 checksums
        self.assertEqual(hashlib.sha1(dex[32:]).digest(), dex[12:32])
        self.assertEqual(zlib.adler32(dex[12:]), struct.unpack_from("<I", dex, 8)[0])

        # Verify all 3 bytecode replacements
        self.assertEqual(sr_gl_patch.NEW_USE_GL_GATE, dex[off_gate:off_gate + len(sr_gl_patch.NEW_USE_GL_GATE)])
        self.assertEqual(sr_gl_patch.NEW_DRAW_BIND_SLICE, dex[off_draw:off_draw + len(sr_gl_patch.NEW_DRAW_BIND_SLICE)])
        self.assertEqual(sr_gl_patch.NEW_CREATE_OES_TEX, dex[off_create:off_create + len(sr_gl_patch.NEW_CREATE_OES_TEX)])

        # Confirm GL_TEXTURE_EXTERNAL_OES (0x00008d65 LE: 65 8d 00 00) replaced 0x03e8 (e8 03)
        self.assertNotIn(b"\x13\x05\xe8\x03", dex)
        self.assertIn(b"\x14\x05\x65\x8d\x00\x00", dex)
        self.assertIn(b"\x14\x02\x65\x8d\x00\x00", dex)

    def test_rejects_compressed_or_mismatched_dex(self):
        apk_deflated, _, _ = build_synthetic_apk(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaisesRegex(ValueError, "stored classes2.dex"):
            sr_gl_patch.patch(apk_deflated)

        apk_bad_len, _, _ = build_synthetic_apk(bad_gate_insns=True)
        with self.assertRaisesRegex(ValueError, "insns_size mismatch"):
            sr_gl_patch.patch(apk_bad_len)

        apk_missing, _, _ = build_synthetic_apk(gate=b"\x00" * 18)
        with self.assertRaisesRegex(ValueError, "Expected exactly one match"):
            sr_gl_patch.patch(apk_missing)

    def test_guest_prepare_shell_wiring_and_octal_payloads(self):
        gp_bytes = GUEST_PREPARE.read_bytes()
        self.assertNotIn(b"\r", gp_bytes, "guest_prepare.sh must use LF line endings")
        gp = gp_bytes.decode("utf-8")

        self.assertIn("coloros_screenrecorder_gl_patch()", gp)
        self.assertIn("051c3fa2604939f708c33a25330e655dd3f87cdba094c4b7e216c53d5050f6b2)", gp)
        self.assertIn("expected=862815ea7d735e8d339e0fbe9a2170e80164a0e07714bbfd58a61071b1ad61e8", gp)
        self.assertIn('[ "${ONEOS_GUEST_SR_GL:-1}" = 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]', gp)
        self.assertIn('$BB umount -l "$SR_APK" 2>/dev/null || true', gp)
        self.assertIn("ColorOS ScreenRecorder: RenderGLTask bound for 30/60 FPS on non-QTI GPU", gp)

        fn_block = gp.split("coloros_screenrecorder_gl_patch()", 1)[1].split("    )\n", 1)[0]
        dd_matches = re.findall(r"printf '((?:\\[0-7]{3})+)' \| \$BB dd of=\"\$2\" bs=1 seek=(\d+) conv=notrunc", fn_block)
        self.assertEqual(6, len(dd_matches))

        decoded_payloads = [
            bytes(int(m, 8) for m in oct_str.split("\\")[1:])
            for oct_str, _ in dd_matches
        ]
        # Payloads [0] and [5] are matching local + central CRC32s; [2], [3], [4] are our 3 DEX edits
        self.assertEqual(decoded_payloads[0], decoded_payloads[5])
        self.assertEqual(sr_gl_patch.NEW_USE_GL_GATE, decoded_payloads[2])
        self.assertEqual(sr_gl_patch.NEW_DRAW_BIND_SLICE, decoded_payloads[3])
        self.assertEqual(sr_gl_patch.NEW_CREATE_OES_TEX, decoded_payloads[4])

    def test_locate_stored_dex_in_apk_and_zip_comment_preservation(self):
        comment = b"OneOS-SR-comment-tail"
        apk, (off_gate, off_draw, off_create), (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with zipfile.ZipFile(BytesIO(apk)) as zf:
            entry = zf.getinfo("classes2.dex")
            local, dex_start, central = sr_gl_patch.locate_stored_dex_in_apk(apk, entry)
            self.assertEqual(b"PK\x03\x04", apk[local:local + 4])
            self.assertEqual(b"dex\n", apk[dex_start:dex_start + 4])
            self.assertEqual(b"PK\x01\x02", apk[central:central + 4])

            with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
                sr_gl_patch.locate_stored_dex_in_apk(apk[:10], entry)
            bad_bounds = bytearray(apk)
            eocd = len(bad_bounds) - 22 - len(comment)
            struct.pack_into("<I", bad_bounds, eocd + 12, 0x7FFF0000)
            with self.assertRaisesRegex(ValueError, "central directory bounds"):
                sr_gl_patch.locate_stored_dex_in_apk(bytes(bad_bounds), entry)
            bad_zip64 = bytearray(apk)
            struct.pack_into("<H", bad_zip64, eocd + 10, 0xFFFF)
            with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
                sr_gl_patch.locate_stored_dex_in_apk(bytes(bad_zip64), entry)

        patched, edits = sr_gl_patch.patch(apk)
        self.assertEqual(len(apk), len(patched))
        self.assertEqual(6, len(edits))
        self.assertEqual(sig_block, patched[sig_off:sig_off + len(sig_block)])
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)
            dex = zf.read("classes2.dex")
            self.assertEqual(sr_gl_patch.NEW_USE_GL_GATE, dex[off_gate:off_gate + len(sr_gl_patch.NEW_USE_GL_GATE)])
            self.assertEqual(sr_gl_patch.NEW_DRAW_BIND_SLICE, dex[off_draw:off_draw + len(sr_gl_patch.NEW_DRAW_BIND_SLICE)])
            self.assertEqual(sr_gl_patch.NEW_CREATE_OES_TEX, dex[off_create:off_create + len(sr_gl_patch.NEW_CREATE_OES_TEX)])

    def test_cli_roundtrip_and_error_paths_without_traceback(self):
        self.assertEqual(0, PATCH_SCRIPT.read_bytes().count(b"\r"))
        self.assertEqual(0, Path(__file__).read_bytes().count(b"\r"))

        comment = b"sr-cli-comment"
        apk, _, (sig_off, sig_block) = build_synthetic_apk(comment=comment)
        with tempfile.TemporaryDirectory(prefix="t_srgl_") as td:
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
                self.assertIn("coloros-screenrecorder-gl-patch:", res.stderr, f"args={cli_args}")
                self.assertNotIn("Traceback", res.stdout + res.stderr, f"args={cli_args}")


if __name__ == "__main__":
    unittest.main()
