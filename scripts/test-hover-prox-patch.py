#!/usr/bin/env python3
"""Verify the Hover Proximity -> TYPE_PROXIMITY session patch in oneos_switch.sh."""

from fnmatch import fnmatchcase
from pathlib import Path
import os
import platform
import re
import shutil
import struct
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
SWITCH_SH = ROOT / "switcher" / "assets" / "oneos_switch.sh"
RETURN_SH = ROOT / "switcher" / "assets" / "return_to_oneui.sh"


def pack_u32(*words: int) -> bytes:
    return struct.pack(f"<{len(words)}I", *words)


def enc_b(delta_bytes: int) -> int:
    assert delta_bytes % 4 == 0
    return 0x14000000 | ((delta_bytes // 4) & 0x03FFFFFF)


def enc_bgt(delta_bytes: int) -> int:
    assert delta_bytes % 4 == 0
    return 0x5400000C | (((delta_bytes // 4) & 0x7FFFF) << 5)


def make_synthetic_hover_so(
    *,
    adrp_x1: int = 0xF0FFFF81,
    add_x1: int = 0x911A7821,
    adrp_x2: int = 0xF0FFFF82,
    add_x2: int = 0x911F9042,
    bl_ctor: int = 0x94000498,
    bl_log: int = 0x9400038B,
    gt_rel: int = 136,
    strb_insn: int = 0x39000389,
    tail_merged: bool = False,
    cave_setup_insns: int = 4,
    include_touch_pocket: bool = False,
    ext_branch_into_gt_off: int | None = None,
) -> bytes:
    buf = bytearray(8192)
    buf[100:135] = b"com.samsung.sensor.hover_proximity\x00"
    buf[200:231] = b"com.samsung.permission.SSENSOR\x00"
    buf[260:280] = b"ear_detect_enable,1\x00"
    buf[320:328] = struct.pack("<ff", 9.0, 1.0)
    ctor = pack_u32(
        0x528007E4, 0xAA0203E5, 0x2A0103E3, adrp_x1,
        add_x1, adrp_x2, add_x2, 0x72A00024,
        0x52800026, 0x528007F4, 0xAA0003F3, 0x72A00034,
        bl_ctor,
    )
    buf[400:400 + len(ctor)] = ctor
    act = pack_u32(
        0x91042261, 0xAA1303E0, 0x2A1503E2, 0xA9424FF4,
        0xF9400BF5, 0xA8C37BFD,
    )
    buf[520:520 + len(act)] = act

    off_read = 1024
    cont = off_read - 44
    read_head = pack_u32(
        0x79402509, 0x7100F93F, 0x54FFFE61, 0xB9401504,
        0x7100249F, enc_bgt(gt_rel - 20), 0x52800029, strb_insn,
        0xBD401500, 0x5E21D800, 0xBD002A60, 0x17FFFFEA,
    )
    buf[off_read:off_read + len(read_head)] = read_head

    off_gt = off_read + gt_rel
    setup_pool = [0x52800080, 0xAA1503E1, 0xAA1A03E2, 0xAA1703E3, 0x91000021, 0x91000042]
    setup = setup_pool[:cave_setup_insns]
    if tail_merged:
        # Shared logging tail at off_read + 136 (like A56 0x0a71c: bl __android_log_print; b cont)
        shared_off = off_read + 136
        shared = pack_u32(bl_log, enc_b(cont - (shared_off + 4)))
        buf[shared_off:shared_off + len(shared)] = shared
        gt_blk = pack_u32(*setup, enc_b(shared_off - (off_gt + 4 * len(setup))))
    else:
        gt_blk = pack_u32(*setup, bl_log, enc_b(cont - (off_gt + 4 * (len(setup) + 1))))
    buf[off_gt:off_gt + len(gt_blk)] = gt_blk

    if ext_branch_into_gt_off is not None:
        ext_pc = off_read + 64
        buf[ext_pc:ext_pc + 4] = pack_u32(enc_b((off_gt + ext_branch_into_gt_off) - ext_pc))

    if include_touch_pocket:
        # Exact Galaxy A56 TouchPocketSensor::readEvents() header (cmp w4, #10; b.lt +220)
        tp_off = off_read + 3664
        tp_head = pack_u32(
            0x79402509, 0x7100F93F, 0x54FFFE61, 0xB9401504,
            0x7100289F, 0x540006EB, 0x52800029, 0x39042269,
            0xBD401500, 0x5E21D800, 0xBD002A60, 0x17FFFFEA,
        )
        buf[tp_off:tp_off + len(tp_head)] = tp_head

    return bytes(buf)


def simulate_hover_read_events(raw_val: int, cmp_word: int, *, compact: bool = False) -> float | None:
    """Emulate patched ARM64 sequence at off_read + 20 and off_gt."""
    if raw_val < 0 or raw_val > 9:
        return None
    if not compact and raw_val == 4:
        return None
    w9 = (raw_val - 1) & 0xFFFFFFFF
    imm12 = (cmp_word >> 10) & 0xFFF
    out_bits = 0 if w9 <= imm12 else 0x40A00000
    return struct.unpack("<f", struct.pack("<I", out_bits))[0]


def simulate_activate_mode(en: int, orr_word: int) -> int:
    """Emulate orr w2, w21, w21, lsl #1 (0x2a1506a2)."""
    assert orr_word == 0x2A1506A2
    w21 = en & 0xFFFFFFFF
    return (w21 | ((w21 << 1) & 0xFFFFFFFF)) & 0xFFFFFFFF


class HoverProxPatchTest(unittest.TestCase):
    def test_switch_script_contains_mode3_and_protos_hysteresis_anchors(self):
        sh = SWITCH_SH.read_text(encoding="utf-8")
        self.assertIn("ear_detect_enable,1", sh)
        self.assertIn(b"ear_detect_enable,3\x00".hex(), sh)
        self.assertIn("PROX_DEF=1", sh)
        head20_prefix = pack_u32(
            0x54FFFE08, 0x7100109F, 0x54FFFDC0, 0x51000489, 0x7100093F, 0x52A81409,
        ).hex()
        cave20_prefix = pack_u32(0x1A8993E9, 0xB9002A69, 0x52800029).hex()
        head12_prefix = pack_u32(
            0x54FFFE08, 0x51000489, 0x7100093F, 0x52A81409, 0x1A8993E9, 0xB9002A69,
        ).hex()
        self.assertIn(head20_prefix, sh)
        self.assertIn(cave20_prefix, sh)
        self.assertIn(head12_prefix, sh)
        self.assertIn(pack_u32(0x2A1506A2).hex(), sh)

    def test_arm64_hover_schmitt_trigger_hysteresis(self):
        # One UI [PROTOS] / [PROTOS_L]:
        # 1..3 => CLOSE (0.0), 4 => SKIP (hysteresis), 0 and 5..9 => FAR (5.0), >9 (255) => SKIP.
        cmp_w = 0x7100093F  # cmp w9, #2
        self.assertEqual(simulate_hover_read_events(0, cmp_w), 5.0)
        for near_raw in (1, 2, 3):
            self.assertEqual(simulate_hover_read_events(near_raw, cmp_w), 0.0)
        self.assertIsNone(simulate_hover_read_events(4, cmp_w))
        for far_raw in (5, 6, 7, 8, 9):
            self.assertEqual(simulate_hover_read_events(far_raw, cmp_w), 5.0)
        self.assertIsNone(simulate_hover_read_events(255, cmp_w))

        # Compact 12B fallback (when tail-merged cave is 12..16B): 1..3 => CLOSE, 0 and 4..9 => FAR.
        for near_raw in (1, 2, 3):
            self.assertEqual(simulate_hover_read_events(near_raw, cmp_w, compact=True), 0.0)
        for far_raw in (0, 4, 5, 6, 7, 8, 9):
            self.assertEqual(simulate_hover_read_events(far_raw, cmp_w, compact=True), 5.0)
        self.assertIsNone(simulate_hover_read_events(255, cmp_w, compact=True))

    def test_arm64_activate_maps_enable_1_to_mode_3_and_0_to_0(self):
        orr_w = 0x2A1506A2
        self.assertEqual(simulate_activate_mode(0, orr_w), 0)
        self.assertEqual(simulate_activate_mode(1, orr_w), 3)

    def test_synthetic_so_matches_all_patch_patterns(self):
        sh = SWITCH_SH.read_text(encoding="utf-8")
        ret = RETURN_SH.read_text(encoding="utf-8")
        for script in (sh, ret):
            self.assertIn("vendor.sensors-hal-multihal", script)
            self.assertIn("android.hardware.sensors-service.samsung-multihal", script)
            self.assertIn("sensors.*multihal", script)
        self.assertIn("use_mode3=0", sh)
        self.assertIn('ONEOS_GUEST_PROX_HIGH_SENSE:-0', sh)
        self.assertIn("ear_detect_enable,3", sh)
        self.assertIn('if [ "$use_mode3" = 1 ]; then', sh)

        ctor_m = re.search(r"e4078052e50302aae303012a[^\s)]+", sh)
        self.assertIsNotNone(ctor_m)
        ctor_glob = ctor_m.group(0)

        variants = [
            make_synthetic_hover_so(),
            make_synthetic_hover_so(
                adrp_x1=0xB0000121, add_x1=0x91304C21,
                adrp_x2=0xD0FFFE42, add_x2=0x91081042,
                bl_ctor=0x940012AB, bl_log=0x94000F12,
                gt_rel=256, strb_insn=0x383C6A69, include_touch_pocket=True,
            ),
            make_synthetic_hover_so(
                adrp_x1=0x10001401, add_x1=0x91000021,
                adrp_x2=0x90000002, add_x2=0x913FFC42,
                bl_ctor=0x97FFFF10, bl_log=0x97FFFE99,
            ),
        ]
        act_pat = pack_u32(
            0x91042261, 0xAA1303E0, 0x2A1503E2, 0xA9424FF4,
            0xF9400BF5, 0xA8C37BFD,
        )
        for so in variants:
            self.assertEqual(so.count(b"com.samsung.sensor.hover_proximity\x00"), 1)
            self.assertEqual(so.count(b"com.samsung.permission.SSENSOR\x00"), 1)
            self.assertEqual(so.count(b"ear_detect_enable,1\x00"), 1)
            self.assertEqual(so.count(act_pat), 1)
            self.assertTrue(fnmatchcase(so[400:452].hex(), ctor_glob))

        bad_so = make_synthetic_hover_so(add_x1=0x911A7863)
        self.assertFalse(fnmatchcase(bad_so[400:452].hex(), ctor_glob))

    @unittest.skipIf(platform.system() == "Windows", "POSIX shell execution runs in Linux/WSL")
    def test_apply_hover_prox_patch_end_to_end_s24fe_and_a56(self):
        sh = SWITCH_SH.read_text(encoding="utf-8")
        fn_start = sh.index("apply_hover_prox_patch() {")
        fn_end = sh.index("\n# Unblock Samsung Camera HAL", fn_start)
        fn_code = sh[fn_start:fn_end]

        def run_patch(
            so_bytes: bytes,
            *,
            tsp_status: str = "WAITING",
            tsp_result: str = "ear_detect_enable,3:OK",
            high_sense: str | None = None,
        ):
            with tempfile.TemporaryDirectory() as td:
                r = Path(td)
                stage = r / "stage"
                stage.mkdir()
                lib = r / "sensors.inputvirtual.so"
                lib.write_bytes(so_bytes)
                tsp = r / "tsp"
                tsp.mkdir()
                (tsp / "cmd").write_text("")
                (tsp / "cmd_status").write_text(tsp_status + "\n")
                (tsp / "cmd_result").write_text(tsp_result + "\n")
                mountinfo = r / "mountinfo"
                mountinfo.write_text("")
                bb = r / "bb"
                bb.write_text(
                    "#!/bin/sh\n"
                    'cmd=$1; shift\n'
                    'case "$cmd" in\n'
                    '  chcon|usleep) exit 0 ;;\n'
                    '  mount) shift; printf "1 1 0:0 %s %s rw\\n" "$1" "$2" >> "' + str(mountinfo) + '"; exit 0 ;;\n'
                    '  umount) exit 0 ;;\n'
                    '  *) exec "$cmd" "$@" ;;\n'
                    'esac\n'
                )
                bb.chmod(0o755)
                grep_bin = shutil.which("grep") or "/bin/grep"
                patched_fn = (
                    fn_code
                    .replace("HPROX_LIB=/vendor/lib64/sensors.inputvirtual.so", f'HPROX_LIB="{lib}"')
                    .replace("/sys/class/sensors/proximity_sensor", str(r / "no_hw_prox"))
                    .replace("/proc/1/mountinfo", str(mountinfo))
                    .replace("/system/bin/grep", grep_bin)
                    .replace("/sys/class/sec/tsp", str(tsp))
                )
                hs_env = f'ONEOS_GUEST_PROX_HIGH_SENSE="{high_sense}"\n' if high_sense is not None else ""
                script = f'STAGE="{stage}"\nBB="{bb}"\nSENSORS_HAL_RESTART=0\n{hs_env}{patched_fn}\napply_hover_prox_patch\n'
                res = subprocess.run(["sh", "-c", script], capture_output=True, text=True, timeout=30)
                patched_file = stage / "session" / "sensors.inputvirtual.session.so"
                ed_file = stage / "data" / "oneos_prox_ed_mode"
                ed_mode = ed_file.read_text(encoding="utf-8").strip() if ed_file.exists() else None
                return res.returncode, res.stdout, res.stderr, patched_file.read_bytes() if patched_file.exists() else None, ed_mode

        # 1a) Default (unset) S24 FE layout keeps native ear_detect_enable,1 (low sense)
        rc, out, err, p, ed_mode = run_patch(make_synthetic_hover_so(gt_rel=136, strb_insn=0x39000389))
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+136 cave=20B strb=89030039 ear_detect mode 1", out)
        self.assertEqual(p[100:125], b"android.sensor.proximity\x00")
        self.assertEqual(p[200], 0)
        self.assertEqual(p[260:280], b"ear_detect_enable,1\x00")
        self.assertEqual(ed_mode, "1")
        self.assertEqual(p[1024 + 20:1024 + 48].hex(), "08feff549f100071c0fdff54890400513f0900710914a85217000014")
        self.assertEqual(p[1024 + 136:1024 + 156].hex(), "e993891a692a00b92900805289030039cfffff17")

        # 1b) Default (unset) A56 layout also keeps ear_detect_enable,1
        a56_so = make_synthetic_hover_so(
            adrp_x1=0xB0000121, add_x1=0x91304C21, adrp_x2=0xD0FFFE42, add_x2=0x91081042,
            bl_ctor=0x940012AB, bl_log=0x9400042B,
            gt_rel=256, strb_insn=0x383C6A69, include_touch_pocket=True,
        )
        rc, out, err, p, ed_mode = run_patch(a56_so, high_sense="0")
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+256 cave=20B strb=696a3c38 ear_detect mode 1", out)
        self.assertEqual(p[260:280], b"ear_detect_enable,1\x00")
        self.assertEqual(ed_mode, "1")

        # 1c) Opt-in ONEOS_GUEST_PROX_HIGH_SENSE=1 on S24 FE upgrades to mode 3 when TSP confirms OK
        rc, out, err, p, ed_mode = run_patch(make_synthetic_hover_so(gt_rel=136, strb_insn=0x39000389), high_sense="1")
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+136 cave=20B strb=89030039 ear_detect mode 3", out)
        self.assertEqual(p[260:280], b"ear_detect_enable,3\x00")
        self.assertEqual(ed_mode, "3")

        # 2) Opt-in high sense on Galaxy A56 layout (mode 3 rejected -> fallback to mode 1)
        rc, out, err, p, ed_mode = run_patch(
            a56_so,
            tsp_status="NG", tsp_result="ear_detect_enable,3:NG",
            high_sense="1",
        )
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+256 cave=20B strb=696a3c38 ear_detect mode 1", out)
        self.assertEqual(p[260:280], b"ear_detect_enable,1\x00")
        self.assertEqual(ed_mode, "1")
        self.assertEqual(p[1024 + 20:1024 + 48].hex(), "08feff549f100071c0fdff54890400513f0900710914a85235000014")
        self.assertEqual(p[1024 + 256:1024 + 276].hex(), "e993891a692a00b929008052696a3c38b1ffff17")

        # 3) Galaxy A56 tail-merged ALOG (4 setup insns + b +136 = 20B cave -> full 20B hysteresis)
        rc, out, err, p, _ = run_patch(
            make_synthetic_hover_so(
                gt_rel=256, strb_insn=0x383C6A69, tail_merged=True, cave_setup_insns=4, include_touch_pocket=True,
            ),
        )
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+256 cave=20B strb=696a3c38", out)

        # 4) Ultra-short 16B tail-merged cave (or external branch hitting off_gt+16) -> 12B compact fallback, byte +16 untouched!
        orig_ext = make_synthetic_hover_so(gt_rel=256, strb_insn=0x383C6A69, ext_branch_into_gt_off=16)
        rc, out, err, p, _ = run_patch(orig_ext)
        self.assertEqual(rc, 0, out + err)
        self.assertIn("readEvents+256 cave=12B strb=696a3c38", out)
        self.assertEqual(p[1024 + 20:1024 + 48].hex(), "08feff54890400513f0900710914a852e993891a692a00b935000014")
        self.assertEqual(p[1024 + 256:1024 + 268].hex(), "29008052696a3c38b3ffff17")
        self.assertEqual(p[1024 + 256 + 16:1024 + 256 + 24], orig_ext[1024 + 256 + 16:1024 + 256 + 24])

        # 5) External branch targeting off_gt+0 (shared block) -> refused safely!
        rc, out, err, p, _ = run_patch(
            make_synthetic_hover_so(gt_rel=256, strb_insn=0x383C6A69, ext_branch_into_gt_off=0)
        )
        self.assertNotEqual(rc, 0)
        self.assertIn("readEvents count=0", out)
        self.assertIn("gt+256=", out)
        self.assertIsNone(p)


if __name__ == "__main__":
    unittest.main()
