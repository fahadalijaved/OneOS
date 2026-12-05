#!/usr/bin/env python3
"""In-place DEX patcher for ColorOS Settings.apk Face ID camera preview aspect-ratio fix.

Why Face ID registration camera preview is squished/distorted on Samsung hosts:
1. ColorOS Settings.apk (res/layout/face_enroll_2d.xml) creates a square 320dp x 320dp
   (900x900 px at 450 dpi) SurfaceView inside mPreviewLayout (FrameLayout, clipChildren=true),
   masked by MaskTranslationView (320dp x 320dp) to a 264dp concentric circle.
2. Samsung's libFaceService.so (FaceDisplayManager) captures 640x480 (4:3 landscape, sensor
   orientation 270 -> NATIVE_WINDOW_SET_BUFFERS_TRANSFORM = ROT_90 | FLIP_H) and calls
   ANativeWindow::perform(SET_SCALING_MODE = SCALE_TO_WINDOW, SET_BUFFERS_DIMENSIONS = surfaceW,H),
   scaling 640x480 into 900x900 via libyuv::I420Scale without aspect-preserving crop.
3. Because Settings.apk (~281 MB) exceeds the 268 MB receiveMax installer limit, this tool
   patches classes13.dex (ZIP_STORED) in-place (preserving the APK Signing Block intact) in two
   LogUtils.d call sites of com.oplus.settings.feature.face.FaceEnrollNewActivity:
   - addSurfaceView()V: replace the 7-unit LogUtils.d with mSurfaceHolder.setFixedSize(640, 480)
     so FaceDisplayManager::isNeedResize() returns false and feeds clean 640x480 (rotated 480x640).
   - updateView(EnrollStatus)V: replace the 31-unit LogUtils.d StringBuilder log with
     if (mSurfaceView != null) mSurfaceView.setScaleY(4.0f / 3.0f) so net on-screen display
     scaling has exact 1.0000:1.0000 aspect parity while mPreviewLayout clips to 900x900.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import re
import struct
import sys
import zipfile
import zlib


ACTIVITY_CLS = "Lcom/oplus/settings/feature/face/FaceEnrollNewActivity;"
ENROLL_STATUS_CLS = "Lcom/oplus/settings/feature/face/FaceEnrollNewActivity$EnrollStatus;"
LOG_UTILS_CLS = "Lcom/oplus/settings/utils/LogUtils;"
PREVIEW_SCALE_Y_BITS = 0x3FAAAAAB  # 4.0f / 3.0f


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const4(reg: int, val: int) -> bytes:
    return pack_units(0x0012 | ((reg & 0xF) << 8) | ((val & 0xF) << 12))


def insn_const16(reg: int, val: int) -> bytes:
    return pack_units(0x0013 | ((reg & 0xFF) << 8), val & 0xFFFF)


def insn_const32(reg: int, val: int) -> bytes:
    return pack_units(0x0014 | ((reg & 0xFF) << 8), val & 0xFFFF, (val >> 16) & 0xFFFF)


def insn_const_string_auto(reg: int, sid: int) -> bytes:
    if sid > 0xFFFF:
        return pack_units(0x001B | ((reg & 0xFF) << 8), sid & 0xFFFF, (sid >> 16) & 0xFFFF)
    return pack_units(0x001A | ((reg & 0xFF) << 8), sid & 0xFFFF)


def insn_new_instance(reg: int, tid: int) -> bytes:
    return pack_units(0x0022 | ((reg & 0xFF) << 8), tid & 0xFFFF)


def insn_move_result(reg: int) -> bytes:
    return pack_units(0x000A | ((reg & 0xFF) << 8))


def insn_move_result_obj(reg: int) -> bytes:
    return pack_units(0x000C | ((reg & 0xFF) << 8))


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_iget_obj(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0054 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iget_bool(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0055 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput_obj(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x005B | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_invoke_virtual_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x106E, method_idx, r0 & 0xF)


def insn_invoke_virtual_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x206E, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_direct_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1070, method_idx, r0 & 0xF)


def insn_invoke_static_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2071, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_interface_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2072, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_interface_3(method_idx: int, r0: int, r1: int, r2: int) -> bytes:
    return pack_units(
        0x3072,
        method_idx,
        (r0 & 0xF) | ((r1 & 0xF) << 4) | ((r2 & 0xF) << 8),
    )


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
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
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
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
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


def find_type_id(dex: bytes, desc: str) -> int:
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    _validate_dex_section(dex, "type_ids", type_ids_size, type_ids_off, 4)
    sid = find_string_id(dex, desc)
    for tid in range(type_ids_size):
        if struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0] == sid:
            return tid
    raise ValueError(f"Type {desc!r} not found in DEX")


def get_type_desc(dex: bytes, tid: int) -> str:
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
    type_ids_size, type_ids_off = struct.unpack_from("<II", dex, 64)
    _validate_dex_section(dex, "type_ids", type_ids_size, type_ids_off, 4)
    if tid >= type_ids_size:
        raise ValueError(f"Invalid type index {tid}")
    sid = struct.unpack_from("<I", dex, type_ids_off + tid * 4)[0]
    return get_dex_string(dex, sid)


def get_proto_desc(dex: bytes, pid: int) -> str:
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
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


def find_field_id(dex: bytes, cls_desc: str, field_name: str, type_desc: str | None = None) -> int:
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
    field_ids_size, field_ids_off = struct.unpack_from("<II", dex, 80)
    _validate_dex_section(dex, "field_ids", field_ids_size, field_ids_off, 8)
    tid_cls = find_type_id(dex, cls_desc)
    sid_name = find_string_id(dex, field_name)
    tid_type = find_type_id(dex, type_desc) if type_desc is not None else None
    matches = []
    for fid in range(field_ids_size):
        cidx, tidx, nidx = struct.unpack_from("<HHI", dex, field_ids_off + fid * 8)
        if cidx == tid_cls and nidx == sid_name:
            if tid_type is None or tidx == tid_type:
                matches.append(fid)
    if len(matches) != 1:
        raise ValueError(f"Expected 1 field {cls_desc}.{field_name}, found {len(matches)}")
    return matches[0]


def find_method_id(dex: bytes, cls_desc: str, meth_name: str, proto_desc: str | None = None) -> int:
    if len(dex) < 112:
        raise ValueError("DEX buffer smaller than 112-byte header")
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


def locate_stored_dex_in_apk(apk: bytes, entry: zipfile.ZipInfo) -> tuple[int, int, int]:
    def word(offset: int) -> int:
        return struct.unpack_from("<I", apk, offset)[0]

    if len(apk) < 22:
        raise ValueError("Truncated ZIP archive")
    try:
        local = entry.header_offset
        if local < 0 or local + 30 > len(apk) or apk[local:local + 4] != b"PK\x03\x04":
            raise ValueError(f"Invalid local header offset for {entry.filename}")
        flags, method = struct.unpack_from("<HH", apk, local + 6)
        if (flags & 8) or method != zipfile.ZIP_STORED or word(local + 14) != entry.CRC:
            raise ValueError(f"Expected a stored {entry.filename} with its CRC in the local header")
        name_bytes, extra_bytes = struct.unpack_from("<HH", apk, local + 26)
        dex_start = local + 30 + name_bytes + extra_bytes
        if dex_start > len(apk):
            raise ValueError(f"Truncated local entry data for {entry.filename}")

        search_start = max(0, len(apk) - 65557)
        pos = len(apk)
        eocd = -1
        while True:
            cand = apk.rfind(b"PK\x05\x06", search_start, pos)
            if cand < 0:
                break
            if cand + 22 <= len(apk):
                cand_comment_len = struct.unpack_from("<H", apk, cand + 20)[0]
                if cand + 22 + cand_comment_len == len(apk):
                    eocd = cand
                    break
            pos = cand + 3
        if eocd < 0:
            raise ValueError("Missing or malformed ZIP end-of-central-directory record")
        disk, cd_disk, disk_entries, total_entries, cd_size, cd_off, comment_len = struct.unpack_from("<HHHHIIH", apk, eocd + 4)
        if (
            disk != 0
            or cd_disk != 0
            or disk_entries == 0xFFFF
            or total_entries == 0xFFFF
            or cd_off == 0xFFFFFFFF
            or cd_size == 0xFFFFFFFF
        ):
            raise ValueError("Multi-disk or ZIP64 archive is not supported")
        if eocd + 22 + comment_len != len(apk) or cd_off + cd_size > eocd:
            raise ValueError("Malformed ZIP central directory bounds")

        central = cd_off
        cd_end = cd_off + cd_size
        while central < cd_end and central + 46 <= eocd and apk[central:central + 4] == b"PK\x01\x02":
            if word(central + 42) == local:
                return local, dex_start, central
            central += 46 + sum(struct.unpack_from("<HHH", apk, central + 28))
    except struct.error as exc:
        raise ValueError(f"Malformed ZIP structure for {entry.filename}: {exc}") from exc
    raise ValueError(f"{entry.filename} is missing from the central directory")


def finalize_dex_edits(
    apk: bytes,
    entry: zipfile.ZipInfo,
    dex: bytearray,
    dex_edits: list[tuple[int, bytes]],
) -> list[tuple[int, bytes]]:
    size = validate_dex_header(dex, entry.filename)

    for pos, repl in dex_edits:
        dex[pos:pos + len(repl)] = repl

    dex[12:32] = hashlib.sha1(dex[32:size]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:size]))

    local, dex_start, central = locate_stored_dex_in_apk(apk, entry)
    crc = struct.pack("<I", zlib.crc32(dex))
    out = [
        (local + 14, crc),
        (dex_start + 8, bytes(dex[8:32])),
    ]
    for pos, repl in sorted(dex_edits):
        out.append((dex_start + pos, repl))
    out.append((central + 16, crc))
    return out


def _find_unique(buf: bytes, needle: bytes) -> list[int]:
    hits = []
    pos = 0
    while True:
        idx = buf.find(needle, pos)
        if idx < 0:
            break
        hits.append(idx)
        pos = idx + 2
    return hits


def locate_face_preview_edits(dex: bytes) -> tuple[str, list[tuple[int, bytes]]]:
    validate_dex_header(dex)
    try:
        return _locate_face_preview_edits_impl(dex)
    except struct.error as exc:
        raise ValueError(f"Malformed DEX structure: {exc}") from exc


def _locate_face_preview_edits_impl(dex: bytes) -> tuple[str, list[tuple[int, bytes]]]:
    sid_tag = find_string_id(dex, "FaceEnrollNewActivity")
    sid_add_msg = find_string_id(dex, "addSurfaceView -- setPreviewSurface")
    sid_upd_from = find_string_id(dex, "updateView -- from ")
    sid_upd_to = find_string_id(dex, " to new status: ")
    tid_sb = find_type_id(dex, "Ljava/lang/StringBuilder;")
    mid_log_d = find_method_id(dex, LOG_UTILS_CLS, "d", "(Ljava/lang/String;Ljava/lang/String;)V")
    mid_add_cb = find_method_id(
        dex, "Landroid/view/SurfaceHolder;", "addCallback", "(Landroid/view/SurfaceHolder$Callback;)V"
    )
    mid_set_fixed = find_method_id(dex, "Landroid/view/SurfaceHolder;", "setFixedSize", "(II)V")
    mid_set_scale_y = find_method_id(dex, "Landroid/view/View;", "setScaleY", "(F)V")
    mid_sb_init = find_method_id(dex, "Ljava/lang/StringBuilder;", "<init>", "()V")
    mid_sb_append_str = find_method_id(
        dex, "Ljava/lang/StringBuilder;", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
    )
    mid_sb_append_obj = find_method_id(
        dex, "Ljava/lang/StringBuilder;", "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;"
    )
    mid_sb_to_str = find_method_id(dex, "Ljava/lang/StringBuilder;", "toString", "()Ljava/lang/String;")
    mid_enum_ordinal = find_method_id(dex, "Ljava/lang/Enum;", "ordinal", "()I")
    fid_m_surface_view = find_field_id(dex, ACTIVITY_CLS, "mSurfaceView", "Landroid/view/SurfaceView;")
    fid_m_is_surface_added = find_field_id(dex, ACTIVITY_CLS, "mIsSurfaceAdded", "Z")
    fid_m_enroll_status = find_field_id(dex, ACTIVITY_CLS, "mEnrollStatus", ENROLL_STATUS_CLS)

    # 1. FaceEnrollNewActivity.addSurfaceView()V:
    #    before: invoke-interface {v0, v1}, SurfaceHolder.addCallback
    #    target: LogUtils.d("FaceEnrollNewActivity", "addSurfaceView -- setPreviewSurface")
    #    after:  iget-boolean v0, v3, mIsSurfaceAdded
    add_pre = insn_invoke_interface_2(mid_add_cb, 0, 1)
    add_orig = (
        insn_const_string_auto(0, sid_tag)
        + insn_const_string_auto(1, sid_add_msg)
        + insn_invoke_static_2(mid_log_d, 0, 1)
    )
    add_post = insn_iget_bool(0, 3, fid_m_is_surface_added)
    add_units = len(add_orig) // 2
    if add_units < 7:
        raise ValueError(f"addSurfaceView target too small ({add_units} units)")
    add_repl = (
        insn_const16(1, 640)
        + insn_const16(2, 480)
        + insn_invoke_interface_3(mid_set_fixed, 0, 1, 2)
        + insn_nop(add_units - 7)
    )

    u_add = _find_unique(dex, add_pre + add_orig + add_post)
    p_add = _find_unique(dex, add_pre + add_repl + add_post)
    if len(u_add) == 1 and len(p_add) == 0:
        add_status = "unpatched"
        add_off = u_add[0] + len(add_pre)
    elif len(p_add) == 1 and len(u_add) == 0:
        add_status = "patched"
        add_off = p_add[0] + len(add_pre)
    else:
        raise ValueError(
            f"Expected unique FaceEnrollNewActivity.addSurfaceView site "
            f"(unpatched={len(u_add)}, patched={len(p_add)})"
        )

    add_code_start = add_off - 0x16 * 2
    if add_code_start < 16:
        raise ValueError("Invalid addSurfaceView code_item offset")
    regs_a, ins_a, outs_a, tries_a = struct.unpack_from("<HHHH", dex, add_code_start - 16)
    insns_a = struct.unpack_from("<I", dex, add_code_start - 4)[0]
    if (regs_a, ins_a, tries_a, insns_a) != (4, 1, 0, 37 + add_units) or outs_a < 3:
        raise ValueError(
            f"Unexpected addSurfaceView code_item header: "
            f"regs={regs_a}, ins={ins_a}, outs={outs_a}, tries={tries_a}, insns={insns_a}"
        )

    # 2. FaceEnrollNewActivity.updateView(EnrollStatus)V:
    #    before: iget-object v0, v6, mEnrollStatus; iput-object v7, v6, mEnrollStatus
    #    target: StringBuilder("updateView -- from " + v0 + " to new status: " + v7) + LogUtils.d
    #    after:  invoke-virtual {v7}, Enum.ordinal(); move-result v7; const/4 v1, 0
    upd_pre = insn_iget_obj(0, 6, fid_m_enroll_status) + insn_iput_obj(7, 6, fid_m_enroll_status)
    upd_orig = (
        insn_new_instance(1, tid_sb)
        + insn_invoke_direct_1(mid_sb_init, 1)
        + insn_const_string_auto(2, sid_upd_from)
        + insn_invoke_virtual_2(mid_sb_append_str, 1, 2)
        + insn_invoke_virtual_2(mid_sb_append_obj, 1, 0)
        + insn_const_string_auto(2, sid_upd_to)
        + insn_invoke_virtual_2(mid_sb_append_str, 1, 2)
        + insn_invoke_virtual_2(mid_sb_append_obj, 1, 7)
        + insn_invoke_virtual_1(mid_sb_to_str, 1)
        + insn_move_result_obj(1)
        + insn_const_string_auto(2, sid_tag)
        + insn_invoke_static_2(mid_log_d, 2, 1)
    )
    upd_post = insn_invoke_virtual_1(mid_enum_ordinal, 7) + insn_move_result(7) + insn_const4(1, 0)
    upd_units = len(upd_orig) // 2
    if upd_units < 10:
        raise ValueError(f"updateView target too small ({upd_units} units)")
    upd_repl_body = (
        insn_iget_obj(1, 6, fid_m_surface_view)
        + insn_if_eqz(1, upd_units - 2)
        + insn_const32(2, PREVIEW_SCALE_Y_BITS)
        + insn_invoke_virtual_2(mid_set_scale_y, 1, 2)
    )
    upd_repl = upd_repl_body + insn_nop(upd_units - len(upd_repl_body) // 2)

    u_upd = _find_unique(dex, upd_pre + upd_orig + upd_post)
    p_upd = _find_unique(dex, upd_pre + upd_repl + upd_post)
    if len(u_upd) == 1 and len(p_upd) == 0:
        upd_status = "unpatched"
        upd_off = u_upd[0] + len(upd_pre)
    elif len(p_upd) == 1 and len(u_upd) == 0:
        upd_status = "patched"
        upd_off = p_upd[0] + len(upd_pre)
    else:
        raise ValueError(
            f"Expected unique FaceEnrollNewActivity.updateView site "
            f"(unpatched={len(u_upd)}, patched={len(p_upd)})"
        )

    upd_code_start = upd_off - len(upd_pre)
    if upd_code_start < 16:
        raise ValueError("Invalid updateView code_item offset")
    regs_u, ins_u, outs_u, tries_u = struct.unpack_from("<HHHH", dex, upd_code_start - 16)
    insns_u = struct.unpack_from("<I", dex, upd_code_start - 4)[0]
    if (regs_u, ins_u, tries_u, insns_u) != (8, 2, 0, 300 + upd_units) or outs_u < 4:
        raise ValueError(
            f"Unexpected updateView code_item header: "
            f"regs={regs_u}, ins={ins_u}, outs={outs_u}, tries={tries_u}, insns={insns_u}"
        )

    if add_status != upd_status:
        raise ValueError(f"Mixed patch state: addSurfaceView={add_status}, updateView={upd_status}")

    return add_status, [(add_off, add_repl), (upd_off, upd_repl)]


def _select_target_dex(archive: zipfile.ZipFile) -> zipfile.ZipInfo:
    dex_entries = [
        info for info in archive.infolist()
        if re.fullmatch(r"classes\d*\.dex", info.filename)
    ]
    hits = []
    marker = b"addSurfaceView -- setPreviewSurface"
    for info in dex_entries:
        if marker in archive.read(info):
            hits.append(info)
    if len(hits) != 1:
        raise ValueError(f"Expected 1 DEX containing {marker.decode()!r}, found {len(hits)}")
    return hits[0]


def check(apk: bytes) -> tuple[str, str, list[tuple[int, int]]]:
    with zipfile.ZipFile(BytesIO(apk)) as archive:
        entry = _select_target_dex(archive)
        locate_stored_dex_in_apk(apk, entry)
        dex = archive.read(entry)
    validate_dex_header(dex, entry.filename)
    status, edits = locate_face_preview_edits(dex)
    spans = [(off, len(repl)) for off, repl in edits]
    return status, entry.filename, spans


def patch(apk: bytes) -> tuple[bytes, list[tuple[int, bytes]]]:
    with zipfile.ZipFile(BytesIO(apk)) as archive:
        entry = _select_target_dex(archive)
        locate_stored_dex_in_apk(apk, entry)
        dex = bytearray(archive.read(entry))

    validate_dex_header(dex, entry.filename)
    status, dex_edits = locate_face_preview_edits(dex)
    if status != "unpatched":
        raise ValueError(f"FaceEnrollNewActivity in {entry.filename} is already patched")

    all_edits = sorted(finalize_dex_edits(apk, entry, dex, dex_edits), key=lambda item: item[0])
    out = bytearray(apk)
    for offset, replacement in all_edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), all_edits


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


def print_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> None:
    print("coloros_settings_face_expected() {")
    print('    case "$1" in')
    print(f"        {source_sha256})")
    print(f"            echo {patched_sha256} ;;")
    print("        *) return 1 ;;")
    print("    esac")
    print("}")
    print("coloros_settings_face_patch() ( # <pinned Settings.apk> <temporary APK>")
    print('    case "$($BB sha256sum "$1" | cut -d\' \' -f1)" in')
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
    print("        *) return 1 ;;")
    print("    esac")
    print('    [ "$($BB sha256sum "$2" | cut -d\' \' -f1)" = "$expected" ]')
    print(")")


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-settings-face-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    mode_group = parser.add_mutually_exclusive_group()
    mode_group.add_argument("--check", action="store_true", help="Verify target methods and print patch status")
    mode_group.add_argument("--patch", action="store_true", help="Patch input Settings.apk to output APK")
    mode_group.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd functions")
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    args = parser.parse_args()

    source = args.input.read_bytes()
    if args.check:
        if args.output:
            parser.error("--check does not take an output path")
        status, dex_name, spans = check(source)
        span_desc = ", ".join(f"0x{off:x}({sz}B)" for off, sz in spans)
        print(f"OK: {status} ({dex_name}: {span_desc}, sha256={sha256(source)})")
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
        sys.exit(f"coloros-settings-face-patch: {exc}")
