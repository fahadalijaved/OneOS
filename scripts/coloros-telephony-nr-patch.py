#!/usr/bin/env python3
"""Generate in-place DEX/JAR patches enabling 5G NR on Samsung 5G hosts in ColorOS.

Why Samsung Exynos 5G hosts get stuck on 4G-only inside the ColorOS guest:
1. telephony-common.jar (RILUtils.convertHalRadioCapability, HIDL + AIDL):
   Samsung Exynos rild (libsec-ril.so) omits RadioAccessFamily.NR (0x100000)
   from GET_RADIO_CAPABILITY (returning raf=262142 == 0x3FFFE -> rat=119687 ==
   0x1D387), even when IRadioConfig.getPhoneCapability reports NSA+SA 5G and
   ril.5g_rf=1. Phone.updateAllowedNetworkTypes() then masks
   getEffectiveAllowedNetworkTypes() & (long)getRadioAccessFamily(), stripping
   NR bit 19 (0x80000 = 524288) from every SET_ALLOWED_NETWORK_TYPES_BITMAP
   and forcing the modem onto LTE-only (119687).
   Patching both convertHalRadioCapability overloads to OR NETWORK_TYPE_BITMASK_NR
   (0x80000) into non-zero converted RAT bitmasks preserves the modem's real NR
   capability without changing convertHalNetworkTypeBitMask (so explicit 4G-only
   user choices still clear NR cleanly).

2. oplus-telephony-common.jar:
   - FiveGDemand.isSupport5GByCarrier(Context, int): returns carrier config
     config_oplus_show_5g_pref (which is absent/false for carriers missing from
     Find X9 Ultra's my_carrier XMLs and ignores oplus_customize_5g_test_version).
     Return true whenever context is non-null.
   - OplusPhoneUtils.isDefault4gPrefByConfig(Context, int): returns
     config_oplus_4g_pref_default (true on some carriers, locking default mode
     to 22 / 4G-only on first SIM load). Return false so 5G-capable defaults
     win.

Every ZIP entry offset stays unchanged (ZIP_STORED) and JAR certificates remain
intact. Only hash-pinned bytes validated on device can be patched with --shell.
"""

from __future__ import annotations

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


NR_BITMASK = 0x00080000


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const4(reg: int, val: int) -> bytes:
    return pack_units(0x0012 | ((reg & 0xF) << 8) | ((val & 0xF) << 12))


def insn_const_high16(reg: int, top16: int) -> bytes:
    return pack_units(0x0015 | ((reg & 0xFF) << 8), top16 & 0xFFFF)


def insn_return(reg: int) -> bytes:
    return pack_units(0x000F | ((reg & 0xFF) << 8))


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_or_int_2addr(dst: int, src: int) -> bytes:
    return pack_units(0x00B6 | ((dst & 0xF) << 8) | ((src & 0xF) << 12))


def insn_nop(count: int = 1) -> bytes:
    return b"\x00\x00" * count


def insn_const_string(reg: int, str_idx: int) -> bytes:
    if str_idx <= 0xFFFF:
        return pack_units(0x001A | ((reg & 0xFF) << 8), str_idx)
    return struct.pack("<HI", 0x001B | ((reg & 0xFF) << 8), str_idx)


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


def get_string(dex: bytes, sid: int) -> str:
    validate_dex_tables(dex)
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    if sid < 0 or sid >= string_ids_size:
        raise ValueError(f"Invalid string index {sid}")
    soff = struct.unpack_from("<I", dex, string_ids_off + sid * 4)[0]
    if soff < 112 or soff >= len(dex):
        raise ValueError(f"Out-of-bounds DEX string offset {soff}")
    _, start = read_uleb128(dex, soff)
    end = dex.find(0, start)
    if end < 0:
        raise ValueError("Unterminated DEX string")
    return dex[start:end].decode("utf-8")


def find_method_id(
    dex: bytes,
    cls_desc: str,
    meth_name: str,
    params: tuple[str, ...] | None = None,
    ret: str | None = None,
) -> int:
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    proto_ids_off = struct.unpack_from("<II", dex, 72)[1]
    method_ids_size, method_ids_off = struct.unpack_from("<II", dex, 88)
    sid_cls = find_string_id(dex, cls_desc)
    sid_name = find_string_id(dex, meth_name)
    tid_cls = next(
        (tid for tid in range(type_ids_size) if struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0] == sid_cls),
        -1,
    )
    if tid_cls < 0:
        raise ValueError(f"Type {cls_desc!r} not found in DEX")

    def proto_matches(pid: int) -> bool:
        _, r_tid, pars_off = struct.unpack_from("<III", dex, proto_ids_off + pid * 12)
        if ret is not None and get_string(dex, struct.unpack_from("<I", dex, type_ids_off + r_tid * 4)[0]) != ret:
            return False
        if params is not None:
            actual: list[str] = []
            if pars_off:
                psz = struct.unpack_from("<I", dex, pars_off)[0]
                actual = [
                    get_string(dex, struct.unpack_from("<I", dex, type_ids_off + struct.unpack_from("<H", dex, pars_off + 4 + i * 2)[0] * 4)[0])
                    for i in range(psz)
                ]
            if tuple(actual) != params:
                return False
        return True

    matches = []
    for mid in range(method_ids_size):
        cid, pid, nid = struct.unpack_from("<HHI", dex, method_ids_off + mid * 8)
        if cid == tid_cls and nid == sid_name and proto_matches(pid):
            matches.append(mid)
    if len(matches) != 1:
        raise ValueError(f"Expected 1 method {cls_desc}.{meth_name}, found {len(matches)}")
    return matches[0]


def find_field_id(dex: bytes, cls_desc: str, field_name: str) -> int:
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    field_ids_size, field_ids_off = struct.unpack_from("<II", dex, 80)
    sid_cls = find_string_id(dex, cls_desc)
    sid_name = find_string_id(dex, field_name)
    tid_cls = next(
        (tid for tid in range(type_ids_size) if struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0] == sid_cls),
        -1,
    )
    if tid_cls < 0:
        raise ValueError(f"Type {cls_desc!r} not found in DEX")
    matches = [
        fid
        for fid in range(field_ids_size)
        if struct.unpack_from("<HHI", dex, field_ids_off + fid * 8)[0::2] == (tid_cls, sid_name)
    ]
    if len(matches) != 1:
        raise ValueError(f"Expected 1 field {cls_desc}.{field_name}, found {len(matches)}")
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


def patch_telephony_common_dex(dex: bytearray) -> list[tuple[int, bytes]]:
    mid_conv_mask = find_method_id(
        dex, "Lcom/android/internal/telephony/RILUtils;", "convertHalNetworkTypeBitMask"
    )
    mid_rilj_log = find_method_id(dex, "Lcom/android/internal/telephony/RIL;", "riljLog")
    mid_rc_init = find_method_id(dex, "Lcom/android/internal/telephony/RadioCapability;", "<init>")
    mid_sb_init = find_method_id(dex, "Ljava/lang/StringBuilder;", "<init>", params=("Ljava/lang/String;",), ret="V")
    sid_sess = find_string_id(dex, "convertHalRadioCapability: session=")

    fid_v10_session = find_field_id(dex, "Landroid/hardware/radio/V1_0/RadioCapability;", "session")
    fid_v10_phase = find_field_id(dex, "Landroid/hardware/radio/V1_0/RadioCapability;", "phase")
    fid_v10_raf = find_field_id(dex, "Landroid/hardware/radio/V1_0/RadioCapability;", "raf")
    fid_v10_uuid = find_field_id(dex, "Landroid/hardware/radio/V1_0/RadioCapability;", "logicalModemUuid")
    fid_v10_status = find_field_id(dex, "Landroid/hardware/radio/V1_0/RadioCapability;", "status")

    fid_aidl_session = find_field_id(dex, "Landroid/hardware/radio/modem/RadioCapability;", "session")
    fid_aidl_phase = find_field_id(dex, "Landroid/hardware/radio/modem/RadioCapability;", "phase")
    fid_aidl_raf = find_field_id(dex, "Landroid/hardware/radio/modem/RadioCapability;", "raf")
    fid_aidl_uuid = find_field_id(dex, "Landroid/hardware/radio/modem/RadioCapability;", "logicalModemUuid")
    fid_aidl_status = find_field_id(dex, "Landroid/hardware/radio/modem/RadioCapability;", "status")

    edits: list[tuple[int, bytes]] = []
    # Both overloads have identical structure: units 0x000e..0x0048 (59 units) format the
    # riljLog message cleanly between field reads (0x0000..0x000d) and new RadioCapability
    # (0x0049..0x0054), where v0, v1, v7 are all overwritten cleanly before use.
    repl_slice = (
        insn_if_eqz(4, 5)                         # u=0x0e..0x0f (2u): if (v4 == 0) skip NR bit
        + insn_const_high16(0, NR_BITMASK >> 16)  # u=0x10..0x11 (2u): v0 = 0x00080000 (NR bit 19)
        + insn_or_int_2addr(4, 0)                 # u=0x12       (1u): v4 |= v0
        + insn_nop(54)                            # u=0x13..0x48 (54u) -> 59 units
    )
    if len(repl_slice) != 59 * 2:
        raise AssertionError("convertHalRadioCapability replacement length mismatch")

    for label, fs, fp, fr, fu, fst in (
        ("HIDL", fid_v10_session, fid_v10_phase, fid_v10_raf, fid_v10_uuid, fid_v10_status),
        ("AIDL", fid_aidl_session, fid_aidl_phase, fid_aidl_raf, fid_aidl_uuid, fid_aidl_status),
    ):
        head = pack_units(
            0x7252, fs,
            0x7352, fp,
            0x7052, fr,
            0x1071, mid_conv_mask, 0x0000,
            0x040A,
            0x7554, fu,
            0x7652, fst,
        )
        pos = dex.find(head)
        if pos < 0 or dex.find(head, pos + 1) >= 0:
            raise ValueError(f"Expected 1 convertHalRadioCapability({label}) match in classes.dex")
        regs, ins, outs, tries = struct.unpack_from("<HHHH", dex, pos - 16)
        insns_size = struct.unpack_from("<I", dex, pos - 4)[0]
        if (regs, ins, outs, tries, insns_size) != (9, 2, 7, 0, 85):
            raise ValueError(
                f"Unexpected code_item header for convertHalRadioCapability({label}): "
                f"{(regs, ins, outs, tries, insns_size)}"
            )
        # Verify riljLog at u=0x46, new-instance at u=0x49, RadioCapability.<init> at u=0x51,
        # return-object v0 at u=0x54, and log string at u=0x10..0x12.
        if bytes(dex[pos + 0x10 * 2:pos + 0x12 * 2]) != insn_const_string(1, sid_sess):
            raise ValueError(f"Expected convertHalRadioCapability log string at u=0x10 ({label})")
        op_sb_init = struct.unpack_from("<HHH", dex, pos + 0x12 * 2)
        if op_sb_init[1] != mid_sb_init:
            raise ValueError(f"Expected StringBuilder.<init> at u=0x12 ({label})")
        if struct.unpack_from("<HHH", dex, pos + 0x46 * 2) != (0x206E, mid_rilj_log, 0x0078):
            raise ValueError(f"Expected RIL.riljLog at u=0x46 ({label})")
        if struct.unpack_from("<H", dex, pos + 0x49 * 2)[0] != 0x0022:
            raise ValueError(f"Expected new-instance v0 at u=0x49 ({label})")
        if struct.unpack_from("<HHH", dex, pos + 0x51 * 2) != (0x0776, mid_rc_init, 0x0000):
            raise ValueError(f"Expected RadioCapability.<init> at u=0x51 ({label})")
        if struct.unpack_from("<H", dex, pos + 0x54 * 2)[0] != 0x0011:
            raise ValueError(f"Expected return-object v0 at u=0x54 ({label})")

        edits.append((pos + 0x0E * 2, repl_slice))

    return edits


def patch_oplus_telephony_common_dex(dex: bytearray) -> list[tuple[int, bytes]]:
    mid_get_bool = find_method_id(
        dex, "Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", "getBooleanCarrierConfig"
    )
    mid_rlog_d = find_method_id(dex, "Lcom/android/telephony/Rlog;", "d")
    mid_tm_def = find_method_id(dex, "Landroid/telephony/TelephonyManager;", "getDefault")
    mid_is_empty = find_method_id(dex, "Landroid/text/TextUtils;", "isEmpty")
    mid_log = find_method_id(dex, "Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", "log")
    sid_fiveg = find_string_id(dex, "FiveGDemand")
    sid_ctx_5g = find_string_id(dex, "isSupport5GByCarrier return false because context is null!")
    sid_show5g = find_string_id(dex, "config_oplus_show_5g_pref")
    sid_4gpref = find_string_id(dex, "config_oplus_4g_pref_default")

    edits: list[tuple[int, bytes]] = []

    # 1. FiveGDemand.isSupport5GByCarrier(Context, int):Z
    anchor_5g = (
        insn_const_string(2, sid_fiveg)
        + pack_units(0x0339, 9)  # if-nez v3, 000b
        + insn_const_string(3, sid_ctx_5g)
        + pack_units(0x2071, mid_rlog_d, 0x0032)
        + insn_const4(2, 0)
        + insn_return(2)
        + insn_const_string(0, sid_show5g)
        + pack_units(0x3071, mid_get_bool, 0x0403)
    )
    pos_5g = dex.find(anchor_5g)
    if pos_5g < 0 or dex.find(anchor_5g, pos_5g + 1) >= 0:
        raise ValueError("Expected 1 FiveGDemand.isSupport5GByCarrier anchor in classes.dex")
    regs, ins, outs, tries = struct.unpack_from("<HHHH", dex, pos_5g - 16)
    insns_size = struct.unpack_from("<I", dex, pos_5g - 4)[0]
    if (regs, ins, outs, tries, insns_size) != (5, 3, 3, 0, 43):
        raise ValueError(
            f"Unexpected FiveGDemand.isSupport5GByCarrier code_item: {(regs, ins, outs, tries, insns_size)}"
        )
    if struct.unpack_from("<H", dex, pos_5g + 0x2A * 2)[0] != 0x030F:
        raise ValueError("Expected return v3 at end of FiveGDemand.isSupport5GByCarrier")
    # Keep null-Context check (u=0x00..0x0a), replace u=0x0b..0x2a (32 units) with return true.
    repl_5g = insn_const4(0, 1) + insn_return(0) + insn_nop(30)
    if len(repl_5g) != 32 * 2:
        raise AssertionError("repl_5g size mismatch")
    edits.append((pos_5g + 0x0B * 2, repl_5g))

    # 2. OplusPhoneUtils.isDefault4gPrefByConfig(Context, int):Z
    anchor_4g_tail = (
        insn_const_string(0, sid_4gpref)
        + pack_units(0x3071, mid_get_bool, 0x0302)
        + pack_units(0x020A)  # move-result v2
    )
    pos_4g_tail = dex.find(anchor_4g_tail)
    if pos_4g_tail < 0 or dex.find(anchor_4g_tail, pos_4g_tail + 1) >= 0:
        raise ValueError("Expected 1 OplusPhoneUtils.isDefault4gPrefByConfig tail anchor in classes.dex")
    pos_4g = pos_4g_tail - 0x2A * 2
    if pos_4g < 16:
        raise ValueError("Invalid OplusPhoneUtils.isDefault4gPrefByConfig offset")
    regs, ins, outs, tries = struct.unpack_from("<HHHH", dex, pos_4g - 16)
    insns_size = struct.unpack_from("<I", dex, pos_4g - 4)[0]
    if (regs, ins, outs, tries, insns_size) != (4, 2, 3, 0, 74):
        raise ValueError(
            f"Unexpected OplusPhoneUtils.isDefault4gPrefByConfig code_item: {(regs, ins, outs, tries, insns_size)}"
        )
    if struct.unpack_from("<HHH", dex, pos_4g) != (0x0071, mid_tm_def, 0x0000):
        raise ValueError("Expected TelephonyManager.getDefault at u=0x00 of isDefault4gPrefByConfig")
    if struct.unpack_from("<HHH", dex, pos_4g + 0x1A * 2) != (0x1071, mid_is_empty, 0x0000):
        raise ValueError("Expected TextUtils.isEmpty at u=0x1a of isDefault4gPrefByConfig")
    if struct.unpack_from("<HHH", dex, pos_4g + 0x46 * 2) != (0x1071, mid_log, 0x0003):
        raise ValueError("Expected OplusPhoneUtils.log at u=0x46 of isDefault4gPrefByConfig")
    if struct.unpack_from("<H", dex, pos_4g + 0x49 * 2)[0] != 0x020F:
        raise ValueError("Expected return v2 at end of isDefault4gPrefByConfig")

    repl_4g = insn_const4(0, 0) + insn_return(0) + insn_nop(72)
    if len(repl_4g) != 74 * 2:
        raise AssertionError("repl_4g size mismatch")
    edits.append((pos_4g, repl_4g))

    return edits


def patch_jar(jar: bytes, kind: str) -> tuple[bytes, list[tuple[int, bytes]]]:
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        if "classes.dex" not in archive.namelist():
            raise ValueError("JAR does not contain classes.dex")
        entry = archive.getinfo("classes.dex")
        locate_stored_dex_in_zip(jar, entry)
        dex = bytearray(archive.read(entry))

    validate_dex_header(dex, entry.filename)
    if kind == "telephony-common":
        dex_edits = patch_telephony_common_dex(dex)
    elif kind == "oplus-telephony-common":
        dex_edits = patch_oplus_telephony_common_dex(dex)
    else:
        raise ValueError(f"Unsupported kind: {kind!r}")

    edits = finalize_dex_edits(jar, entry, dex, dex_edits)
    edits.sort(key=lambda item: item[0])
    out = bytearray(jar)
    for offset, replacement in edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), edits


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


def format_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> str:
    lines = [
        f"        {source_sha256})",
        '            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&',
    ]
    for index, (offset, replacement) in enumerate(edits):
        joiner = "|| return 1" if index == len(edits) - 1 else "&&"
        lines.append(
            f"            printf '{shell_octal(replacement)}' | "
            f'$BB dd of="$2" bs=1 seek={offset} conv=notrunc 2>/dev/null {joiner}'
        )
    lines.append(f"            expected={patched_sha256}")
    lines.append("            ;;")
    return "\n".join(lines)


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-telephony-nr-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    parser.add_argument(
        "--telephony-common",
        nargs="+",
        metavar="PATH",
        help="Input [and optional output] path for telephony-common_patched.jar",
    )
    parser.add_argument(
        "--oplus-telephony",
        nargs="+",
        metavar="PATH",
        help="Input [and optional output] path for oplus-telephony-common_patched.jar",
    )
    parser.add_argument(
        "--telephony-common-pins",
        nargs="+",
        metavar="PATH",
        help="Several telephony-common jars (AOSP-based guest sets): with --shell prints ONE "
        "coloros_telephony_nr_expected/_patch pair with a case arm per jar; without it, a pin list",
    )
    parser.add_argument("--shell", action="store_true", help="Print guest_prepare.sh dd functions")
    args = parser.parse_args()

    if args.telephony_common_pins:
        if args.telephony_common or args.oplus_telephony:
            parser.error("--telephony-common-pins stands alone")
        pins = {}
        for spec in args.telephony_common_pins:
            source = Path(spec).read_bytes()
            patched, edits = patch_jar(source, "telephony-common")
            pins[sha256(source)] = (sha256(patched), edits)
        if not args.shell:
            for src_sha, (dst_sha, edits) in sorted(pins.items()):
                print(f"telephony-common: {src_sha} -> {dst_sha} ({len(edits)} spans)")
            return
        print("coloros_telephony_nr_expected() (")
        print('    case "$1" in')
        for src_sha, (dst_sha, _) in sorted(pins.items()):
            print(f"        {src_sha}) echo {dst_sha} ;;")
        print("        *) return 1 ;;")
        print("    esac")
        print(")")
        print("coloros_telephony_nr_patch() ( # <pinned jar> <temporary JAR>")
        print('    case "$($BB sha256sum "$1" | cut -d\' \' -f1)" in')
        for src_sha, (dst_sha, edits) in sorted(pins.items()):
            print(format_shell_case(src_sha, dst_sha, edits))
        print("        *) return 1 ;;")
        print("    esac")
        print('    [ "$($BB sha256sum "$2" | cut -d\' \' -f1)" = "$expected" ]')
        print(")")
        return

    if not args.telephony_common and not args.oplus_telephony:
        parser.error("Specify --telephony-common and/or --oplus-telephony")

    for kind, spec, fn_name in (
        ("telephony-common", args.telephony_common, "coloros_telephony_nr"),
        ("oplus-telephony-common", args.oplus_telephony, "coloros_oplus_telephony_5g"),
    ):
        if not spec:
            continue
        if len(spec) > 2:
            parser.error(f"Too many arguments for {kind}: {spec}")
        inp = Path(spec[0])
        source = inp.read_bytes()
        patched, edits = patch_jar(source, kind)
        src_sha = sha256(source)
        dst_sha = sha256(patched)
        if len(spec) == 2:
            Path(spec[1]).write_bytes(patched)
        if args.shell:
            print(f"{fn_name}_expected() (")
            print('    case "$1" in')
            print(f"        {src_sha}) echo {dst_sha} ;;")
            print("        *) return 1 ;;")
            print("    esac")
            print(")")
            print(f"{fn_name}_patch() ( # <pinned jar> <temporary JAR>")
            print('    case "$($BB sha256sum "$1" | cut -d\' \' -f1)" in')
            print(format_shell_case(src_sha, dst_sha, edits))
            print("        *) return 1 ;;")
            print("    esac")
            print('    [ "$($BB sha256sum "$2" | cut -d\' \' -f1)" = "$expected" ]')
            print(")")
        else:
            print(f"{kind}: {src_sha} -> {dst_sha} ({len(edits)} spans)")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error) as exc:
        sys.exit(f"coloros-telephony-nr-patch: {exc}")
