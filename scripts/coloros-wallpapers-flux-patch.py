#!/usr/bin/env python3
"""Generate the in-place APK patch for ColorOS Wallpapers online, Flux, and Red "1" themes.

Why these features need in-place DEX patching in a Samsung host container:
1. Both GetThemeContract.c() and GetWallpaperContract.newRequestHeader() populate the HTTP
   `brand` header via DeviceInfoUtilsKt.d() -> DeviceInfoUtilsKt.c(String), which reads
   android.os.Build.BRAND ("samsung", kept globally so Samsung's com.sec.imsservice VoLTE stays
   registered). OPPO's CDN (https://module-dist-*.allawnos.com/v1/enum/child) enforces
   `brand in ["OPPO", "ONEPLUS", "REALME"]` and returns an empty list (`cats=[]`) for `SAMSUNG`.
   Right inside the same class, DeviceInfoUtilsKt.y() already reads
   `ro.oplus.image.system_ext.brand` ("oppo" on ColorOS, "oneplus" on OxygenOS, "realme" on
   Realme UI). Routing DeviceInfoUtilsKt.c(String) through DeviceInfoUtilsKt.y() (with fallback
   to the caller's default / "oppo") satisfies OPPO's CDN without touching global Build.BRAND.
2. AppFeatureUtil$isWeatherWallpaperFeature$2 ("Sublime Grandeur" mountain themes) and
   DeviceInfoUtilsKt.C() gate features on `ro.product.first_api_level >= 35` / `>= 36` via
   DeviceInfoUtilsKt$cachedFirstApiLevel$2.invoke() (and i0.c()). On hosts that shipped with
   Android 14 (`ro.product.first_api_level=34`, e.g. Galaxy S24 FE), this hides Mountain Flux
   themes locally even when `com.oplus.wallpapers.weather_mountain_wallpaper` is enabled.
   Returning Build.VERSION.SDK_INT strictly inside Wallpapers's classes6.dex unlocks Mountain
   Flux themes without altering global `ro.product.first_api_level` (preserving Keystore /
   Play Integrity).
3. "Red \"1\" clock style" (`OPlusRedOneActivity` / `oneplus_red_one_enable`) is already bundled
   in ColorOS 17 Wallpapers (`classes4.dex`, `classes5.dex`, `classes6.dex`), including preview UI
   and localized strings, but gated on `DeviceInfoUtilsKt.T()` (`ro.oplus.image.system_ext.brand
   == "oneplus"`). Bypassing the visibility gate in `MoreNewPersonalViewModel.t()` (`classes5.dex`)
   and the search index gates in `WallpapersSearchIndexablesProvider.queryRawData()` (`classes4.dex`)
   and `PersonalSearchIndexProvider.queryRawData()` (`classes5.dex`) exposes the menu natively.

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


# 1. classes6.dex: Lcom/oplus/wallpapers/rely/utils/DeviceInfoUtilsKt$cachedFirstApiLevel$2;->invoke()Ljava/lang/Integer;
#    (13 code units = 26 bytes)
ORIG_CACHED_FIRST_API = bytes.fromhex(
    "1a 01 14 f6 "
    "60 00 71 00 "
    "71 20 18 78 01 00 "
    "0a 01 "
    "71 10 1b 8e 01 00 "
    "0c 01 "
    "11 01"
)
NEW_CACHED_FIRST_API = bytes.fromhex(
    "1a 01 14 f6 "        # const-string v1, "ro.product.first_api_level"
    "60 00 71 00 "        # sget v0, Landroid/os/Build$VERSION;->SDK_INT:I
    "01 01 "              # move v1, v0
    "00 00 00 00 00 00 "  # nop x3
    "71 10 1b 8e 01 00 "  # invoke-static {v1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    "0c 01 "              # move-result-object v1
    "11 01"               # return-object v1
)

# 2. classes6.dex: Lcom/oplus/wallpapers/rely/utils/DeviceInfoUtilsKt;->c(Ljava/lang/String;)Ljava/lang/String;
#    (26 code units = 52 bytes, registers=4, ins=1 [v3], outs=2)
ORIG_GET_BRAND = bytes.fromhex(
    "62 00 72 00 "
    "38 00 17 00 "
    "62 01 40 c5 "
    "1a 02 1f 2c "
    "71 20 b4 ae 21 00 "
    "6e 20 cb 8e 10 00 "
    "0c 00 "
    "1b 01 48 0a 01 00 "
    "71 20 b4 ae 10 00 "
    "39 00 03 00 "
    "28 02 "
    "07 03 "
    "11 03"
)
NEW_GET_BRAND = bytes.fromhex(
    "71 00 c3 65 00 00 "  # invoke-static {}, DeviceInfoUtilsKt.y()Ljava/lang/String;
    "0c 00 "              # move-result-object v0
    "38 00 08 00 "        # if-eqz v0, +0008 (-> 000c)
    "71 10 3b e9 00 00 "  # invoke-static {v0}, StringsKt.isBlank(Ljava/lang/CharSequence;)Z
    "0a 01 "              # move-result v1
    "38 01 07 00 "        # if-eqz v1, +0007 (-> 0011)
    "07 30 "              # move-object v0, v3
    "39 00 04 00 "        # if-nez v0, +0004 (-> 0011)
    "1a 00 5a e9 "        # const-string v0, "oppo"
    "62 01 40 c5 "        # sget-object v1, Locale.ENGLISH:Ljava/util/Locale;
    "6e 20 cb 8e 10 00 "  # invoke-virtual {v0, v1}, String.toLowerCase(Ljava/util/Locale;)Ljava/lang/String;
    "0c 00 "              # move-result-object v0
    "00 00 "              # nop
    "00 00 "              # nop
    "11 00"               # return-object v0
)

# 3. classes6.dex: Lcom/oplus/wallpapers/rely/utils/i0;->c()I
#    (25 code units = 50 bytes)
ORIG_UTIL_FIRST_API = bytes.fromhex(
    "62 00 a3 7d "
    "39 00 10 00 "
    "1a 00 14 f6 "
    "60 01 71 00 "
    "71 20 18 78 10 00 "
    "0a 00 "
    "71 10 1b 8e 00 00 "
    "0c 00 "
    "69 00 a3 7d "
    "62 00 a3 7d "
    "6e 10 0d 8e 00 00 "
    "0a 00 "
    "0f 00"
)
NEW_UTIL_FIRST_API = bytes.fromhex(
    "62 00 a3 7d "        # sget-object v0, Li0;->c:Ljava/lang/Integer;
    "39 00 10 00 "        # if-nez v0, +0010 (-> 0012)
    "1a 00 14 f6 "        # const-string v0, "ro.product.first_api_level"
    "60 01 71 00 "        # sget v1, Landroid/os/Build$VERSION;->SDK_INT:I
    "01 10 "              # move v0, v1
    "00 00 00 00 00 00 "  # nop x3
    "71 10 1b 8e 00 00 "  # invoke-static {v0}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    "0c 00 "              # move-result-object v0
    "69 00 a3 7d "        # sput-object v0, Li0;->c:Ljava/lang/Integer;
    "62 00 a3 7d "        # sget-object v0, Li0;->c:Ljava/lang/Integer;
    "6e 10 0d 8e 00 00 "  # invoke-virtual {v0}, Ljava/lang/Integer;->intValue()I
    "0a 00 "              # move-result v0
    "0f 00"               # return v0
)

# 4. classes4.dex: WallpapersSearchIndexablesProvider.queryRawData() tail around DeviceInfoUtilsKt.T()
#    NOP out `if-eqz v0, +5` at +8..+12 so Settings Search indexes "Red \"1\" clock style".
ORIG_SEARCH_WALLPAPERS = bytes.fromhex(
    "71 00 25 a4 00 00 "  # invoke-static {}, DeviceInfoUtilsKt.T()Z
    "0a 00 "              # move-result v0
    "38 00 05 00 "        # if-eqz v0, +0005
    "70 20 d0 9c 65 00 "  # invoke-direct {v5, v6}, addRedOneClockItem(MatrixCursor)V
    "11 06"               # return-object v6
)
NEW_RED_ONE_NOP = b"\x00\x00\x00\x00"

# 5. classes5.dex: PersonalSearchIndexProvider.queryRawData() tail around DeviceInfoUtilsKt.T()
#    NOP out `if-eqz v0, +5` at +8..+12.
ORIG_SEARCH_PERSONAL = bytes.fromhex(
    "71 00 a5 91 00 00 "  # invoke-static {}, DeviceInfoUtilsKt.T()Z
    "0a 00 "              # move-result v0
    "38 00 05 00 "        # if-eqz v0, +0005
    "70 20 f9 19 21 00 "  # invoke-direct {v1, v2}, addRedOneClockItem(MatrixCursor)V
    "11 02"               # return-object v2
)

# 6. classes5.dex: MoreNewPersonalViewModel.t() check around MoreNewPersonalViewModel.r() & "oplus_red_one"
#    Replace `if-nez v6, +0x10` at +8..+12 with `goto +0x10; nop` so "oplus_red_one" is always added.
ORIG_MORE_RED_ONE_FILTER = bytes.fromhex(
    "70 10 ff 22 0b 00 "  # invoke-direct {v11}, MoreNewPersonalViewModel.r()Z
    "0a 06 "              # move-result v6
    "39 06 10 00 "        # if-nez v6, +0010
    "6e 10 48 1c 05 00 "  # invoke-virtual {v5}, UxConfigEntity$Item.getItemKey()Ljava/lang/String;
    "0c 06 "              # move-result-object v6
    "1a 07 17 77"         # const-string v7, "oplus_red_one"
)
NEW_MORE_RED_ONE_GOTO = bytes.fromhex("28 10 00 00")


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def locate_stored_dex_in_apk(apk, entry):
    def word(offset):
        return struct.unpack_from("<I", apk, offset)[0]

    if len(apk) < 22:
        raise ValueError("Truncated ZIP archive")
    try:
        local = entry.header_offset
        if local < 0 or local + 30 > len(apk) or apk[local:local + 4] != b"PK\x03\x04":
            raise ValueError(f"Invalid local header offset for {entry.filename}")
        flags, method = struct.unpack_from("<HH", apk, local + 6)
        if flags & 8 or method != zipfile.ZIP_STORED or word(local + 14) != entry.CRC:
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


def patch_dex_bytes(apk, entry, dex, specs):
    """Apply (label, anchor, rel_off, repl, check_len) edits to a single stored DEX."""
    if len(dex) < 112:
        raise ValueError(f"Unexpected {entry.filename} container length")
    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError(f"Unexpected {entry.filename} header magic")
    size = struct.unpack_from("<I", dex, 32)[0]
    if size != len(dex):
        raise ValueError(f"Unexpected {entry.filename} container length")

    dex_edits = []
    for label, anchor, rel_off, repl, check_len in specs:
        pos = dex.find(anchor)
        if pos < 0 or dex.find(anchor, pos + 1) >= 0:
            raise ValueError(f"Expected exactly one match for {label}")
        if check_len and (pos < 4 or struct.unpack_from("<I", dex, pos - 4)[0] != len(anchor) // 2):
            raise ValueError(f"Method insns_size mismatch for {label}")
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


def patch(apk):
    dex_specs = (
        ("classes4.dex", (
            ("WallpapersSearchIndexablesProvider Red-One", ORIG_SEARCH_WALLPAPERS, 8, NEW_RED_ONE_NOP, False),
        )),
        ("classes5.dex", (
            ("PersonalSearchIndexProvider Red-One", ORIG_SEARCH_PERSONAL, 8, NEW_RED_ONE_NOP, False),
            ("MoreNewPersonalViewModel Red-One filter", ORIG_MORE_RED_ONE_FILTER, 8, NEW_MORE_RED_ONE_GOTO, False),
        )),
        ("classes6.dex", (
            ("cachedFirstApiLevel", ORIG_CACHED_FIRST_API, 0, NEW_CACHED_FIRST_API, True),
            ("DeviceInfoUtilsKt.c brand", ORIG_GET_BRAND, 0, NEW_GET_BRAND, True),
            ("i0.c firstApiLevel", ORIG_UTIL_FIRST_API, 0, NEW_UTIL_FIRST_API, True),
        )),
    )

    with zipfile.ZipFile(BytesIO(apk)) as archive:
        names = set(archive.namelist())
        loaded = []
        for dex_name, specs in dex_specs:
            if dex_name not in names:
                raise ValueError(f"APK does not contain {dex_name}")
            entry = archive.getinfo(dex_name)
            if entry.compress_type != zipfile.ZIP_STORED:
                raise ValueError(f"Expected a stored {entry.filename} with its CRC in the local header")
            locate_stored_dex_in_apk(apk, entry)
            loaded.append((entry, bytearray(archive.read(entry)), specs))

    edits = []
    for entry, dex, specs in loaded:
        edits.extend(patch_dex_bytes(apk, entry, dex, specs))
    edits.sort(key=lambda item: item[0])

    result = bytearray(apk)
    for offset, replacement in edits:
        result[offset:offset + len(replacement)] = replacement
    return bytes(result), edits


class _ArgParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        self.print_usage(sys.stderr)
        sys.exit(f"coloros-wallpapers-flux-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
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


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error) as exc:
        sys.exit(f"coloros-wallpapers-flux-patch: {exc}")
