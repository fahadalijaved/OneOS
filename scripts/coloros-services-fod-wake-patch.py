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
   - OneOSFpTouch.backlight(Z)V (u=0x00..0x0c and u=0x61..0x81): returns immediately when high==false
     or mHold==true (keeper loop); on initial hold(true) reads the primary /sys/class/backlight/*/brightness
     node, returning immediately (<0.5 ms) when already lit (> 0), or polling every 15 ms up to 360 ms
     until backlight > 0 before spot("2") and onPointerDown() run.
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


def insn_goto8(offset: int) -> bytes:
    if not -128 <= offset <= 127:
        raise ValueError("goto8 offset out of range")
    return struct.pack("<Bb", 0x28, offset)


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_if_nez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0039 | ((reg & 0xFF) << 8), offset)


def insn_if_gtz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003C | ((reg & 0xFF) << 8), offset)


def insn_if_lez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x003D | ((reg & 0xFF) << 8), offset)


def insn_if_eq(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0032 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_ne(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0033 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_move_result(reg: int) -> bytes:
    return pack_units(0x000A | ((reg & 0xFF) << 8))


def insn_move_result_object(reg: int) -> bytes:
    return pack_units(0x000C | ((reg & 0xFF) << 8))


def insn_add_int_lit8(dst: int, src: int, lit: int) -> bytes:
    return struct.pack("<HBb", 0x00D8 | ((dst & 0xFF) << 8), src & 0xFF, lit)


def insn_iget(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0052 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iget_bool(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0055 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0059 | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_invoke_direct_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1070, method_idx, r0 & 0xF)


def insn_invoke_direct_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2070, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_static_0(method_idx: int) -> bytes:
    return pack_units(0x0071, method_idx, 0)


def insn_invoke_static_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1071, method_idx, r0 & 0xF)


def insn_invoke_static_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2071, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_nop(count: int = 1) -> bytes:
    return b"\x00\x00" * count


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_uleb128(buf: bytes, pos: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            return result, pos
        shift += 7


def get_dex_string(dex: bytes, sid: int) -> str:
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    if sid >= string_ids_size:
        raise ValueError("Invalid string index")
    soff = struct.unpack_from("<I", dex, string_ids_off + sid * 4)[0]
    _, start = read_uleb128(dex, soff)
    end = dex.index(0, start)
    return dex[start:end].decode("utf-8", errors="replace")


def find_string_id(dex: bytes, target: str) -> int:
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    target_bytes = target.encode("utf-8")
    lo, hi = 0, string_ids_size - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        soff = struct.unpack_from("<I", dex, string_ids_off + mid * 4)[0]
        _, start = read_uleb128(dex, soff)
        end = dex.index(0, start)
        cur = dex[start:end]
        if cur == target_bytes:
            return mid
        if cur < target_bytes:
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

    local = entry.header_offset
    flags, method = struct.unpack_from("<HH", raw, local + 6)
    if (flags & 8) or method != zipfile.ZIP_STORED or word(local + 14) != entry.CRC:
        raise ValueError(f"Expected a stored {entry.filename} with its CRC in the local header")
    name_bytes, extra_bytes = struct.unpack_from("<HH", raw, local + 26)
    dex_start = local + 30 + name_bytes + extra_bytes

    eocd = len(raw) - 22
    if raw[eocd:eocd + 4] != b"PK\x05\x06":
        raise ValueError("Expected a ZIP with no comment")
    central = word(eocd + 16)
    while central < eocd and raw[central:central + 4] == b"PK\x01\x02":
        if word(central + 42) == local:
            return local, dex_start, central
        central += 46 + sum(struct.unpack_from("<HHH", raw, central + 28))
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
GREEN_PATH = "/sys/class/lcd/panel/fp_green_circle"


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
    seh_cls = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;"
    sid_0 = find_string_id(dex, "0")
    sid_1 = find_string_id(dex, "1")
    sid_2 = find_string_id(dex, "2")
    sid_lhbm = find_string_id(dex, LHBM_PATH)
    sid_bl_dir = find_string_id(dex, "/sys/class/backlight")
    if max(sid_0, sid_1, sid_2, sid_lhbm) > 0xFFFF:
        raise ValueError("OneOSFpTouch/OneOSSehTouch string index exceeds 16-bit range")

    mid_seh_on = find_method_id(dex, seh_cls, "on")
    mid_seh_read = find_method_id(dex, seh_cls, "read")
    mid_seh_write = find_method_id(dex, seh_cls, "write")
    mid_seh_brightness = find_method_id(dex, seh_cls, "brightness")
    mid_seh_seh = find_method_id(dex, seh_cls, "seh")
    mid_str_equals = find_method_id(dex, "Ljava/lang/String;", "equals")

    # 1. hold(Z)V: exact prologue u=0x00..0x0d (14 units)
    # Replace u=0x02..0x0d: backlight(true) FIRST (wakes dark panel via oplusTouch(true) if needed),
    # then spot("2"), then repaint(), then nop.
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
    if op_mhold != 0x345C:
        raise ValueError("Expected iput-boolean v4, v3, mHold at u=0x0e of OneOSFpTouch.hold (r21)")
    repl_hold = (
        insn_invoke_direct_2(mid_backlight, 3, 4)  # u=0x02..0x04 (3u): backlight(true)
        + insn_const_string(0, sid_2)              # u=0x05..0x06 (2u): v0 = "2"
        + insn_invoke_static_1(mid_spot, 0)        # u=0x07..0x09 (3u): spot("2")
        + pack_units(0x0071, mid_repaint, 0x0000)  # u=0x0a..0x0c (3u): repaint()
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

    # Replace u=0x54..0x74 (33 units = 66 bytes; TRY[0] ends 0x58, TRY[1] 0x5e..0x75):
    # Skip 60% flash when already lit (>0) or mHold==true; on dark screen call oplusTouch(true)
    # on iteration 1 and poll brightness every 15 ms up to 24 x 15 ms = 360 ms.
    repl_bl_tail = (
        insn_if_eqz(11, 0x21)                      # u=0x54..0x55 (2u): if (!high) goto 0x75 (return-void)
        + insn_if_lez(2, 4)                        # u=0x56..0x57 (2u): if (v2 <= 0) goto 0x5a
        + insn_return_void()                       # u=0x58       (1u): panel lit (or exit target)
        + insn_nop(1)                              # u=0x59       (1u)
        + insn_iget_bool(0, 10, fid_mhold)         # u=0x5a..0x5b (2u): v0 = this.mHold
        + insn_if_nez(0, -4)                       # u=0x5c..0x5d (2u): if (v0 != 0) goto 0x58 (return-void)
        + insn_const4(0, 1)                        # u=0x5e       (1u): TRY[1] starts; v0 = 1
        + insn_if_ne(11, 0, 7)                     # u=0x5f..0x60 (2u): if (v11 != 1) goto 0x66
        + insn_invoke_direct_2(mid_oplus, 10, 11)  # u=0x61..0x63 (3u): oplusTouch(true) on first dark pass
        + insn_const16(11, 26)                     # u=0x64..0x65 (2u): v11 = 26 -> 24 sleeps (25..2)
        + insn_add_int_lit8(11, 11, -1)            # u=0x66..0x67 (2u): v11--
        + pack_units(0x0B36, 3)                    # u=0x68..0x69 (2u): if-gt v11, v0 -> +3 (0x6b)
        + insn_goto8(0x58 - 0x6A)                  # u=0x6a       (1u): timeout -> goto 0x58 (return-void)
        + insn_const_wide16(0, 15)                 # u=0x6b..0x6c (2u): v0:v1 = 15L ms
        + insn_invoke_static_2(mid_sleep, 0, 1)    # u=0x6d..0x6f (3u): Thread.sleep(15L)
        + insn_const4(2, 0)                        # u=0x70       (1u): reset v2 = 0 for aget-object at 0x4e
        + insn_goto8(0x43 - 0x71)                  # u=0x71       (1u): goto 0x43 (-46)
        + insn_nop(3)                              # u=0x72..0x74 (3u) -> 33 units total
    )
    if len(repl_bl_tail) != 33 * 2:
        raise AssertionError("repl_bl_tail (r21) size mismatch")

    # 3. event(III)V: locate !mDown cleanup at u=0xbe..0xc8 (insns=205) and replace off(); mIgnored=i with release(); nop; nop.
    ev_fail_prefix = (
        insn_if_nez(11, 0x0E)
        + insn_invoke_direct_2(mid_hold, 9, 2)
        + insn_invoke_direct_1(mid_off, 9)
    )
    pos_ev_fail = dex.find(ev_fail_prefix)
    if pos_ev_fail < 0 or dex.find(ev_fail_prefix, pos_ev_fail + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.event !mDown cleanup (r21) in classes2.dex")
    op_ign_r, _ = struct.unpack_from("<HH", dex, pos_ev_fail + len(ev_fail_prefix))
    ret_r = struct.unpack_from("<H", dex, pos_ev_fail + len(ev_fail_prefix) + 4)[0]
    if op_ign_r != 0x9A59 or ret_r != 0x000E:
        raise ValueError("Expected iput v10, v9, mIgnored; return-void in OneOSFpTouch.event (r21)")
    pos_ev_base = pos_ev_fail - 0xBE * 2
    regs_e, ins_e, outs_e, tries_e = struct.unpack_from("<HHHH", dex, pos_ev_base - 16)
    insns_e = struct.unpack_from("<I", dex, pos_ev_base - 4)[0]
    if (regs_e, ins_e, tries_e, insns_e) != (13, 4, 0, 205) or outs_e < 4:
        raise ValueError("Unexpected OneOSFpTouch.event code_item header (r21)")
    repl_ev_fail = (
        insn_invoke_direct_1(mid_release, 9)
        + insn_nop(2)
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
        (pos_bl + 0x54 * 2, repl_bl_tail),
        (pos_ev_fail + 5 * 2, repl_ev_fail),
        (pos_armloop, repl_armloop),
        (pos_hold + 0x02 * 2, repl_hold),
        (pos_seharm, repl_seharm),
        (pos_sehdown_mid, repl_sehdown),
        (pos_sehup + 0x18 * 2, repl_sehup),
    ]


def _patch_classes2_fptouch_r28(dex: bytearray, mid_spot: int, mid_sleep: int) -> list[tuple[int, bytes]]:
    """Patch r28 OneOSFpTouch.armLoop() & OneOSSehTouch.{arm,up,down}() for zero phantom wake glow and fast FOD touch."""
    seh_cls = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSSehTouch;"
    sid_0 = find_string_id(dex, "0")
    sid_1 = find_string_id(dex, "1")
    sid_2 = find_string_id(dex, "2")
    sid_lhbm = find_string_id(dex, LHBM_PATH)
    sid_green = find_string_id(dex, GREEN_PATH)
    if max(sid_0, sid_1, sid_2, sid_lhbm, sid_green) > 0xFFFF:
        raise ValueError("OneOSFpTouch/OneOSSehTouch string index exceeds 16-bit range")

    mid_seh_arm = find_method_id(dex, seh_cls, "arm")
    mid_seh_brightness = find_method_id(dex, seh_cls, "brightness")
    mid_seh_circle = find_method_id(dex, seh_cls, "circle")
    mid_seh_green = find_method_id(dex, seh_cls, "green")
    mid_seh_level = find_method_id(dex, seh_cls, "level")
    mid_seh_on = find_method_id(dex, seh_cls, "on")
    mid_seh_read = find_method_id(dex, seh_cls, "read")
    mid_seh_seh = find_method_id(dex, seh_cls, "seh")
    mid_seh_state = find_method_id(dex, seh_cls, "state")
    mid_seh_write = find_method_id(dex, seh_cls, "write")
    mid_str_equals = find_method_id(dex, "Ljava/lang/String;", "equals")
    mid_cur_thread = find_method_id(dex, "Ljava/lang/Thread;", "currentThread")
    mid_interrupt = find_method_id(dex, "Ljava/lang/Thread;", "interrupt")

    # 1. OneOSFpTouch.armLoop()V: disable background polling that re-arms local_hbm="1" while scanning.
    arm_prolog = (
        insn_const_string(0, sid_lhbm)
        + insn_const_wide16(1, 300)
        + insn_invoke_static_2(mid_sleep, 1, 2)
    )
    pos_armloop = dex.find(arm_prolog)
    if pos_armloop < 0 or dex.find(arm_prolog, pos_armloop + 1) >= 0:
        raise ValueError("Expected exactly one OneOSFpTouch.armLoop() prologue (r28) in classes2.dex")
    regs_a, ins_a, outs_a, tries_a = struct.unpack_from("<HHHH", dex, pos_armloop - 16)
    insns_a = struct.unpack_from("<I", dex, pos_armloop - 4)[0]
    if (regs_a, ins_a, tries_a, insns_a) != (8, 1, 2, 61) or outs_a < 2:
        raise ValueError("Unexpected OneOSFpTouch.armLoop code_item header (r28)")
    if bytes(dex[pos_armloop + 0x26 * 2:pos_armloop + 0x29 * 2]) != insn_invoke_static_1(mid_spot, 4):
        raise ValueError("Expected spot(\"1\") at u=0x26 of OneOSFpTouch.armLoop (r28)")
    if bytes(dex[pos_armloop + 0x38 * 2:pos_armloop + 0x3B * 2]) != insn_invoke_static_1(mid_spot, 5):
        raise ValueError("Expected spot(\"0\") at u=0x38 of OneOSFpTouch.armLoop (r28)")

    # 2. OneOSSehTouch.arm()V: no-op before RECHECK_LOCK / TRY[0] so wake never pre-lights local_hbm="1".
    seh_arm_tail = (
        insn_invoke_static_0(mid_seh_on)
        + insn_move_result(0)
        + insn_if_nez(0, 3)
        + insn_goto8(0x11)
        + insn_invoke_static_1(mid_seh_state, 1)
        + insn_invoke_static_0(mid_seh_green)
        + insn_move_result(0)
        + insn_if_nez(0, 9)
        + insn_const_string(0, sid_lhbm)
        + insn_const_string(1, sid_1)
        + insn_invoke_static_2(mid_seh_write, 0, 1)
        + insn_return_void()
    )
    pos_arm_tail = dex.find(seh_arm_tail)
    if pos_arm_tail < 0 or dex.find(seh_arm_tail, pos_arm_tail + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.arm() tail (r28) in classes2.dex")
    pos_seharm = pos_arm_tail - 0x0A * 2
    regs_sa, ins_sa, outs_sa, tries_sa = struct.unpack_from("<HHHH", dex, pos_seharm - 16)
    insns_sa = struct.unpack_from("<I", dex, pos_seharm - 4)[0]
    if (regs_sa, ins_sa, tries_sa, insns_sa) != (3, 0, 2, 37) or outs_sa < 2:
        raise ValueError("Unexpected OneOSSehTouch.arm code_item header (r28)")
    if struct.unpack_from("<HH", dex, pos_seharm)[0] != 0x0062 or struct.unpack_from("<H", dex, pos_seharm + 4)[0] != 0x001D:
        raise ValueError("Unexpected OneOSSehTouch.arm prologue (r28)")

    # 3. OneOSSehTouch.up()V: always write "0" to local_hbm instead of leaving panel armed at "1".
    seh_up_anchor = (
        insn_const4(0, 1)
        + insn_invoke_static_1(mid_seh_seh, 0)
        + insn_const4(0, 0)
        + insn_invoke_static_1(mid_seh_circle, 0)
    )
    pos_up_anchor = dex.find(seh_up_anchor)
    if pos_up_anchor < 0 or dex.find(seh_up_anchor, pos_up_anchor + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.up() anchor (r28) in classes2.dex")
    pos_sehup = pos_up_anchor - 0x0D * 2
    regs_su, ins_su, outs_su, tries_su = struct.unpack_from("<HHHH", dex, pos_sehup - 16)
    insns_su = struct.unpack_from("<I", dex, pos_sehup - 4)[0]
    if (regs_su, ins_su, tries_su, insns_su) != (4, 0, 0, 67) or outs_su < 2:
        raise ValueError("Unexpected OneOSSehTouch.up code_item header (r28)")
    if bytes(dex[pos_sehup + 0x19 * 2:pos_sehup + 0x1B * 2]) != insn_const_string(3, sid_0):
        raise ValueError("Expected v3=\"0\" at u=0x19 of OneOSSehTouch.up (r28)")
    if bytes(dex[pos_sehup + 0x1D * 2:pos_sehup + 0x22 * 2]) != (
        insn_const_string(1, sid_green) + insn_invoke_static_2(mid_seh_write, 1, 3)
    ):
        raise ValueError("Expected green write(\"0\") at u=0x1d of OneOSSehTouch.up (r28)")
    if (struct.unpack_from("<H", dex, pos_sehup + 0x2E * 2)[0] & 0xFFFF) != 0x0163:
        raise ValueError("Expected sget-boolean v1, sArmed at u=0x2e of OneOSSehTouch.up (r28)")
    if bytes(dex[pos_sehup + 0x30 * 2:pos_sehup + 0x39 * 2]) != (
        insn_if_eqz(1, 4)
        + insn_const_string(3, sid_1)
        + insn_const_string(1, sid_lhbm)
        + insn_invoke_static_2(mid_seh_write, 1, 3)
    ):
        raise ValueError("Expected sArmed branch + local_hbm write at u=0x30 of OneOSSehTouch.up (r28)")

    # 4. OneOSSehTouch.down()V:
    #    - 0 ms fast-path straight to seh(2) when local_hbm is already "2" (after OneOSFpTouch.spot("2"))
    #    - 0 -> 1 -> 2 step ordering with 15 x 20 ms retries when waking from DOZE/OFF
    down_orig_p1 = (
        insn_const_string(0, sid_0)
        + insn_const_string(1, sid_lhbm)
        + insn_invoke_static_1(mid_seh_read, 1)
        + insn_move_result_object(2)
        + pack_units(0x206E, mid_str_equals, 0x0020)
        + insn_move_result(0)
        + insn_const_wide16(2, 40)
        + insn_const_string(4, sid_1)
        + insn_if_eqz(0, 0x10)
        + insn_invoke_static_2(mid_seh_write, 1, 4)
    )
    down_sleep = (
        insn_invoke_static_2(mid_sleep, 2, 3)
        + insn_goto8(8)
        + insn_invoke_static_0(mid_cur_thread)
        + insn_move_result_object(0)
        + pack_units(0x106E, mid_interrupt, 0x0000)
    )
    down_orig_p2 = (
        insn_invoke_static_0(mid_seh_green)
        + insn_move_result(0)
        + insn_const4(5, 0)
        + insn_const4(6, 1)
        + insn_if_nez(0, 0x0C)
        + insn_const_string(0, sid_2)
        + insn_invoke_static_2(mid_seh_write, 1, 0)
        + insn_move_result(0)
        + insn_if_eqz(0, 4)
        + pack_units(0x6001)  # move v0, v6
        + insn_goto8(2)
        + pack_units(0x5001)  # move v0, v5
    )
    down_anchor = down_orig_p1 + down_sleep + down_orig_p2
    pos_down_mid = dex.find(down_anchor)
    if pos_down_mid < 0 or dex.find(down_anchor, pos_down_mid + 1) >= 0:
        raise ValueError("Expected exactly one OneOSSehTouch.down() middle block (r28) in classes2.dex")
    pos_down = pos_down_mid - 0x0D * 2
    regs_d, ins_d, outs_d, tries_d = struct.unpack_from("<HHHH", dex, pos_down - 16)
    insns_d = struct.unpack_from("<I", dex, pos_down - 4)[0]
    if (regs_d, ins_d, tries_d, insns_d) != (7, 0, 2, 130) or outs_d < 2:
        raise ValueError("Unexpected OneOSSehTouch.down code_item header (r28)")

    # Validate tail anchors & extract sGreenLit (u=0x4c) and sBright (u=0x69) field IDs.
    if bytes(dex[pos_down + 0x40 * 2:pos_down + 0x4C * 2]) != (
        insn_invoke_static_0(mid_seh_green)
        + insn_move_result(1)
        + insn_if_eqz(1, 0x0C)
        + insn_const_string(0, sid_green)
        + insn_invoke_static_2(mid_seh_write, 0, 4)
        + insn_move_result(0)
    ):
        raise ValueError("Unexpected green() tail at u=0x40 of OneOSSehTouch.down (r28)")
    op_sgreen, fid_sgreenlit = struct.unpack_from("<HH", dex, pos_down + 0x4C * 2)
    if op_sgreen != 0x006A:
        raise ValueError("Expected sput-boolean v0, sGreenLit at u=0x4c of OneOSSehTouch.down (r28)")
    op_sbright, fid_sbright = struct.unpack_from("<HH", dex, pos_down + 0x69 * 2)
    if op_sbright != 0x056A:
        raise ValueError("Expected sput-boolean v5, sBright at u=0x69 of OneOSSehTouch.down (r28)")
    if bytes(dex[pos_down + 0x60 * 2:pos_down + 0x69 * 2]) != (
        insn_invoke_static_1(mid_seh_level, 0)
        + insn_move_result(0)
        + pack_units(0x012D, 0x0100)  # cmpl-float v1, v0, v1
        + insn_if_lez(1, 3)
        + pack_units(0x6501)          # move v5, v6
    ):
        raise ValueError("Unexpected level/cmpl-float sequence at u=0x60 of OneOSSehTouch.down (r28)")
    if bytes(dex[pos_down + 0x6F * 2:pos_down + 0x82 * 2]) != (
        insn_invoke_static_1(mid_seh_brightness, 0)
        + down_sleep
        + insn_const4(0, 2)
        + insn_invoke_static_1(mid_seh_seh, 0)
        + insn_return_void()
    ):
        raise ValueError("Unexpected sleep/seh(2) tail at u=0x6f of OneOSSehTouch.down (r28)")

    repl_down_p1 = (
        insn_const_string(1, sid_lhbm)               # u=0x0d..0x0e (2u)
        + insn_const_string(4, sid_1)                # u=0x0f..0x10 (2u)
        + insn_invoke_static_0(mid_seh_green)        # u=0x11..0x13 (3u)
        + insn_move_result(0)                        # u=0x14       (1u)
        + insn_if_nez(0, 0x4B - 0x15)                # u=0x15..0x16 (2u): green() -> 0x4b
        + insn_invoke_static_1(mid_seh_read, 1)      # u=0x17..0x19 (3u)
        + insn_move_result_object(5)                 # u=0x1a       (1u): keep v0=0 at 0x53!
        + insn_if_eqz(5, 0x53 - 0x1B)                # u=0x1b..0x1c (2u): no LHBM -> 0x53 (circle+bright+40ms)
        + insn_const_wide16(2, 20)                   # u=0x1d..0x1e (2u): sleep 20 ms
        + insn_const16(6, 15)                        # u=0x1f..0x20 (2u): tries = 15
        + insn_goto8(0x2D - 0x21)                    # u=0x21       (1u): enter FastPath/step loop at 0x2d
    )
    if len(repl_down_p1) != 21 * 2:
        raise AssertionError("repl_down_p1 (r28) size mismatch")

    repl_down_p2 = (
        insn_const_string(0, sid_2)                  # u=0x2d..0x2e (2u): "2"
        + pack_units(0x206E, mid_str_equals, 0x0050) # u=0x2f..0x31 (3u): "2".equals(cur)
        + insn_move_result(0)                        # u=0x32       (1u)
        + insn_if_nez(0, 0x7D - 0x33)                # u=0x33..0x34 (2u): already "2" -> 0x7d (seh(2), 0 ms sleep!)
        + insn_if_eq(5, 4, 0x3E - 0x35)              # u=0x35..0x36 (2u): already at step "1" -> 0x3e
        + insn_invoke_static_2(mid_seh_write, 1, 4)  # u=0x37..0x39 (3u): step 1: write(LHBM, "1")
        + insn_move_result(0)                        # u=0x3a       (1u)
        + insn_if_eqz(0, 0x46 - 0x3B)                # u=0x3b..0x3c (2u): write("1") failed -> 0x46 (retry)
        + pack_units(0x4507)                         # u=0x3d       (1u): move-object v5, v4 (remember "1")
        + insn_const_string(0, sid_2)                # u=0x3e..0x3f (2u): "2"
        + insn_invoke_static_2(mid_seh_write, 1, 0)  # u=0x40..0x42 (3u): step 2: write(LHBM, "2")
        + insn_move_result(0)                        # u=0x43       (1u): lit
        + insn_if_nez(0, 0x57 - 0x44)                # u=0x44..0x45 (2u): lit -> 0x57 (tail_level, v0=1)
        + insn_add_int_lit8(6, 6, -1)                # u=0x46..0x47 (2u): tries--
        + insn_if_gtz(6, 0x22 - 0x48)                # u=0x48..0x49 (2u): tries > 0 -> sleep 20 ms at 0x22
        + insn_goto8(0x53 - 0x4A)                    # u=0x4a       (1u): exhausted -> 0x53 (circle, v0=0)
        + insn_const_string(0, sid_green)            # u=0x4b..0x4c (2u): green() path from u=0x15
        + insn_invoke_static_2(mid_seh_write, 0, 4)  # u=0x4d..0x4f (3u): write(GREEN, "1")
        + insn_move_result(0)                        # u=0x50       (1u): v0 = lit = sGreenLit
        + pack_units(0x006A, fid_sgreenlit)          # u=0x51..0x52 (2u): sput-boolean v0, sGreenLit
        + insn_const4(1, 1)                          # u=0x53       (1u): true
        + insn_invoke_static_1(mid_seh_circle, 1)    # u=0x54..0x56 (3u): circle(true)
        + insn_const_wide16(2, 40)                   # u=0x57..0x58 (2u): post-lit/circle 40 ms wait
        + insn_const4(1, 0)                          # u=0x59       (1u): float 0.0f
        + insn_if_eqz(0, 0x5E - 0x5A)                # u=0x5a..0x5b (2u): lit==0 -> 1.0f
        + pack_units(0x1001)                         # u=0x5c       (1u): move v0, v1 (0.0f)
        + insn_goto8(0x60 - 0x5D)                    # u=0x5d       (1u): -> level
        + pack_units(0x0015, 0x3F80)                 # u=0x5e..0x5f (2u): const/high16 v0, 1.0f
        + insn_invoke_static_1(mid_seh_level, 0)     # u=0x60..0x62 (3u): lv = level(...)
        + insn_move_result(0)                        # u=0x63       (1u)
        + pack_units(0x012D, 0x0100)                 # u=0x64..0x65 (2u): cmpl-float v1, v0, v1
        + insn_const4(5, 0)                          # u=0x66       (1u): sBright = false reg
        + insn_const4(6, 1)                          # u=0x67       (1u): sBright = true reg
        + insn_if_gtz(1, 0x6D - 0x68)                # u=0x68..0x69 (2u): lv > 0 -> 0x6d (sBright = true)
        + pack_units(0x056A, fid_sbright)            # u=0x6a..0x6b (2u): sput-boolean v5, sBright
        + insn_goto8(0x72 - 0x6C)                    # u=0x6c       (1u): -> 0x72 (Thread.sleep(40))
        + pack_units(0x066A, fid_sbright)            # u=0x6d..0x6e (2u): sput-boolean v6, sBright
        + insn_invoke_static_1(mid_seh_brightness, 0)# u=0x6f..0x71 (3u): brightness(lv) -> 0x72
    )
    if len(repl_down_p2) != 69 * 2:
        raise AssertionError("repl_down_p2 (r28) size mismatch")

    return sorted([
        (pos_armloop, insn_return_void() + insn_nop(1)),
        (pos_seharm, insn_return_void() + insn_nop(1)),
        (pos_down + 0x0D * 2, repl_down_p1),
        (pos_down + 0x2D * 2, repl_down_p2),
        (pos_sehup + 0x2E * 2, insn_nop(6)),
    ], key=lambda item: item[0])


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
        try:
            find_string_id(dex, "/sys/class/backlight")
            has_backlight_dir = True
        except ValueError:
            has_backlight_dir = False
        if not has_backlight_dir:
            return _patch_classes2_fptouch_r28(dex, mid_spot, mid_sleep)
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


def patch(jar: bytes, mode: str = "fod") -> tuple[bytes, list[tuple[int, bytes]]]:
    if mode not in ("fod", "freezer", "both"):
        raise ValueError(f"Unsupported mode: {mode!r}")
    edits: list[tuple[int, bytes]] = []
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        names = set(archive.namelist())
        if "classes.dex" in names:
            e1 = archive.getinfo("classes.dex")
            d1 = bytearray(archive.read(e1))
            c1_edits: list[tuple[int, bytes]] = []
            if mode in ("freezer", "both"):
                c1_edits.extend(patch_classes1_freezer(d1))
            if FACE_NULL_MSG.encode("utf-8") in d1:
                c1_edits.extend(patch_classes1_face_sleep(d1))
            if c1_edits:
                edits.extend(finalize_dex_edits(jar, e1, d1, c1_edits))
        elif mode in ("freezer", "both"):
            raise ValueError("JAR does not contain classes.dex")
        if mode in ("fod", "both"):
            if "classes2.dex" not in names:
                raise ValueError("JAR does not contain classes2.dex")
            e2 = archive.getinfo("classes2.dex")
            d2 = bytearray(archive.read(e2))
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


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument(
        "--mode",
        choices=("fod", "freezer", "both"),
        default="fod",
        help="Which in-place DEX patch(es) to apply (default: fod)",
    )
    parser.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd case")
    args = parser.parse_args()

    source = args.input.read_bytes()
    patched, edits = patch(source, mode=args.mode)
    if args.output:
        args.output.write_bytes(patched)
    if args.shell:
        print_shell_case(sha256(source), sha256(patched), edits)
    else:
        print(f"{sha256(source)} -> {sha256(patched)} ({len(edits)} spans, mode={args.mode})")


if __name__ == "__main__":
    main()
