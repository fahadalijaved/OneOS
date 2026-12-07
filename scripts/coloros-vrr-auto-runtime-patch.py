#!/usr/bin/env python3
"""In-place DEX patcher for ColorOS oplus-services_patched.jar VRR Auto-select (60 <-> 120 Hz).

Why this runtime patch is needed on discrete 60/120 Hz panels (e.g. Samsung S24 FE):
1. In ColorOS 17 oplus-services.jar (classes3.dex), OplusRefreshRatePolicyImpl.adjustPreferredModeId(I)I
   intercepts rateId=0 (Auto) via OplusRefreshRateUtils.getDefaultRefreshRateId(I)I, which clamps
   rateId=0 to 2 (fixed 60.0 Hz) instead of returning 0 (dynamic / no fixed app vote).
2. OplusRefreshRatePolicyImpl.lambda$setDisplayConfigSpecs$5 hardcodes allowGroupSwitching=false
   (const/4 v6, #0) when constructing SurfaceControl$DesiredDisplayModeSpecs.
3. OplusRefreshRatePolicyImpl.startAppSwitchBoost calls setDisplayConfigSpecs(120HzMode, sb)
   directly, pinning SurfaceFlinger to [120, 120] behind LocalDisplayAdapter's cache even after
   stopBoostDisplayRefreshRate() clears mAppSwitchBoostPriority.

Patching these three sites in-place in classes3.dex (ZIP_STORED) and pairing with slot-0
rateId=0 in refresh_rate_config.xml allows Auto (0) to pass modeId=0 / [60, 120] through
DisplayModeDirector to SurfaceFlinger while keeping High (3) at 120 Hz and Standard (2) at 60 Hz.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


POLICY_CLS = "Lcom/android/server/wm/OplusRefreshRatePolicyImpl;"
UTILS_CLS = "Lcom/android/server/wm/OplusRefreshRateUtils;"
SPECS_CLS = "Landroid/view/SurfaceControl$DesiredDisplayModeSpecs;"
TRACE_CLS = "Landroid/os/Trace;"
SB_CLS = "Ljava/lang/StringBuilder;"
ACTIVITY_CLS = "Lcom/android/server/wm/ActivityRecord;"
DISPLAY_MODE_CLS = "Landroid/view/Display$Mode;"
RANGES_CLS = "Landroid/view/SurfaceControl$RefreshRateRanges;"
IDLE_CFG_CLS = "Landroid/view/SurfaceControl$IdleScreenRefreshRateConfig;"
WORK_DUR_CLS = "Landroid/view/SurfaceControl$WorkDuration;"

# Standard Dalvik instruction widths in 16-bit code units (for opcodes 0x00..0xFF).
# Payloads (0x0100, 0x0200, 0x0300) are handled explicitly by dalvik_insn_width.
_DALVIK_WIDTHS = {
    0x00: 1, 0x01: 1, 0x04: 1, 0x07: 1, 0x0A: 1, 0x0B: 1, 0x0C: 1, 0x0D: 1,
    0x0E: 1, 0x0F: 1, 0x10: 1, 0x11: 1, 0x12: 1, 0x1D: 1, 0x1E: 1, 0x21: 1,
    0x27: 1, 0x28: 1, 0x3E: 1, 0x3F: 1, 0x40: 1, 0x41: 1, 0x42: 1, 0x43: 1,
    0x73: 1, 0x79: 1, 0x7A: 1, 0xE3: 1, 0xE4: 1, 0xE5: 1, 0xE6: 1, 0xE7: 1,
    0xE8: 1, 0xE9: 1, 0xEA: 1, 0xEB: 1, 0xEC: 1, 0xED: 1, 0xEE: 1, 0xEF: 1,
    0xF0: 1, 0xF1: 1, 0xF2: 1, 0xF3: 1, 0xF4: 1, 0xF5: 1, 0xF6: 1, 0xF7: 1,
    0xF8: 1, 0xF9: 1, 0xFE: 1, 0xFF: 1,
    0x02: 2, 0x05: 2, 0x08: 2, 0x13: 2, 0x15: 2, 0x16: 2, 0x19: 2, 0x1A: 2,
    0x1C: 2, 0x1F: 2, 0x20: 2, 0x22: 2, 0x23: 2, 0x29: 2,
    0x03: 3, 0x06: 3, 0x09: 3, 0x14: 3, 0x17: 3, 0x1B: 3, 0x24: 3, 0x25: 3,
    0x26: 3, 0x2A: 3, 0x2B: 3, 0x2C: 3, 0xFA: 4, 0xFB: 4, 0xFC: 3, 0xFD: 3,
    0x18: 5,
}
for _op in range(0x2D, 0x3E):
    _DALVIK_WIDTHS[_op] = 2
for _op in range(0x44, 0x6E):
    _DALVIK_WIDTHS[_op] = 2
for _op in range(0x6E, 0x73):
    _DALVIK_WIDTHS[_op] = 3
for _op in range(0x74, 0x79):
    _DALVIK_WIDTHS[_op] = 3
for _op in range(0x7B, 0x90):
    _DALVIK_WIDTHS[_op] = 1
for _op in range(0x90, 0xB0):
    _DALVIK_WIDTHS[_op] = 2
for _op in range(0xB0, 0xD0):
    _DALVIK_WIDTHS[_op] = 1
for _op in range(0xD0, 0xE3):
    _DALVIK_WIDTHS[_op] = 2


def dalvik_insn_width(units: tuple[int, ...], pos: int) -> int:
    word = units[pos]
    if word == 0x0100:  # packed-switch-payload
        if pos + 1 >= len(units):
            raise ValueError("Truncated packed-switch-payload")
        return 4 + units[pos + 1] * 2
    if word == 0x0200:  # sparse-switch-payload
        if pos + 1 >= len(units):
            raise ValueError("Truncated sparse-switch-payload")
        return 2 + units[pos + 1] * 4
    if word == 0x0300:  # fill-array-data-payload
        if pos + 3 >= len(units):
            raise ValueError("Truncated fill-array-data-payload")
        elem_width = units[pos + 1]
        elem_count = units[pos + 2] | (units[pos + 3] << 16)
        return 4 + (elem_width * elem_count + 1) // 2
    return _DALVIK_WIDTHS[word & 0xFF]


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const4(reg: int, val: int) -> bytes:
    return pack_units(0x0012 | ((reg & 0xF) << 8) | ((val & 0xF) << 12))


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
    dex: bytes, name: str, count: int, off: int, elem_size: int, filename: str = "classes3.dex"
) -> None:
    if count == 0:
        return
    if off < 112 or off + count * elem_size > len(dex):
        raise ValueError(
            f"Out-of-bounds {filename} {name} table (size={count}, off={off}, dex_len={len(dex)})"
        )


def validate_dex_tables(dex: bytes, filename: str = "classes3.dex") -> None:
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


def validate_dex_header(dex: bytes, filename: str = "classes3.dex") -> int:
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
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    _validate_dex_section(dex, "string_ids", string_ids_size, string_ids_off, 4)
    if sid >= string_ids_size:
        raise ValueError(f"Invalid string index {sid}")
    soff = struct.unpack_from("<I", dex, string_ids_off + sid * 4)[0]
    if soff < 112 or soff >= len(dex):
        raise ValueError(f"Out-of-bounds DEX string offset {soff}")
    _, start = read_uleb128(dex, soff)
    end = dex.index(0, start)
    return dex[start:end].decode("utf-8", errors="replace")


def _mutf8_sort_key(raw: bytes) -> bytes:
    return (
        raw.replace(b"\xc0\x80", b"\x00")
        .decode("utf-8", errors="surrogatepass")
        .encode("utf-16-be", errors="surrogatepass")
    )


def find_string_id(dex: bytes, target: str) -> int:
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    _validate_dex_section(dex, "string_ids", string_ids_size, string_ids_off, 4)
    target_key = _mutf8_sort_key(target.encode("utf-8"))
    lo, hi = 0, string_ids_size - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        soff = struct.unpack_from("<I", dex, string_ids_off + mid * 4)[0]
        if soff < 112 or soff >= len(dex):
            raise ValueError(f"Out-of-bounds DEX string offset {soff}")
        _, start = read_uleb128(dex, soff)
        end = dex.index(0, start)
        cur_key = _mutf8_sort_key(dex[start:end])
        if cur_key == target_key:
            return mid
        if cur_key < target_key:
            lo = mid + 1
        else:
            hi = mid - 1
    raise ValueError(f"String {target!r} not found in DEX")


def get_type_desc(dex: bytes, tid: int) -> str:
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    _validate_dex_section(dex, "type_ids", type_ids_size, type_ids_off, 4)
    if tid >= type_ids_size:
        raise ValueError(f"Invalid type index {tid}")
    sid = struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0]
    return get_dex_string(dex, sid)


def find_type_id(dex: bytes, desc: str) -> int:
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    _validate_dex_section(dex, "type_ids", type_ids_size, type_ids_off, 4)
    sid = find_string_id(dex, desc)
    for tid in range(type_ids_size):
        if struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0] == sid:
            return tid
    raise ValueError(f"Type {desc!r} not found in DEX")


def get_proto_desc(dex: bytes, pid: int) -> str:
    proto_ids_size, proto_ids_off = struct.unpack_from("<II", dex, 72)
    _validate_dex_section(dex, "proto_ids", proto_ids_size, proto_ids_off, 12)
    if pid >= proto_ids_size:
        raise ValueError(f"Invalid proto index {pid}")
    _, ret_tid, params_off = struct.unpack_from("<III", dex, proto_ids_off + pid * 12)
    params = []
    if params_off:
        if params_off < 112 or params_off + 4 > len(dex):
            raise ValueError(f"Out-of-bounds DEX type_list offset {params_off}")
        count = struct.unpack_from("<I", dex, params_off)[0]
        if params_off + 4 + count * 2 > len(dex):
            raise ValueError(f"Out-of-bounds DEX type_list count {count} at {params_off}")
        for idx in range(count):
            t = struct.unpack_from("<H", dex, params_off + 4 + idx * 2)[0]
            params.append(get_type_desc(dex, t))
    return "(" + "".join(params) + ")" + get_type_desc(dex, ret_tid)


def find_method_id(dex: bytes, cls_desc: str, meth_name: str, proto_desc: str | None = None) -> int:
    method_ids_size, method_ids_off = struct.unpack_from("<II", dex, 88)
    _validate_dex_section(dex, "method_ids", method_ids_size, method_ids_off, 8)
    tid_cls = find_type_id(dex, cls_desc)
    sid_name = find_string_id(dex, meth_name)
    matches = []
    for mid in range(method_ids_size):
        cidx, pidx, nidx = struct.unpack_from("<HHI", dex, method_ids_off + mid * 8)
        if cidx == tid_cls and nidx == sid_name:
            if proto_desc is None or get_proto_desc(dex, pidx) == proto_desc:
                matches.append(mid)
    if len(matches) != 1:
        raise ValueError(
            f"Expected 1 method {cls_desc}.{meth_name}{proto_desc or ''}, found {len(matches)}"
        )
    return matches[0]


def get_class_method_code_offsets(dex: bytes, cls_desc: str) -> dict[int, int]:
    """Return {method_id: code_off} for all direct and virtual methods of cls_desc."""
    tid_cls = find_type_id(dex, cls_desc)
    class_defs_size, class_defs_off = struct.unpack_from("<II", dex, 96)
    _validate_dex_section(dex, "class_defs", class_defs_size, class_defs_off, 32)
    data_off = None
    for i in range(class_defs_size):
        c_idx, _, _, _, _, _, c_data_off, _ = struct.unpack_from(
            "<IIIIIIII", dex, class_defs_off + i * 32
        )
        if c_idx == tid_cls:
            data_off = c_data_off
            break
    if not data_off:
        raise ValueError(f"Class definition {cls_desc!r} with class_data not found in DEX")
    if data_off < 112 or data_off >= len(dex):
        raise ValueError(f"Out-of-bounds class_data_off {data_off} for {cls_desc}")

    pos = data_off
    static_fields, pos = read_uleb128(dex, pos)
    instance_fields, pos = read_uleb128(dex, pos)
    direct_methods, pos = read_uleb128(dex, pos)
    virtual_methods, pos = read_uleb128(dex, pos)
    for _ in range(static_fields + instance_fields):
        _, pos = read_uleb128(dex, pos)
        _, pos = read_uleb128(dex, pos)

    methods: dict[int, int] = {}
    for count in (direct_methods, virtual_methods):
        mid = 0
        for _ in range(count):
            d_mid, pos = read_uleb128(dex, pos)
            mid += d_mid
            _, pos = read_uleb128(dex, pos)
            code_off, pos = read_uleb128(dex, pos)
            if code_off:
                methods[mid] = code_off
    return methods


def read_code_item(
    dex: bytes, code_off: int, label: str
) -> tuple[int, int, int, int, int, tuple[int, ...], list[tuple[int, int]]]:
    if code_off < 112 or code_off + 16 > len(dex):
        raise ValueError(f"Out-of-bounds code_item offset {code_off} for {label}")
    regs, ins, outs, tries, _, insns_size = struct.unpack_from("<HHHHII", dex, code_off)
    insns_off = code_off + 16
    insns_end = insns_off + insns_size * 2
    if insns_end > len(dex):
        raise ValueError(f"Out-of-bounds instructions for {label}")
    units = struct.unpack_from(f"<{insns_size}H", dex, insns_off)
    try_ranges: list[tuple[int, int]] = []
    if tries:
        tries_off = insns_end + (2 if (insns_size & 1) else 0)
        if tries_off + tries * 8 > len(dex):
            raise ValueError(f"Out-of-bounds try_items for {label}")
        for idx in range(tries):
            start_addr, insn_cnt, _ = struct.unpack_from("<IHH", dex, tries_off + idx * 8)
            try_ranges.append((start_addr, start_addr + insn_cnt))
    return regs, ins, outs, tries, insns_off, units, try_ranges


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
    size = validate_dex_header(dex, entry.filename)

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


def _locate_adjust_preferred_mode_id(
    dex: bytes, code_map: dict[int, int]
) -> tuple[str, int, bytes, bytes]:
    mid_adj = find_method_id(dex, POLICY_CLS, "adjustPreferredModeId", "(I)I")
    mid_get_def = find_method_id(dex, POLICY_CLS, "getCurrentDefaultRateId", "()I")
    mid_utils_def = find_method_id(dex, UTILS_CLS, "getDefaultRefreshRateId", "(I)I")
    if mid_adj not in code_map:
        raise ValueError("adjustPreferredModeId(I)I code_item missing")
    regs, ins, _, tries, insns_off, units, _ = read_code_item(
        dex, code_map[mid_adj], "adjustPreferredModeId"
    )
    if ins != 2 or tries != 0 or regs < 3 or len(units) != 12:
        raise ValueError(
            f"Unexpected adjustPreferredModeId header: regs={regs}, ins={ins}, tries={tries}, sz={len(units)}"
        )
    if (units[0] & 0xFF) != 0x38 or units[1] != 3:
        raise ValueError("Unexpected adjustPreferredModeId prologue if-eqz")
    v_arg = (units[0] >> 8) & 0xFF
    if units[2] != (0x000F | (v_arg << 8)):
        raise ValueError("Unexpected adjustPreferredModeId early return")
    if (units[3] & 0xFF) != 0x6E or (units[3] >> 12) != 1 or units[4] != mid_get_def:
        raise ValueError("Unexpected getCurrentDefaultRateId call in adjustPreferredModeId")
    if (units[6] & 0xFF) != 0x0A:
        raise ValueError("Unexpected move-result after getCurrentDefaultRateId")
    v_dst = (units[6] >> 8) & 0xFF
    if units[11] != (0x000F | (v_dst << 8)):
        raise ValueError("Unexpected final return in adjustPreferredModeId")

    unpatched_tail = pack_units(0x1071, mid_utils_def, v_dst, 0x000A | (v_dst << 8))
    patched_tail = insn_nop(4)
    tail_off = insns_off + 7 * 2
    actual = bytes(dex[tail_off:tail_off + 8])
    if actual == unpatched_tail:
        return "unpatched", tail_off, unpatched_tail, patched_tail
    if actual == patched_tail:
        return "patched", tail_off, unpatched_tail, patched_tail
    raise ValueError("Unexpected bytecode in adjustPreferredModeId")


def _locate_allow_group_switching(
    dex: bytes, code_map: dict[int, int]
) -> tuple[str, int, bytes, bytes]:
    specs_proto = (
        f"(Landroid/os/IBinder;IZ{RANGES_CLS}{RANGES_CLS}{IDLE_CFG_CLS}{WORK_DUR_CLS})V"
    )
    mid_lambda = find_method_id(
        dex,
        POLICY_CLS,
        "lambda$setDisplayConfigSpecs$5",
        f"(I{RANGES_CLS}F{DISPLAY_MODE_CLS})V",
    )
    mid_specs_init = find_method_id(dex, SPECS_CLS, "<init>", specs_proto)
    if mid_lambda not in code_map:
        raise ValueError("lambda$setDisplayConfigSpecs$5 code_item missing")
    _, ins, _, _, insns_off, units, _ = read_code_item(
        dex, code_map[mid_lambda], "lambda$setDisplayConfigSpecs$5"
    )
    if ins != 5:
        raise ValueError(f"Unexpected lambda$setDisplayConfigSpecs$5 ins={ins}")

    calls = []
    insns = []
    u = 0
    while u < len(units):
        w = dalvik_insn_width(units, u)
        if u + w > len(units):
            raise ValueError("Truncated instruction in lambda$setDisplayConfigSpecs$5")
        insns.append((u, w))
        if (units[u] & 0xFF) == 0x76 and units[u + 1] == mid_specs_init:
            calls.append(u)
        u += w

    if len(calls) != 1:
        raise ValueError(
            f"Expected 1 DesiredDisplayModeSpecs.<init> call in lambda$setDisplayConfigSpecs$5, found {len(calls)}"
        )
    call_u = calls[0]
    arg_cnt = (units[call_u] >> 8) & 0xFF
    if arg_cnt != 8:
        raise ValueError(f"Unexpected DesiredDisplayModeSpecs.<init> arg count {arg_cnt}")
    start_reg = units[call_u + 2]
    bool_reg = start_reg + 3
    if bool_reg > 0xF:
        raise ValueError(f"allowGroupSwitching register v{bool_reg} exceeds 4-bit const/4 range")

    def _writes_reg(idx_u: int, target: int) -> bool:
        word = units[idx_u]
        op = word & 0xFF
        if op in (0x01, 0x07, 0x20, 0x21, 0x23) or (0x52 <= op <= 0x58) or (0x7B <= op <= 0x8F) or (0xB0 <= op <= 0xCF) or (0xD0 <= op <= 0xD7):
            dst = (word >> 8) & 0xF
            wide_12x = (
                0x04, 0x53,
                0x7D, 0x7E, 0x80, 0x81, 0x83, 0x86, 0x88, 0x89, 0x8B,
                0xBB, 0xBC, 0xBD, 0xBE, 0xBF, 0xC0, 0xC1, 0xC2, 0xC3, 0xC4, 0xC5,
                0xCB, 0xCC, 0xCD, 0xCE, 0xCF,
            )
            return dst == target or (op in wide_12x and dst + 1 == target)
        if op == 0x04:
            dst = (word >> 8) & 0xF
            return dst == target or dst + 1 == target
        if op in (0x02, 0x05, 0x08, 0x0A, 0x0B, 0x0C, 0x0D, 0x1F, 0x22) or (0x13 <= op <= 0x1C) or (0x44 <= op <= 0x4A) or (0x60 <= op <= 0x66) or (0x90 <= op <= 0xAF) or (0xD8 <= op <= 0xE2):
            dst = (word >> 8) & 0xFF
            is_wide = op in (0x05, 0x0B, 0x16, 0x17, 0x18, 0x19, 0x45, 0x61) or (0x9B <= op <= 0xA5) or (0xAB <= op <= 0xAF)
            return dst == target or (is_wide and dst + 1 == target)
        if op in (0x03, 0x06, 0x09):
            dst = units[idx_u + 1]
            return dst == target or (op == 0x06 and dst + 1 == target)
        return False

    def _branch_targets(idx_u: int) -> list[int]:
        word = units[idx_u]
        op = word & 0xFF
        if op == 0x28:
            off = ((word >> 8) ^ 0x80) - 0x80
            return [idx_u + off]
        if op == 0x29 or (0x32 <= op <= 0x3D):
            raw_off = units[idx_u + 1]
            off = (raw_off ^ 0x8000) - 0x8000
            return [idx_u + off]
        if op == 0x2A:
            raw_off = units[idx_u + 1] | (units[idx_u + 2] << 16)
            off = (raw_off ^ 0x80000000) - 0x80000000
            return [idx_u + off]
        if op in (0x2B, 0x2C):
            raw_off = units[idx_u + 1] | (units[idx_u + 2] << 16)
            off = (raw_off ^ 0x80000000) - 0x80000000
            p_u = idx_u + off
            if 0 <= p_u and p_u + 2 <= len(units):
                ident = units[p_u]
                sz = units[p_u + 1]
                t_base = p_u + 4 if ident == 0x0100 else p_u + 2 + 2 * sz
                if ident in (0x0100, 0x0200) and t_base + 2 * sz <= len(units):
                    out_t = []
                    for k in range(sz):
                        traw = units[t_base + 2 * k] | (units[t_base + 2 * k + 1] << 16)
                        toff = (traw ^ 0x80000000) - 0x80000000
                        out_t.append(idx_u + toff)
                    return out_t
        return []

    const_u = None
    for idx_u, _ in reversed(insns):
        if idx_u >= call_u:
            continue
        word = units[idx_u]
        op = word & 0xFF
        if op == 0x12 and ((word >> 8) & 0xF) == bool_reg:
            const_u = idx_u
            break
        if (0x28 <= op <= 0x3D) or op in (0x0E, 0x0F, 0x10, 0x11, 0x27, 0x2B, 0x2C):
            break
        if _writes_reg(idx_u, bool_reg):
            break

    if const_u is None:
        raise ValueError(
            f"Could not find const/4 v{bool_reg} before DesiredDisplayModeSpecs.<init>"
        )

    for b_u, _ in insns:
        for tgt in _branch_targets(b_u):
            if const_u < tgt <= call_u:
                raise ValueError(
                    f"Branch at u=0x{b_u:x} targets 0x{tgt:x} inside (0x{const_u:x}, 0x{call_u:x}]"
                )

    val = (units[const_u] >> 12) & 0xF
    unpatched_bytes = insn_const4(bool_reg, 0)
    patched_bytes = insn_const4(bool_reg, 1)
    edit_off = insns_off + const_u * 2
    if val == 0:
        return "unpatched", edit_off, unpatched_bytes, patched_bytes
    if val == 1:
        return "patched", edit_off, unpatched_bytes, patched_bytes
    raise ValueError(f"Unexpected allowGroupSwitching const/4 value {val}")


def _locate_start_app_switch_boost(
    dex: bytes, code_map: dict[int, int]
) -> tuple[str, int, bytes, bytes]:
    mid_boost = find_method_id(dex, POLICY_CLS, "startAppSwitchBoost", f"({ACTIVITY_CLS})V")
    mid_set_specs = find_method_id(
        dex, POLICY_CLS, "setDisplayConfigSpecs", f"({DISPLAY_MODE_CLS}{SB_CLS})V"
    )
    mid_trace_begin = find_method_id(dex, TRACE_CLS, "traceBegin", "(JLjava/lang/String;)V")
    if mid_boost not in code_map:
        raise ValueError("startAppSwitchBoost code_item missing")
    _, ins, _, _, insns_off, units, try_ranges = read_code_item(
        dex, code_map[mid_boost], "startAppSwitchBoost"
    )
    if ins != 2:
        raise ValueError(f"Unexpected startAppSwitchBoost ins={ins}")

    set_calls = []
    trace_begins = []
    u = 0
    while u < len(units):
        w = dalvik_insn_width(units, u)
        if u + w > len(units):
            raise ValueError("Truncated instruction in startAppSwitchBoost")
        op = units[u] & 0xFF
        if op in (0x6E, 0x70) and units[u + 1] == mid_set_specs:
            set_calls.append(u)
        elif op == 0x71 and units[u + 1] == mid_trace_begin:
            trace_begins.append(u)
        u += w

    if len(set_calls) == 1:
        call_u = set_calls[0]
        if (units[call_u] & 0xFF) != 0x70 or (units[call_u] >> 12) != 3:
            raise ValueError("Unexpected invoke opcode for setDisplayConfigSpecs in startAppSwitchBoost")
        for t_start, t_end in try_ranges:
            if t_start < call_u + 3 and call_u < t_end:
                raise ValueError("setDisplayConfigSpecs call in startAppSwitchBoost overlaps try_item")
        edit_off = insns_off + call_u * 2
        orig = bytes(dex[edit_off:edit_off + 6])
        return "unpatched", edit_off, orig, insn_nop(3)

    if len(set_calls) == 0 and len(trace_begins) == 1:
        tb_u = trace_begins[0]
        nop_u = tb_u + 3
        if nop_u + 3 < len(units) and units[nop_u:nop_u + 3] == (0, 0, 0):
            overlaps_try = any(t_start < nop_u + 3 and nop_u < t_end for t_start, t_end in try_ranges)
            next_op = units[nop_u + 3] & 0xFF
            tid_sb = find_type_id(dex, SB_CLS)
            try:
                mid_trace_end = find_method_id(dex, TRACE_CLS, "traceEnd", "(J)V")
            except ValueError:
                mid_trace_end = None
            is_sb = next_op == 0x22 and nop_u + 4 < len(units) and units[nop_u + 4] == tid_sb
            is_te = (
                mid_trace_end is not None
                and (
                    (next_op == 0x71 and nop_u + 4 < len(units) and units[nop_u + 4] == mid_trace_end)
                    or (
                        next_op == 0x16
                        and nop_u + 6 < len(units)
                        and (units[nop_u + 5] & 0xFF) == 0x71
                        and units[nop_u + 6] == mid_trace_end
                    )
                )
            )
            if not overlaps_try and (is_sb or is_te):
                edit_off = insns_off + nop_u * 2
                return "patched", edit_off, b"", insn_nop(3)

    raise ValueError(
        f"Expected unique setDisplayConfigSpecs call in startAppSwitchBoost (found {len(set_calls)})"
    )


def locate_vrr_edits(dex: bytes) -> tuple[str, list[tuple[str, int, bytes, bytes]]]:
    validate_dex_header(dex, "classes3.dex")
    try:
        code_map = get_class_method_code_offsets(dex, POLICY_CLS)
        e1 = _locate_adjust_preferred_mode_id(dex, code_map)
        e2 = _locate_allow_group_switching(dex, code_map)
        e3 = _locate_start_app_switch_boost(dex, code_map)
    except struct.error as exc:
        raise ValueError(f"Malformed DEX structure: {exc}") from exc

    statuses = {e1[0], e2[0], e3[0]}
    if len(statuses) != 1:
        raise ValueError(f"Inconsistent patch state across VRR targets: {(e1[0], e2[0], e3[0])}")
    status = next(iter(statuses))
    items = [
        ("adjustPreferredModeId", e1[1], e1[2], e1[3]),
        ("lambda$setDisplayConfigSpecs$5", e2[1], e2[2], e2[3]),
        ("startAppSwitchBoost", e3[1], e3[2], e3[3]),
    ]
    return status, items


def check(jar: bytes) -> tuple[str, list[tuple[str, int, int]]]:
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        if "classes3.dex" not in archive.namelist():
            raise ValueError("JAR does not contain classes3.dex")
        entry = archive.getinfo("classes3.dex")
        locate_stored_dex_in_zip(jar, entry)
        dex = archive.read(entry)
    validate_dex_header(dex, entry.filename)
    status, items = locate_vrr_edits(dex)
    return status, [(name, off, len(repl)) for name, off, _, repl in items]


def patch(jar: bytes) -> tuple[bytes, list[tuple[int, bytes]]]:
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        if "classes3.dex" not in archive.namelist():
            raise ValueError("JAR does not contain classes3.dex")
        entry = archive.getinfo("classes3.dex")
        locate_stored_dex_in_zip(jar, entry)
        dex = bytearray(archive.read(entry))

    validate_dex_header(dex, entry.filename)
    status, items = locate_vrr_edits(dex)
    if status != "unpatched":
        raise ValueError("oplus-services VRR Auto-select hooks are already patched")

    dex_edits = [(off, repl) for _, off, _, repl in items]
    edits = finalize_dex_edits(jar, entry, dex, dex_edits)
    edits.sort(key=lambda item: item[0])
    out = bytearray(jar)
    for offset, replacement in edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), edits


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


def print_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> None:
    print("coloros_oplus_services_vrr_expected() {")
    print('    case "$1" in')
    print(f"        {source_sha256})")
    print(f"            echo {patched_sha256} ;;")
    print("        *) return 1 ;;")
    print("    esac")
    print("}")
    print("coloros_oplus_services_vrr_patch() ( # <source oplus-services jar> <temporary JAR>")
    print('    case "$($BB sha256sum "$1" | cut -d\' \' -f1)" in')
    print(f"        {source_sha256})")
    print('            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&')
    for index, (offset, replacement) in enumerate(edits):
        joiner = "|| return 1" if index == len(edits) - 1 else "&&"
        print(
            f"            printf '{shell_octal(replacement)}' | "
            f'$BB dd of="$2" bs=1 seek={offset} conv=notrunc 2>/dev/null {joiner}'
        )
    print(f"            expected={patched_sha256}")
    print("            ;;")
    print("        *) return 1 ;;")
    print("    esac")
    print('    [ "$($BB sha256sum "$2" | cut -d\' \' -f1)" = "$expected" ]')
    print(")")


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-vrr-auto-runtime-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    mode_group = parser.add_mutually_exclusive_group()
    mode_group.add_argument("--check", action="store_true", help="Verify target methods and print patch status")
    mode_group.add_argument("--patch", action="store_true", help="Patch input JAR to output JAR")
    mode_group.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd functions")
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    args = parser.parse_args()

    source = args.input.read_bytes()
    if args.check:
        if args.output:
            parser.error("--check does not take an output path")
        status, summary = check(source)
        desc = ", ".join(f"{name}@0x{off:x}({sz}B)" for name, off, sz in summary)
        print(f"OK: {status} (sha256={sha256(source)}, {desc})")
        return

    if args.patch and not args.output:
        parser.error("--patch requires an output path")

    patched, edits = patch(source)
    if args.output:
        args.output.write_bytes(patched)
    if args.shell:
        print_shell_case(sha256(source), sha256(patched), edits)
    else:
        print(f"{sha256(source)} -> {sha256(patched)} ({len(edits)} spans)")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error) as exc:
        sys.exit(f"coloros-vrr-auto-runtime-patch: {exc}")
