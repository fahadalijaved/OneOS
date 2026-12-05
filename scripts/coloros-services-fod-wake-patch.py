#!/usr/bin/env python3
"""Generate the in-place JAR patch for OneOSFpTouch dark-screen panel wake wait in services_patched.jar.

Why dark-screen blind FOD unlock needs this patch on ColorOS + Samsung optical-UDFPS hosts:
1. After the 5 s off-screen FOD ring hides, the OLED panel enters Display.STATE_OFF (backlight == 0).
2. On a blind touch to the dark screen, OneOSFpTouch.hold(true) previously wrote local_hbm=2 to the
   unpowered panel, and OneOSFpTouch.pointer(true) called oplusTouch(true) (which asks SystemUI's
   OnScreenFingerprintUiMech.onFpTouch(true) to call DisplayManagerGlobal.requestDisplayPower(0, 2),
   taking ~240 ms in SurfaceFlinger) and then immediately called onPointerDown() 1 ms later, so
   Samsung's optical sensor captured a pitch-black frame and rejected the first touch.
3. This in-place patch updates four methods of OneOSFpTouch in classes2.dex (ZIP_STORED) inside
   services_patched.jar without mutating the downloaded package file:
   - OneOSFpTouch.hold(Z)V (u=0x02..0x0d): invokes oplusTouch(true) FIRST, then backlight(true),
     then spot("2") once the panel is lit.
   - OneOSFpTouch.backlight(Z)V: returns immediately when high==false or mHold==true (keeper loop);
     on 0.5.60 polls /sys/class/backlight/*/brightness up to 360 ms until > 0, while on r21 returns
     non-blocking so the evdev reader stays unblocked while keep() drives local_hbm=2 every 16 ms.
   - OneOSFpTouch.pointer(ZFF)Z (u=0xfa..0xfe): NOPs the duplicate oplusTouch(true) call since
     hold(true) already dispatched touch-down to ColorOS SystemUI.
   - OneOSFpTouch.event(III)V (u=0xb6..0xe7 and u=0x10c..0x110): replaces the passive stationary-finger
     !scanning() wait (which deadlocked when the touch panel sent no motion events) with an active
     10 x 20 ms SystemClock.sleep poll loop, and calls release() (oplusTouch(false) + OneOSSehTouch.up()
     + off()) without sticking mIgnored on transient pointer(true) == false.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const4(reg: int, val: int) -> bytes:
    return pack_units(0x0012 | ((reg & 0xF) << 8) | ((val & 0xF) << 12))


def insn_const16(reg: int, val: int) -> bytes:
    return pack_units(0x0013 | ((reg & 0xFF) << 8), val & 0xFFFF)


def insn_const_wide16(reg: int, val: int) -> bytes:
    return pack_units(0x0016 | ((reg & 0xFF) << 8), val & 0xFFFF)


def insn_const_string(reg: int, str_idx: int) -> bytes:
    return pack_units(0x001A | ((reg & 0xFF) << 8), str_idx)


def insn_return_void() -> bytes:
    return pack_units(0x000E)


def insn_move(dst: int, src: int) -> bytes:
    return pack_units(0x0001 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_move_from16(dst: int, src: int) -> bytes:
    return pack_units(0x0002 | ((dst & 0xFF) << 8), src & 0xFFFF)


def insn_goto8(offset: int) -> bytes:
    if not -128 <= offset <= 127:
        raise ValueError("goto8 offset out of range")
    return struct.pack("<Bb", 0x28, offset)


def insn_goto16(offset: int) -> bytes:
    return struct.pack("<Hh", 0x0029, offset)


def insn_if_eq(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0032 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_ne(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0033 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_ge(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0035 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_gt(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0036 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_if_nez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0039 | ((reg & 0xFF) << 8), offset)


def insn_if_ltz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003A | ((reg & 0xFF) << 8), offset)


def insn_if_gez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003B | ((reg & 0xFF) << 8), offset)


def insn_if_gtz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003C | ((reg & 0xFF) << 8), offset)


def insn_if_lez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003D | ((reg & 0xFF) << 8), offset)


def insn_move_result(reg: int) -> bytes:
    return pack_units(0x000A | ((reg & 0xFF) << 8))


def insn_move_result_obj(reg: int) -> bytes:
    return pack_units(0x000C | ((reg & 0xFF) << 8))


def insn_aget(dst: int, arr: int, idx: int) -> bytes:
    return pack_units(0x0044 | ((dst & 0xFF) << 8), (arr & 0xFF) | ((idx & 0xFF) << 8))


def insn_aget_obj(dst: int, arr: int, idx: int) -> bytes:
    return pack_units(0x0046 | ((dst & 0xFF) << 8), (arr & 0xFF) | ((idx & 0xFF) << 8))


def insn_aput(src: int, arr: int, idx: int) -> bytes:
    return pack_units(0x004B | ((src & 0xFF) << 8), (arr & 0xFF) | ((idx & 0xFF) << 8))


def insn_add_int_lit8(dst: int, src: int, lit: int) -> bytes:
    return struct.pack("<HBb", 0x00D8 | ((dst & 0xFF) << 8), src & 0xFF, lit)


def insn_rem_int_lit8(dst: int, src: int, lit: int) -> bytes:
    return struct.pack("<HBb", 0x00DC | ((dst & 0xFF) << 8), src & 0xFF, lit)


def insn_int_to_float(dst: int, src: int) -> bytes:
    return pack_units(0x0082 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_float_to_int(dst: int, src: int) -> bytes:
    return pack_units(0x0087 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_add_int_2addr(dst: int, src: int) -> bytes:
    return pack_units(0x00B0 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_sub_int_2addr(dst: int, src: int) -> bytes:
    return pack_units(0x00B1 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_mul_int_2addr(dst: int, src: int) -> bytes:
    return pack_units(0x00B2 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_mul_float_2addr(dst: int, src: int) -> bytes:
    return pack_units(0x00C8 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_iget(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0052 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iget_obj(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0054 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iget_bool(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0055 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0059 | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput_obj(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x005B | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput_bool(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x005C | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_invoke_virtual_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x206E, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_direct_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1070, method_idx, r0 & 0xF)


def insn_invoke_direct_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2070, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_direct_4(method_idx: int, r0: int, r1: int, r2: int, r3: int) -> bytes:
    return pack_units(
        0x4070,
        method_idx,
        (r0 & 0xF) | ((r1 & 0xF) << 4) | ((r2 & 0xF) << 8) | ((r3 & 0xF) << 12),
    )


def insn_invoke_static_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1071, method_idx, r0 & 0xF)


def insn_invoke_static_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2071, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_nop(count: int = 1) -> bytes:
    return b"\x00\x00" * count


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_uleb128(buf: bytes, pos: int) -> tuple[int, int]:
    if pos < 0 or pos >= len(buf):
        raise ValueError(f"ULEB128 offset {pos} out of bounds (len={len(buf)})")
    result = 0
    shift = 0
    while True:
        if pos >= len(buf):
            raise ValueError("Truncated ULEB128 in DEX")
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            return result, pos
        shift += 7
        if shift >= 35:
            raise ValueError("Malformed ULEB128 in DEX")


def _validate_dex_section(
    dex: bytes, name: str, count: int, off: int, elem_size: int, filename: str = "classes.dex"
) -> None:
    if count == 0:
        return
    if off < 112 or off + count * elem_size > len(dex):
        raise ValueError(
            f"Out-of-bounds {filename} {name} table (size={count}, off={off}, dex_len={len(dex)})"
        )


def validate_dex_tables(dex: bytes, filename: str = "classes.dex") -> None:
    if len(dex) < 112:
        raise ValueError(f"Unexpected {filename} container length")
    for name, hdr_off, elem_size in (
        ("string_ids", 56, 4),
        ("type_ids", 64, 4),
        ("proto_ids", 72, 12),
        ("field_ids", 80, 8),
        ("method_ids", 88, 8),
        ("class_defs", 96, 32),
    ):
        count, off = struct.unpack_from("<II", dex, hdr_off)
        _validate_dex_section(dex, name, count, off, elem_size, filename)


def validate_dex_header(dex: bytes, filename: str = "classes.dex") -> int:
    if len(dex) < 112:
        raise ValueError(f"Unexpected {filename} container length")
    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError(f"Unexpected {filename} header magic")
    size = struct.unpack_from("<I", dex, 32)[0]
    if size != len(dex):
        raise ValueError(f"Unexpected {filename} container length")
    validate_dex_tables(dex, filename)
    return size


def get_dex_string(dex: bytes, sid: int) -> str:
    validate_dex_tables(dex)
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    if sid < 0 or sid >= string_ids_size:
        raise ValueError("Invalid string index")
    soff = struct.unpack_from("<I", dex, string_ids_off + sid * 4)[0]
    if soff < 112 or soff >= len(dex):
        raise ValueError(f"Out-of-bounds DEX string offset {soff}")
    _, start = read_uleb128(dex, soff)
    end = dex.find(0, start)
    if end < 0:
        raise ValueError("Unterminated DEX string")
    return dex[start:end].decode("utf-8", errors="replace")


def _mutf8_sort_key(raw: bytes) -> bytes:
    return (
        raw.replace(b"\xc0\x80", b"\x00")
        .decode("utf-8", errors="surrogatepass")
        .encode("utf-16-be", errors="surrogatepass")
    )


def find_string_id(dex: bytes, target: str) -> int:
    validate_dex_tables(dex)
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    target_key = _mutf8_sort_key(target.encode("utf-8", errors="surrogatepass"))
    lo, hi = 0, string_ids_size - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        soff = struct.unpack_from("<I", dex, string_ids_off + mid * 4)[0]
        if soff < 112 or soff >= len(dex):
            raise ValueError(f"Out-of-bounds DEX string offset {soff}")
        _, start = read_uleb128(dex, soff)
        end = dex.find(0, start)
        if end < 0:
            raise ValueError("Unterminated DEX string")
        cur_key = _mutf8_sort_key(dex[start:end])
        if cur_key == target_key:
            return mid
        if cur_key < target_key:
            lo = mid + 1
        else:
            hi = mid - 1
    raise ValueError(f"String {target!r} not found in DEX")


def find_method_id(dex: bytes, cls_desc: str, meth_name: str) -> int:
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    method_ids_size, method_ids_off = struct.unpack_from("<II", dex, 88)
    sid_cls = find_string_id(dex, cls_desc)
    sid_name = find_string_id(dex, meth_name)
    tid_cls = -1
    for tid in range(type_ids_size):
        if struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0] == sid_cls:
            tid_cls = tid
            break
    if tid_cls < 0:
        raise ValueError(f"Type {cls_desc!r} not found in DEX")
    matches = []
    for mid in range(method_ids_size):
        cidx, _, nidx = struct.unpack_from("<HHI", dex, method_ids_off + mid * 8)
        if cidx == tid_cls and nidx == sid_name:
            matches.append(mid)
    if len(matches) != 1:
        raise ValueError(f"Expected 1 method {cls_desc}.{meth_name}, found {len(matches)}")
    return matches[0]


def locate_stored_dex_in_zip(raw: bytes, entry: zipfile.ZipInfo) -> tuple[int, int, int]:
    def word(offset: int) -> int:
        return struct.unpack_from("<I", raw, offset)[0]

    if len(raw) < 22:
        raise ValueError("Truncated ZIP archive")
    try:
        local = entry.header_offset
        if local < 0 or local + 30 > len(raw) or raw[local:local + 4] != b"PK\x03\x04":
            raise ValueError(f"Invalid local header offset for {entry.filename}")
        flags, method = struct.unpack_from("<HH", raw, local + 6)
        if (flags & 8) or method != zipfile.ZIP_STORED or word(local + 14) != entry.CRC:
            raise ValueError(f"Expected a stored {entry.filename} with its CRC in the local header")
        name_bytes, extra_bytes = struct.unpack_from("<HH", raw, local + 26)
        dex_start = local + 30 + name_bytes + extra_bytes
        if dex_start > len(raw):
            raise ValueError(f"Truncated local entry data for {entry.filename}")

        search_start = max(0, len(raw) - 65557)
        pos = len(raw)
        eocd = -1
        while True:
            cand = raw.rfind(b"PK\x05\x06", search_start, pos)
            if cand < 0:
                break
            if cand + 22 <= len(raw):
                cand_comment_len = struct.unpack_from("<H", raw, cand + 20)[0]
                if cand + 22 + cand_comment_len == len(raw):
                    eocd = cand
                    break
            pos = cand + 3
        if eocd < 0:
            raise ValueError("Missing or malformed ZIP end-of-central-directory record")
        disk, cd_disk, disk_entries, total_entries, cd_size, cd_off, comment_len = struct.unpack_from("<HHHHIIH", raw, eocd + 4)
        if (
            disk != 0
            or cd_disk != 0
            or disk_entries == 0xFFFF
            or total_entries == 0xFFFF
            or cd_off == 0xFFFFFFFF
            or cd_size == 0xFFFFFFFF
        ):
            raise ValueError("Multi-disk or ZIP64 archive is not supported")
        if eocd + 22 + comment_len != len(raw) or cd_off + cd_size > eocd:
            raise ValueError("Malformed ZIP central directory bounds")

        central = cd_off
        cd_end = cd_off + cd_size
        while central < cd_end and central + 46 <= eocd and raw[central:central + 4] == b"PK\x01\x02":
            if word(central + 42) == local:
                return local, dex_start, central
            central += 46 + sum(struct.unpack_from("<HHH", raw, central + 28))
    except struct.error as exc:
        raise ValueError(f"Malformed ZIP structure for {entry.filename}: {exc}") from exc
    raise ValueError(f"{entry.filename} is missing from the central directory")


def finalize_dex_edits(
    raw: bytes,
    entry: zipfile.ZipInfo,
    dex: bytearray,
    dex_edits: list[tuple[int, bytes]],
) -> list[tuple[int, bytes]]:
    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError(f"Unexpected {entry.filename} header magic")
    size = struct.unpack_from("<I", dex, 32)[0]
    if size != len(dex):
        raise ValueError(f"Unexpected {entry.filename} container length")

    for pos, repl in dex_edits:
        dex[pos:pos + len(repl)] = repl

    dex[12:32] = hashlib.sha1(dex[32:size]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:size]))

    local, dex_start, central = locate_stored_dex_in_zip(raw, entry)
    crc = struct.pack("<I", zlib.crc32(dex))
    out = [
        (local + 14, crc),
        (dex_start + 8, bytes(dex[8:32])),
    ]
    for pos, repl in sorted(dex_edits):
        out.append((dex_start + pos, repl))
    out.append((central + 16, crc))
    return out


FACE_NULL_MSG = "OneOS: the face HAL gave no session; face unlock is off"
LHBM_PATH = "/sys/class/lcd/panel/local_hbm"


def patch_classes1_face_sleep(dex: bytearray) -> list[tuple[int, bytes]]:
    """Sleep 5 s when Samsung's face HAL returns a null session in 0.5.58 FaceStartUserClient.

    r21 services_patched.jar ships 0.5.58's null-session guard without the 5 s backoff: when
    the host HAL returns null (e.g. missing /data/vendor_de/90/facedata), BiometricScheduler
    reschedules FaceStartUserClient ~1,600 times/s, pegging logd/system_server/face-service and
    overheating the device. Replacing the Slog.w block inside u=0x20..0x2f with SystemClock.sleep(5000)
    while keeping v0 as String across the entire try block prevents busy-spinning and passes verification.
    """
    sid_tag = find_string_id(dex, "FaceStartUserClient")
    sid_msg = find_string_id(dex, FACE_NULL_MSG)
    mid_sleep = find_method_id(dex, "Landroid/os/SystemClock;", "sleep")
    if sid_tag > 0xFFFF or sid_msg > 0xFFFF:
        raise ValueError("FaceStartUserClient string index exceeds 16-bit const-string range")

    anchor = (
        insn_if_nez(3, 0x12)
        + insn_const_string(3, sid_tag)
        + insn_const_string(0, sid_msg)
    )
    pos = dex.find(anchor)
    if pos < 0 or dex.find(anchor, pos + 1) >= 0:
        raise ValueError("Expected exactly one 0.5.58 FaceStartUserClient null-session guard in classes.dex")

    pos_base = pos - 0x1E * 2
    regs, ins, outs, tries = struct.unpack_from("<HHHH", dex, pos_base - 16)
    insns = struct.unpack_from("<I", dex, pos_base - 4)[0]
    if (regs, ins, tries, insns) != (7, 1, 1, 97) or outs < 4:
        raise ValueError("Unexpected FaceStartUserClient.startHalOperation code_item header")

    # Verify u=0x24..0x2f instructions: Slog.w(v3, v0), getCallback(v6), move-result-object v3, const/4 v0,0, invoke-interface {v3,v6,v0}, return-void
    u24_op, _, u24_regs = struct.unpack_from("<HHH", dex, pos_base + 0x24 * 2)
    u27_op, mid_getcb, u27_reg = struct.unpack_from("<HHH", dex, pos_base + 0x27 * 2)
    u2a_mro = struct.unpack_from("<H", dex, pos_base + 0x2A * 2)[0]
    u2b_c0 = struct.unpack_from("<H", dex, pos_base + 0x2B * 2)[0]
    u2c_op, mid_ocf, u2c_regs = struct.unpack_from("<HHH", dex, pos_base + 0x2C * 2)
    u2f_ret = struct.unpack_from("<H", dex, pos_base + 0x2F * 2)[0]
    if (
        u24_op != 0x2071 or u24_regs != 0x0003
        or u27_op != 0x106E or u27_reg != 0x0006
        or u2a_mro != 0x030C
        or u2b_c0 != 0x0012
        or u2c_op != 0x3072 or u2c_regs != 0x0063
        or u2f_ret != 0x000E
    ):
        raise ValueError("Unexpected instruction sequence in FaceStartUserClient null-session guard")

    repl = (
        pack_units(0x0416, 5000)                  # u=0x20..0x21 (2u): const-wide/16 v4, 5000
        + insn_invoke_static_2(mid_sleep, 4, 5)   # u=0x22..0x24 (3u): SystemClock.sleep(5000L)
        + insn_nop(2)                             # u=0x25..0x26 (2u)
        + pack_units(0x106E, mid_getcb, 0x0006)   # u=0x27..0x29 (3u): v6.getCallback()
        + pack_units(0x030C)                      # u=0x2a       (1u): move-result-object v3
        + insn_const4(4, 0)                       # u=0x2b       (1u): v4 = false (keeps v0=String)
        + pack_units(0x3072, mid_ocf, 0x0463)     # u=0x2c..0x2e (3u): v3.onClientFinished(v6, v4)
        + insn_return_void()                      # u=0x2f       (1u): return-void
    )
    if len(repl) != 16 * 2:
        raise AssertionError("FaceStartUserClient replacement size mismatch")
    return [(pos_base + 0x20 * 2, repl)]


def _patch_classes2_fptouch_r21(dex: bytearray, mid_hold: int, mid_backlight: int, mid_spot: int,
                               mid_oplus: int, mid_repaint: int, mid_off: int,
                               mid_release: int, mid_sleep: int) -> list[tuple[int, bytes]]:
    fp_cls = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;"
    seh_cls = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;"
    sid_0 = find_string_id(dex, "0")
    sid_1 = find_string_id(dex, "1")
    sid_2 = find_string_id(dex, "2")
    sid_lhbm = find_string_id(dex, LHBM_PATH)
    sid_bl_dir = find_string_id(dex, "/sys/class/backlight")
    if max(sid_0, sid_1, sid_2, sid_lhbm) > 0xFFFF:
        raise ValueError("OneOSFpTouch/OneOSSehTouch string index exceeds 16-bit range")

    mid_scanning = find_method_id(dex, fp_cls, "scanning")
    mid_pointer = find_method_id(dex, fp_cls, "pointer")
    mid_line = find_method_id(dex, fp_cls, "line")
    mid_seh_at = find_method_id(dex, fp_cls, "sehAt")
    mid_sysclock_sleep = find_method_id(dex, "Landroid/os/SystemClock;", "sleep")
    mid_seh_on = find_method_id(dex, seh_cls, "on")
    mid_seh_read = find_method_id(dex, seh_cls, "read")
    mid_seh_write = find_method_id(dex, seh_cls, "write")
    mid_seh_brightness = find_method_id(dex, seh_cls, "brightness")
    mid_seh_seh = find_method_id(dex, seh_cls, "seh")
    mid_str_equals = find_method_id(dex, "Ljava/lang/String;", "equals")

    # 1. hold(Z)V: exact prologue u=0x00..0x0d (14 units)
    # Replace u=0x02..0x0d: oplusTouch(true) -> backlight(true) -> spot("2") -> nop (matches 0.5.60; keep() repaints).
    hold_prolog = (
        insn_if_eqz(4, 0x25)
        + insn_const_string(4, sid_2)
        + insn_invoke_static_1(mid_spot, 4)
        + insn_const4(4, 1)
        + insn_invoke_direct_2(mid_backlight, 3, 4)
        + pack_units(0x0071, mid_repaint, 0x0000)
    )
    pos_hold = dex.find(hold_prolog)
    if pos_hold < 0 or dex.find(hold_prolog, pos_hold + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.hold(Z)V prologue (r21) in classes2.dex")
    regs_h, ins_h, outs_h, tries_h = struct.unpack_from("<HHHH", dex, pos_hold - 16)
    insns_h = struct.unpack_from("<I", dex, pos_hold - 4)[0]
    if (regs_h, ins_h, tries_h, insns_h) != (5, 2, 1, 59) or outs_h < 3:
        raise ValueError("Unexpected OneOSFpTouch.hold code_item header (r21)")
    op_mhold, fid_mhold = struct.unpack_from("<HH", dex, pos_hold + 0x0E * 2)
    op_mkeeper, fid_mkeeper = struct.unpack_from("<HH", dex, pos_hold + 0x1F * 2)
    if op_mhold != 0x345C or op_mkeeper != 0x305B:
        raise ValueError("Expected mHold/mKeeper fields in OneOSFpTouch.hold (r21)")
    repl_hold = (
        insn_invoke_direct_2(mid_oplus, 3, 4)      # u=0x02..0x04 (3u): oplusTouch(true)
        + insn_invoke_direct_2(mid_backlight, 3, 4)  # u=0x05..0x07 (3u): backlight(true)
        + insn_const_string(0, sid_2)              # u=0x08..0x09 (2u): v0 = "2"
        + insn_invoke_static_1(mid_spot, 0)        # u=0x0a..0x0c (3u): spot("2")
        + insn_nop(1)                              # u=0x0d       (1u): v4 stays 1
    )
    if len(repl_hold) != 12 * 2:
        raise AssertionError("repl_hold (r21) size mismatch")

    # 2. backlight(Z)V: locate via "/sys/class/backlight" string load at u=0x02..0x03 (152 units)
    if sid_bl_dir > 0xFFFF:
        load_bl_dir = pack_units(0x011B, sid_bl_dir & 0xFFFF, sid_bl_dir >> 16)
    else:
        load_bl_dir = insn_const_string(1, sid_bl_dir)
    pos_bl_load = dex.find(load_bl_dir)
    if pos_bl_load < 0 or dex.find(load_bl_dir, pos_bl_load + 1) >= 0:
        raise ValueError("Expected exactly one '/sys/class/backlight' load in classes2.dex (r21)")
    pos_bl = pos_bl_load - 2 * 2
    regs_b, ins_b, outs_b, tries_b = struct.unpack_from("<HHHH", dex, pos_bl - 16)
    insns_b = struct.unpack_from("<I", dex, pos_bl - 4)[0]
    if (regs_b, ins_b, tries_b, insns_b) != (12, 2, 2, 152) or outs_b < 3:
        raise ValueError("Unexpected OneOSFpTouch.backlight code_item header (r21)")
    if struct.unpack_from("<HHH", dex, pos_bl + 0x54 * 2) != (0x06DA, 0x0606, 0x06DB):
        raise ValueError("Expected mul-int/lit8 v6, v6, 6; div-int/lit8 at u=0x54 of OneOSFpTouch.backlight (r21)")
    if struct.unpack_from("<H", dex, pos_bl + 0x75 * 2)[0] != 0x000E:
        raise ValueError("Expected return-void at u=0x75 of OneOSFpTouch.backlight (r21)")

    # Patch head u=0x00..0x0c (13 units, keeping TRY[0] non-empty across 0x000d..0x0058):
    # if (!high || mHold) return-void; non-blocking wake return (hold(true) already called oplusTouch(true),
    # and keep() drives spot("2") every 16 ms without blocking the evdev reader thread).
    repl_bl_head = (
        insn_if_eqz(11, 0x06)                      # u=0x00..0x01 (2u): if (!high) goto 0x06 (return-void)
        + insn_iget_bool(0, 10, fid_mhold)         # u=0x02..0x03 (2u): v0 = this.mHold
        + insn_if_eqz(0, 3)                        # u=0x04..0x05 (2u): if (!mHold) goto 0x07
        + insn_return_void()                       # u=0x06       (1u): return-void
        + insn_return_void()                       # u=0x07       (1u): non-blocking wake return-void
        + insn_nop(5)                              # u=0x08..0x0c (5u) -> 13 units total
    )
    if len(repl_bl_head) != 13 * 2:
        raise AssertionError("repl_bl_head (r21) size mismatch")

    # Replace u=0x54..0x74 (33 units = 66 bytes; TRY[0] ends 0x58, TRY[1] 0x5e..0x75):
    # Remove 60% flash, duplicate oplusTouch(true), and blocking 360 ms Thread.sleep(15) loop.
    repl_bl_tail = (
        insn_if_eqz(11, 0x21)                      # u=0x54..0x55 (2u): if (!high) goto 0x75 (return-void)
        + insn_if_lez(2, 4)                        # u=0x56..0x57 (2u): if (v2 <= 0) goto 0x5a
        + insn_return_void()                       # u=0x58       (1u): panel lit
        + insn_nop(1)                              # u=0x59       (1u)
        + insn_iget_bool(0, 10, fid_mhold)         # u=0x5a..0x5b (2u): v0 = this.mHold
        + insn_if_nez(0, -4)                       # u=0x5c..0x5d (2u): if (v0 != 0) goto 0x58
        + insn_return_void()                       # u=0x5e       (1u): TRY[1] non-empty; return-void
        + insn_nop(22)                             # u=0x5f..0x74 (22u) -> 33 units total
    )
    if len(repl_bl_tail) != 33 * 2:
        raise AssertionError("repl_bl_tail (r21) size mismatch")

    # 2b. pointer(ZFF)Z (insns=588, tries=2): bypass duplicate oplusTouch(true) + 60 ms mViaOppo sDownAt polling
    # loop at u=0x122..0x177 (inside TRY[1] 0x0122..0x0225) while preserving pointer(false) -> onPointerUp.
    ptr_anchor = (
        insn_if_eqz(20, 0x58)
        + insn_invoke_direct_2(mid_oplus, 1, 6)
        + insn_invoke_static_1(mid_seh_at, 0)
        + pack_units(0x100B)  # move-result-wide v16
    )
    pos_ptr_anchor = dex.find(ptr_anchor)
    if pos_ptr_anchor < 0 or dex.find(ptr_anchor, pos_ptr_anchor + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.pointer(ZFF)Z mViaOppo anchor (r21) in classes2.dex")
    pos_ptr_base = pos_ptr_anchor - 0x120 * 2
    regs_p, ins_p, outs_p, tries_p = struct.unpack_from("<HHHH", dex, pos_ptr_base - 16)
    insns_p = struct.unpack_from("<I", dex, pos_ptr_base - 4)[0]
    if (regs_p, ins_p, tries_p, insns_p) != (23, 4, 2, 588) or outs_p < 4:
        raise ValueError("Unexpected OneOSFpTouch.pointer code_item header (r21)")
    if struct.unpack_from("<H", dex, pos_ptr_base + 0x177 * 2)[0] != 0x100F:
        raise ValueError("Expected return v16 at u=0x177 of OneOSFpTouch.pointer (r21)")
    op_pprov, _ = struct.unpack_from("<HH", dex, pos_ptr_base + 0x1CD * 2)
    if op_pprov != 0x1054:
        raise ValueError("Expected iget-object v0, v1, mProvider at u=0x1cd of OneOSFpTouch.pointer (r21)")
    repl_ptr = (
        insn_move_from16(16, 6)                    # u=0x122..0x123 (2u): v16 = true
        + insn_goto16(0x01CD - 0x0124)             # u=0x124..0x125 (2u): goto 0x01cd (onPointerDown)
        + insn_nop(82)                             # u=0x126..0x177 (82u) -> 86 units total
    )
    if len(repl_ptr) != 86 * 2:
        raise AssertionError("repl_ptr (r21) size mismatch")

    # 3. event(III)V (insns=205, tries=0):
    # - Compact EV_ABS tail (u=0x13..0x33) to reclaim 8u.
    # - When mDown==true: stay down if mDownSlot>=0 && mId[mDownSlot]>=0; else scan FOD circle,
    #   handing off mDownSlot = v10 on SYNTH_SLOT 9 -> slot 0, or arming mDownSlot = -4 (~48-64 ms debounce).
    # - When !mDown: add 10 x 20 ms SystemClock.sleep(20L) scanning() retry loop and release() on failure.
    ev_fail_prefix = (
        insn_if_nez(11, 0x0E)
        + insn_invoke_direct_2(mid_hold, 9, 2)
        + insn_invoke_direct_1(mid_off, 9)
    )
    pos_ev_fail = dex.find(ev_fail_prefix)
    if pos_ev_fail < 0 or dex.find(ev_fail_prefix, pos_ev_fail + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.event !mDown cleanup (r21) in classes2.dex")
    op_ign_r, fid_mignored_chk = struct.unpack_from("<HH", dex, pos_ev_fail + len(ev_fail_prefix))
    ret_r = struct.unpack_from("<H", dex, pos_ev_fail + len(ev_fail_prefix) + 4)[0]
    if op_ign_r != 0x9A59 or ret_r != 0x000E:
        raise ValueError("Expected iput v10, v9, mIgnored; return-void in OneOSFpTouch.event (r21)")
    pos_ev_base = pos_ev_fail - 0xBE * 2
    regs_e, ins_e, outs_e, tries_e = struct.unpack_from("<HHHH", dex, pos_ev_base - 16)
    insns_e = struct.unpack_from("<I", dex, pos_ev_base - 4)[0]
    if (regs_e, ins_e, tries_e, insns_e) != (13, 4, 0, 205) or outs_e < 4:
        raise ValueError("Unexpected OneOSFpTouch.event code_item header (r21)")

    def ev_field(u: int, expected_op: int) -> int:
        op, fid = struct.unpack_from("<HH", dex, pos_ev_base + u * 2)
        if op != expected_op:
            raise ValueError(f"Unexpected opcode 0x{op:04x} (expected 0x{expected_op:04x}) at event+0x{u:x}")
        return fid

    fid_mslot = ev_field(0x10, 0x9C59)
    fid_mx = ev_field(0x17, 0x9A54)
    fid_my = ev_field(0x22, 0x9A54)
    fid_mid = ev_field(0x2D, 0x9A54)
    fid_mdown = ev_field(0x3A, 0x9A55)
    fid_mdownslot = ev_field(0x40, 0x9B52)
    fid_mignored = ev_field(0x55, 0x9A52)
    if fid_mignored != fid_mignored_chk:
        raise ValueError("mIgnored field mismatch in OneOSFpTouch.event (r21)")
    fid_mr = ev_field(0x62, 0x9A52)
    fid_msx = ev_field(0x7D, 0x9352)
    fid_mcx = ev_field(0x81, 0x9052)
    fid_msy = ev_field(0x8A, 0x9552)
    fid_mcy = ev_field(0x8E, 0x9052)

    repl_ev = (
        # u=0x00..0x2b (44u): EV_ABS with shared tail at u=0x27..0x2b
        insn_const4(0, 3)                           # 0x00 (1u): EV_ABS
        + insn_const16(1, 10)                       # 0x01..0x02 (2u): SLOTS
        + insn_const4(2, 0)                         # 0x03 (1u)
        + insn_if_ne(10, 0, 0x2C - 0x04)            # 0x04..0x05 (2u): !EV_ABS -> 0x2c
        + insn_const16(10, 47)                      # 0x06..0x07 (2u): ABS_MT_SLOT
        + insn_if_ne(11, 10, 0x13 - 0x08)           # 0x08..0x09 (2u)
        + insn_if_ltz(12, 0x0F - 0x0A)              # 0x0a..0x0b (2u)
        + insn_if_ge(12, 1, 0x0F - 0x0C)            # 0x0c..0x0d (2u)
        + insn_goto8(0x10 - 0x0E)                   # 0x0e (1u)
        + insn_move(12, 2)                          # 0x0f (1u)
        + insn_iput(12, 9, fid_mslot)               # 0x10..0x11 (2u)
        + insn_return_void()                        # 0x12 (1u)
        + insn_const16(10, 53)                      # 0x13..0x14 (2u): ABS_MT_POSITION_X
        + insn_if_ne(11, 10, 0x1A - 0x15)           # 0x15..0x16 (2u)
        + insn_iget_obj(10, 9, fid_mx)              # 0x17..0x18 (2u)
        + insn_goto8(0x27 - 0x19)                   # 0x19 (1u)
        + insn_const16(10, 54)                      # 0x1a..0x1b (2u): ABS_MT_POSITION_Y
        + insn_if_ne(11, 10, 0x21 - 0x1C)           # 0x1c..0x1d (2u)
        + insn_iget_obj(10, 9, fid_my)              # 0x1e..0x1f (2u)
        + insn_goto8(0x27 - 0x20)                   # 0x20 (1u)
        + insn_const16(10, 57)                      # 0x21..0x22 (2u): ABS_MT_TRACKING_ID
        + insn_if_ne(11, 10, 0xCC - 0x23)           # 0x23..0x24 (2u) -> return
        + insn_iget_obj(10, 9, fid_mid)             # 0x25..0x26 (2u)
        + insn_iget(9, 9, fid_mslot)                # 0x27..0x28 (2u): shared tail
        + insn_aput(12, 10, 9)                      # 0x29..0x2a (2u)
        + insn_return_void()                        # 0x2b (1u)
        # u=0x2c..0x2f (4u): EV_SYN (0, 0) check
        + insn_if_nez(10, 0xCC - 0x2C)              # 0x2c..0x2d (2u)
        + insn_if_nez(11, 0xCC - 0x2E)              # 0x2e..0x2f (2u)
        # u=0x30..0x3e (15u): mDown == true guard
        + insn_iget_bool(10, 9, fid_mdown)          # 0x30..0x31 (2u)
        + insn_if_eqz(10, 0x3F - 0x32)              # 0x32..0x33 (2u): !mDown -> 0x3f
        + insn_iget(11, 9, fid_mdownslot)           # 0x34..0x35 (2u)
        + insn_if_ltz(11, 0x4C - 0x36)              # 0x36..0x37 (2u): mDownSlot < 0 -> 0x4c (FOD scan)
        + insn_iget_obj(10, 9, fid_mid)             # 0x38..0x39 (2u)
        + insn_aget(10, 10, 11)                     # 0x3a..0x3b (2u)
        + insn_if_ltz(10, 0x4C - 0x3C)              # 0x3c..0x3d (2u): mId[mDownSlot] < 0 -> 0x4c (FOD scan)
        + insn_return_void()                        # 0x3e (1u): active slot still down
        # u=0x3f..0x4b (13u): !mDown mIgnored clear
        + insn_iget(10, 9, fid_mignored)            # 0x3f..0x40 (2u)
        + insn_if_ltz(10, 0x4C - 0x41)              # 0x41..0x42 (2u)
        + insn_iget_obj(11, 9, fid_mid)             # 0x43..0x44 (2u)
        + insn_aget(10, 11, 10)                     # 0x45..0x46 (2u)
        + insn_if_gez(10, 0x4C - 0x47)              # 0x47..0x48 (2u)
        + insn_const4(10, -1)                       # 0x49 (1u)
        + insn_iput(10, 9, fid_mignored)            # 0x4a..0x4b (2u)
        # u=0x4c..0x7b (48u): FOD-circle scan (reach = 2 * mR * mR in v11; caches float coords in v6, v7)
        + insn_iget(11, 9, fid_mr)                  # 0x4c..0x4d (2u)
        + insn_mul_int_2addr(11, 11)                # 0x4e (1u)
        + insn_add_int_2addr(11, 11)                # 0x4f (1u)
        + insn_move(10, 2)                          # 0x50 (1u): i = 0
        + insn_if_ge(10, 1, 0xB3 - 0x51)            # 0x51..0x52 (2u): i >= 10 -> 0xb3 (no FOD slot)
        + insn_iget_obj(0, 9, fid_mid)              # 0x53..0x54 (2u)
        + insn_aget(0, 0, 10)                       # 0x55..0x56 (2u)
        + insn_if_ltz(0, 0xB0 - 0x57)               # 0x57..0x58 (2u): id < 0 -> 0xb0 (i++)
        + insn_iget(0, 9, fid_mignored)             # 0x59..0x5a (2u)
        + insn_if_eq(10, 0, 0xB0 - 0x5B)            # 0x5b..0x5c (2u): i == mIgnored -> 0xb0 (i++)
        + insn_iget_obj(0, 9, fid_mx)               # 0x5d..0x5e (2u)
        + insn_aget(0, 0, 10)                       # 0x5f..0x60 (2u)
        + insn_int_to_float(0, 0)                   # 0x61 (1u)
        + insn_iget(3, 9, fid_msx)                  # 0x62..0x63 (2u)
        + insn_mul_float_2addr(0, 3)                # 0x64 (1u)
        + insn_move(6, 0)                           # 0x65 (1u): v6 = (float) mX[i] * mScaleX
        + insn_float_to_int(3, 0)                   # 0x66 (1u)
        + insn_iget(0, 9, fid_mcx)                  # 0x67..0x68 (2u)
        + insn_sub_int_2addr(3, 0)                  # 0x69 (1u)
        + insn_iget_obj(0, 9, fid_my)               # 0x6a..0x6b (2u)
        + insn_aget(0, 0, 10)                       # 0x6c..0x6d (2u)
        + insn_int_to_float(0, 0)                   # 0x6e (1u)
        + insn_iget(4, 9, fid_msy)                  # 0x6f..0x70 (2u)
        + insn_mul_float_2addr(0, 4)                # 0x71 (1u)
        + insn_move(7, 0)                           # 0x72 (1u): v7 = (float) mY[i] * mScaleY
        + insn_float_to_int(4, 0)                   # 0x73 (1u)
        + insn_iget(0, 9, fid_mcy)                  # 0x74..0x75 (2u)
        + insn_sub_int_2addr(4, 0)                  # 0x76 (1u)
        + insn_mul_int_2addr(3, 3)                  # 0x77 (1u)
        + insn_mul_int_2addr(4, 4)                  # 0x78 (1u)
        + insn_add_int_2addr(3, 4)                  # 0x79 (1u)
        + insn_if_gt(3, 11, 0xB0 - 0x7A)            # 0x7a..0x7b (2u): d2 > reach -> 0xb0 (i++)
        # u=0x7c..0x82 (7u): FOD slot v10 active! If mDown==true -> hand off mDownSlot = v10 and return
        + insn_iget_bool(11, 9, fid_mdown)          # 0x7c..0x7d (2u)
        + insn_if_eqz(11, 0x83 - 0x7E)              # 0x7e..0x7f (2u): !mDown -> 0x83
        + insn_iput(10, 9, fid_mdownslot)           # 0x80..0x81 (2u): handoff slot
        + insn_return_void()                        # 0x82 (1u)
        # u=0x83..0x97 (21u): !mDown 10 x 20 ms scanning() retry loop
        + insn_const16(5, 11)                       # 0x83..0x84 (2u): 1 check + up to 10 x 20 ms sleeps
        + insn_invoke_direct_1(mid_scanning, 9)     # 0x85..0x87 (3u)
        + insn_move_result(11)                      # 0x88 (1u)
        + insn_if_nez(11, 0x98 - 0x89)              # 0x89..0x8a (2u): scanning() == true -> 0x98
        + insn_add_int_lit8(5, 5, -1)               # 0x8b..0x8c (2u)
        + insn_if_lez(5, 0x95 - 0x8D)               # 0x8d..0x8e (2u): timeout -> 0x95
        + insn_const_wide16(3, 20)                  # 0x8f..0x90 (2u)
        + insn_invoke_static_2(mid_sysclock_sleep, 3, 4)  # 0x91..0x93 (3u)
        + insn_goto8(0x85 - 0x94)                   # 0x94 (1u) -> 0x85
        + insn_iput(10, 9, fid_mignored)            # 0x95..0x96 (2u): timeout -> mIgnored = i
        + insn_return_void()                        # 0x97 (1u)
        # u=0x98..0xaf (24u): clear mIgnored, mDownSlot = i, hold(true), pointer(true, v6, v7)
        + insn_const4(0, -1)                        # 0x98 (1u)
        + insn_iput(0, 9, fid_mignored)             # 0x99..0x9a (2u)
        + insn_iput(10, 9, fid_mdownslot)           # 0x9b..0x9c (2u)
        + insn_const4(11, 1)                        # 0x9d (1u)
        + insn_invoke_direct_2(mid_hold, 9, 11)     # 0x9e..0xa0 (3u)
        + insn_invoke_direct_4(mid_pointer, 9, 11, 6, 7)  # 0xa1..0xa3 (3u)
        + insn_move_result(11)                      # 0xa4 (1u)
        + insn_iput_bool(11, 9, fid_mdown)          # 0xa5..0xa6 (2u)
        + insn_if_nez(11, 0xCC - 0xA7)              # 0xa7..0xa8 (2u): success -> 0xcc
        + insn_invoke_direct_2(mid_hold, 9, 2)      # 0xa9..0xab (3u): hold(false)
        + insn_invoke_direct_1(mid_release, 9)      # 0xac..0xae (3u): release()
        + insn_return_void()                        # 0xaf (1u)
        # u=0xb0..0xb2 (3u): FOD scan loop increment
        + insn_add_int_lit8(10, 10, 1)              # 0xb0..0xb1 (2u)
        + insn_goto8(0x51 - 0xB2)                   # 0xb2 (1u) -> 0x51
        # u=0xb3..0xcc (26u): no active FOD slot; if mDown: !mHold -> cleanup+release; else arm -4 & re-check mHold
        + insn_iget_bool(10, 9, fid_mdown)          # 0xb3..0xb4 (2u)
        + insn_if_eqz(10, 0xCC - 0xB5)              # 0xb5..0xb6 (2u): !mDown -> 0xcc
        + insn_iget_bool(10, 9, fid_mhold)          # 0xb7..0xb8 (2u)
        + insn_if_eqz(10, 0xC6 - 0xB9)              # 0xb9..0xba (2u): !mHold -> 0xc6 (immediate lift cleanup)
        + insn_iget(10, 9, fid_mdownslot)           # 0xbb..0xbc (2u)
        + insn_if_ltz(10, 0xC2 - 0xBD)              # 0xbd..0xbe (2u): already < 0 -> 0xc2 (re-check mHold)
        + insn_const4(10, -4)                       # 0xbf (1u): ~48-64 ms debounce in keep()
        + insn_iput(10, 9, fid_mdownslot)           # 0xc0..0xc1 (2u)
        + insn_iget_bool(10, 9, fid_mhold)          # 0xc2..0xc3 (2u): re-read volatile mHold (close TOCTOU)
        + insn_if_nez(10, 0xCC - 0xC4)              # 0xc4..0xc5 (2u): still mHold -> 0xcc
        + insn_iput_bool(2, 9, fid_mdown)           # 0xc6..0xc7 (2u): mDown = false (v2 == 0)
        + insn_const4(10, -1)                       # 0xc8 (1u)
        + insn_iput(10, 9, fid_mdownslot)           # 0xc9..0xca (2u): mDownSlot = -1
        + insn_goto8(0xA9 - 0xCB)                   # 0xcb (1u) -> 0xa9 (hold(false); release(); return-void;)
        + insn_return_void()                        # 0xcc (1u)
    )
    if len(repl_ev) != 205 * 2:
        raise AssertionError(f"repl_ev (r21) size mismatch: {len(repl_ev)} != {205 * 2}")

    # 3b. keep()V (regs=7, ins=1, outs=2->4, tries=2, insns=75):
    # - Bump outs_size from 2 to 4 (coff + 4) for invoke-direct pointer(false, 0f, 0f).
    # - Replace File(LHBM_PATH).getPath() with const-string; remove redundant mHold re-reads & backlight(true).
    # - On each 16 ms tick when mDownSlot < 0: increment (-4->-3->-2->-1->0) and commit lift on >= 0.
    keep_anchor = (
        insn_rem_int_lit8(4, 2, 5)
        + insn_if_nez(4, 0x0E)
        + insn_invoke_direct_1(mid_scanning, 6)
        + insn_move_result(4)
        + insn_if_nez(4, 0x08)
        + insn_iput_bool(1, 6, fid_mhold)
        + insn_invoke_direct_1(mid_off, 6)
        + insn_return_void()
    )
    pos_keep_anchor = dex.find(keep_anchor)
    if pos_keep_anchor < 0 or dex.find(keep_anchor, pos_keep_anchor + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.keep()V anchor (r21) in classes2.dex")
    pos_keep = pos_keep_anchor - 0x0F * 2
    regs_k, ins_k, outs_k, tries_k = struct.unpack_from("<HHHH", dex, pos_keep - 16)
    insns_k = struct.unpack_from("<I", dex, pos_keep - 4)[0]
    if (regs_k, ins_k, outs_k, tries_k, insns_k) != (7, 1, 2, 2, 75):
        raise ValueError("Unexpected OneOSFpTouch.keep code_item header (r21)")
    start_k0, cnt_k0, h_k0 = struct.unpack_from("<IHH", dex, pos_keep + 152)
    start_k1, cnt_k1, h_k1 = struct.unpack_from("<IHH", dex, pos_keep + 160)
    if (start_k0, cnt_k0, start_k1, cnt_k1) != (0x000F, 0x001A, 0x002F, 0x001A):
        raise ValueError("Unexpected OneOSFpTouch.keep try_item ranges (r21)")

    repl_keep = (
        insn_const_string(5, sid_2)                 # 0x00..0x01 (2u): v5 = "2"
        + insn_const4(1, 0)                         # 0x02 (1u): 0 / false / 0.0f / null
        + insn_move(2, 1)                           # 0x03 (1u): n = 0
        # loop top (0x04):
        + insn_iget_bool(3, 6, fid_mhold)           # 0x04..0x05 (2u)
        + insn_if_eqz(3, 0x4A - 0x06)               # 0x06..0x07 (2u): !mHold -> 0x4a
        + insn_add_int_lit8(2, 2, 1)                # 0x08..0x09 (2u): ++n
        + insn_rem_int_lit8(4, 2, 5)                # 0x0a..0x0b (2u): n % 5
        + insn_iget(3, 6, fid_mdownslot)            # 0x0c..0x0d (2u): mDownSlot
        # TRY[0] 0x000e .. 0x002d:
        + insn_if_gez(3, 0x16 - 0x0E)               # 0x0e..0x0f (2u): mDownSlot >= 0 -> 0x16
        + insn_add_int_lit8(3, 3, 1)                # 0x10..0x11 (2u): -4->-3->-2->-1->0
        + insn_if_gez(3, 0x41 - 0x12)               # 0x12..0x13 (2u): >= 0 -> 0x41 (commit_lift)
        + insn_iput(3, 6, fid_mdownslot)            # 0x14..0x15 (2u): store -3..-1
        + insn_if_nez(4, 0x2A - 0x16)               # 0x16..0x17 (2u): n%5 != 0 -> 0x2a
        + insn_invoke_direct_1(mid_scanning, 6)     # 0x18..0x1a (3u)
        + insn_move_result(4)                       # 0x1b (1u)
        + insn_if_nez(4, 0x2A - 0x1C)               # 0x1c..0x1d (2u): scanning() -> 0x2a
        + insn_iput_bool(1, 6, fid_mhold)           # 0x1e..0x1f (2u): mHold = false (volatile)
        + insn_iput_obj(1, 6, fid_mkeeper)          # 0x20..0x21 (2u): mKeeper = null
        + insn_iget(3, 6, fid_mdownslot)            # 0x22..0x23 (2u): re-read mDownSlot
        + insn_if_ltz(3, 0x41 - 0x24)               # 0x24..0x25 (2u): mDownSlot < 0 -> 0x41 (commit_lift)
        + insn_invoke_direct_1(mid_off, 6)          # 0x26..0x28 (3u): off() while finger rests
        + insn_return_void()                        # 0x29 (1u)
        + insn_invoke_static_1(mid_spot, 5)         # 0x2a..0x2c (3u): spot("2"); TRY[0] ends 0x2d
        # TRY[1] 0x002d .. 0x0036:
        + pack_units(0x0071, mid_repaint, 0x0000)   # 0x2d..0x2f (3u): repaint()
        + insn_const_wide16(3, 16)                  # 0x30..0x31 (2u)
        + insn_invoke_static_2(mid_sleep, 3, 4)     # 0x32..0x34 (3u): Thread.sleep(16L)
        + insn_goto8(0x04 - 0x35)                   # 0x35 (1u) -> 0x04; TRY[1] ends 0x36
        + insn_nop(11)                              # 0x36..0x40 (11u)
        # commit_lift (0x41..0x4a):
        + insn_iput_bool(1, 6, fid_mdown)           # 0x41..0x42 (2u): mDown = false
        + insn_iput_bool(1, 6, fid_mhold)           # 0x43..0x44 (2u): mHold = false
        + insn_iput_obj(1, 6, fid_mkeeper)          # 0x45..0x46 (2u): mKeeper = null
        + insn_invoke_direct_4(mid_pointer, 6, 1, 1, 1)  # 0x47..0x49 (3u): pointer(false, 0f, 0f)
        + insn_return_void()                        # 0x4a (1u)
    )
    if len(repl_keep) != 75 * 2:
        raise AssertionError(f"repl_keep (r21) size mismatch: {len(repl_keep)} != {75 * 2}")
    repl_keep_tries = (
        struct.pack("<IHH", 0x000E, 0x001F, h_k0)
        + struct.pack("<IHH", 0x002D, 0x0009, h_k1)
    )

    # 4. OneOSFpTouch.armLoop()V: disable 300 ms background local_hbm polling & phantom arming ("1").
    arm_loop_prolog = (
        insn_const_string(0, sid_lhbm)
        + insn_const_wide16(1, 300)
        + insn_invoke_static_2(mid_sleep, 1, 2)
    )
    pos_armloop = dex.find(arm_loop_prolog)
    if pos_armloop < 0 or dex.find(arm_loop_prolog, pos_armloop + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.armLoop prologue (r21) in classes2.dex")
    regs_al, ins_al, outs_al, tries_al = struct.unpack_from("<HHHH", dex, pos_armloop - 16)
    insns_al = struct.unpack_from("<I", dex, pos_armloop - 4)[0]
    if (regs_al, ins_al, tries_al, insns_al) != (8, 1, 2, 61):
        raise ValueError("Unexpected OneOSFpTouch.armLoop code_item header (r21)")
    repl_armloop = insn_return_void() + insn_nop(1)

    # 5. OneOSSehTouch.arm()V: prevent phantom local_hbm="1" arming on overlay show.
    seh_arm_exact = (
        pack_units(0x0071, mid_seh_on, 0x0000)
        + insn_move_result(0)
        + insn_if_nez(0, 3)
        + insn_return_void()
        + insn_const_string(0, sid_lhbm)
        + insn_const_string(1, sid_1)
        + insn_invoke_static_2(mid_seh_write, 0, 1)
        + insn_return_void()
    )
    pos_seharm = dex.find(seh_arm_exact)
    if pos_seharm < 0 or dex.find(seh_arm_exact, pos_seharm + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.arm body (r21) in classes2.dex")
    regs_sa, ins_sa, outs_sa, tries_sa = struct.unpack_from("<HHHH", dex, pos_seharm - 16)
    insns_sa = struct.unpack_from("<I", dex, pos_seharm - 4)[0]
    if (regs_sa, ins_sa, tries_sa, insns_sa) != (2, 0, 0, 15):
        raise ValueError("Unexpected OneOSSehTouch.arm code_item header (r21)")
    repl_seharm = insn_return_void() + insn_nop(14)

    # 6. OneOSSehTouch.down()V: skip 1.0f screen brightness flash & avoid 40-80 ms sleep when spot already "2".
    seh_down_mid = (
        pack_units(0x0015, 0x3F80)                  # const/high16 v0, 1.0f
        + insn_invoke_static_1(mid_seh_brightness, 0)
        + insn_const_string(0, sid_0)
        + insn_const_string(1, sid_lhbm)
        + insn_invoke_static_1(mid_seh_read, 1)
        + pack_units(0x020C)                        # move-result-object v2
        + pack_units(0x206E, mid_str_equals, 0x0020)
        + insn_move_result(0)
        + insn_const_wide16(2, 40)
        + insn_if_eqz(0, 0x12)
    )
    pos_sehdown_mid = dex.find(seh_down_mid)
    if pos_sehdown_mid < 0 or dex.find(seh_down_mid, pos_sehdown_mid + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.down body (r21) in classes2.dex")
    pos_sehdown = pos_sehdown_mid - 0x0D * 2
    regs_sd, ins_sd, outs_sd, tries_sd = struct.unpack_from("<HHHH", dex, pos_sehdown - 16)
    insns_sd = struct.unpack_from("<I", dex, pos_sehdown - 4)[0]
    if (regs_sd, ins_sd, tries_sd, insns_sd) != (4, 0, 2, 71):
        raise ValueError("Unexpected OneOSSehTouch.down code_item header (r21)")
    if bytes(dex[pos_sehdown + 0x22 * 2:pos_sehdown + 0x24 * 2]) != insn_const_string(0, sid_1):
        raise ValueError("Expected const-string v0, '1' at u=0x22 of OneOSSehTouch.down (r21)")
    if bytes(dex[pos_sehdown + 0x42 * 2:pos_sehdown + 0x46 * 2]) != (insn_const4(0, 2) + insn_invoke_static_1(mid_seh_seh, 0)):
        raise ValueError("Expected seh(2) at u=0x42 of OneOSSehTouch.down (r21)")
    repl_sehdown = (
        insn_const_string(1, sid_lhbm)                # u=0x0d..0x0e (2u): v1 = LHBM
        + insn_invoke_static_1(mid_seh_read, 1)       # u=0x0f..0x11 (3u): read(LHBM)
        + pack_units(0x020C)                          # u=0x12       (1u): move-result-object v2
        + insn_const_string(0, sid_2)                 # u=0x13..0x14 (2u): v0 = "2"
        + pack_units(0x206E, mid_str_equals, 0x0020)  # u=0x15..0x17 (3u): "2".equals(v2)
        + insn_move_result(0)                         # u=0x18       (1u)
        + insn_if_nez(0, 0x42 - 0x19)                 # u=0x19..0x1a (2u): if already "2", goto seh(2) (+0x29)
        + insn_const_wide16(2, 24)                    # u=0x1b..0x1c (2u): fallback sleep 24 ms per step
        + insn_nop(5)                                 # u=0x1d..0x21 (5u)
    )
    if len(repl_sehdown) != 21 * 2:
        raise AssertionError("repl_sehdown (r21) size mismatch")

    # 7. OneOSSehTouch.up()V: turn local_hbm off ("1" -> "0") on lift and drop brightness(NaN) IPC.
    seh_up_tail = (
        insn_const_string(0, sid_lhbm)
        + insn_const_string(1, sid_1)
        + insn_invoke_static_2(mid_seh_write, 0, 1)
        + pack_units(0x0015, 0x7FC0)                  # const/high16 v0, NaN
        + insn_invoke_static_1(mid_seh_brightness, 0)
        + insn_return_void()
    )
    pos_sehup_tail = dex.find(seh_up_tail)
    if pos_sehup_tail < 0 or dex.find(seh_up_tail, pos_sehup_tail + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.up tail (r21) in classes2.dex")
    pos_sehup = pos_sehup_tail - 0x11 * 2
    regs_su, ins_su, outs_su, tries_su = struct.unpack_from("<HHHH", dex, pos_sehup - 16)
    insns_su = struct.unpack_from("<I", dex, pos_sehup - 4)[0]
    if (regs_su, ins_su, tries_su, insns_su) != (2, 0, 0, 30):
        raise ValueError("Unexpected OneOSSehTouch.up code_item header (r21)")
    repl_sehup = (
        insn_const_string(1, sid_0)                   # u=0x18..0x19 (2u): v1 = "0" (v0=LHBM)
        + insn_invoke_static_2(mid_seh_write, 0, 1)   # u=0x1a..0x1c (3u): write(LHBM, "0")
    )
    if len(repl_sehup) != 5 * 2:
        raise AssertionError("repl_sehup (r21) size mismatch")

    return [
        (pos_bl, repl_bl_head),
        (pos_bl + 0x54 * 2, repl_bl_tail),
        (pos_ev_base, repl_ev),
        (pos_hold + 0x02 * 2, repl_hold),
        (pos_keep - 12, struct.pack("<H", 4)),
        (pos_keep, repl_keep),
        (pos_keep + 152, repl_keep_tries),
        (pos_ptr_base + 0x122 * 2, repl_ptr),
        (pos_armloop, repl_armloop),
        (pos_seharm, repl_seharm),
        (pos_sehdown_mid, repl_sehdown),
        (pos_sehup + 0x18 * 2, repl_sehup),
    ]


def patch_classes2_fptouch(dex: bytearray) -> list[tuple[int, bytes]]:
    cls = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSFpTouch;"
    sid_2 = find_string_id(dex, "2")
    mid_spot = find_method_id(dex, cls, "spot")
    mid_backlight = find_method_id(dex, cls, "backlight")
    mid_oplus = find_method_id(dex, cls, "oplusTouch")
    mid_repaint = find_method_id(dex, cls, "repaint")
    mid_scanning = find_method_id(dex, cls, "scanning")
    mid_hold = find_method_id(dex, cls, "hold")
    mid_off = find_method_id(dex, cls, "off")
    mid_release = find_method_id(dex, cls, "release")
    mid_sleep = find_method_id(dex, "Ljava/lang/Thread;", "sleep")

    try:
        sid_prop = find_string_id(dex, "persist.oneos.fp_backlight_boost")
    except ValueError:
        return _patch_classes2_fptouch_r21(
            dex, mid_hold, mid_backlight, mid_spot, mid_oplus,
            mid_repaint, mid_off, mid_release, mid_sleep,
        )

    mid_prop = find_method_id(dex, cls, "propTrue")
    mid_uptime = find_method_id(dex, "Landroid/os/SystemClock;", "uptimeMillis")
    mid_sysclock_sleep = find_method_id(dex, "Landroid/os/SystemClock;", "sleep")

    # 1. Locate OneOSFpTouch.hold(Z)V via its exact prologue u=0x00..0x0d (14 units)
    hold_prolog = (
        insn_if_eqz(4, 0x25)
        + insn_const_string(4, sid_2)
        + insn_invoke_static_1(mid_spot, 4)
        + insn_const4(4, 1)
        + insn_invoke_direct_2(mid_backlight, 3, 4)
        + pack_units(0x0071, mid_repaint, 0x0000)
    )
    pos_hold = dex.find(hold_prolog)
    if pos_hold < 0 or dex.find(hold_prolog, pos_hold + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.hold(Z)V prologue in classes2.dex")
    regs_h, ins_h, outs_h, tries_h = struct.unpack_from("<HHHH", dex, pos_hold - 16)
    insns_h = struct.unpack_from("<I", dex, pos_hold - 4)[0]
    if (regs_h, ins_h, tries_h, insns_h) != (5, 2, 1, 59) or outs_h < 3:
        raise ValueError("Unexpected OneOSFpTouch.hold code_item header")
    op_mhold, fid_mhold = struct.unpack_from("<HH", dex, pos_hold + 0x0E * 2)
    if op_mhold != 0x345C:
        raise ValueError("Expected iput-boolean v4, v3, mHold at u=0x0e of OneOSFpTouch.hold")

    # Replace u=0x02..0x0d (12 units = 24 bytes):
    # oplusTouch(true) -> backlight(true) [waits until panel lit] -> spot("2") -> nop; v4 stays 1 (true).
    repl_hold = (
        insn_invoke_direct_2(mid_oplus, 3, 4)     # u=0x02..0x04 (3u)
        + insn_invoke_direct_2(mid_backlight, 3, 4) # u=0x05..0x07 (3u)
        + insn_const_string(0, sid_2)             # u=0x08..0x09 (2u)
        + insn_invoke_static_1(mid_spot, 0)       # u=0x0a..0x0c (3u)
        + insn_nop(1)                             # u=0x0d       (1u) -> 12 units
    )
    if len(repl_hold) != 12 * 2:
        raise AssertionError("repl_hold size mismatch")

    # 2. Locate OneOSFpTouch.backlight(Z)V via its exact prologue u=0x00..0x0c (13 units)
    if sid_prop > 0xFFFF:
        load_prop = pack_units(0x001B, sid_prop & 0xFFFF, sid_prop >> 16)
    else:
        load_prop = insn_const_string(0, sid_prop)
    bl_prolog = (
        insn_if_eqz(11, 0x0D)
        + load_prop
        + insn_invoke_static_1(mid_prop, 0)
        + pack_units(0x000A, 0x0039, 4, 0x0029, 0x0077)
    )
    pos_bl = dex.find(bl_prolog)
    if pos_bl < 0 or dex.find(bl_prolog, pos_bl + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.backlight(Z)V prologue in classes2.dex")
    regs_b, ins_b, outs_b, tries_b = struct.unpack_from("<HHHH", dex, pos_bl - 16)
    insns_b = struct.unpack_from("<I", dex, pos_bl - 4)[0]
    if (regs_b, ins_b, tries_b, insns_b) != (12, 2, 2, 165) or outs_b < 3:
        raise ValueError("Unexpected OneOSFpTouch.backlight code_item header")
    if struct.unpack_from("<HHH", dex, pos_bl + 0x61 * 2) != (0x06DA, 0x0606, 0x06DB):
        raise ValueError("Expected mul-int/lit8 v6, v6, 6; div-int/lit8 at u=0x61 of OneOSFpTouch.backlight")
    if struct.unpack_from("<H", dex, pos_bl + 0x82 * 2)[0] != 0x000E:
        raise ValueError("Expected return-void at u=0x82 of OneOSFpTouch.backlight")

    # Replace u=0x00..0x0c (13 units = 26 bytes, outside TRY[0]):
    # if (!high) return; if (mHold) return; v11 = 24 (max 360 ms wait); goto 0x0d.
    repl_bl_head = (
        insn_if_eqz(11, 0x0A)            # u=0x00..0x01 (2u): if (!high) goto 0x0a
        + insn_iget_bool(0, 10, fid_mhold) # u=0x02..0x03 (2u): v0 = this.mHold
        + insn_if_eqz(0, 3)              # u=0x04..0x05 (2u): if (!mHold) goto 0x07
        + insn_return_void()             # u=0x06       (1u): keep() returns immediately
        + insn_const16(11, 24)           # u=0x07..0x08 (2u): v11 = 24 iterations
        + insn_goto8(4)                  # u=0x09       (1u): goto 0x0d
        + insn_return_void()             # u=0x0a       (1u): high==false returns immediately
        + insn_nop(2)                    # u=0x0b..0x0c (2u) -> 13 units
    )
    if len(repl_bl_head) != 13 * 2:
        raise AssertionError("repl_bl_head size mismatch")

    # Replace u=0x61..0x81 (33 units = 66 bytes; respects TRY[0] end=0x65 and TRY[1] 0x6b..0x82):
    # If brightness > 0 -> return immediately; else decrement v11 and sleep 15 ms inside TRY[1]
    # before looping back to u=0x50 (re-reading v5.getPath() with v2 reset to 0).
    repl_bl_tail = (
        insn_if_lez(2, 4)                # u=0x61..0x62 (2u): if (v2 <= 0) goto 0x65
        + insn_return_void()             # u=0x63       (1u): panel lit -> return!
        + insn_nop(1)                    # u=0x64       (1u): TRY[0] ends cleanly at 0x65
        + insn_add_int_lit8(11, 11, -1)  # u=0x65..0x66 (2u): v11--
        + insn_if_lez(11, 3)             # u=0x67..0x68 (2u): if (v11 <= 0) goto 0x6a (timeout)
        + insn_goto8(2)                  # u=0x69       (1u): goto 0x6b (TRY[1] start)
        + insn_return_void()             # u=0x6a       (1u): timeout -> return!
        + insn_const_wide16(0, 15)       # u=0x6b..0x6c (2u): v0:v1 = 15L ms
        + insn_invoke_static_2(mid_sleep, 0, 1) # u=0x6d..0x6f (3u): Thread.sleep(15L) (non-empty TRY[1])
        + insn_const4(2, 0)              # u=0x70       (1u): reset v2 = 0 for aget-object at 0x5b
        + insn_goto8(0x50 - 0x71)        # u=0x71       (1u): goto 0x50 (-33)
        + insn_nop(16)                   # u=0x72..0x81 (16u) -> 33 units
    )
    if len(repl_bl_tail) != 33 * 2:
        raise AssertionError("repl_bl_tail size mismatch")

    # 3. Locate OneOSFpTouch.pointer(ZFF)Z duplicate oplusTouch(true) at u=0xfa..0xfe (5 units)
    ptr_dup = (
        insn_if_eqz(11, 5)
        + insn_invoke_direct_2(mid_oplus, 10, 6)
    )
    pos_ptr_dup = dex.find(ptr_dup)
    if pos_ptr_dup < 0 or dex.find(ptr_dup, pos_ptr_dup + 1) >= 0:
        raise ValueError("Expected exactly one duplicate oplusTouch(true) site in OneOSFpTouch.pointer")
    repl_ptr_dup = insn_nop(5)

    # 4. Locate OneOSFpTouch.event(III)V scanning-wait block (u=0xb2..0xe7) and !mDown tail (u=0x108..0x111)
    ev_scan_anchor = (
        insn_invoke_direct_1(mid_scanning, 0)
        + insn_move_result(3)
        + insn_if_nez(3, 0x32)
        + pack_units(0x0071, mid_uptime, 0x0000)
        + pack_units(0x030B)  # move-result-wide v3
    )
    pos_ev_scan = dex.find(ev_scan_anchor)
    if pos_ev_scan < 0 or dex.find(ev_scan_anchor, pos_ev_scan + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.event scanning-wait anchor in classes2.dex")
    pos_ev_base = pos_ev_scan - 0xB2 * 2
    regs_e, ins_e, outs_e, tries_e = struct.unpack_from("<HHHH", dex, pos_ev_base - 16)
    insns_e = struct.unpack_from("<I", dex, pos_ev_base - 4)[0]
    if (regs_e, ins_e, tries_e, insns_e) != (20, 4, 0, 293) or outs_e < 4:
        raise ValueError("Unexpected OneOSFpTouch.event code_item header")

    op_wait, fid_mwait = struct.unpack_from("<HH", dex, pos_ev_base + 0xBC * 2)
    op_ign, fid_mign = struct.unpack_from("<HH", dex, pos_ev_base + 0xE3 * 2)
    if op_wait != 0x0552 or op_ign != 0x0159:
        raise ValueError("Unexpected mWaitSlot/mIgnored field instructions in OneOSFpTouch.event")

    ev_fail_orig = (
        insn_const4(5, 0)
        + insn_invoke_direct_2(mid_hold, 0, 5)
        + insn_invoke_direct_1(mid_off, 0)
        + insn_iput(1, 0, fid_mign)
        + insn_return_void()
    )
    if bytes(dex[pos_ev_base + 0x108 * 2:pos_ev_base + 0x112 * 2]) != ev_fail_orig:
        raise ValueError("Unexpected !mDown cleanup sequence at u=0x108..0x111 of OneOSFpTouch.event")

    # Replace u=0xb6..0xe7 (50 units = 100 bytes): active 10 x 20 ms SystemClock.sleep poll while !scanning().
    # Only v0 (this), v1 (slot i), v2 (-1) are live at u=0xe8; v3..v6 are dead at u=0xe8.
    repl_ev_wait = (
        insn_if_nez(3, 0x32)                              # u=0xb6..0xb7 (2u): if (scanning()) goto 0xe8
        + insn_iget(3, 0, fid_mwait)                      # u=0xb8..0xb9 (2u): v3 = this.mWaitSlot
        + insn_if_ne(3, 1, 7)                             # u=0xba..0xbb (2u): if (v3 != i) goto 0xc1
        + insn_iput(1, 0, fid_mign)                       # u=0xbc..0xbd (2u): mIgnored = i
        + insn_iput(2, 0, fid_mwait)                      # u=0xbe..0xbf (2u): mWaitSlot = -1
        + insn_return_void()                              # u=0xc0       (1u): return
        + insn_iput(1, 0, fid_mwait)                      # u=0xc1..0xc2 (2u): mWaitSlot = i
        + insn_const16(6, 10)                             # u=0xc3..0xc4 (2u): v6 = 10 iterations (200 ms)
        + insn_const_wide16(4, 20)                        # u=0xc5..0xc6 (2u): v4:v5 = 20L ms
        + insn_invoke_static_2(mid_sysclock_sleep, 4, 5)  # u=0xc7..0xc9 (3u): SystemClock.sleep(20L)
        + insn_invoke_direct_1(mid_scanning, 0)           # u=0xca..0xcc (3u): this.scanning()
        + insn_move_result(3)                             # u=0xcd       (1u): v3 = scanning()
        + insn_if_nez(3, 0xE8 - 0xCE)                     # u=0xce..0xcf (2u): if (v3 != 0) goto 0xe8
        + insn_add_int_lit8(6, 6, -1)                     # u=0xd0..0xd1 (2u): v6--
        + insn_if_gtz(6, 0xC5 - 0xD2)                     # u=0xd2..0xd3 (2u): if (v6 > 0) goto 0xc5
        + insn_iput(1, 0, fid_mign)                       # u=0xd4..0xd5 (2u): timeout -> mIgnored = i
        + insn_iput(2, 0, fid_mwait)                      # u=0xd6..0xd7 (2u): mWaitSlot = -1
        + insn_return_void()                              # u=0xd8       (1u): return
        + insn_nop(15)                                    # u=0xd9..0xe7 (15u) -> 50 units total
    )
    if len(repl_ev_wait) != 50 * 2:
        raise AssertionError("repl_ev_wait size mismatch")

    # Replace u=0x10c..0x110 (5 units = 10 bytes): call release() (oplusTouch(false)+up+off) and leave mIgnored clear.
    repl_ev_fail = (
        insn_invoke_direct_1(mid_release, 0)              # u=0x10c..0x10e (3u): release()
        + insn_nop(2)                                     # u=0x10f..0x110 (2u): no mIgnored trap
    )
    if len(repl_ev_fail) != 5 * 2:
        raise AssertionError("repl_ev_fail size mismatch")

    return [
        (pos_bl, repl_bl_head),
        (pos_bl + 0x61 * 2, repl_bl_tail),
        (pos_ev_base + 0xB6 * 2, repl_ev_wait),
        (pos_ev_base + 0x10C * 2, repl_ev_fail),
        (pos_hold + 0x02 * 2, repl_hold),
        (pos_ptr_dup, repl_ptr_dup),
    ]


def patch_classes1_freezer(dex: bytearray) -> list[tuple[int, bytes]]:
    """Unblock AOSP cgroup v2 CachedAppOptimizer freezing when OPPO HANS kernel driver is absent.

    On Samsung kernels without OPPO's hans_socket_server driver, OplusHansManager.isReady() is false,
    causing CachedAppOptimizerExtImpl.checkFreezeProc() to mark every cached app isPendingFreeze=true +
    virtualFreeze=true and return false, permanently aborting AOSP cgroup v2 freezing (Apps frozen: 0).
    NOPing both checkFreezeProc() guard blocks in CachedAppOptimizer.freezeAppAsyncInternalLSP() lets
    AOSP CachedAppOptimizer freeze cached apps via standard kernel cgroup.freeze + BINDER_FREEZE while
    leaving checkUnfreezeProc() and kill-whitelist hooks intact.
    """
    mid_check_freeze = find_method_id(
        dex,
        "Lcom/android/server/am/ICachedAppOptimizerExt;",
        "checkFreezeProc",
    )
    tail = (
        pack_units(0x2072, mid_check_freeze, 0x0091)  # invoke-interface {v1, v9}, checkFreezeProc
        + insn_move_result(1)                         # move-result v1
        + insn_if_nez(1, 3)                           # if-nez v1, +3
        + insn_return_void()                          # return-void
    )
    matches = []
    start = 0
    while True:
        pos = dex.find(tail, start)
        if pos < 0:
            break
        matches.append(pos)
        start = pos + 2
    if len(matches) != 2:
        raise ValueError(
            f"Expected 2 ICachedAppOptimizerExt.checkFreezeProc() sites in classes.dex, found {len(matches)}"
        )
    if matches[1] - matches[0] != 0x70 * 2:
        raise ValueError("Unexpected distance between checkFreezeProc() sites in freezeAppAsyncInternalLSP")

    edits: list[tuple[int, bytes]] = []
    expected_if_eqz = insn_if_eqz(1, 0x0B)
    for pos in matches:
        block_start = pos - 12
        op1, fid1 = struct.unpack_from("<HH", dex, block_start)
        if_eqz = bytes(dex[block_start + 4:block_start + 8])
        op2, fid2 = struct.unpack_from("<HH", dex, block_start + 8)
        if op1 != 0x8154 or op2 != 0x8154 or fid1 != fid2 or if_eqz != expected_if_eqz:
            raise ValueError("Unexpected mCachedAppOptimizerExt guard before checkFreezeProc()")
        # 13 code units (26 bytes): iget-object; if-eqz; iget-object; invoke-interface; move-result; if-nez; return-void
        edits.append((block_start, insn_nop(13)))
    return edits


def patch(jar: bytes, mode: str = "fod", face_sleep: bool = True) -> tuple[bytes, list[tuple[int, bytes]]]:
    if mode not in ("fod", "freezer", "both"):
        raise ValueError(f"Unsupported mode: {mode!r}")
    edits: list[tuple[int, bytes]] = []
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        names = set(archive.namelist())
        if "classes.dex" in names:
            e1 = archive.getinfo("classes.dex")
            if mode in ("freezer", "both"):
                locate_stored_dex_in_zip(jar, e1)
            d1 = bytearray(archive.read(e1))
            validate_dex_header(d1, e1.filename)
            c1_edits: list[tuple[int, bytes]] = []
            if mode in ("freezer", "both"):
                c1_edits.extend(patch_classes1_freezer(d1))
            if face_sleep and FACE_NULL_MSG.encode("utf-8") in d1:
                c1_edits.extend(patch_classes1_face_sleep(d1))
            if c1_edits:
                edits.extend(finalize_dex_edits(jar, e1, d1, c1_edits))
        elif mode in ("freezer", "both"):
            raise ValueError("JAR does not contain classes.dex")
        if mode in ("fod", "both"):
            if "classes2.dex" not in names:
                raise ValueError("JAR does not contain classes2.dex")
            e2 = archive.getinfo("classes2.dex")
            locate_stored_dex_in_zip(jar, e2)
            d2 = bytearray(archive.read(e2))
            validate_dex_header(d2, e2.filename)
            edits.extend(finalize_dex_edits(jar, e2, d2, patch_classes2_fptouch(d2)))

    edits.sort(key=lambda item: item[0])
    out = bytearray(jar)
    for offset, replacement in edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), edits


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


def print_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> None:
    print(f"        {source_sha256})")
    print('            cp "$1" "$2" &&')
    for index, (offset, replacement) in enumerate(edits):
        joiner = "|| return 1" if index == len(edits) - 1 else "&&"
        print(
            f"            printf '{shell_octal(replacement)}' | "
            f'$BB dd of="$2" bs=1 seek={offset} conv=notrunc 2>/dev/null {joiner}'
        )
    print(f"            expected={patched_sha256}")
    print("            ;;")


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-services-fod-wake-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument(
        "--mode",
        choices=("fod", "freezer", "both"),
        default="fod",
        help="Which in-place DEX patch(es) to apply (default: fod)",
    )
    parser.add_argument("--no-face-sleep", action="store_true", help="Do not apply FaceStartUserClient 5s sleep patch in classes.dex")
    parser.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd case")
    args = parser.parse_args()

    source = args.input.read_bytes()
    patched, edits = patch(source, mode=args.mode, face_sleep=not args.no_face_sleep)
    if args.output:
        args.output.write_bytes(patched)
    if args.shell:
        print_shell_case(sha256(source), sha256(patched), edits)
    else:
        print(f"{sha256(source)} -> {sha256(patched)} ({len(edits)} spans, mode={args.mode})")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error) as exc:
        sys.exit(f"coloros-services-fod-wake-patch: {exc}")
