#!/usr/bin/env python3
"""Generate the fixed APK patch for ColorOS OplusScreenRecorder 30/60 FPS GPU rendering.

In Fixed FPS mode (30 / 60 FPS), OplusScreenRecorder instantiates FixedVideoRecorder
(Lh6/l;), which selects RenderGLTask (Li6/i;, SurfaceTexture -> GLES20 -> EGLWindowSurface)
only when Build.MODEL == "PKB110" (Lcom/oplus/screenrecorder/common/h;->l()Z), and
otherwise falls back to FixedRenderTask (Lh6/g;, CPU ImageReader -> ByteBuffer.put ->
ImageWriter). On non-Qualcomm GPUs (e.g. Samsung Exynos Xclipse / Mali with
debug.sf.enable_hwc_vds=0), the GPU VirtualDisplay RGBA_8888 stride is wider than the
encoder ImageWriter buffer capacity, throwing BufferOverflowException ("fillUpInputImage
Error: null") on frame 1, leaking the single maxImages=1 ImageWriter slot, and leaving
30/60 FPS screen recording stuck at 00:00 with 0 encoded frames.

This in-place classes2.dex patch:
1. Makes Lcom/oplus/screenrecorder/common/h;->l()Z return true so FixedVideoRecorder uses
   GPU RenderGLTask (Li6/i;) instead of CPU FixedRenderTask (Lh6/g;).
2. Fixes OPPO's invalid texture target constant 1000 (0x03e8 -> GL_INVALID_ENUM) to
   GL_TEXTURE_EXTERNAL_OES (0x8d65) in Li6/b;->b(IIIII)I and Li6/a;->a(I[FI)V.

Every ZIP entry offset and the APK Signing Block stay at their exact byte positions so
PackageManagerService's system-partition certificate scan reads OPPO's original signature.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import zipfile
import zlib


# 1. Lcom/oplus/screenrecorder/common/h;->l()Z (9 code units = 18 bytes)
#    Original: Intrinsics.areEqual("PKB110", Build.MODEL)
ORIG_USE_GL_GATE = bytes.fromhex(
    "1a 00 3e 11 "
    "62 01 2a 00 "
    "71 20 90 0c 10 00 "
    "0a 00 "
    "0f 00"
)
NEW_USE_GL_GATE = bytes.fromhex(
    "12 10 "        # const/4 v0, 1
    "0f 00 "        # return v0
    "00 00 00 00 00 00 00 00 00 00 00 00 00 00"
)

# 2. Li6/b;->b(IIIII)I (38 code units = 76 bytes)
#    Original binds caller's target=1000 (0x03e8); replace target with 0x00008d65
#    (GL_TEXTURE_EXTERNAL_OES) while keeping exact 38 code units.
ORIG_CREATE_OES_TEX = bytes.fromhex(
    "12 10 "
    "23 01 c9 03 "
    "71 10 7a 01 03 00 "
    "12 03 "
    "71 30 86 01 10 03 "
    "44 00 01 03 "
    "71 20 7c 01 02 00 "
    "13 00 02 28 "
    "71 30 90 01 02 06 "
    "13 00 03 28 "
    "71 30 90 01 02 06 "
    "13 06 01 28 "
    "71 30 90 01 62 04 "
    "13 04 00 28 "
    "71 30 90 01 42 05 "
    "44 02 01 03 "
    "0f 02"
)
NEW_CREATE_OES_TEX = bytes.fromhex(
    "12 10 "              # const/4 v0, 1
    "23 01 c9 03 "        # new-array v1, v0, [I
    "71 10 7a 01 03 00 "  # invoke-static {v3}, GLES20.glActiveTexture(I)V
    "12 03 "              # const/4 v3, 0
    "71 30 86 01 10 03 "  # invoke-static {v0, v1, v3}, GLES20.glGenTextures(I[II)V
    "44 00 01 03 "        # aget v0, v1, v3
    "12 13 "              # const/4 v3, 1
    "14 02 65 8d 00 00 "  # const v2, 0x00008d65 (GL_TEXTURE_EXTERNAL_OES)
    "71 20 7c 01 02 00 "  # invoke-static {v2, v0}, GLES20.glBindTexture(II)V
    "13 01 00 28 "        # const/16 v1, 0x2800 (GL_TEXTURE_MAG_FILTER)
    "71 30 90 01 12 05 "  # invoke-static {v2, v1, v5}, GLES20.glTexParameteri(III)V
    "b0 31 "              # add-int/2addr v1, v3 (0x2801 GL_TEXTURE_MIN_FILTER)
    "71 30 90 01 12 04 "  # invoke-static {v2, v1, v4}, GLES20.glTexParameteri(III)V
    "b0 31 "              # add-int/2addr v1, v3 (0x2802 GL_TEXTURE_WRAP_S)
    "71 30 90 01 12 06 "  # invoke-static {v2, v1, v6}, GLES20.glTexParameteri(III)V
    "b0 31 "              # add-int/2addr v1, v3 (0x2803 GL_TEXTURE_WRAP_T)
    "71 30 90 01 12 06 "  # invoke-static {v2, v1, v6}, GLES20.glTexParameteri(III)V
    "00 00 "              # nop
    "0f 00"               # return v0
)

# 3. Li6/a;->a(I[FI)V draw slice at units 0x23..0x2f (13 code units = 26 bytes,
#    strictly inside try_item [0x06..0x3c) so all try/catch & branch PCs stay unchanged).
ORIG_DRAW_BIND_SLICE = bytes.fromhex(
    "13 05 e8 03 "
    "71 20 7c 01 45 00 "
    "12 54 "
    "12 46 "
    "71 30 83 01 24 06 "
    "71 20 7c 01 25 00"
)
NEW_DRAW_BIND_SLICE = bytes.fromhex(
    "14 05 65 8d 00 00 "  # const v5, 0x00008d65 (GL_TEXTURE_EXTERNAL_OES)
    "71 20 7c 01 45 00 "  # invoke-static {v5, v4}, GLES20.glBindTexture(II)V
    "12 54 "              # const/4 v4, 5 (GL_TRIANGLE_STRIP)
    "12 46 "              # const/4 v6, 4
    "71 30 83 01 24 06 "  # invoke-static {v4, v2, v6}, GLES20.glDrawArrays(III)V
    "00 00 "              # nop
    "00 00"               # nop
)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def patch(apk):
    def word(offset):
        return struct.unpack_from("<I", apk, offset)[0]

    with zipfile.ZipFile(BytesIO(apk)) as archive:
        entry = archive.getinfo("classes2.dex")
        dex = bytearray(archive.read(entry))

    local = entry.header_offset
    flags, method = struct.unpack_from("<HH", apk, local + 6)
    if flags & 8 or method != zipfile.ZIP_STORED or word(local + 14) != entry.CRC:
        raise ValueError("Expected a stored classes2.dex with its CRC in the local header")
    name_bytes, extra_bytes = struct.unpack_from("<HH", apk, local + 26)
    dex_start = local + 30 + name_bytes + extra_bytes

    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError("Unexpected classes2.dex header magic")
    size = word_dex = struct.unpack_from("<I", dex, 32)[0]
    if word_dex != len(dex):
        raise ValueError("Unexpected classes2.dex container length")

    dex_edits = []
    for label, orig, repl, check_len in (
        ("h.l()Z gate", ORIG_USE_GL_GATE, NEW_USE_GL_GATE, True),
        ("GLHelper.createTex", ORIG_CREATE_OES_TEX, NEW_CREATE_OES_TEX, True),
        ("GLDrawer.draw slice", ORIG_DRAW_BIND_SLICE, NEW_DRAW_BIND_SLICE, False),
    ):
        if len(orig) != len(repl):
            raise ValueError(f"Replacement length mismatch for {label}")
        pos = dex.find(orig)
        if pos < 0 or dex.find(orig, pos + 1) >= 0:
            raise ValueError(f"Expected exactly one match for {label}")
        if check_len and struct.unpack_from("<I", dex, pos - 4)[0] != len(orig) // 2:
            raise ValueError(f"Method insns_size mismatch for {label}")
        dex[pos:pos + len(repl)] = repl
        dex_edits.append((pos, repl))

    dex[12:32] = hashlib.sha1(dex[32:size]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:size]))

    eocd = len(apk) - 22
    if apk[eocd:eocd + 4] != b"PK\x05\x06":
        raise ValueError("Expected a ZIP with no comment")
    central = word(eocd + 16)
    while central < eocd and apk[central:central + 4] == b"PK\x01\x02":
        if word(central + 42) == local:
            break
        central += 46 + sum(struct.unpack_from("<HHH", apk, central + 28))
    else:
        raise ValueError("classes2.dex is missing from the central directory")

    crc = struct.pack("<I", zlib.crc32(dex))
    edits = [
        (local + 14, crc),
        (dex_start + 8, bytes(dex[8:32])),
    ]
    for pos, repl in sorted(dex_edits):
        edits.append((dex_start + pos, repl))
    edits.append((central + 16, crc))

    result = bytearray(apk)
    for offset, replacement in edits:
        result[offset:offset + len(replacement)] = replacement
    return bytes(result), edits


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    original = args.apk.read_bytes()
    patched, edits = patch(original)
    args.output.write_bytes(patched)
    with zipfile.ZipFile(args.output) as archive:
        if archive.testzip():
            raise ValueError("Rewritten APK failed CRC verification")
    print(f"Source SHA-256: {sha256(original)}")
    print(f"Output SHA-256: {sha256(patched)}")
    for offset, replacement in edits:
        octal = "".join(f"\\{byte:03o}" for byte in replacement)
        print(f"printf '{octal}' | $BB dd of=\"$2\" bs=1 seek={offset} conv=notrunc 2>/dev/null")
