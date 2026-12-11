#!/usr/bin/env python3
"""Unit tests for scripts/coloros-telephony-nr-patch.py, guest_radio_cap_nr.py, and 5G wiring."""

from __future__ import annotations

import hashlib
import importlib.util
from io import BytesIO
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
PATCHER_PATH = ROOT / "scripts" / "coloros-telephony-nr-patch.py"
SMALI_PATCH_PATH = ROOT / "switcher" / "patches" / "guest_radio_cap_nr.py"
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"
SWITCH_SH = ROOT / "switcher" / "assets" / "oneos_switch.sh"

spec_nr = importlib.util.spec_from_file_location("coloros_telephony_nr_patch", PATCHER_PATH)
mod = importlib.util.module_from_spec(spec_nr)
spec_nr.loader.exec_module(mod)


def find_posix_sh() -> str | None:
    sh = shutil.which("sh")
    if sh:
        return sh
    if os.name == "nt":
        git_sh = Path(r"C:\Program Files\Git\bin\sh.exe")
        if git_sh.exists():
            return str(git_sh)
    return None


def encode_uleb128(val: int) -> bytes:
    out = bytearray()
    while True:
        b = val & 0x7F
        val >>= 7
        if val:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def finalize_dex_and_zip(dex: bytearray, entries: dict[str, bytes] | None = None) -> bytes:
    dex_size = len(dex)
    struct.pack_into("<I", dex, 32, dex_size)
    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))

    buf = BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n\n")
        zf.writestr("classes.dex", bytes(dex))
        if entries:
            for k, v in entries.items():
                zf.writestr(k, v)
    return buf.getvalue()


def build_dex_tables(
    strings: list[str],
    types: list[str],
    protos: list[tuple[str, tuple[str, ...]]],
    fields: list[tuple[str, str]],
    methods: list[tuple[str, tuple[str, tuple[str, ...]], str]],
    total_size: int = 8192,
) -> tuple[bytearray, dict[str, int], dict[tuple[str, str], int], dict[tuple[str, tuple[str, tuple[str, ...]], str], int]]:
    assert strings == sorted(strings, key=lambda s: s.encode("utf-8")), "strings must be UTF-8 sorted"
    dex = bytearray(total_size)
    dex[:8] = b"dex\n039\x00"

    sid_map: dict[str, int] = {}
    s_offs: list[int] = []
    cur = 256
    for idx, s in enumerate(strings):
        sid_map[s] = idx
        raw = s.encode("utf-8")
        uleb = encode_uleb128(len(s))
        s_offs.append(cur)
        dex[cur:cur + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
        cur += len(uleb) + len(raw) + 1

    string_ids_off = (cur + 3) & ~3
    for i, soff in enumerate(s_offs):
        struct.pack_into("<I", dex, string_ids_off + i * 4, soff)

    tid_map: dict[str, int] = {}
    type_ids_off = string_ids_off + len(strings) * 4
    for i, t in enumerate(types):
        tid_map[t] = i
        struct.pack_into("<I", dex, type_ids_off + i * 4, sid_map[t])

    # Proto parameter type_lists
    tl_cursor = type_ids_off + len(types) * 4 + len(protos) * 12
    tl_cursor = (tl_cursor + 3) & ~3
    pid_map: dict[tuple[str, tuple[str, ...]], int] = {}
    proto_ids_off = type_ids_off + len(types) * 4
    for i, (ret, pars) in enumerate(protos):
        pid_map[(ret, pars)] = i
        pars_off = 0
        if pars:
            pars_off = tl_cursor
            struct.pack_into("<I", dex, pars_off, len(pars))
            for j, p_desc in enumerate(pars):
                struct.pack_into("<H", dex, pars_off + 4 + j * 2, tid_map[p_desc])
            tl_cursor = (pars_off + 4 + len(pars) * 2 + 3) & ~3
        struct.pack_into("<III", dex, proto_ids_off + i * 12, sid_map["Ldummy;"], tid_map[ret], pars_off)

    field_ids_off = tl_cursor
    fid_map: dict[tuple[str, str], int] = {}
    for i, (cls_d, fname) in enumerate(fields):
        fid_map[(cls_d, fname)] = i
        struct.pack_into("<HHI", dex, field_ids_off + i * 8, tid_map[cls_d], 0, sid_map[fname])

    method_ids_off = (field_ids_off + len(fields) * 8 + 3) & ~3
    mid_map: dict[tuple[str, tuple[str, tuple[str, ...]], str], int] = {}
    for i, (cls_d, proto_key, mname) in enumerate(methods):
        mid_map[(cls_d, proto_key, mname)] = i
        struct.pack_into(
            "<HHI", dex, method_ids_off + i * 8, tid_map[cls_d], pid_map[proto_key], sid_map[mname]
        )

    struct.pack_into("<II", dex, 56, len(strings), string_ids_off)
    struct.pack_into("<II", dex, 64, len(types), type_ids_off)
    struct.pack_into("<II", dex, 72, len(protos), proto_ids_off)
    struct.pack_into("<II", dex, 80, len(fields), field_ids_off)
    struct.pack_into("<II", dex, 88, len(methods), method_ids_off)
    return dex, sid_map, fid_map, mid_map


def build_synthetic_telephony_common_jar() -> tuple[bytes, dict[str, int]]:
    strings = sorted([
        "Landroid/hardware/radio/V1_0/RadioCapability;",
        "Landroid/hardware/radio/modem/RadioCapability;",
        "Lcom/android/internal/telephony/RIL;",
        "Lcom/android/internal/telephony/RILUtils;",
        "Lcom/android/internal/telephony/RadioCapability;",
        "Ljava/lang/String;",
        "Ljava/lang/StringBuilder;",
        "Ldummy;",
        "I",
        "V",
        "<init>",
        "convertHalNetworkTypeBitMask",
        "convertHalRadioCapability: session=",
        "logicalModemUuid",
        "phase",
        "raf",
        "riljLog",
        "session",
        "status",
    ], key=lambda s: s.encode("utf-8"))
    types = [
        "Landroid/hardware/radio/V1_0/RadioCapability;",
        "Landroid/hardware/radio/modem/RadioCapability;",
        "Lcom/android/internal/telephony/RIL;",
        "Lcom/android/internal/telephony/RILUtils;",
        "Lcom/android/internal/telephony/RadioCapability;",
        "Ljava/lang/String;",
        "Ljava/lang/StringBuilder;",
        "Ldummy;",
        "I",
        "V",
    ]
    protos = [
        ("V", ()),
        ("V", ("Ljava/lang/String;",)),
        ("I", ("I",)),
        ("V", ("I",)),
    ]
    fields = [
        ("Landroid/hardware/radio/V1_0/RadioCapability;", "session"),
        ("Landroid/hardware/radio/V1_0/RadioCapability;", "phase"),
        ("Landroid/hardware/radio/V1_0/RadioCapability;", "raf"),
        ("Landroid/hardware/radio/V1_0/RadioCapability;", "logicalModemUuid"),
        ("Landroid/hardware/radio/V1_0/RadioCapability;", "status"),
        ("Landroid/hardware/radio/modem/RadioCapability;", "session"),
        ("Landroid/hardware/radio/modem/RadioCapability;", "phase"),
        ("Landroid/hardware/radio/modem/RadioCapability;", "raf"),
        ("Landroid/hardware/radio/modem/RadioCapability;", "logicalModemUuid"),
        ("Landroid/hardware/radio/modem/RadioCapability;", "status"),
    ]
    methods = [
        ("Lcom/android/internal/telephony/RILUtils;", ("I", ("I",)), "convertHalNetworkTypeBitMask"),
        ("Lcom/android/internal/telephony/RIL;", ("V", ("Ljava/lang/String;",)), "riljLog"),
        ("Lcom/android/internal/telephony/RadioCapability;", ("V", ()), "<init>"),
        # Multiple StringBuilder.<init> overloads to verify prototype disambiguation:
        ("Ljava/lang/StringBuilder;", ("V", ()), "<init>"),
        ("Ljava/lang/StringBuilder;", ("V", ("I",)), "<init>"),
        ("Ljava/lang/StringBuilder;", ("V", ("Ljava/lang/String;",)), "<init>"),
    ]
    dex, sid_map, fid_map, mid_map = build_dex_tables(strings, types, protos, fields, methods, 12288)

    mid_conv = mid_map[("Lcom/android/internal/telephony/RILUtils;", ("I", ("I",)), "convertHalNetworkTypeBitMask")]
    mid_rilj = mid_map[("Lcom/android/internal/telephony/RIL;", ("V", ("Ljava/lang/String;",)), "riljLog")]
    mid_rc_init = mid_map[("Lcom/android/internal/telephony/RadioCapability;", ("V", ()), "<init>")]
    mid_sb_str = mid_map[("Ljava/lang/StringBuilder;", ("V", ("Ljava/lang/String;",)), "<init>")]
    sid_sess = sid_map["convertHalRadioCapability: session="]

    offsets: dict[str, int] = {}
    for idx, (label, cls_d) in enumerate([
        ("hidl", "Landroid/hardware/radio/V1_0/RadioCapability;"),
        ("aidl", "Landroid/hardware/radio/modem/RadioCapability;"),
    ]):
        code_off = 4096 + idx * 512
        struct.pack_into("<HHHHII", dex, code_off, 9, 2, 7, 0, 0, 85)
        insns = code_off + 16
        offsets[label] = insns

        head = mod.pack_units(
            0x7252, fid_map[(cls_d, "session")],
            0x7352, fid_map[(cls_d, "phase")],
            0x7052, fid_map[(cls_d, "raf")],
            0x1071, mid_conv, 0x0000,
            0x040A,
            0x7554, fid_map[(cls_d, "logicalModemUuid")],
            0x7652, fid_map[(cls_d, "status")],
        )
        dex[insns:insns + len(head)] = head
        # Fill logging region u=0x0e..0x48 (first filler unit, string at 0x10, sb.<init> at 0x12, riljLog at 0x46)
        dex[insns + 0x10 * 2:insns + 0x12 * 2] = mod.insn_const_string(1, sid_sess)
        dex[insns + 0x12 * 2:insns + 0x15 * 2] = mod.pack_units(0x2070, mid_sb_str, 0x10)
        dex[insns + 0x46 * 2:insns + 0x49 * 2] = mod.pack_units(0x206E, mid_rilj, 0x0078)
        dex[insns + 0x49 * 2:insns + 0x4B * 2] = mod.pack_units(0x0022, 0x0001)
        dex[insns + 0x51 * 2:insns + 0x54 * 2] = mod.pack_units(0x0776, mid_rc_init, 0x0000)
        dex[insns + 0x54 * 2:insns + 0x55 * 2] = mod.pack_units(0x0011)

    return finalize_dex_and_zip(dex), offsets


def build_synthetic_oplus_telephony_jar() -> tuple[bytes, dict[str, int]]:
    strings = sorted([
        "Landroid/content/Context;",
        "Landroid/telephony/TelephonyManager;",
        "Landroid/text/TextUtils;",
        "Lcom/android/telephony/Rlog;",
        "Lcom/oplus/internal/telephony/networktype/FiveGDemand;",
        "Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;",
        "Ljava/lang/CharSequence;",
        "Ljava/lang/String;",
        "Ldummy;",
        "FiveGDemand",
        "I",
        "V",
        "Z",
        "config_oplus_4g_pref_default",
        "config_oplus_show_5g_pref",
        "d",
        "getBooleanCarrierConfig",
        "getDefault",
        "isEmpty",
        "isSupport5GByCarrier return false because context is null!",
        "log",
    ], key=lambda s: s.encode("utf-8"))
    types = [
        "Landroid/content/Context;",
        "Landroid/telephony/TelephonyManager;",
        "Landroid/text/TextUtils;",
        "Lcom/android/telephony/Rlog;",
        "Lcom/oplus/internal/telephony/networktype/FiveGDemand;",
        "Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;",
        "Ljava/lang/CharSequence;",
        "Ljava/lang/String;",
        "Ldummy;",
        "I",
        "V",
        "Z",
    ]
    protos = [
        ("V", ()),
        ("Z", ("Landroid/content/Context;", "Ljava/lang/String;", "I")),
        ("I", ("Ljava/lang/String;", "Ljava/lang/String;")),
        ("Landroid/telephony/TelephonyManager;", ()),
        ("Z", ("Ljava/lang/CharSequence;",)),
        ("V", ("Ljava/lang/String;",)),
    ]
    methods = [
        ("Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", ("Z", ("Landroid/content/Context;", "Ljava/lang/String;", "I")), "getBooleanCarrierConfig"),
        ("Lcom/android/telephony/Rlog;", ("I", ("Ljava/lang/String;", "Ljava/lang/String;")), "d"),
        ("Landroid/telephony/TelephonyManager;", ("Landroid/telephony/TelephonyManager;", ()), "getDefault"),
        ("Landroid/text/TextUtils;", ("Z", ("Ljava/lang/CharSequence;",)), "isEmpty"),
        ("Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", ("V", ("Ljava/lang/String;",)), "log"),
    ]
    dex, sid_map, _, mid_map = build_dex_tables(strings, types, protos, [], methods, 12288)

    mid_get_bool = mid_map[("Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", ("Z", ("Landroid/content/Context;", "Ljava/lang/String;", "I")), "getBooleanCarrierConfig")]
    mid_rlog_d = mid_map[("Lcom/android/telephony/Rlog;", ("I", ("Ljava/lang/String;", "Ljava/lang/String;")), "d")]
    mid_tm_def = mid_map[("Landroid/telephony/TelephonyManager;", ("Landroid/telephony/TelephonyManager;", ()), "getDefault")]
    mid_is_empty = mid_map[("Landroid/text/TextUtils;", ("Z", ("Ljava/lang/CharSequence;",)), "isEmpty")]
    mid_log = mid_map[("Lcom/oplus/internal/telephony/networktype/OplusPhoneUtils;", ("V", ("Ljava/lang/String;",)), "log")]

    # FiveGDemand.isSupport5GByCarrier: (5, 3, 3, 0, 43)
    code_5g = 4096
    struct.pack_into("<HHHHII", dex, code_5g, 5, 3, 3, 0, 0, 43)
    ins_5g = code_5g + 16
    anchor_5g = (
        mod.insn_const_string(2, sid_map["FiveGDemand"])
        + mod.pack_units(0x0339, 9)
        + mod.insn_const_string(3, sid_map["isSupport5GByCarrier return false because context is null!"])
        + mod.pack_units(0x2071, mid_rlog_d, 0x0032)
        + mod.insn_const4(2, 0)
        + mod.insn_return(2)
        + mod.insn_const_string(0, sid_map["config_oplus_show_5g_pref"])
        + mod.pack_units(0x3071, mid_get_bool, 0x0403)
    )
    dex[ins_5g:ins_5g + len(anchor_5g)] = anchor_5g
    dex[ins_5g + 0x2A * 2:ins_5g + 0x2B * 2] = mod.pack_units(0x030F)

    # OplusPhoneUtils.isDefault4gPrefByConfig: (4, 2, 3, 0, 74)
    code_4g = 5120
    struct.pack_into("<HHHHII", dex, code_4g, 4, 2, 3, 0, 0, 74)
    ins_4g = code_4g + 16
    dex[ins_4g:ins_4g + 6] = mod.pack_units(0x0071, mid_tm_def, 0x0000)
    dex[ins_4g + 0x1A * 2:ins_4g + 0x1D * 2] = mod.pack_units(0x1071, mid_is_empty, 0x0000)
    tail_4g = (
        mod.insn_const_string(0, sid_map["config_oplus_4g_pref_default"])
        + mod.pack_units(0x3071, mid_get_bool, 0x0302)
        + mod.pack_units(0x020A)
    )
    dex[ins_4g + 0x2A * 2:ins_4g + 0x2A * 2 + len(tail_4g)] = tail_4g
    dex[ins_4g + 0x46 * 2:ins_4g + 0x49 * 2] = mod.pack_units(0x1071, mid_log, 0x0003)
    dex[ins_4g + 0x49 * 2:ins_4g + 0x4A * 2] = mod.pack_units(0x020F)

    return finalize_dex_and_zip(dex), {"ins_5g": ins_5g, "ins_4g": ins_4g}


SAMPLE_RILUTILS_SMALI = """\
.class public Lcom/android/internal/telephony/RILUtils;
.super Ljava/lang/Object;

.method public static convertHalNetworkTypeBitMask(I)I
    .locals 1

    const/4 v0, 0x0

    return v0
.end method

.method public static convertHalRadioCapability(Landroid/hardware/radio/V1_0/RadioCapability;Lcom/android/internal/telephony/RIL;)Lcom/android/internal/telephony/RadioCapability;
    .locals 7

    iget v0, p0, Landroid/hardware/radio/V1_0/RadioCapability;->raf:I

    invoke-static {v0}, Lcom/android/internal/telephony/RILUtils;->convertHalNetworkTypeBitMask(I)I

    move-result v3

    .line 42
    new-instance v0, Lcom/android/internal/telephony/RadioCapability;

    return-object v0
.end method

.method public static convertHalRadioCapability(Landroid/hardware/radio/modem/RadioCapability;Lcom/android/internal/telephony/RIL;)Lcom/android/internal/telephony/RadioCapability;
    .locals 7

    iget v0, p0, Landroid/hardware/radio/modem/RadioCapability;->raf:I

    invoke-static {v0}, Lcom/android/internal/telephony/RILUtils;->convertHalNetworkTypeBitMask(I)I

    move-result v3

    new-instance v0, Lcom/android/internal/telephony/RadioCapability;

    return-object v0
.end method
"""


class Coloros5gNrPatchTests(unittest.TestCase):
    def test_telephony_common_dex_patch_and_zip_integrity(self):
        jar_bytes, offsets = build_synthetic_telephony_common_jar()
        patched, edits = mod.patch_jar(jar_bytes, "telephony-common")

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(b"Manifest-Version: 1.0\n\n", zf.read("META-INF/MANIFEST.MF"))
            dex = zf.read("classes.dex")

        self.assertEqual(len(jar_bytes), len(patched))
        self.assertEqual(dex[12:32], hashlib.sha1(dex[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", dex, 8)[0], zlib.adler32(dex[12:]))

        expected_slice = (
            mod.insn_if_eqz(4, 5)
            + mod.insn_const_high16(0, mod.NR_BITMASK >> 16)
            + mod.insn_or_int_2addr(4, 0)
            + mod.insn_nop(54)
        )
        for label in ("hidl", "aidl"):
            off = offsets[label]
            self.assertEqual(dex[off + 0x0E * 2:off + 0x49 * 2], expected_slice)

        with self.assertRaises(ValueError):
            mod.patch_jar(patched, "telephony-common")
        self.assertGreaterEqual(len(edits), 5)

    def test_oplus_telephony_common_dex_patch_and_zip_integrity(self):
        jar_bytes, offsets = build_synthetic_oplus_telephony_jar()
        patched, edits = mod.patch_jar(jar_bytes, "oplus-telephony-common")

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex = zf.read("classes.dex")

        self.assertEqual(dex[12:32], hashlib.sha1(dex[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", dex, 8)[0], zlib.adler32(dex[12:]))

        ins_5g = offsets["ins_5g"]
        self.assertEqual(struct.unpack_from("<H", dex, ins_5g + 0x09 * 2)[0], 0x0212)  # null-ctx false preserved
        self.assertEqual(
            dex[ins_5g + 0x0B * 2:ins_5g + 0x2B * 2],
            mod.insn_const4(0, 1) + mod.insn_return(0) + mod.insn_nop(30),
        )
        ins_4g = offsets["ins_4g"]
        self.assertEqual(
            dex[ins_4g:ins_4g + 74 * 2],
            mod.insn_const4(0, 0) + mod.insn_return(0) + mod.insn_nop(72),
        )

        with self.assertRaises(ValueError):
            mod.patch_jar(patched, "oplus-telephony-common")
        self.assertGreaterEqual(len(edits), 5)

    def test_cli_shell_mode_output_applies_cleanly_under_posix_sh(self):
        sh_exe = find_posix_sh()
        if not sh_exe:
            self.skipTest("No POSIX sh available")
        jar_tc, _ = build_synthetic_telephony_common_jar()
        jar_otc, _ = build_synthetic_oplus_telephony_jar()
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            p_tc = tdp / "tc.jar"
            p_tc_out = tdp / "tc_out.jar"
            p_otc = tdp / "otc.jar"
            p_otc_out = tdp / "otc_out.jar"
            p_tc.write_bytes(jar_tc)
            p_otc.write_bytes(jar_otc)

            res = subprocess.run(
                [
                    sys.executable,
                    str(PATCHER_PATH),
                    "--telephony-common",
                    str(p_tc),
                    str(p_tc_out),
                    "--oplus-telephony",
                    str(p_otc),
                    str(p_otc_out),
                    "--shell",
                ],
                capture_output=True,
                text=True,
                check=True,
            )
            sh_tc = tdp / "sh_tc.jar"
            sh_otc = tdp / "sh_otc.jar"
            script = (
                "BB=''\n"
                + res.stdout
                + f'coloros_telephony_nr_patch "{p_tc.as_posix()}" "{sh_tc.as_posix()}"\n'
                + f'coloros_oplus_telephony_5g_patch "{p_otc.as_posix()}" "{sh_otc.as_posix()}"\n'
            )
            subprocess.run([sh_exe, "-e", "-s"], input=script, text=True, check=True, capture_output=True)
            self.assertEqual(p_tc_out.read_bytes(), sh_tc.read_bytes())
            self.assertEqual(p_otc_out.read_bytes(), sh_otc.read_bytes())

    def test_telephony_common_pins_for_aosp_sets(self):
        sh_exe = find_posix_sh()
        if not sh_exe:
            self.skipTest("No POSIX sh available")
        jar_tc, _ = build_synthetic_telephony_common_jar()
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            p_tc = tdp / "tc.jar"
            p_tc.write_bytes(jar_tc)
            res = subprocess.run(
                [sys.executable, str(PATCHER_PATH), "--telephony-common-pins", str(p_tc), "--shell"],
                capture_output=True, text=True, check=True,
            )
            self.assertEqual(res.stdout.count("coloros_telephony_nr_expected()"), 1)
            self.assertEqual(res.stdout.count("coloros_telephony_nr_patch()"), 1)
            out = tdp / "out.jar"
            script = "BB=''\n" + res.stdout + f'coloros_telephony_nr_patch "{p_tc.as_posix()}" "{out.as_posix()}"\n'
            subprocess.run([sh_exe, "-e", "-s"], input=script, text=True, check=True, capture_output=True)
            ref = tdp / "ref.jar"
            subprocess.run(
                [sys.executable, str(PATCHER_PATH), "--telephony-common", str(p_tc), str(ref)],
                capture_output=True, text=True, check=True,
            )
            self.assertEqual(ref.read_bytes(), out.read_bytes())

    def test_guest_prepare_nr_patch_logs_and_aosp_pins(self):
        gp = PREPARE_SH.read_text(encoding="utf-8")
        for needle in (
            "Telephony NR patch: on",
            "Telephony NR patch: off",
            "is not pinned, left as shipped",
            "48f1c98d6bdd26249419047cc58aaa6683d270c65c30de83dd4e01dbbeed5bd1) echo 4bae1b1adab4f748b3efbd6cf8ccdad44a0c17886d871b2ba2d5a8525cd4fe5b",
            "c5b50fd7fefe21988c8f920aa68dcd81e7b826cd0abe5b7509c999d6d8f0cdf2) echo 34c975a3128e4b3792dcf630b6bbf46e560e26e43c12c497030ad66ca6a90f98",
        ):
            self.assertIn(needle, gp)

    def test_guest_radio_cap_nr_smali_patcher(self):
        with tempfile.TemporaryDirectory() as td:
            smali_dir = Path(td) / "smali_classes2" / "com" / "android" / "internal" / "telephony"
            smali_dir.mkdir(parents=True)
            target = smali_dir / "RILUtils.smali"
            target.write_text(SAMPLE_RILUTILS_SMALI, encoding="utf-8", newline="\n")

            res = subprocess.run(
                [sys.executable, str(SMALI_PATCH_PATH), td],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertEqual("smali_classes2\n", res.stdout)
            patched_text = target.read_text(encoding="utf-8")
            self.assertEqual(patched_text.count("const/high16 v0, 0x80000"), 2)
            self.assertEqual(patched_text.count("or-int/2addr v3, v0"), 2)
            self.assertIn(":oneos_rc_nr_0", patched_text)
            self.assertIn(":oneos_rc_nr_1", patched_text)
            self.assertIn(".method public static convertHalNetworkTypeBitMask(I)I\n    .locals 1\n\n    const/4 v0, 0x0\n\n    return v0\n.end method", patched_text)

            again = subprocess.run([sys.executable, str(SMALI_PATCH_PATH), td], capture_output=True, text=True)
            self.assertNotEqual(0, again.returncode)
            self.assertIn("already patched", again.stderr)

    def test_guest_prepare_and_oneos_switch_5g_wiring(self):
        gp = PREPARE_SH.read_text(encoding="utf-8")
        sw = SWITCH_SH.read_text(encoding="utf-8")

        for needle in (
            "coloros_oplus_telephony_5g_expected()",
            "coloros_oplus_telephony_5g_patch()",
            "coloros_telephony_nr_expected()",
            "coloros_telephony_nr_patch()",
            "getprop ril.5g_rf",
            "getprop ril.enabled_5g_rf",
            "ONEOS_GUEST_5G:-1",
            'OTC_OUT="$STAGE/oneos_oplus_telephony_common_patched.jar"',
            'TC_OUT="$STAGE/oneos_telephony_common_patched.jar"',
            '"$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/boot.*',
            '"$STAGE"/data/misc/apexdata/com.android.art/cache-info.xml',
            '"$STAGE"/data/misc/apexdata/com.android.art/oneos_jars',
            "seed_settings \"$GSET\" settings_global oplus_customize_5g_test_version=1",
        ):
            self.assertIn(needle, gp, f"Missing in guest_prepare.sh: {needle}")

        # Verify guards.txt invariant: telephony-common_patched.jar itself is never modified.
        tc_block = gp.split("coloros_telephony_nr_expected()", 1)[1].split("Bound telephony-common_patched.jar", 1)[0]
        self.assertNotIn('mv -f "$TC_TMP" "$STAGE/telephony-common_patched.jar"', tc_block)
        self.assertIn('if [ "$TC_FRESH" = 1 ]; then', tc_block)

        # Verify seed happens before section 5.1 marker (outside mobile_data test slice).
        idx_seed = gp.index("oplus_customize_5g_test_version=1")
        idx_51 = gp.index('echo "=== 5.1 $(date +%T) settings seeded ==="')
        self.assertLess(idx_seed, idx_51)

        # Verify oneos_switch.sh sets HOST_5G and updates guest setting in UI Activator.
        self.assertIn("HOST_5G=0", sw)
        self.assertIn("if [ $GUEST_OPLUS = 1 ] && [ $HOST_5G = 1 ]; then", sw)
        self.assertIn("settings put global oplus_customize_5g_test_version 1", sw)

    def test_guest_prepare_non_pinned_or_non_5g_fallback_under_posix_sh(self):
        sh_exe = find_posix_sh()
        if not sh_exe:
            self.skipTest("No POSIX sh available")
        gp = PREPARE_SH.read_text(encoding="utf-8")
        otc_block = gp[
            gp.index("coloros_oplus_telephony_5g_expected()"):
            gp.index("# Play services and the Play Store from One UI's copy")
        ]
        tc_block = gp[
            gp.index("coloros_telephony_nr_expected()"):
            gp.index("# libcamera_client_patched.so")
        ]

        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            (tdp / "rootfs/system/framework").mkdir(parents=True)
            (tdp / "rootfs/system_ext/framework").mkdir(parents=True)
            otc = tdp / "oplus-telephony-common_patched.jar"
            tc = tdp / "telephony-common_patched.jar"
            otc.write_bytes(b"unpinned-otc")
            tc.write_bytes(b"unpinned-tc")
            (tdp / "rootfs/system_ext/framework/oplus-telephony-common.jar").write_bytes(b"orig-otc")
            (tdp / "rootfs/system/framework/telephony-common.jar").write_bytes(b"orig-tc")
            stale_otc = tdp / "oneos_oplus_telephony_common_patched.jar"
            stale_tc = tdp / "oneos_telephony_common_patched.jar"
            stale_otc.write_bytes(b"stale")
            stale_tc.write_bytes(b"stale")
            art_dir = tdp / "data/misc/apexdata/com.android.art/dalvik-cache/arm64"
            art_dir.mkdir(parents=True)
            (art_dir / "boot.art").write_bytes(b"boot")

            env_head = (
                f'STAGE="{tdp.as_posix()}"\n'
                f'ROOTFS="{(tdp / "rootfs").as_posix()}"\n'
                f'GUEST_SYSTEM_EXT="{(tdp / "rootfs/system_ext").as_posix()}"\n'
                'BB=busybox_stub\n'
                'busybox_stub() {\n'
                '  case "$1" in\n'
                '    sha256sum) shift; sha256sum "$@" ;;\n'
                '    mktemp) shift; mktemp "$@" ;;\n'
                '    dd) shift; dd "$@" ;;\n'
                '    chcon|umount|mount) return 0 ;;\n'
                '    *) return 0 ;;\n'
                '  esac\n'
                '}\n'
                'getprop() { [ "$1" = ril.5g_rf ] && echo 1; }\n'
                'ONEOS_GUEST_5G=0\n'
            )
            subprocess.run(
                [sh_exe, "-e", "-s"],
                input=env_head + otc_block + tc_block,
                text=True,
                check=True,
                capture_output=True,
            )
            # Stale patched JARs removed when disabled; original guarded JARs untouched; boot.art kept
            self.assertFalse(stale_otc.exists())
            self.assertFalse(stale_tc.exists())
            self.assertEqual(b"unpinned-tc", tc.read_bytes())
            self.assertTrue((art_dir / "boot.art").exists())


    def test_find_string_id_mutf8_and_surrogate_order(self):
        entries = [b"", b"\xc0\x80sentinel", b"2", "\U0001F600".encode("utf-8"), "\ufffd".encode("utf-8")]
        entries_sorted = sorted(entries, key=mod._mutf8_sort_key)
        dex = bytearray(4096)
        dex[:8] = b"dex\n039\x00"
        cur = 256
        offs = []
        for raw in entries_sorted:
            u = encode_uleb128(1)
            offs.append(cur)
            dex[cur:cur + len(u) + len(raw) + 1] = u + raw + b"\x00"
            cur += len(u) + len(raw) + 1
        sid_off = (cur + 3) & ~3
        for i, soff in enumerate(offs):
            struct.pack_into("<I", dex, sid_off + i * 4, soff)
        struct.pack_into("<I", dex, 32, len(dex))
        struct.pack_into("<II", dex, 56, len(entries_sorted), sid_off)
        self.assertEqual(mod.find_string_id(bytes(dex), "2"), entries_sorted.index(b"2"))
        self.assertEqual(mod.find_string_id(bytes(dex), "\U0001F600"), entries_sorted.index("\U0001F600".encode("utf-8")))
        self.assertEqual(mod.find_string_id(bytes(dex), "\ufffd"), entries_sorted.index("\ufffd".encode("utf-8")))


    def test_zip_comment_bounds_zip64_and_cli_argparser(self):
        comment = b"telephony-nr-zip-comment"
        for kind, raw_jar in (
            ("telephony-common", build_synthetic_telephony_common_jar()[0]),
            ("oplus-telephony-common", build_synthetic_oplus_telephony_jar()[0]),
        ):
            eocd_orig = len(raw_jar) - 22
            jar_c = bytearray(raw_jar)
            struct.pack_into("<H", jar_c, eocd_orig + 20, len(comment))
            jar_commented = bytes(jar_c) + comment
            patched, _ = mod.patch_jar(jar_commented, kind)
            self.assertEqual(len(jar_commented), len(patched))
            with zipfile.ZipFile(BytesIO(jar_commented)) as zf_in:
                entry = zf_in.getinfo("classes.dex")
            with zipfile.ZipFile(BytesIO(patched)) as zf:
                self.assertIsNone(zf.testzip())
                self.assertEqual(comment, zf.comment)

            with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
                mod.locate_stored_dex_in_zip(jar_commented[:10], entry)
            bad_bounds = bytearray(jar_commented)
            struct.pack_into("<I", bad_bounds, eocd_orig + 12, 0x7FFF0000)
            with self.assertRaisesRegex(ValueError, "central directory bounds"):
                mod.locate_stored_dex_in_zip(bytes(bad_bounds), entry)
            bad_zip64 = bytearray(jar_commented)
            struct.pack_into("<H", bad_zip64, eocd_orig + 10, 0xFFFF)
            with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
                mod.locate_stored_dex_in_zip(bytes(bad_zip64), entry)

        for args in ([], ["--shell"]):
            res = subprocess.run([sys.executable, str(PATCHER_PATH), *args], capture_output=True, text=True)
            self.assertEqual(1, res.returncode)
            self.assertIn("coloros-telephony-nr-patch:", res.stderr)
            self.assertNotIn("Traceback", res.stdout + res.stderr)


if __name__ == "__main__":
    unittest.main()
