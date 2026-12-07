#!/usr/bin/env python3
"""Generate the in-place APK patch for ColorOS KeyguardPersonalityClocks Red "1" clock style.

Why KeyguardPersonalityClocks.apk needs patching on ColorOS / OPPO builds:
When "Show \"1\" in red on clock" (`Settings.System.oneplus_red_one_enable`) is toggled on in
Wallpapers & style, `KeyguardPersonalityClocks` (`OnePlusRedOneSwitchObserver`) already watches
`oneplus_red_one_enable` directly with no brand check, and renders the red "1" span/layer
(`OnePlusUtils.getOnePlusRedOneSpan`). However, 4 sites in `classes.dex` and `classes2.dex` gate
observer registration and red-layer rendering on `Ls5/a;.a:Z` (`ro.oplus.image.system_ext.brand
== "oneplus"`). Flipping `Ls5/a;.a` globally would alter OPPO Find X9U clock layouts, fonts,
and weather icons (`ClockViewRootModel`, `ExtraInfoManager`, `CommonUtils.getFontPath`), so we
instead NOP only the 4 Red-One `if-eqz` checks:
- `classes.dex`: `BaseClockImpl._init_$lambda$8` (registers `OnePlusRedOneSwitchObserver`)
- `classes2.dex`: `DigitalClockImpl._init_$lambda$4` (registers `OnePlusRedOneSwitchObserver`)
- `classes2.dex`: `DigitalClockColorCoordinator.isRedOneHourMask`
- `classes2.dex`: `DigitalClockColorCoordinator.resolveUseOnePlusRedLayer`

Every ZIP entry offset and the APK Signing Block stay at their exact byte positions so
PackageManagerService's system-partition scan reads OPPO's original signature.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


NOP_2U = b"\x00\x00\x00\x00"

# classes.dex: BaseClockImpl._init_$lambda$8 (registers OnePlusRedOneSwitchObserver)
ORIG_BASE_OBSERVER = bytes.fromhex(
    "63 00 8f 12 "        # sget-boolean v0, Ls5/a;.a:Z
    "38 00 0d 00 "        # if-eqz v0, +0x0d   <-- NOP (+4..+8)
    "54 40 07 06 "        # iget-object v0, v4, onePlusRedOneSwitchListener
    "54 41 08 06 "        # iget-object v1, v4, pluginContext
    "6e 10 7e 16 02 00 "  # invoke-virtual {v2}, CommonUtils.getUserId()I
    "0a 03 "              # move-result v3
    "71 30 2f 14 10 03"   # invoke-static {v0, v1, v3}, OnePlusRedOneSwitchObserver.addListener
)

# classes2.dex: DigitalClockImpl._init_$lambda$4 (registers OnePlusRedOneSwitchObserver)
ORIG_DIGITAL_OBSERVER = bytes.fromhex(
    "63 00 b7 d5 "        # sget-boolean v0, Ls5/a;.a:Z
    "38 00 0d 00 "        # if-eqz v0, +0x0d   <-- NOP (+4..+8)
    "54 40 b0 8e "        # iget-object v0, v4, onePlusRedOneSwitchListener
    "54 41 b3 8e "        # iget-object v1, v4, pluginContext
    "6e 10 28 93 02 00 "  # invoke-virtual {v2}, CommonUtils.getUserId()I
    "0a 03 "              # move-result v3
    "71 30 5e 90 10 03"   # invoke-static {v0, v1, v3}, OnePlusRedOneSwitchObserver.addListener
)

# classes2.dex: DigitalClockColorCoordinator.isRedOneHourMask(MyCustomizedTextView)Z
ORIG_HOUR_MASK = bytes.fromhex(
    "71 20 58 11 21 00 "  # invoke-static {v1, v2}, TextUtils.equals
    "0a 01 "              # move-result v1
    "38 01 07 00 "        # if-eqz v1, +7
    "63 01 b7 d5 "        # sget-boolean v1, Ls5/a;.a:Z
    "38 01 03 00 "        # if-eqz v1, +3   <-- NOP (+16..+20)
    "0f 00 "              # return v0
    "12 01 "              # const/4 v1, 0
    "0f 01"               # return v1
)

# classes2.dex: DigitalClockColorCoordinator.resolveUseOnePlusRedLayer(...)Z
ORIG_RED_LAYER = bytes.fromhex(
    "12 01 "              # const/4 v1, 0
    "39 04 03 00 "        # if-nez v4, +3
    "0f 01 "              # return v1
    "63 00 b7 d5 "        # sget-boolean v0, Ls5/a;.a:Z
    "38 00 31 00 "        # if-eqz v0, +0x31   <-- NOP (+12..+16)
    "39 03 03 00 "        # if-nez v3, +3
    "28 2d "              # goto +0x2d
    "62 03 72 8d"         # sget-object v3, GlassRegion.HOUR_TENS
)


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def shell_octal(data: bytes) -> str:
    return "".join(f"\\{byte:03o}" for byte in data)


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


def patch_dex_bytes(
    apk: bytes,
    entry: zipfile.ZipInfo,
    dex: bytearray,
    sites: tuple[tuple[str, bytes, int, bytes], ...],
) -> list[tuple[int, bytes]]:
    if len(dex) < 112:
        raise ValueError(f"Unexpected {entry.filename} container length")
    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError(f"Unexpected {entry.filename} header magic")
    size = struct.unpack_from("<I", dex, 32)[0]
    if size != len(dex):
        raise ValueError(f"Unexpected {entry.filename} container length")

    dex_edits: list[tuple[int, bytes]] = []
    for label, anchor, rel_off, repl in sites:
        pos = dex.find(anchor)
        if pos < 0 or dex.find(anchor, pos + 1) >= 0:
            raise ValueError(f"Expected exactly one match for {label}")
        edit_pos = pos + rel_off
        if edit_pos + len(repl) > len(dex):
            raise ValueError(f"Replacement out of range for {label}")
        dex[edit_pos:edit_pos + len(repl)] = repl
        dex_edits.append((edit_pos, repl))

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


def patch(apk: bytes) -> tuple[bytes, list[tuple[int, bytes]]]:
    specs = (
        ("classes.dex", (
            ("BaseClockImpl._init_$lambda$8", ORIG_BASE_OBSERVER, 4, NOP_2U),
        )),
        ("classes2.dex", (
            ("DigitalClockImpl._init_$lambda$4", ORIG_DIGITAL_OBSERVER, 4, NOP_2U),
            ("DigitalClockColorCoordinator.isRedOneHourMask", ORIG_HOUR_MASK, 16, NOP_2U),
            ("DigitalClockColorCoordinator.resolveUseOnePlusRedLayer", ORIG_RED_LAYER, 12, NOP_2U),
        )),
    )

    with zipfile.ZipFile(BytesIO(apk)) as archive:
        names = set(archive.namelist())
        loaded = []
        for dex_name, sites in specs:
            if dex_name not in names:
                raise ValueError(f"APK does not contain {dex_name}")
            entry = archive.getinfo(dex_name)
            if entry.compress_type != zipfile.ZIP_STORED:
                raise ValueError(f"Expected a stored {entry.filename} with its CRC in the local header")
            locate_stored_dex_in_apk(apk, entry)
            loaded.append((entry, bytearray(archive.read(entry)), sites))

    all_edits: list[tuple[int, bytes]] = []
    for entry, dex, sites in loaded:
        all_edits.extend(patch_dex_bytes(apk, entry, dex, sites))
    all_edits.sort(key=lambda item: item[0])

    out = bytearray(apk)
    for offset, replacement in all_edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), all_edits


def print_shell_case(source_sha256: str, patched_sha256: str, edits: list[tuple[int, bytes]]) -> None:
    print(f"            {source_sha256})")
    print('                cp "$1" "$2" &&')
    for index, (offset, replacement) in enumerate(edits):
        joiner = "|| return 1" if index == len(edits) - 1 else "&&"
        print(
            f"                printf '{shell_octal(replacement)}' | "
            f'$BB dd of="$2" bs=1 seek={offset} conv=notrunc 2>/dev/null {joiner}'
        )
    print(f"                expected={patched_sha256}")
    print("                ;;")


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-keyguard-redone-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd case")
    args = parser.parse_args()

    if not args.output and not args.shell:
        raise ValueError("Specify an output path or --shell")

    source = args.input.read_bytes()
    patched, edits = patch(source)
    if args.output:
        args.output.write_bytes(patched)
        with zipfile.ZipFile(args.output) as archive:
            if archive.testzip():
                raise ValueError("Rewritten APK failed CRC verification")
    if args.shell:
        print_shell_case(sha256(source), sha256(patched), edits)
    else:
        print(f"{sha256(source)} -> {sha256(patched)} ({len(edits)} spans)")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error) as exc:
        sys.exit(f"coloros-keyguard-redone-patch: {exc}")
