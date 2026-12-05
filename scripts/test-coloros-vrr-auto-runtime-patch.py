#!/usr/bin/env python3
"""Unit tests for scripts/coloros-vrr-auto-runtime-patch.py and guest_prepare.sh VRR + Hook B wiring."""

from __future__ import annotations

import glob
import hashlib
import importlib.util
from io import BytesIO
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
VRR_PATCH_PATH = ROOT / "scripts" / "coloros-vrr-auto-runtime-patch.py"
PREPARE_SH = ROOT / "switcher" / "assets" / "guest_prepare.sh"
CHECK_DEX_PY = ROOT / "scripts" / "check-dex.py"

spec = importlib.util.spec_from_file_location("vrr_auto_patch", VRR_PATCH_PATH)
vrr_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vrr_mod)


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


def _mutf8_key(raw: bytes) -> bytes:
    return (
        raw.replace(b"\xc0\x80", b"\x00")
        .decode("utf-8", errors="surrogatepass")
        .encode("utf-16-be", errors="surrogatepass")
    )


def find_posix_sh() -> str | None:
    sh = shutil.which("sh")
    if sh:
        return sh
    if os.name == "nt":
        git_sh = Path(r"C:\Program Files\Git\bin\sh.exe")
        if git_sh.exists():
            return str(git_sh)
    return None


def _shorty_of(ret: str, params: tuple[str, ...] | list[str]) -> bytes:
    def _sc(t: str) -> str:
        return "L" if t.startswith(("L", "[")) else t
    return (_sc(ret) + "".join(_sc(p) for p in params)).encode("utf-8")


def build_synthetic_oplus_services_jar(
    compress_type: int = zipfile.ZIP_STORED,
    overlap_try_on_boost: bool = False,
) -> tuple[bytes, dict]:
    types = [
        "F",
        "I",
        "J",
        "Landroid/os/IBinder;",
        "Landroid/os/Trace;",
        vrr_mod.DISPLAY_MODE_CLS,
        vrr_mod.SPECS_CLS,
        vrr_mod.IDLE_CFG_CLS,
        vrr_mod.RANGES_CLS,
        vrr_mod.WORK_DUR_CLS,
        vrr_mod.ACTIVITY_CLS,
        vrr_mod.POLICY_CLS,
        vrr_mod.UTILS_CLS,
        vrr_mod.SB_CLS,
        "V",
        "Z",
    ]
    protos = [
        ("I", []),
        ("I", ["I"]),
        ("V", [vrr_mod.ACTIVITY_CLS]),
        ("V", [vrr_mod.DISPLAY_MODE_CLS, vrr_mod.SB_CLS]),
        ("V", ["I", vrr_mod.RANGES_CLS, "F", vrr_mod.DISPLAY_MODE_CLS]),
        (
            "V",
            [
                "Landroid/os/IBinder;",
                "I",
                "Z",
                vrr_mod.RANGES_CLS,
                vrr_mod.RANGES_CLS,
                vrr_mod.IDLE_CFG_CLS,
                vrr_mod.WORK_DUR_CLS,
            ],
        ),
        ("V", ["J", "Ljava/lang/String;"]),
    ]
    # Keep method list sorted by (class_idx, name_idx, proto_idx) for clean class_data diffs.
    methods = [
        ("Landroid/os/Trace;", "traceBegin", "V", ["J", "Ljava/lang/String;"]),
        (
            vrr_mod.SPECS_CLS,
            "<init>",
            "V",
            [
                "Landroid/os/IBinder;",
                "I",
                "Z",
                vrr_mod.RANGES_CLS,
                vrr_mod.RANGES_CLS,
                vrr_mod.IDLE_CFG_CLS,
                vrr_mod.WORK_DUR_CLS,
            ],
        ),
        (vrr_mod.POLICY_CLS, "adjustPreferredModeId", "I", ["I"]),
        (vrr_mod.POLICY_CLS, "getCurrentDefaultRateId", "I", []),
        (
            vrr_mod.POLICY_CLS,
            "lambda$setDisplayConfigSpecs$5",
            "V",
            ["I", vrr_mod.RANGES_CLS, "F", vrr_mod.DISPLAY_MODE_CLS],
        ),
        (vrr_mod.POLICY_CLS, "setDisplayConfigSpecs", "V", [vrr_mod.DISPLAY_MODE_CLS, vrr_mod.SB_CLS]),
        (vrr_mod.POLICY_CLS, "startAppSwitchBoost", "V", [vrr_mod.ACTIVITY_CLS]),
        (vrr_mod.UTILS_CLS, "getDefaultRefreshRateId", "I", ["I"]),
    ]
    shorties = [_shorty_of(r, prms) for r, prms in protos]
    raw_strings = (
        [b"", b"\xc0\x80vrr_mutf8_sentinel", b"Ljava/lang/Object;", b"Ljava/lang/String;"]
        + [s.encode("utf-8") for s in types]
        + shorties
        + [
            b"<init>",
            b"adjustPreferredModeId",
            b"getCurrentDefaultRateId",
            b"getDefaultRefreshRateId",
            b"lambda$setDisplayConfigSpecs$5",
            b"setDisplayConfigSpecs",
            b"startAppSwitchBoost",
            b"traceBegin",
        ]
    )
    all_types = sorted(set(types + ["Ljava/lang/Object;", "Ljava/lang/String;"]))
    dex = bytearray(8192)
    dex[:8] = b"dex\n039\x00"

    sorted_raw = sorted(set(raw_strings), key=_mutf8_key)
    sid_map = {s: i for i, s in enumerate(sorted_raw)}
    cur = 0x100
    s_offs = []
    for raw in sorted_raw:
        u16_len = len(_mutf8_key(raw)) // 2
        uleb = encode_uleb128(u16_len)
        s_offs.append(cur)
        dex[cur:cur + len(uleb) + len(raw) + 1] = uleb + raw + b"\x00"
        cur += len(uleb) + len(raw) + 1

    cur = (cur + 3) & ~3
    string_ids_off = cur
    for i, soff in enumerate(s_offs):
        struct.pack_into("<I", dex, string_ids_off + i * 4, soff)
    cur += len(sorted_raw) * 4

    all_types = sorted(all_types, key=lambda t: sid_map[t.encode("utf-8")])
    type_ids_off = cur
    tid_map = {}
    for i, t in enumerate(all_types):
        tid_map[t] = i
        struct.pack_into("<I", dex, type_ids_off + i * 4, sid_map[t.encode("utf-8")])
    cur += len(all_types) * 4

    protos = sorted(protos, key=lambda rp: (tid_map[rp[0]], [tid_map[x] for x in rp[1]]))
    proto_ids_off = cur
    proto_map = {}
    type_list_cursor = proto_ids_off + len(protos) * 12
    tl_offs = []
    for i, (ret, params) in enumerate(protos):
        proto_map[(ret, tuple(params))] = i
        shorty_sid = sid_map[_shorty_of(ret, params)]
        if params:
            params_off = type_list_cursor
            tl_offs.append(params_off)
            struct.pack_into("<I", dex, params_off, len(params))
            for j, p in enumerate(params):
                struct.pack_into("<H", dex, params_off + 4 + j * 2, tid_map[p])
            type_list_cursor = (params_off + 4 + len(params) * 2 + 3) & ~3
        else:
            params_off = 0
        struct.pack_into("<III", dex, proto_ids_off + i * 12, shorty_sid, tid_map[ret], params_off)
    cur = type_list_cursor

    methods = sorted(
        methods,
        key=lambda m: (tid_map[m[0]], sid_map[m[1].encode("utf-8")], proto_map[(m[2], tuple(m[3]))]),
    )
    method_ids_off = cur
    mid_map = {}
    for i, (cls_d, name, ret, params) in enumerate(methods):
        mid_map[(cls_d, name, ret, tuple(params))] = i
        struct.pack_into(
            "<HHI",
            dex,
            method_ids_off + i * 8,
            tid_map[cls_d],
            proto_map[(ret, tuple(params))],
            sid_map[name.encode("utf-8")],
        )
    cur += len(methods) * 8
    cur = (cur + 3) & ~3

    mid_adj = mid_map[(vrr_mod.POLICY_CLS, "adjustPreferredModeId", "I", ("I",))]
    mid_get_def = mid_map[(vrr_mod.POLICY_CLS, "getCurrentDefaultRateId", "I", ())]
    mid_utils_def = mid_map[(vrr_mod.UTILS_CLS, "getDefaultRefreshRateId", "I", ("I",))]
    mid_lambda = mid_map[
        (vrr_mod.POLICY_CLS, "lambda$setDisplayConfigSpecs$5", "V", ("I", vrr_mod.RANGES_CLS, "F", vrr_mod.DISPLAY_MODE_CLS))
    ]
    mid_specs_init = mid_map[
        (
            vrr_mod.SPECS_CLS,
            "<init>",
            "V",
            (
                "Landroid/os/IBinder;",
                "I",
                "Z",
                vrr_mod.RANGES_CLS,
                vrr_mod.RANGES_CLS,
                vrr_mod.IDLE_CFG_CLS,
                vrr_mod.WORK_DUR_CLS,
            ),
        )
    ]
    mid_boost = mid_map[(vrr_mod.POLICY_CLS, "startAppSwitchBoost", "V", (vrr_mod.ACTIVITY_CLS,))]
    mid_set_specs = mid_map[
        (vrr_mod.POLICY_CLS, "setDisplayConfigSpecs", "V", (vrr_mod.DISPLAY_MODE_CLS, vrr_mod.SB_CLS))
    ]
    mid_trace_begin = mid_map[("Landroid/os/Trace;", "traceBegin", "V", ("J", "Ljava/lang/String;"))]

    cur = 0x1200
    # 1. adjustPreferredModeId (12 units)
    ci_adj = cur
    c_adj = ci_adj + 16
    struct.pack_into("<HHHHII", dex, ci_adj, 3, 2, 1, 0, 0, 12)
    adj_code = vrr_mod.pack_units(
        0x0238, 3,                         # if-eqz v2, +3
        0x020F,                            # return v2
        0x106E, mid_get_def, 0x0001,       # invoke-virtual {v1}, getCurrentDefaultRateId()
        0x000A,                            # move-result v0
        0x1071, mid_utils_def, 0x0000,     # invoke-static {v0}, getDefaultRefreshRateId(I)
        0x000A,                            # move-result v0
        0x000F,                            # return v0
    )
    assert len(adj_code) == 24
    dex[c_adj:c_adj + len(adj_code)] = adj_code
    cur = (c_adj + len(adj_code) + 3) & ~3

    # 2. lambda$setDisplayConfigSpecs$5 (15 units)
    ci_lam = cur
    c_lam = ci_lam + 16
    struct.pack_into("<HHHHII", dex, ci_lam, 17, 5, 10, 0, 0, 15)
    lam_code = vrr_mod.pack_units(
        0x0912,                            # const/4 v9, #0
        0x0A12,                            # const/4 v10, #0
        0x0612,                            # const/4 v6, #0 (allowGroupSwitching=false) -> +0x2*2
        0xE807,                            # move-object v8, v14
        0xD501,                            # move v5, v13
        0xE707,                            # move-object v7, v14
        0x0876, mid_specs_init, 0x0003,    # invoke-direct/range {v3..v10}, DesiredDisplayModeSpecs.<init>
        0x000E,                            # return-void
        0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
    )
    assert len(lam_code) == 30
    dex[c_lam:c_lam + len(lam_code)] = lam_code
    cur = (c_lam + len(lam_code) + 3) & ~3

    # 3. startAppSwitchBoost (16 units + 1 try_item + catch handlers)
    ci_bst = cur
    c_bst = ci_bst + 16
    struct.pack_into("<HHHHII", dex, ci_bst, 23, 2, 5, 1, 0, 16)
    bst_code = vrr_mod.pack_units(
        0x0716, 32,                        # const-wide/16 v7, #32
        0x3071, mid_trace_begin, 0x8706,   # invoke-static {v7,v8,v6}, Trace.traceBegin
        0x3070, mid_set_specs, 0x0E01,     # invoke-direct {v1,v0,v14}, setDisplayConfigSpecs -> +0x5*2
        0x0622, tid_map[vrr_mod.SB_CLS],   # new-instance v6, StringBuilder
        0x000E,                            # return-void
        0x000E,                            # return-void (try target)
        0x0000, 0x0000, 0x0000, 0x0000,
    )
    assert len(bst_code) == 32
    dex[c_bst:c_bst + len(bst_code)] = bst_code
    tries_off = c_bst + len(bst_code)
    if overlap_try_on_boost:
        struct.pack_into("<IHH", dex, tries_off, 0x0002, 0x0007, 0x0001)
    else:
        struct.pack_into("<IHH", dex, tries_off, 0x0000, 0x0002, 0x0001)
    dex[tries_off + 8:tries_off + 11] = bytes([1, 0, 0x0B])
    cur = (tries_off + 11 + 3) & ~3

    # class_data_item for OplusRefreshRatePolicyImpl
    class_data_off = cur
    direct_m = sorted([(mid_lambda, 0x1002, ci_lam), (mid_boost, 0x0002, ci_bst)])
    cd_buf = bytearray()
    cd_buf += encode_uleb128(0)  # static_fields
    cd_buf += encode_uleb128(0)  # instance_fields
    cd_buf += encode_uleb128(2)  # direct_methods: lambda$setDisplayConfigSpecs$5, startAppSwitchBoost
    cd_buf += encode_uleb128(1)  # virtual_methods: adjustPreferredModeId
    prev_mid = 0
    for mid, flags, coff in direct_m:
        cd_buf += encode_uleb128(mid - prev_mid) + encode_uleb128(flags) + encode_uleb128(coff)
        prev_mid = mid
    cd_buf += encode_uleb128(mid_adj) + encode_uleb128(0x0001) + encode_uleb128(ci_adj)
    dex[class_data_off:class_data_off + len(cd_buf)] = cd_buf
    cur = (class_data_off + len(cd_buf) + 3) & ~3

    class_defs_off = cur
    struct.pack_into(
        "<IIIIIIII",
        dex,
        class_defs_off,
        tid_map[vrr_mod.POLICY_CLS],
        0x0001,
        tid_map["Ljava/lang/Object;"],
        0,
        0xFFFFFFFF,
        0,
        class_data_off,
        0,
    )
    cur = (class_defs_off + 32 + 3) & ~3

    map_off = cur
    map_items = [
        (0x0000, 1, 0),
        (0x0001, len(sorted_raw), string_ids_off),
        (0x0002, len(all_types), type_ids_off),
        (0x0003, len(protos), proto_ids_off),
        (0x0005, len(methods), method_ids_off),
        (0x0006, 1, class_defs_off),
        (0x2000, 1, class_data_off),
        (0x1001, len(tl_offs), tl_offs[0]),
        (0x2001, 3, ci_adj),
        (0x2002, len(sorted_raw), s_offs[0]),
        (0x1000, 1, map_off),
    ]
    map_items.sort(key=lambda it: it[2])
    struct.pack_into("<I", dex, cur, len(map_items))
    cur += 4
    for m_type, m_cnt, m_off in map_items:
        struct.pack_into("<HHII", dex, cur, m_type, 0, m_cnt, m_off)
        cur += 12
    dex = dex[:cur]

    struct.pack_into("<II", dex, 32, len(dex), 112)
    struct.pack_into("<I", dex, 40, 0x12345678)
    struct.pack_into("<I", dex, 52, map_off)
    struct.pack_into("<II", dex, 56, len(sorted_raw), string_ids_off)
    struct.pack_into("<II", dex, 64, len(all_types), type_ids_off)
    struct.pack_into("<II", dex, 72, len(protos), proto_ids_off)
    struct.pack_into("<II", dex, 80, 0, 0)
    struct.pack_into("<II", dex, 88, len(methods), method_ids_off)
    struct.pack_into("<II", dex, 96, 1, class_defs_off)
    struct.pack_into("<II", dex, 104, len(dex) - 112, 112)

    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))

    bio = BytesIO()
    with zipfile.ZipFile(bio, "w") as zf:
        zf.writestr("classes3.dex", bytes(dex), compress_type=compress_type)
    return bio.getvalue(), {"c_adj": c_adj, "c_lam": c_lam, "c_bst": c_bst}


class ColorOSVrrAutoRuntimePatchTests(unittest.TestCase):
    def test_synthetic_oplus_services_patch_shell_parity_and_check_dex(self):
        jar, meta = build_synthetic_oplus_services_jar()
        status, summary = vrr_mod.check(jar)
        self.assertEqual("unpatched", status)
        self.assertEqual(
            [
                ("adjustPreferredModeId", meta["c_adj"] + 7 * 2, 8),
                ("lambda$setDisplayConfigSpecs$5", meta["c_lam"] + 2 * 2, 2),
                ("startAppSwitchBoost", meta["c_bst"] + 5 * 2, 6),
            ],
            summary,
        )

        patched, edits = vrr_mod.patch(jar)
        self.assertEqual(len(jar), len(patched))
        self.assertEqual(6, len(edits))

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            d3 = zf.read("classes3.dex")

        self.assertEqual(d3[12:32], hashlib.sha1(d3[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", d3, 8)[0], zlib.adler32(d3[12:]))
        self.assertEqual(b"\x00" * 8, d3[meta["c_adj"] + 7 * 2:meta["c_adj"] + 11 * 2])
        self.assertEqual(b"\x12\x16", d3[meta["c_lam"] + 2 * 2:meta["c_lam"] + 3 * 2])
        self.assertEqual(b"\x00" * 6, d3[meta["c_bst"] + 5 * 2:meta["c_bst"] + 8 * 2])

        self.assertEqual("patched", vrr_mod.check(patched)[0])
        with self.assertRaises(ValueError):
            vrr_mod.patch(patched)

        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            src_p = t / "oplus-services_patched.jar"
            out_py = t / "out_py.jar"
            out_sh = t / "out_sh.jar"
            src_p.write_bytes(jar)

            subprocess.run(
                [sys.executable, "-I", str(VRR_PATCH_PATH), "--patch", str(src_p), str(out_py)],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertEqual(patched, out_py.read_bytes())

            r_shell = subprocess.run(
                [sys.executable, "-I", str(VRR_PATCH_PATH), "--shell", str(src_p)],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertNotIn("\r\n", r_shell.stdout)
            sh_bin = find_posix_sh()
            if sh_bin:
                script = (
                    f"BB=''\n{r_shell.stdout}\n"
                    f'coloros_oplus_services_vrr_patch "{src_p.as_posix()}" "{out_sh.as_posix()}"\n'
                )
                subprocess.run([sh_bin, "-e", "-c", script], check=True)
                self.assertEqual(patched, out_sh.read_bytes())

            sdk = os.environ.get("ANDROID_HOME", "/opt/android-sdk")
            if glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump*")):
                chk = subprocess.run(
                    [sys.executable, str(CHECK_DEX_PY), str(out_py)],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(0, chk.returncode, chk.stdout + chk.stderr)

    def test_real_r21_oplus_services_if_present_matches_guest_prepare(self):
        candidates = [
            (
                Path(r"C:\Users\Mykhailo\.gemini\antigravity\brain\07b9af34-51ff-4ceb-8658-6a86a37cd13d\scratch\r21_check\oplus-services_patched.jar"),
                "bc361030f848a47726992089f63c166afe7e8ee6f5462af31c66c5d0692a012c",
                "6ffb4081fe1008b6478bbe22091f67bcaacd906daf61eaf6850d8b8447efbbd7",
            ),
            (
                Path("/mnt/c/Users/Mykhailo/.gemini/antigravity/brain/07b9af34-51ff-4ceb-8658-6a86a37cd13d/scratch/r21_check/oplus-services_patched.jar"),
                "bc361030f848a47726992089f63c166afe7e8ee6f5462af31c66c5d0692a012c",
                "6ffb4081fe1008b6478bbe22091f67bcaacd906daf61eaf6850d8b8447efbbd7",
            ),
            (
                Path(r"C:\Users\Mykhailo\Desktop\OneOS-main\out\overlays_x9u_in_1105_r21\oplus-services_patched.jar"),
                "16c683ddec05962514205f35581b46ee05eb08afb026b2f0ab25e9a05001a6bc",
                "66c81c2fe0ae9223503ff7a50bdda5eeb87204aeec377b6ad1f47be1aa190617",
            ),
            (
                Path("/mnt/c/Users/Mykhailo/Desktop/OneOS-main/out/overlays_x9u_in_1105_r21/oplus-services_patched.jar"),
                "16c683ddec05962514205f35581b46ee05eb08afb026b2f0ab25e9a05001a6bc",
                "66c81c2fe0ae9223503ff7a50bdda5eeb87204aeec377b6ad1f47be1aa190617",
            ),
        ]
        found = [(p, s, e) for p, s, e in candidates if p.is_file()]
        if not found:
            self.skipTest("No local r21 oplus-services_patched.jar found")
        gp = PREPARE_SH.read_text(encoding="utf-8")
        for jar_p, src_sha, exp_sha in found:
            with self.subTest(jar=str(jar_p)):
                raw = jar_p.read_bytes()
                self.assertEqual(src_sha, vrr_mod.sha256(raw))
                status, _ = vrr_mod.check(raw)
                self.assertEqual("unpatched", status)
                patched, _ = vrr_mod.patch(raw)
                self.assertEqual(exp_sha, vrr_mod.sha256(patched))
                self.assertIn(src_sha, gp)
                self.assertIn(exp_sha, gp)

    def test_fails_closed_on_compressed_oob_truncated_or_overlapping_try(self):
        jar_comp, _ = build_synthetic_oplus_services_jar(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaises(ValueError):
            vrr_mod.check(jar_comp)
        with self.assertRaises(ValueError):
            vrr_mod.patch(jar_comp)

        jar_try, _ = build_synthetic_oplus_services_jar(overlap_try_on_boost=True)
        with self.assertRaises(ValueError):
            vrr_mod.check(jar_try)
        with self.assertRaises(ValueError):
            vrr_mod.patch(jar_try)

        def wrap_jar(dex_bytes: bytes) -> bytes:
            bio = BytesIO()
            with zipfile.ZipFile(bio, "w") as zf:
                zf.writestr("classes3.dex", dex_bytes, compress_type=zipfile.ZIP_STORED)
            return bio.getvalue()

        for length in (0, 50, 111):
            with self.subTest(truncated_len=length):
                bad = wrap_jar((b"dex\n039\x00" + b"\x00" * 120)[:length])
                with self.assertRaises(ValueError):
                    vrr_mod.check(bad)
                with self.assertRaises(ValueError):
                    vrr_mod.patch(bad)

        def make_oob_dex(hdr_off: int, count: int, off: int) -> bytes:
            dex = bytearray(200)
            dex[:8] = b"dex\n039\x00"
            struct.pack_into("<I", dex, 32, len(dex))
            struct.pack_into("<II", dex, hdr_off, count, off)
            return bytes(dex)

        for label, bad_dex in (
            ("oob_string_ids", make_oob_dex(56, 1, 9999)),
            ("oob_class_defs", make_oob_dex(96, 1, 9999)),
            ("hdr_overlap_class_defs", make_oob_dex(96, 1, 80)),
        ):
            with self.subTest(case=label):
                bad = wrap_jar(bad_dex)
                with self.assertRaises(ValueError):
                    vrr_mod.check(bad)
                with self.assertRaises(ValueError):
                    vrr_mod.patch(bad)

        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            bad_jar = t / "bad.jar"
            out_jar = t / "out.jar"
            bad_jar.write_bytes(wrap_jar(make_oob_dex(96, 1, 9999)))
            for args in (["--check", str(bad_jar)], ["--patch", str(bad_jar), str(out_jar)], ["--shell", str(bad_jar)]):
                res = subprocess.run(
                    [sys.executable, "-I", str(VRR_PATCH_PATH), *args],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(1, res.returncode)
                self.assertIn("coloros-vrr-auto-runtime-patch:", res.stderr)
                self.assertNotIn("Traceback", res.stderr)
                self.assertNotIn("struct.error", res.stderr)

    def test_guest_prepare_wires_oplus_services_vrr_patch_and_preserves_guard(self):
        sh_bin = find_posix_sh()
        if not sh_bin:
            self.skipTest("No POSIX sh available")
        gp = PREPARE_SH.read_text(encoding="utf-8")
        self.assertIn("coloros_oplus_services_vrr_expected()", gp)
        self.assertIn("coloros_oplus_services_vrr_patch()", gp)
        self.assertIn("bc361030f848a47726992089f63c166afe7e8ee6f5462af31c66c5d0692a012c", gp)
        self.assertIn("6ffb4081fe1008b6478bbe22091f67bcaacd906daf61eaf6850d8b8447efbbd7", gp)
        self.assertIn("16c683ddec05962514205f35581b46ee05eb08afb026b2f0ab25e9a05001a6bc", gp)
        self.assertIn("66c81c2fe0ae9223503ff7a50bdda5eeb87204aeec377b6ad1f47be1aa190617", gp)
        self.assertIn('stat -c %d:%i "$guarded_oplus_services"', gp)

        s = gp.index("coloros_oplus_services_vrr_expected() {")
        e = gp.index("else\n    echo \"No oplus-services.jar in the guest image: only services.jar carries guards\"\nfi", s)
        vrr_block = gp[s:e + len('else\n    echo "No oplus-services.jar in the guest image: only services.jar carries guards"\nfi')]

        def run_vrr_block(display_dump: str, opt: str) -> tuple[str, Path, Path, Path]:
            with tempfile.TemporaryDirectory() as td:
                st = Path(td)
                rf = st / "rootfs"
                (rf / "system/framework").mkdir(parents=True)
                (st / "data/dalvik-cache/arm64").mkdir(parents=True)
                (st / "data/misc/apexdata/com.android.art/dalvik-cache/arm64").mkdir(parents=True)
                dc1 = st / "data/dalvik-cache/arm64/system@framework@oplus-services.jar@classes.dex"
                dc2 = st / "data/misc/apexdata/com.android.art/dalvik-cache/arm64/system@framework@oplus-services.jar@classes.dex"
                dc1.write_text("stale1")
                dc2.write_text("stale2")
                src = st / "oplus-services_patched.jar"
                src.write_bytes(b"src-oplus")
                (rf / "system/framework/oplus-services.jar").write_bytes(b"guest-oplus")
                (st / "display_host.txt").write_text(display_dump, encoding="utf-8")
                (st / "guards.txt").write_text("bc361030f848a47726992089f63c166afe7e8ee6f5462af31c66c5d0692a012c  oplus-services_patched.jar\n")
                bb = st / "bb"
                log = st / "ops.log"
                bb.write_text(
                    "#!/bin/sh\n"
                    'cmd="$1"; shift\n'
                    'case "$cmd" in\n'
                    "  sha256sum)\n"
                    '    case "$(cat "$1")" in\n'
                    '      src-oplus) echo bc361030f848a47726992089f63c166afe7e8ee6f5462af31c66c5d0692a012c  "$1" ;;\n'
                    '      src-oplus+vrr) echo 6ffb4081fe1008b6478bbe22091f67bcaacd906daf61eaf6850d8b8447efbbd7  "$1" ;;\n'
                    '      *) echo 0000000000000000000000000000000000000000000000000000000000000000  "$1" ;;\n'
                    "    esac ;;\n"
                    '  mktemp) mktemp "$1" ;;\n'
                    "  chcon|umount) exit 0 ;;\n"
                    "  mount)\n"
                    '    if [ "$1" = "--bind" ]; then printf "BIND %s -> %s\\n" "$2" "$3" >> "' + log.as_posix() + '"; cp "$2" "$3"; fi\n'
                    "    exit 0 ;;\n"
                    "esac\n"
                )
                bb.chmod(0o755)
                tail_s = vrr_block.index('guarded_oplus_services="$STAGE/oplus-services_patched.jar"')
                script = (
                    f'STAGE="{st.as_posix()}"\n'
                    f'ROOTFS="{rf.as_posix()}"\n'
                    f'BB="{bb.as_posix()}"\n'
                    f"ONEOS_GUEST_VRR_AUTO_FIX={opt}\n"
                    'stat() { echo "1:100"; }\n'
                    + vrr_block[:tail_s]
                    + 'coloros_oplus_services_vrr_patch() { printf "%s+vrr" "$(cat "$1")" > "$2"; }\n'
                    + vrr_block[tail_s:]
                )
                res = subprocess.run([sh_bin, "-e", "-s"], input=script, capture_output=True, text=True, check=True)
                out_jar = st / "oneos_oplus_services_patched.jar"
                self.assertEqual(b"src-oplus", src.read_bytes())
                if opt == "1" and "fps=90" not in display_dump:
                    self.assertTrue(out_jar.exists())
                    self.assertIn("oneos_oplus_services_patched.jar ->", res.stdout)
                    self.assertFalse(dc1.exists())
                    self.assertFalse(dc2.exists())
                else:
                    self.assertFalse(out_jar.exists())
                    self.assertIn("Bound oplus-services_patched.jar ->", res.stdout)
                    self.assertTrue(dc1.exists())
                return res.stdout, out_jar, src, log

        run_vrr_block("supportedModes [{id=1, fps=120.0}, {id=2, fps=60.0}]\n", "1")
        run_vrr_block("supportedModes [{id=1, fps=120.0}, {id=2, fps=60.0}]\n", "0")
        run_vrr_block("supportedModes [{id=1, fps=120.0}, {id=2, fps=90.0}, {id=3, fps=60.0}]\n", "1")

    def test_guest_prepare_wires_hook_b_settings_face_patch_and_toggles(self):
        sh_bin = find_posix_sh()
        if not sh_bin:
            self.skipTest("No POSIX sh available")
        gp = PREPARE_SH.read_text(encoding="utf-8")
        self.assertIn("coloros_settings_face_expected()", gp)
        self.assertIn("coloros_settings_face_patch()", gp)
        self.assertIn("ff9baef85faf02702e59685ebf91c106362b553a84c12f6522c8701c8fd42fb8", gp)
        self.assertIn("0a6c0344617b2445cd98e75ac3045ca3d906147f46b04ac0d1bc4385e43abd00", gp)

        s = gp.index("    coloros_settings_face_expected() {")
        e = gp.index("\nfi\n# The guest's /oem", s)
        hook_b = gp[s:e]
        seeks = [int(m) for m in re.findall(r"seek=(\d+)", hook_b)]
        self.assertEqual([18471786, 18471832, 21510264, 21519900, 280193429], seeks)

        def run_hook_b(opt: str, soc: str) -> tuple[str, bool, bool, str]:
            with tempfile.TemporaryDirectory() as td:
                st = Path(td)
                sext = st / "rootfs/system_ext"
                (sext / "priv-app/Settings").mkdir(parents=True)
                (st / "data/dalvik-cache/arm64").mkdir(parents=True)
                (st / "data/misc/apexdata/com.android.art/dalvik-cache/arm64").mkdir(parents=True)
                (st / "data/app/x/com.android.settings-1/oat/arm64").mkdir(parents=True)
                (st / "data/app/x/com.oplus.settings-1/oat/arm64").mkdir(parents=True)
                stale_files = [
                    st / "data/dalvik-cache/arm64/system_ext@priv-app@Settings@Settings.apk@classes.dex",
                    st / "data/misc/apexdata/com.android.art/dalvik-cache/arm64/system_ext@priv-app@Settings@Settings.apk@classes.dex",
                    st / "data/app/x/com.android.settings-1/oat/arm64/base.odex",
                    st / "data/app/x/com.oplus.settings-1/oat/arm64/base.odex",
                ]
                for sf in stale_files:
                    sf.write_text("stale")
                st_apk = sext / "priv-app/Settings/Settings.apk"
                st_apk.write_bytes(b"stock-settings")
                log = st / "ops.log"
                bb = st / "bb"
                bb.write_text(
                    "#!/bin/sh\n"
                    'cmd="$1"; shift\n'
                    'case "$cmd" in\n'
                    f'  umount) printf "UMOUNT %s\\n" "$2" >> "{log.as_posix()}"; exit 0 ;;\n'
                    "  sha256sum)\n"
                    '    case "$(cat "$1")" in\n'
                    '      stock-settings) echo ff9baef85faf02702e59685ebf91c106362b553a84c12f6522c8701c8fd42fb8  "$1" ;;\n'
                    '      stock-settings+face) echo 0a6c0344617b2445cd98e75ac3045ca3d906147f46b04ac0d1bc4385e43abd00  "$1" ;;\n'
                    '      *) echo 0000000000000000000000000000000000000000000000000000000000000000  "$1" ;;\n'
                    "    esac ;;\n"
                    '  mktemp) mktemp "$1" ;;\n'
                    "  chcon) exit 0 ;;\n"
                    "  mount)\n"
                    '    if [ "$1" = "--bind" ]; then printf "BIND %s -> %s\\n" "$2" "$3" >> "' + log.as_posix() + '"; fi\n'
                    "    exit 0 ;;\n"
                    "esac\n"
                )
                bb.chmod(0o755)
                tail_s = hook_b.index('    ST_APK="$GUEST_SYSTEM_EXT/priv-app/Settings/Settings.apk"')
                script = (
                    f'STAGE="{st.as_posix()}"\n'
                    f'GUEST_SYSTEM_EXT="{sext.as_posix()}"\n'
                    f'BB="{bb.as_posix()}"\n'
                    f"ONEOS_GUEST_FACE_PREVIEW_FIX={opt}\n"
                    f'getprop() {{ [ "$1" = ro.soc.manufacturer ] && echo "{soc}"; return 0; }}\n'
                    'stat() { echo "1:200"; }\n'
                    + hook_b[:tail_s]
                    + '    coloros_settings_face_patch() { printf "%s+face" "$(cat "$1")" > "$2"; }\n'
                    + hook_b[tail_s:]
                )
                res = subprocess.run([sh_bin, "-e", "-c", script], capture_output=True, text=True, check=True)
                out_apk = st / "oneos_Settings_patched.apk"
                ops = log.read_text(encoding="utf-8") if log.exists() else ""
                stale_purged = not any(sf.exists() for sf in stale_files)
                return res.stdout, out_apk.exists(), stale_purged, ops

        out_on, built_on, purged_on, ops_on = run_hook_b("1", "S.LSI")
        self.assertTrue(built_on)
        self.assertTrue(purged_on)
        self.assertIn("UMOUNT ", ops_on)
        self.assertIn("BIND ", ops_on)
        self.assertIn("Face ID 640x480 + 4/3 scaleY preview patch bound", out_on)

        out_off, built_off, purged_off, ops_off = run_hook_b("0", "S.LSI")
        self.assertFalse(built_off)
        self.assertFalse(purged_off)
        self.assertIn("UMOUNT ", ops_off)
        self.assertNotIn("BIND ", ops_off)
        self.assertEqual("", out_off.strip())

        out_qti, built_qti, purged_qti, ops_qti = run_hook_b("1", "QTI")
        self.assertFalse(built_qti)
        self.assertFalse(purged_qti)
        self.assertIn("UMOUNT ", ops_qti)
        self.assertNotIn("BIND ", ops_qti)

    def test_m2_files_have_strict_lf_line_endings(self):
        for path in (
            VRR_PATCH_PATH,
            Path(__file__).resolve(),
            ROOT / "scripts" / "test-coloros-vrr-auto-config.py",
            PREPARE_SH,
        ):
            raw = path.read_bytes()
            self.assertEqual(0, raw.count(b"\r"), f"CR found in {path}")


    def test_malformed_dex_cli_and_tightened_start_app_switch_boost(self):
        with tempfile.TemporaryDirectory() as td:
            bad = Path(td) / "corrupt30.dex"
            bad.write_bytes(b"dex\n039\x00" + b"\x00" * 22)
            res = subprocess.run([sys.executable, str(VRR_PATCH_PATH), str(bad)], capture_output=True, text=True)
            self.assertNotEqual(0, res.returncode)
            self.assertNotIn("Traceback", res.stderr + res.stdout)

    def test_allow_group_switching_wide_clobber_and_branch_merge_rejected(self):
        def _build_lambda_variant(insns_bytes: bytes) -> tuple[bytes, dict[int, int]]:
            raw_jar, _ = build_synthetic_oplus_services_jar()
            with zipfile.ZipFile(BytesIO(raw_jar)) as zf:
                dex = bytearray(zf.read("classes3.dex"))
            cmap = vrr_mod.get_class_method_code_offsets(dex, vrr_mod.POLICY_CLS)
            mid_lam = vrr_mod.find_method_id(
                dex,
                vrr_mod.POLICY_CLS,
                "lambda$setDisplayConfigSpecs$5",
                f"(I{vrr_mod.RANGES_CLS}F{vrr_mod.DISPLAY_MODE_CLS})V",
            )
            coff = cmap[mid_lam]
            struct.pack_into("<I", dex, coff + 12, len(insns_bytes) // 2)
            dex[coff + 16:coff + 16 + len(insns_bytes)] = insns_bytes
            return bytes(dex), cmap

        mid_init = vrr_mod.find_method_id(
            zipfile.ZipFile(BytesIO(build_synthetic_oplus_services_jar()[0])).read("classes3.dex"),
            vrr_mod.SPECS_CLS,
            "<init>",
            f"(Landroid/os/IBinder;IZ{vrr_mod.RANGES_CLS}{vrr_mod.RANGES_CLS}{vrr_mod.IDLE_CFG_CLS}{vrr_mod.WORK_DUR_CLS})V",
        )
        pu = lambda *u: struct.pack(f"<{len(u)}H", *u)

        # Case 1: int-to-long v5, v0 (0x0581) overwrites v5:v6 (bool_reg=v6) after const/4 v6, 0
        c_i2l = pu(0x0612, 0x0581, 0x0876, mid_init, 0x0003, 0x000E)
        dex1, cmap1 = _build_lambda_variant(c_i2l)
        with self.assertRaises(ValueError):
            vrr_mod._locate_allow_group_switching(dex1, cmap1)

        # Case 2: add-double v5, v0, v1 (0x05AB, 0x0100) overwrites v5:v6 after const/4 v6, 0
        c_dadd = pu(0x0612, 0x05AB, 0x0100, 0x0876, mid_init, 0x0003, 0x000E)
        dex2, cmap2 = _build_lambda_variant(c_dadd)
        with self.assertRaises(ValueError):
            vrr_mod._locate_allow_group_switching(dex2, cmap2)

        # Case 3: non-wide long-to-float v5, v0 (0x0585) does NOT clobber v6
        c_l2f = pu(0x0612, 0x0585, 0x0876, mid_init, 0x0003, 0x000E)
        dex3, cmap3 = _build_lambda_variant(c_l2f)
        st, _, _, _ = vrr_mod._locate_allow_group_switching(dex3, cmap3)
        self.assertEqual(st, "unpatched")

        # Case 4: incoming if-eqz v0, +3 jumps past const/4 v6, 0 (u=3) directly to call_u (u=4)
        c_br = pu(0x1612, 0x0038, 0x0003, 0x0612, 0x0876, mid_init, 0x0003, 0x000E)
        dex4, cmap4 = _build_lambda_variant(c_br)
        with self.assertRaises(ValueError):
            vrr_mod._locate_allow_group_switching(dex4, cmap4)


    def test_zip_comment_bounds_zip64_and_cli_argparser(self):
        jar, _ = build_synthetic_oplus_services_jar()
        comment = b"vrr-runtime-zip-comment"
        eocd_orig = len(jar) - 22
        jar_c = bytearray(jar)
        struct.pack_into("<H", jar_c, eocd_orig + 20, len(comment))
        jar_commented = bytes(jar_c) + comment

        patched, _ = vrr_mod.patch(jar_commented)
        self.assertEqual(len(jar_commented), len(patched))
        with zipfile.ZipFile(BytesIO(jar_commented)) as zf_in:
            entry = zf_in.getinfo("classes3.dex")
        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)

        with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
            vrr_mod.locate_stored_dex_in_zip(jar_commented[:10], entry)
        bad_bounds = bytearray(jar_commented)
        struct.pack_into("<I", bad_bounds, eocd_orig + 12, 0x7FFF0000)
        with self.assertRaisesRegex(ValueError, "central directory bounds"):
            vrr_mod.locate_stored_dex_in_zip(bytes(bad_bounds), entry)
        bad_zip64 = bytearray(jar_commented)
        struct.pack_into("<H", bad_zip64, eocd_orig + 10, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
            vrr_mod.locate_stored_dex_in_zip(bytes(bad_zip64), entry)

        res = subprocess.run([sys.executable, "-I", str(VRR_PATCH_PATH)], capture_output=True, text=True)
        self.assertEqual(1, res.returncode)
        self.assertIn("coloros-vrr-auto-runtime-patch:", res.stderr)
        self.assertNotIn("Traceback", res.stdout + res.stderr)


if __name__ == "__main__":
    unittest.main()
