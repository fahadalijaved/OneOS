#!/usr/bin/env python3
"""In-place DEX patcher for ColorOS services_patched.jar Face ID enrollment frame filtering.

Why this runtime patch is needed on pinned ColorOS 17 sets (e.g. x9u-in-1105-sultra):
1. Samsung's AIDL Face HAL emits vendor acquisition hints (acquiredInfo=22, vendorCode>=1000,
   such as 1012/1014/1050/1051) through ISessionCallback.onEnrollmentFrame(EnrollmentFrame),
   which routes via AidlResponseHandler.lambda$onEnrollmentFrame$3 ->
   FaceEnrollClient.onEnrollmentFrame(FaceEnrollFrame), bypassing FaceEnrollClient.onAcquired(II)V.
2. ColorOS's Settings (ScreenLockFaceEnrollController.handleEnrollmentHelp) counts each new hint
   as a failed frame (mFailedCount++) and cancels enrollment at 5.
3. Because x9u-in-1105-sultra pins services_patched.jar externally via sha256/remote.txt, this tool
   patches AidlResponseHandler.lambda$onEnrollmentFrame$3 in-place in classes.dex (ZIP_STORED) of
   either services_patched.jar or oneos_services_patched.jar (post fod_wake/freezer patches) by
   replacing the 72-byte StringBuilder/Slog.w skip branch with a OneOSGuestFp.on()Z + (22, >= 1000)
   early-return guard, updating DEX SHA-1/Adler32 and ZIP local/central CRC32.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


FACE_CLS = "Lcom/android/server/biometrics/sensors/face/aidl/AidlResponseHandler;"
EXT_CLS = "Lcom/android/server/biometrics/sensors/face/aidl/IFaceAidlResponseHandlerExt;"
GUEST_FP_CLS = "Lcom/android/server/locksettings/OneOSGuestFp;"


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const16(reg: int, val: int) -> bytes:
    return pack_units(0x0013 | ((reg & 0xFF) << 8), val & 0xFFFF)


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


def insn_return_void() -> bytes:
    return pack_units(0x000E)


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_if_nez(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0039 | ((reg & 0xFF) << 8), offset)


def insn_if_ne(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0033 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_if_lt(r_a: int, r_b: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0034 | ((r_a & 0xF) << 8) | ((r_b & 0xF) << 12), offset)


def insn_invoke_virtual_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x106E, method_idx, r0 & 0xF)


def insn_invoke_virtual_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x206E, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_direct_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x1070, method_idx, r0 & 0xF)


def insn_invoke_static_0(method_idx: int) -> bytes:
    return pack_units(0x0071, method_idx, 0)


def insn_invoke_static_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x2071, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_interface_3(method_idx: int, r0: int, r1: int, r2: int) -> bytes:
    return pack_units(0x3072, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4) | ((r2 & 0xF) << 8))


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


def _build_branch_sequences(dex: bytes) -> tuple[bytes, bytes, bytes]:
    mid_guestfp_on = find_method_id(dex, GUEST_FP_CLS, "on", "()Z")
    mid_ext_on_acq = find_method_id(dex, EXT_CLS, "onAcquired", "(II)Z")
    tid_sb = find_type_id(dex, "Ljava/lang/StringBuilder;")
    mid_sb_init = find_method_id(dex, "Ljava/lang/StringBuilder;", "<init>", "()V")
    mid_sb_append_str = find_method_id(
        dex, "Ljava/lang/StringBuilder;", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
    )
    mid_sb_append_int = find_method_id(
        dex, "Ljava/lang/StringBuilder;", "append", "(I)Ljava/lang/StringBuilder;"
    )
    mid_sb_to_str = find_method_id(dex, "Ljava/lang/StringBuilder;", "toString", "()Ljava/lang/String;")
    mid_slog_w = find_method_id(dex, "Landroid/util/Slog;", "w", "(Ljava/lang/String;Ljava/lang/String;)I")
    sid_skip = find_string_id(dex, "skip enrollment frame return: ")
    sid_comma = find_string_id(dex, ", ")

    prefix = insn_invoke_interface_3(mid_ext_on_acq, 4, 2, 3) + insn_move_result(4)

    body_after_if = (
        insn_new_instance(4, tid_sb)
        + insn_invoke_direct_1(mid_sb_init, 4)
        + insn_const_string_auto(5, sid_skip)
        + insn_invoke_virtual_2(mid_sb_append_str, 4, 5)
        + insn_move_result_obj(4)
        + insn_invoke_virtual_2(mid_sb_append_int, 4, 2)
        + insn_move_result_obj(4)
        + insn_const_string_auto(5, sid_comma)
        + insn_invoke_virtual_2(mid_sb_append_str, 4, 5)
        + insn_move_result_obj(4)
        + insn_invoke_virtual_2(mid_sb_append_int, 4, 3)
        + insn_move_result_obj(4)
        + insn_invoke_virtual_1(mid_sb_to_str, 4)
        + insn_move_result_obj(4)
        + insn_invoke_static_2(mid_slog_w, 0, 4)
        + insn_return_void()
    )
    branch_units = 2 + len(body_after_if) // 2
    orig_branch = insn_if_eqz(4, branch_units) + body_after_if
    if branch_units < 17:
        raise ValueError(f"Branch space too small ({branch_units} units)")

    nop_units = branch_units - 17
    repl_branch = (
        insn_if_nez(4, 0x10)
        + insn_invoke_static_0(mid_guestfp_on)
        + insn_move_result(4)
        + insn_if_eqz(4, branch_units - 6)
        + insn_const16(4, 22)
        + insn_if_ne(2, 4, branch_units - 10)
        + insn_const16(4, 1000)
        + insn_if_lt(3, 4, branch_units - 14)
        + insn_return_void()
        + insn_nop(nop_units)
    )
    if len(repl_branch) != len(orig_branch):
        raise AssertionError("Replacement branch length mismatch")
    return prefix, orig_branch, repl_branch


def locate_lambda_on_enrollment_frame(dex: bytes) -> tuple[str, int, bytes, bytes]:
    validate_dex_header(dex)
    try:
        prefix, orig_branch, repl_branch = _build_branch_sequences(dex)
    except struct.error as exc:
        raise ValueError(f"Malformed DEX structure: {exc}") from exc
    anchor_unpatched = prefix + orig_branch
    anchor_patched = prefix + repl_branch

    u_hits = []
    pos = 0
    while True:
        idx = dex.find(anchor_unpatched, pos)
        if idx < 0:
            break
        u_hits.append(idx)
        pos = idx + 2

    p_hits = []
    pos = 0
    while True:
        idx = dex.find(anchor_patched, pos)
        if idx < 0:
            break
        p_hits.append(idx)
        pos = idx + 2

    if len(u_hits) == 1 and len(p_hits) == 0:
        status = "unpatched"
        anchor_pos = u_hits[0]
    elif len(p_hits) == 1 and len(u_hits) == 0:
        status = "patched"
        anchor_pos = p_hits[0]
    else:
        raise ValueError(
            f"Expected unique AidlResponseHandler.lambda$onEnrollmentFrame$3 branch "
            f"(unpatched={len(u_hits)}, patched={len(p_hits)})"
        )

    branch_off = anchor_pos + len(prefix)
    code_start = branch_off - 0x20 * 2
    if code_start < 16:
        raise ValueError("Invalid code_item offset for AidlResponseHandler.lambda$onEnrollmentFrame$3")
    regs, ins, outs, tries = struct.unpack_from("<HHHH", dex, code_start - 16)
    insns = struct.unpack_from("<I", dex, code_start - 4)[0]
    expected_insns = 40 + len(orig_branch) // 2
    if (regs, ins, tries, insns) != (8, 2, 0, expected_insns) or outs < 3:
        raise ValueError(
            f"Unexpected lambda$onEnrollmentFrame$3 code_item header: "
            f"regs={regs}, ins={ins}, outs={outs}, tries={tries}, insns={insns}"
        )
    return status, branch_off, orig_branch, repl_branch


def check(jar: bytes) -> tuple[str, int, int]:
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        if "classes.dex" not in archive.namelist():
            raise ValueError("JAR does not contain classes.dex")
        entry = archive.getinfo("classes.dex")
        locate_stored_dex_in_zip(jar, entry)
        dex = archive.read(entry)
    validate_dex_header(dex, entry.filename)
    status, branch_off, orig_branch, _ = locate_lambda_on_enrollment_frame(dex)
    return status, branch_off, len(orig_branch)


def patch(jar: bytes) -> tuple[bytes, list[tuple[int, bytes]]]:
    with zipfile.ZipFile(BytesIO(jar)) as archive:
        if "classes.dex" not in archive.namelist():
            raise ValueError("JAR does not contain classes.dex")
        entry = archive.getinfo("classes.dex")
        locate_stored_dex_in_zip(jar, entry)
        dex = bytearray(archive.read(entry))

    validate_dex_header(dex, entry.filename)
    status, branch_off, _, repl_branch = locate_lambda_on_enrollment_frame(dex)
    if status != "unpatched":
        raise ValueError("AidlResponseHandler.lambda$onEnrollmentFrame$3 is already patched")

    edits = finalize_dex_edits(jar, entry, dex, [(branch_off, repl_branch)])
    edits.sort(key=lambda item: item[0])
    out = bytearray(jar)
    for offset, replacement in edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), edits


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


def print_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> None:
    print("coloros_face_enroll_expected() {")
    print('    case "$1" in')
    print(f"        {source_sha256})")
    print(f"            echo {patched_sha256} ;;")
    print("        *) return 1 ;;")
    print("    esac")
    print("}")
    print("coloros_face_enroll_patch() ( # <source services jar> <temporary JAR>")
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
        sys.exit(f"coloros-face-enroll-runtime-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    mode_group = parser.add_mutually_exclusive_group()
    mode_group.add_argument("--check", action="store_true", help="Verify target method and print patch status")
    mode_group.add_argument("--patch", action="store_true", help="Patch input JAR to output JAR")
    mode_group.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd functions")
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    args = parser.parse_args()

    source = args.input.read_bytes()
    if args.check:
        if args.output:
            parser.error("--check does not take an output path")
        status, branch_off, branch_len = check(source)
        print(f"OK: {status} (sha256={sha256(source)}, classes.dex+0x{branch_off:x}, {branch_len}B)")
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
        sys.exit(f"coloros-face-enroll-runtime-patch: {exc}")
