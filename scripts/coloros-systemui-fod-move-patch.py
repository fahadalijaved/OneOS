#!/usr/bin/env python3
"""Generate the in-place APK patch for ColorOS off-screen FOD motion wake & BiometricPrompt icon fix.

Why off-screen fingerprint wake & BiometricPrompt need patching on Samsung optical-UDFPS hosts:
1. When AOD clock is off (`Setting_AodEnable=0`) and "Show fingerprint icon when screen is off"
   (`show_fingerprint_when_screen_off=1`) is enabled, ColorOS enters FOD-only Doze with
   `OplusWakeUpController.isEnableTap == true`. In `registerWakeUpMonitor()`, the `isEnableTap`
   branch skips `registerAMDSensor()` and also skips registering `tiltSensorListener` whenever
   Raise-to-Wake (`isWakeUpGestureEnable()`) is enabled, leaving NO motion sensor registered.
2. `OplusWakeUpController.registerAMDSensor()` queries `getMotionSensorType()` -> `33171026`
   (`0x01fa2652`, Qualcomm QTI AMD sensor), which returns `null` on Samsung devices, while AOSP
   `Sensor.TYPE_TILT_DETECTOR` (`22`) requires a >= 35 deg tilt and ignores slight table nudges.
   Samsung Galaxy devices expose `com.samsung.sensor.wake_up_motion` (`65590`, wake-up, no special
   permission) specifically for slight phone movement on a table/hand.
3. In `OnScreenFingerprintUiMech$updateFpIconAlpha$1.run()`, `authWhileOff` (`onDreamingStart &&
   fpShowReason == 4 && getDeviceDisplayState() == STATE_OFF`) aborts showing `fpIcon` whenever the
   display is `STATE_OFF` — blocking BOTH initial FOD ring display on lock (8 ms before `DOZE`
   commits) AND every subsequent motion wake from `STATE_OFF`. NOPing that single `if-nez v7`
   check lets `fpIcon.setVisibility(VISIBLE)` request `STATE_DOZE` cleanly while still enforcing
   `switchHelper.showInScreenOff`.
4. In `OnScreenFpSwitchHelper.<init>()`, forcing `continueUsingFp = true` lets the 5 s `onHide()`
   timer hide the FOD ring and turn the panel dark (`STATE_OFF`) WITHOUT cancelling
   `FingerprintAuthenticationClient`, so blind dark-screen touch unlock continues working.
5. On Samsung AMOLED optical UDFPS panels (`/sys/class/lcd/panel/local_hbm`), keeping Doze in
   `Display.STATE_DOZE` (`3`) instead of `STATE_DOZE_SUSPEND` (`4`) or `STATE_ON` (`2`) preserves
   `Display.isDozeState == true` (so the 5 s `onHide` callback transitions cleanly to `STATE_OFF`
   = `1`) while keeping SurfaceFlinger unsuspended during the 5 s FOD window.
6. For `BiometricPrompt`, ColorOS's `OplusPromptIconViewModelExImpl.getFingerprintIconViewAsset()`
   and `BiometricAuthIconViewModel.getCoexSfpsIconViewAsset()` both return `-1` so only ColorOS's
   native `OnScreenFingerprintIcon` (`showUdfpsOverlay reason=3`) renders. However, ColorOS 17
   forgot to suppress `BiometricAuthIconViewModel.getCoexIconViewAsset()`, which still returns
   AOSP's Lottie raw IDs (`0x7f12005e..0x7f120064`), drawing a second fingerprint icon on top of
   `OnScreenFingerprintIcon` in Face+FP Coex prompts and drawing a bright white circle with an
   unlocked padlock directly over `[ CONTINUE ]` after Face recognition succeeds. Returning `-1`
   from `getCoexIconViewAsset()` leaves only ColorOS's native FOD ring in both Fingerprint-only
   and Coex prompts and leaves `[ CONTINUE ]` completely unobstructed.
7. For OnePlus/ColorOS "Red \"1\" clock style" (`Settings.System.oneplus_red_one_enable`),
   `OplusClockExImpl.setTextWithRedOneStyle()` is already active in `classes3.dex` whenever
   `RedOneStyleObserver.isRedOneStyle` is true, but `Clock.onAttachedToWindow()` and
   `Clock.onDetachedFromWindow()` in `classes2.dex` gate `RedOneStyleObserver.addListener` /
   `removeListener` on `FlavorTwoFeatureOption.isFlavorTwoDevice()`. NOPing those two `if-eqz`
   branches registers `RedOneStyleObserver` on OPPO/ColorOS builds so Quick Settings & status-bar
   clocks follow the toggle natively.

This patch updates `classes.dex`, `classes2.dex`, `classes3.dex`, and `classes7.dex` in-place inside
`ColorPanoramicSystemUI.apk`:
- `classes.dex` (`DozeService.setDozeScreenState(I)V` `u=6..11`): maps `STATE_DOZE` (`3`) /
  `STATE_DOZE_SUSPEND` (`4`) to `Display.STATE_DOZE` (`3`) at `0.121f` brightness.
- `classes2.dex` (`Clock.onAttachedToWindow()` / `onDetachedFromWindow()`): NOPs the two
  `isFlavorTwoDevice()` gates before `RedOneStyleObserver.addListener` / `removeListener`.
- `classes3.dex`:
  - `OplusWakeUpController.registerWakeUpMonitor()` (`u=0x6f..0xa8`): routes directly to
    `u=0xa9: registerAMDSensor()` so motion detection registers even when `isEnableTap == true`
    and Raise-to-Wake is enabled.
  - `OplusWakeUpController.unregisterWakeUpMonitor()` (`u=0x45..0x5a`): routes directly to
    `u=0x5b: unregisterAMDSensor()`.
  - `OplusWakeUpController.getMotionSensorType()I`: schedules the initial 5 s hide alarm via
    `this.setHideAlarm()` and returns `65590` (`com.samsung.sensor.wake_up_motion`) when present
    on `this.sensorManager`, falling back to `22` (`Sensor.TYPE_TILT_DETECTOR`) otherwise.
  - `OplusWakeUpController$amdSensorListener$1.onSensorChanged(SensorEvent)V`: keeps
    `motionMoving = false`, invokes `notifyWakeUpCallback(2)` to wake Doze and show the FOD ring,
    and calls `setHideAlarm()` so the ring auto-hides after 5 s.
  - `OnScreenFingerprintUiMech$updateFpIconAlpha$1.run()` (`u=0x1c6`): NOPs the `authWhileOff`
    abort branch (`if-nez v7`) so off-screen FOD icons can wake the display from `STATE_OFF`.
  - `OnScreenFpSwitchHelper.<init>()` (`u=0x13e`): forces `continueUsingFp = true` (`move v4, v2`)
    so the 5 s hide timer turns off the ring without killing `FingerprintAuthenticationClient`.
- `classes7.dex` (`BiometricAuthIconViewModel.getCoexIconViewAsset` `u=0..46`): returns `-1`
  (`const/4 v0, -1; return v0` + NOPs), matching `getCoexSfpsIconViewAsset()`.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import sys
import zipfile
import zlib


SAMSUNG_WAKE_UP_MOTION = 65590
AOSP_TILT_DETECTOR = 22


def pack_units(*units: int) -> bytes:
    return struct.pack(f"<{len(units)}H", *units)


def insn_const4(reg: int, val: int) -> bytes:
    return pack_units(0x0012 | ((reg & 0xF) << 8) | ((val & 0xF) << 12))


def insn_const16(reg: int, val: int) -> bytes:
    return pack_units(0x0013 | ((reg & 0xFF) << 8), val & 0xFFFF)


def insn_const32(reg: int, val: int) -> bytes:
    return pack_units(0x0014 | ((reg & 0xFF) << 8), val & 0xFFFF, (val >> 16) & 0xFFFF)


def insn_const_high16(reg: int, high16: int) -> bytes:
    return pack_units(0x0015 | ((reg & 0xFF) << 8), high16 & 0xFFFF)


def insn_move_result_obj(reg: int) -> bytes:
    return pack_units(0x000C | ((reg & 0xFF) << 8))


def insn_return(reg: int) -> bytes:
    return pack_units(0x000F | ((reg & 0xFF) << 8))


def insn_return_void() -> bytes:
    return pack_units(0x000E)


def insn_goto8(offset: int) -> bytes:
    if not -128 <= offset <= 127:
        raise ValueError("goto8 offset out of range")
    return struct.pack("<Bb", 0x28, offset)


def insn_if_eqz(reg: int, offset: int) -> bytes:
    return struct.pack("<Hh", 0x0038 | ((reg & 0xFF) << 8), offset)


def insn_nop(count: int = 1) -> bytes:
    return b"\x00\x00" * count


def insn_iget_obj(dst: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x0054 | ((dst & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_iput_bool(src: int, obj: int, field_idx: int) -> bytes:
    return pack_units(0x005C | ((src & 0xF) << 8) | ((obj & 0xF) << 12), field_idx)


def insn_invoke_virtual_1(method_idx: int, r0: int) -> bytes:
    return pack_units(0x106E, method_idx, r0 & 0xF)


def insn_invoke_virtual_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x206E, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


def insn_invoke_virtual_3(method_idx: int, r0: int, r1: int, r2: int) -> bytes:
    return pack_units(0x306E, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4) | ((r2 & 0xF) << 8))


def insn_invoke_super_2(method_idx: int, r0: int, r1: int) -> bytes:
    return pack_units(0x206F, method_idx, (r0 & 0xF) | ((r1 & 0xF) << 4))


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
    raise ValueError(f"String {target!r} not found in DEX string table")


def find_wake_method_ids(dex: bytes, mid_notify_wake: int) -> dict[str, int]:
    string_ids_size, string_ids_off = struct.unpack_from("<II", dex, 56)
    method_ids_size, method_ids_off = struct.unpack_from("<II", dex, 88)
    if mid_notify_wake >= method_ids_size:
        raise ValueError("Invalid notifyWakeUpCallback method index")

    def get_str(sid: int) -> str:
        if sid >= string_ids_size:
            raise ValueError("Invalid string index")
        soff = struct.unpack_from("<I", dex, string_ids_off + sid * 4)[0]
        _, start = read_uleb128(dex, soff)
        end = dex.index(0, start)
        return dex[start:end].decode("utf-8", errors="replace")

    cls_idx = struct.unpack_from("<H", dex, method_ids_off + mid_notify_wake * 8)[0]
    found: dict[str, int] = {}
    lo = max(0, mid_notify_wake - 32)
    hi = min(method_ids_size, mid_notify_wake + 32)
    for mid in range(lo, hi):
        cidx, _, nidx = struct.unpack_from("<HHI", dex, method_ids_off + mid * 8)
        if cidx == cls_idx:
            found[get_str(nidx)] = mid
    return found


def find_register_amd_refs(dex: bytes, mid_get_motion: int) -> tuple[int, int]:
    """Extract (fid_sensorManager, mid_getDefaultSensor_IZ) from OplusWakeUpController.registerAMDSensor."""
    anchor = pack_units(0x1112, 0x0038, 18)  # const/4 v1, 1; if-eqz v0, +18
    matches: list[tuple[int, int]] = []
    pos = 0
    while True:
        idx = dex.find(anchor, pos)
        if idx < 0:
            break
        if idx >= 4 and idx + 24 <= len(dex):
            op_sm, fid_sm = struct.unpack_from("<HH", dex, idx - 4)
            op_gm, mid_gm, arg_gm = struct.unpack_from("<HHH", dex, idx + 10)
            op_mv = struct.unpack_from("<H", dex, idx + 16)[0]
            op_gds, mid_gds, arg_gds = struct.unpack_from("<HHH", dex, idx + 18)
            if (
                op_sm == 0x6054
                and op_gm == 0x1070
                and mid_gm == mid_get_motion
                and arg_gm == 0x0006
                and op_mv == 0x030A
                and op_gds == 0x306E
                and arg_gds == 0x0130
            ):
                matches.append((fid_sm, mid_gds))
        pos = idx + 2
    if len(matches) != 1:
        raise ValueError(f"Expected 1 registerAMDSensor reference, found {len(matches)}")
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
    if dex[:4] != b"dex\n" or dex[7:8] != b"\x00":
        raise ValueError(f"Unexpected {entry.filename} header magic")
    size = struct.unpack_from("<I", dex, 32)[0]
    if size != len(dex):
        raise ValueError(f"Unexpected {entry.filename} container length")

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


def patch_classes_doze(dex: bytearray) -> list[tuple[int, bytes]]:
    # Locate DozeService.setDozeScreenState(I)V prologue added by make-coloros-panoramic-aod.py:
    # u=0..8: const/4 v0, 3; if-eq p1, v0, +5; const/4 v0, 4; if-ne p1, v0, +8; const v0, 0.12f
    # Upstream r21+ emitted the same 12-unit prologue twice in a row (u=0..11 and u=12..23).
    doze_prolog = (
        insn_const4(0, 3)
        + pack_units(0x0332, 5)
        + insn_const4(0, 4)
        + pack_units(0x0333, 8)
        + pack_units(0x0014, 0xC28F, 0x3DF5)
    )
    matches = []
    start = 0
    while True:
        pos = dex.find(doze_prolog, start)
        if pos < 0:
            break
        matches.append(pos)
        start = pos + 2

    if not matches or len(matches) > 2:
        raise ValueError(f"Expected 1 or 2 DozeService.setDozeScreenState prologues in classes.dex, found {len(matches)}")
    if len(matches) == 2 and matches[1] != matches[0] + 12 * 2:
        raise ValueError("Expected duplicate DozeService.setDozeScreenState prologues to be adjacent")

    pos_doze = matches[0]
    regs_d, ins_d, outs_d, tries_d = struct.unpack_from("<HHHH", dex, pos_doze - 16)
    insns_d = struct.unpack_from("<I", dex, pos_doze - 4)[0]
    if (regs_d, ins_d, tries_d) != (4, 2, 0) or outs_d < 2 or insns_d < (58 if len(matches) == 1 else 70):
        raise ValueError("Unexpected DozeService.setDozeScreenState code_item header")

    op_sdsb, mid_sdsb, args_sdsb = struct.unpack_from("<HHH", dex, pos_doze + 9 * 2)
    if op_sdsb != 0x206F or args_sdsb != 0x0002:
        raise ValueError("Expected invoke-super {v2, v0} DreamService.setDozeScreenBrightness at u=9")
    if len(matches) == 2:
        op2, mid2, args2 = struct.unpack_from("<HHH", dex, matches[1] + 9 * 2)
        if (op2, mid2, args2) != (op_sdsb, mid_sdsb, args_sdsb):
            raise ValueError("Expected identical invoke-super DreamService.setDozeScreenBrightness at duplicate prologue")

    # Replace u=6..11 (6 units = 12 bytes):
    # const/high16 v0, 0x3df80000 (0.121f); invoke-super {v2, v0}, setDozeScreenBrightness; const/4 v3, 3 (STATE_DOZE)
    repl_doze = (
        insn_const_high16(0, 0x3DF8)          # 2 units
        + insn_invoke_super_2(mid_sdsb, 2, 0) # 3 units
        + insn_const4(3, 3)                   # 1 unit -> 6 units (12 bytes)
    )
    if len(repl_doze) != 6 * 2:
        raise AssertionError("repl_doze size mismatch")
    edits = [(pos_doze + 6 * 2, repl_doze)]
    if len(matches) == 2:
        edits.append((matches[1], insn_nop(12)))
    return edits


def patch_classes3_wake(dex: bytearray) -> list[tuple[int, bytes]]:
    # Locate OplusWakeUpController.getMotionSensorType()I via its MTK/QTI fallback constants
    # (const v4, 65612; return v4; const v4, 33171026; return v4 at u=65..72).
    tail_motion = (
        pack_units(0x0414, 65612 & 0xFFFF, 65612 >> 16)
        + insn_return(4)
        + pack_units(0x0414, 33171026 & 0xFFFF, 33171026 >> 16)
        + insn_return(4)
    )
    pos_tail = dex.find(tail_motion)
    if pos_tail < 0 or dex.find(tail_motion, pos_tail + 1) >= 0:
        raise ValueError("Expected exactly one getMotionSensorType fallback sequence")
    motion_code_start = pos_tail - 65 * 2
    regs_m, ins_m, outs_m, tries_m = struct.unpack_from("<HHHH", dex, motion_code_start - 16)
    insns_m = struct.unpack_from("<I", dex, motion_code_start - 4)[0]
    if (regs_m, ins_m, tries_m, insns_m) != (5, 1, 1, 73) or outs_m < 3:
        raise ValueError("Unexpected getMotionSensorType code_item header")

    # Locate OplusWakeUpController$amdSensorListener$1.onSensorChanged(SensorEvent)V
    # via const/high16 v0, 2.0f (0x40000000); cmpg-float v9, v9, v0 at u=260..263.
    amd_cmp = pack_units(0x0015, 0x4000, 0x092E, 0x0009)
    pos_amd = dex.find(amd_cmp)
    if pos_amd < 0 or dex.find(amd_cmp, pos_amd + 1) >= 0:
        raise ValueError("Expected exactly one amdSensorListener 2.0f comparison")
    listener_code_start = pos_amd - 260 * 2
    regs_a, ins_a, outs_a, tries_a = struct.unpack_from("<HHHH", dex, listener_code_start - 16)
    insns_a = struct.unpack_from("<I", dex, listener_code_start - 4)[0]
    if (regs_a, ins_a, tries_a, insns_a) != (10, 2, 0, 294) or outs_a < 2:
        raise ValueError("Unexpected amdSensorListener.onSensorChanged code_item header")

    op_this0, fid_this0 = struct.unpack_from("<HH", dex, listener_code_start + 25 * 2)
    op_nwake, mid_nwake, _ = struct.unpack_from("<HHH", dex, listener_code_start + 27 * 2)
    op_mmov, fid_mmov = struct.unpack_from("<HH", dex, listener_code_start + 279 * 2)
    if op_this0 != 0x8854 or op_nwake != 0x206E or (op_mmov & 0xFF) != 0x5C:
        raise ValueError("Unexpected field/method opcodes in amdSensorListener.onSensorChanged")

    mids = find_wake_method_ids(dex, mid_nwake)
    req_mids = (
        "notifyWakeUpCallback",
        "setHideAlarm",
        "getMotionSensorType",
        "registerAMDSensor",
        "registerProximitySensor",
        "unregisterAMDSensor",
        "unregisterProximitySensor",
    )
    if mids.get("notifyWakeUpCallback") != mid_nwake or any(k not in mids for k in req_mids):
        raise ValueError("Could not resolve OplusWakeUpController methods")
    mid_set_hide = mids["setHideAlarm"]
    mid_get_motion = mids["getMotionSensorType"]
    mid_reg_amd = mids["registerAMDSensor"]
    mid_reg_prox = mids["registerProximitySensor"]
    mid_unreg_amd = mids["unregisterAMDSensor"]
    mid_unreg_prox = mids["unregisterProximitySensor"]
    fid_sm, mid_gds = find_register_amd_refs(dex, mid_get_motion)

    # Patch 1a: getMotionSensorType u=0..14 (15 units = 30 bytes, strictly before TRY start=15)
    # Schedules initial 5 s hide alarm, checks sensorManager.getDefaultSensor(65590, true),
    # and jumps unconditionally to u=68 (keeping TRY[0] u=15..64 untouched).
    repl_motion_head = (
        insn_invoke_virtual_1(mid_set_hide, 4)        # u=0..2  (3u): this.setHideAlarm()
        + insn_iget_obj(0, 4, fid_sm)                 # u=3..4  (2u): v0 = this.sensorManager
        + insn_const32(1, SAMSUNG_WAKE_UP_MOTION)     # u=5..7  (3u): v1 = 65590 (wake_up_motion)
        + insn_const4(2, 1)                           # u=8     (1u): v2 = true
        + insn_invoke_virtual_3(mid_gds, 0, 1, 2)     # u=9..11 (3u): v0.getDefaultSensor(65590, true)
        + insn_move_result_obj(0)                     # u=12    (1u): v0 = Sensor
        + insn_goto8(55)                              # u=13    (1u): goto u=68
        + insn_nop(1)                                 # u=14    (1u) -> 15 units (30 bytes)
    )
    if len(repl_motion_head) != 15 * 2:
        raise AssertionError("repl_motion_head size mismatch")

    # Patch 1b: getMotionSensorType u=65..72 (8 units = 16 bytes, outside TRY[0])
    # Preserves valid int return at u=65 for dead catch-handler targets (u=49/u=57 -> u=65),
    # and at u=68 returns 65590 if non-null else jumps to u=65 (Tilt Detector 22 fallback).
    repl_motion_tail = (
        insn_const16(4, AOSP_TILT_DETECTOR)           # u=65..66 (2u): v4 = 22
        + insn_return(4)                              # u=67     (1u): return v4
        + insn_if_eqz(0, -3)                          # u=68..69 (2u): if (v0 == null) goto u=65
        + insn_return(1)                              # u=70     (1u): return 65590
        + insn_nop(2)                                 # u=71..72 (2u) -> 8 units (16 bytes)
    )
    if len(repl_motion_tail) != 8 * 2:
        raise AssertionError("repl_motion_tail size mismatch")

    # Patch 2: amdSensorListener.onSensorChanged u=256..284 (29 units = 58 bytes)
    amd_tail_off = listener_code_start + 256 * 2
    if struct.unpack_from("<H", dex, listener_code_start + 284 * 2)[0] != 0x000E:
        raise ValueError("Expected return-void at u=284 of amdSensorListener.onSensorChanged")
    repl_amd_tail = (
        insn_iget_obj(8, 8, fid_this0)           # 2 units: v8 = this.this$0
        + insn_iput_bool(5, 8, fid_mmov)         # 2 units: v8.motionMoving = false (v5 == 0)
        + insn_const4(0, 2)                      # 1 unit:  v0 = 2 (TYPE_AMD)
        + insn_invoke_virtual_2(mid_nwake, 8, 0) # 3 units: v8.notifyWakeUpCallback(2)
        + insn_invoke_virtual_1(mid_set_hide, 8) # 3 units: v8.setHideAlarm()
        + insn_return_void()                     # 1 unit
        + insn_nop(17)                           # 17 units -> 29 units (58 bytes)
    )
    if len(repl_amd_tail) != 29 * 2:
        raise AssertionError("repl_amd_tail size mismatch")

    # Patch 3: OplusWakeUpController.registerWakeUpMonitor() u=0x6f..0xa8 (58 units = 116 bytes)
    # In the isEnableTap==true branch, skip the broken tiltSensorListener / isWakeUpGestureEnable
    # check and jump directly to u=0xa9 (invoke-virtual {v10}, registerAMDSensor()V).
    pat_reg = (
        insn_goto8(4)
        + insn_invoke_virtual_1(mid_reg_amd, 10)
        + insn_invoke_virtual_1(mid_reg_prox, 10)
    )
    pos_reg_a8 = dex.find(pat_reg)
    if pos_reg_a8 < 0 or dex.find(pat_reg, pos_reg_a8 + 1) >= 0:
        raise ValueError("Expected exactly one registerWakeUpMonitor AMD anchor")
    reg_code_start = pos_reg_a8 - 0xA8 * 2
    regs_r, ins_r, outs_r, tries_r = struct.unpack_from("<HHHH", dex, reg_code_start - 16)
    insns_r = struct.unpack_from("<I", dex, reg_code_start - 4)[0]
    if (regs_r, ins_r, tries_r, insns_r) != (11, 1, 0, 374) or outs_r < 5:
        raise ValueError("Unexpected registerWakeUpMonitor code_item header")
    if struct.unpack_from("<H", dex, reg_code_start + 0x6F * 2)[0] != 0x0162:
        raise ValueError("Expected sget-object v1 at u=0x6f of registerWakeUpMonitor")
    repl_reg = insn_goto8(0xA9 - 0x6F) + insn_nop(0xA9 - 0x6F - 1)
    if len(repl_reg) != 58 * 2:
        raise AssertionError("repl_reg size mismatch")

    # Patch 4: OplusWakeUpController.unregisterWakeUpMonitor() u=0x45..0x5a (22 units = 44 bytes)
    # Jump directly to u=0x5b (invoke-virtual {v7}, unregisterAMDSensor()V).
    pat_unreg = (
        insn_goto8(4)
        + insn_invoke_virtual_1(mid_unreg_amd, 7)
        + insn_invoke_virtual_1(mid_unreg_prox, 7)
    )
    pos_unreg_5a = dex.find(pat_unreg)
    if pos_unreg_5a < 0 or dex.find(pat_unreg, pos_unreg_5a + 1) >= 0:
        raise ValueError("Expected exactly one unregisterWakeUpMonitor AMD anchor")
    unreg_code_start = pos_unreg_5a - 0x5A * 2
    regs_u, ins_u, outs_u, tries_u = struct.unpack_from("<HHHH", dex, unreg_code_start - 16)
    insns_u = struct.unpack_from("<I", dex, unreg_code_start - 4)[0]
    if (regs_u, ins_u, tries_u, insns_u) != (8, 1, 0, 153) or outs_u < 5:
        raise ValueError("Unexpected unregisterWakeUpMonitor code_item header")
    if struct.unpack_from("<H", dex, unreg_code_start + 0x45 * 2)[0] != 0x0262:
        raise ValueError("Expected sget-object v2 at u=0x45 of unregisterWakeUpMonitor")
    repl_unreg = insn_goto8(0x5B - 0x45) + insn_nop(0x5B - 0x45 - 1)
    if len(repl_unreg) != 22 * 2:
        raise AssertionError("repl_unreg size mismatch")

    # Patch 5: OnScreenFingerprintUiMech$updateFpIconAlpha$1.run() u=0x1c6 (2 units = 4 bytes)
    # NOP `if-nez v7, +4` (`authWhileOff`) so off-screen FOD icons can wake STATE_OFF -> STATE_DOZE.
    pat_auth_off = pack_units(
        0x0639, 12,  # u=0x1be: if-nez v6, +12  (isPanoramaImmersed)
        0x0B38, 4,   # u=0x1c0: if-eqz v11, +4  (needDelayDreaming)
        0x0838, 8,   # u=0x1c2: if-eqz v8, +8   (isAODFpShown)
        0x0A39, 6,   # u=0x1c4: if-nez v10, +6  (needDelayUntilDoze)
        0x0739, 4,   # u=0x1c6: if-nez v7, +4   (authWhileOff)
        0x0938, 112, # u=0x1c8: if-eqz v9, +112 (authDuplicated)
    )
    pos_auth_off = dex.find(pat_auth_off)
    if pos_auth_off < 0 or dex.find(pat_auth_off, pos_auth_off + 1) >= 0:
        raise ValueError("Expected exactly one updateFpIconAlpha$1 authWhileOff branch sequence")
    upd_code_start = pos_auth_off - 0x1BE * 2
    regs_f, ins_f, _, tries_f = struct.unpack_from("<HHHH", dex, upd_code_start - 16)
    insns_f = struct.unpack_from("<I", dex, upd_code_start - 4)[0]
    if (regs_f, ins_f, tries_f, insns_f) != (17, 1, 0, 1316):
        raise ValueError("Unexpected updateFpIconAlpha$1.run code_item header")

    # Patch 6: OnScreenFpSwitchHelper.<init>() u=0x13e (1 unit = 2 bytes)
    # Change `move v4, v3` (0) -> `move v4, v2` (1) so continueUsingFp stays true and the 5 s
    # hide timer hides the FOD ring without cancelling FingerprintAuthenticationClient.
    sid_cont_fp = find_string_id(dex, "continue_using_fp_while_screen_off")
    if sid_cont_fp > 0xFFFF:
        pat_cont = pack_units(0x041B, sid_cont_fp & 0xFFFF, sid_cont_fp >> 16)
    else:
        pat_cont = pack_units(0x041A, sid_cont_fp)
    pos_cont = dex.find(pat_cont)
    if pos_cont < 0 or dex.find(pat_cont, pos_cont + 1) >= 0:
        raise ValueError("Expected exactly one continue_using_fp_while_screen_off load in classes3.dex")
    sw_code_start = pos_cont - 0x12B * 2
    regs_s, ins_s, _, tries_s = struct.unpack_from("<HHHH", dex, sw_code_start - 16)
    insns_s = struct.unpack_from("<I", dex, sw_code_start - 4)[0]
    if (regs_s, ins_s, tries_s, insns_s) != (23, 2, 1, 475):
        raise ValueError("Unexpected OnScreenFpSwitchHelper.<init> code_item header")
    expected_cont_tail = pack_units(0x0438, 3, 0x0328, 0x3401, 0x0228, 0x2401)
    if (
        dex[sw_code_start + 0x13B * 2:sw_code_start + 0x141 * 2] != expected_cont_tail
        or struct.unpack_from("<H", dex, sw_code_start + 0x141 * 2)[0] != 0x145C
    ):
        raise ValueError("Unexpected continueUsingFp assignment sequence in OnScreenFpSwitchHelper.<init>")

    return [
        (amd_tail_off, repl_amd_tail),
        (motion_code_start, repl_motion_head),
        (pos_tail, repl_motion_tail),
        (reg_code_start + 0x6F * 2, repl_reg),
        (unreg_code_start + 0x45 * 2, repl_unreg),
        (pos_auth_off + 8 * 2, insn_nop(2)),
        (sw_code_start + 0x13E * 2, pack_units(0x2401)),
    ]


def patch_classes7_biometric_prompt(dex: bytearray) -> list[tuple[int, bytes]]:
    # Locate BiometricAuthIconViewModel.getCoexIconViewAsset in classes7.dex via its unique
    # tail (const v0, 0x7f120061; if-eqz v3, +7; if-eqz v1, +5; const v0, 0x7f12005e; return v0).
    coex_tail = pack_units(
        0x0014, 0x0061, 0x7F12,
        0x0338, 7,
        0x0138, 5,
        0x0014, 0x005E, 0x7F12,
        0x000F,
    )
    pos_tail = dex.find(coex_tail)
    if pos_tail < 0 or dex.find(coex_tail, pos_tail + 1) >= 0:
        raise ValueError("Expected exactly one BiometricAuthIconViewModel.getCoexIconViewAsset tail in classes7.dex")
    code_start = pos_tail - 0x24 * 2
    regs_c, ins_c, outs_c, tries_c = struct.unpack_from("<HHHH", dex, code_start - 16)
    insns_c = struct.unpack_from("<I", dex, code_start - 4)[0]
    if (regs_c, ins_c, tries_c, insns_c) != (6, 6, 0, 47) or outs_c < 1:
        raise ValueError("Unexpected getCoexIconViewAsset code_item header")

    # Return -1 (matching OplusPromptIconViewModelExImpl.getFingerprintIconViewAsset and
    # BiometricAuthIconViewModel.getCoexSfpsIconViewAsset) so AOSP's Coex Lottie never stacks
    # over ColorOS's OnScreenFingerprintIcon or over the Face-unlock [ CONTINUE ] button.
    repl_coex = insn_const4(0, -1) + insn_return(0) + insn_nop(45)
    if len(repl_coex) != 47 * 2:
        raise AssertionError("repl_coex size mismatch")
    return [(code_start, repl_coex)]


CLOCK_ATTACH_RED_ONE_TAIL = bytes.fromhex(
    "62 00 c7 98 6e 10 5e e3 00 00 71 00 27 e2 00 00 "
    "0a 00 38 00 0d 00 71 00 be b6 00 00 0c 00 54 51 "
    "91 01 54 55 9d 76 6e 30 bd b6 10 05 0e 00"
)
CLOCK_DETACH_RED_ONE_TAIL = bytes.fromhex(
    "62 00 c7 98 6e 10 5e e3 00 00 71 00 27 e2 00 00 "
    "0a 00 38 00 0d 00 71 00 be b6 00 00 0c 00 54 31 "
    "91 01 54 33 9d 76 6e 30 c2 b6 10 03 0e 00"
)


def patch_classes2_red_one(dex: bytearray) -> list[tuple[int, bytes]]:
    # Bypass FlavorTwoFeatureOption.isFlavorTwoDevice() before RedOneStyleObserver.addListener /
    # removeListener in Clock.onAttachedToWindow() and Clock.onDetachedFromWindow().
    edits = []
    for label, tail in (
        ("Clock.onAttachedToWindow", CLOCK_ATTACH_RED_ONE_TAIL),
        ("Clock.onDetachedFromWindow", CLOCK_DETACH_RED_ONE_TAIL),
    ):
        pos = dex.find(tail)
        if pos < 0 or dex.find(tail, pos + 1) >= 0:
            raise ValueError(f"Expected exactly one {label} Red-One tail in classes2.dex")
        edits.append((pos + 18, insn_nop(2)))
    return edits


def patch(apk: bytes) -> tuple[bytes, list[tuple[int, bytes]]]:
    with zipfile.ZipFile(BytesIO(apk)) as archive:
        names = set(archive.namelist())
        for req in ("classes.dex", "classes2.dex", "classes3.dex", "classes7.dex"):
            if req not in names:
                raise ValueError(f"APK does not contain {req}")
        e1 = archive.getinfo("classes.dex")
        e2 = archive.getinfo("classes2.dex")
        e3 = archive.getinfo("classes3.dex")
        e7 = archive.getinfo("classes7.dex")
        for info in (e1, e2, e3, e7):
            locate_stored_dex_in_apk(apk, info)
        d1 = bytearray(archive.read(e1))
        d2 = bytearray(archive.read(e2))
        d3 = bytearray(archive.read(e3))
        d7 = bytearray(archive.read(e7))
        for fn, db in (("classes.dex", d1), ("classes2.dex", d2), ("classes3.dex", d3), ("classes7.dex", d7)):
            validate_dex_header(db, fn)

    edits1 = finalize_dex_edits(apk, e1, d1, patch_classes_doze(d1))
    edits2 = finalize_dex_edits(apk, e2, d2, patch_classes2_red_one(d2))
    edits3 = finalize_dex_edits(apk, e3, d3, patch_classes3_wake(d3))
    edits7 = finalize_dex_edits(apk, e7, d7, patch_classes7_biometric_prompt(d7))
    all_edits = sorted(edits1 + edits2 + edits3 + edits7, key=lambda item: item[0])

    out = bytearray(apk)
    for offset, replacement in all_edits:
        out[offset:offset + len(replacement)] = replacement
    return bytes(out), all_edits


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
        sys.exit(f"coloros-systemui-fod-move-patch: {message}")


def main() -> None:
    parser = _ArgParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--shell", action="store_true", help="Print the guest_prepare.sh dd case")
    args = parser.parse_args()

    source = args.input.read_bytes()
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
        sys.exit(f"coloros-systemui-fod-move-patch: {exc}")
