#!/usr/bin/env python3
"""Unit tests for ColorOS OplusScreenRecorder 30/60 FPS RenderGLTask patch."""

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
        zf.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 104, compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes2.dex", bytes(dex), compress_type=compress_type)
    raw = buf.getvalue()

    # Splice a synthetic APK Signing Block right before Central Directory to verify offset preservation
    eocd = raw.rfind(b"PK\x05\x06")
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


if __name__ == "__main__":
    unittest.main()
