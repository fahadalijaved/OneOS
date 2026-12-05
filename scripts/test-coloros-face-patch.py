#!/usr/bin/env python3
"""Unit tests for scripts/coloros-settings-face-patch.py and scripts/coloros-face-enroll-runtime-patch.py."""

import hashlib
import importlib.util
from io import BytesIO
from pathlib import Path
import os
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
SETTINGS_PATCH_PATH = ROOT / "scripts" / "coloros-settings-face-patch.py"
RUNTIME_PATCH_PATH = ROOT / "scripts" / "coloros-face-enroll-runtime-patch.py"
FACE_ENROLL_PATCH_PATH = ROOT / "scripts" / "patch-coloros-face-enroll.py"

spec_s = importlib.util.spec_from_file_location("settings_face_patch", SETTINGS_PATCH_PATH)
settings_mod = importlib.util.module_from_spec(spec_s)
spec_s.loader.exec_module(settings_mod)

spec_r = importlib.util.spec_from_file_location("runtime_face_patch", RUNTIME_PATCH_PATH)
runtime_mod = importlib.util.module_from_spec(spec_r)
spec_r.loader.exec_module(runtime_mod)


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


def build_dex_tables(
    raw_strings: list[bytes],
    types: list[str],
    protos: list[tuple[str, list[str]]],
    fields: list[tuple[str, str, str]],
    methods: list[tuple[str, str, str, list[str]]],
    total_size: int = 8192,
) -> tuple[bytearray, dict[bytes, int], dict[str, int], dict[tuple[str, str, str], int], dict[tuple[str, str, str, tuple[str, ...]], int]]:
    """Build a valid DEX header + sorted string_ids + type_ids + proto_ids + field_ids + method_ids."""
    dex = bytearray(total_size)
    dex[:8] = b"dex\n039\x00"

    # Sort strings by DEX UTF-16 code unit order (including MUTF-8 \xc0\x80!)
    sorted_raw = sorted(set(raw_strings), key=_mutf8_key)
    sid_map = {s: i for i, s in enumerate(sorted_raw)}

    cur = 0x100
    s_offs = []
    for raw in sorted_raw:
        # uleb128 length = UTF-16 code units count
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

    type_ids_off = cur
    tid_map = {}
    for i, t in enumerate(types):
        tid_map[t] = i
        struct.pack_into("<I", dex, type_ids_off + i * 4, sid_map[t.encode("utf-8")])
    cur += len(types) * 4

    proto_ids_off = cur
    proto_map = {}
    type_list_cursor = proto_ids_off + len(protos) * 12
    for i, (ret, params) in enumerate(protos):
        proto_map[(ret, tuple(params))] = i
        shorty_sid = sid_map[b""] if b"" in sid_map else 0
        if params:
            params_off = type_list_cursor
            struct.pack_into("<I", dex, params_off, len(params))
            for j, p in enumerate(params):
                struct.pack_into("<H", dex, params_off + 4 + j * 2, tid_map[p])
            type_list_cursor = (params_off + 4 + len(params) * 2 + 3) & ~3
        else:
            params_off = 0
        struct.pack_into("<III", dex, proto_ids_off + i * 12, shorty_sid, tid_map[ret], params_off)
    cur = type_list_cursor

    field_ids_off = cur
    fid_map = {}
    for i, (cls_d, name, type_d) in enumerate(fields):
        fid_map[(cls_d, name, type_d)] = i
        struct.pack_into(
            "<HHI", dex, field_ids_off + i * 8, tid_map[cls_d], tid_map[type_d], sid_map[name.encode("utf-8")]
        )
    cur += len(fields) * 8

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
    assert cur < 0x1000, f"Tables overflowed into code space: {cur}"

    struct.pack_into("<I", dex, 32, len(dex))
    struct.pack_into("<II", dex, 56, len(sorted_raw), string_ids_off)
    struct.pack_into("<II", dex, 64, len(types), type_ids_off)
    struct.pack_into("<II", dex, 72, len(protos), proto_ids_off)
    struct.pack_into("<II", dex, 80, len(fields), field_ids_off)
    struct.pack_into("<II", dex, 88, len(methods), method_ids_off)
    return dex, sid_map, tid_map, fid_map, mid_map


def build_synthetic_settings_apk(
    compress_type: int = zipfile.ZIP_STORED,
    corrupt_add_header: bool = False,
) -> tuple[bytes, dict]:
    types = [
        "F",
        "I",
        "Landroid/view/SurfaceHolder$Callback;",
        "Landroid/view/SurfaceHolder;",
        "Landroid/view/SurfaceView;",
        "Landroid/view/View;",
        "Lcom/oplus/settings/feature/face/FaceEnrollNewActivity$EnrollStatus;",
        "Lcom/oplus/settings/feature/face/FaceEnrollNewActivity;",
        "Lcom/oplus/settings/utils/LogUtils;",
        "Ljava/lang/Enum;",
        "Ljava/lang/Object;",
        "Ljava/lang/String;",
        "Ljava/lang/StringBuilder;",
        "V",
        "Z",
    ]
    protos = [
        ("V", []),
        ("I", []),
        ("V", ["F"]),
        ("V", ["I", "I"]),
        ("V", ["Landroid/view/SurfaceHolder$Callback;"]),
        ("V", ["Ljava/lang/String;", "Ljava/lang/String;"]),
        ("Ljava/lang/String;", []),
        ("Ljava/lang/StringBuilder;", ["Ljava/lang/Object;"]),
        ("Ljava/lang/StringBuilder;", ["Ljava/lang/String;"]),
    ]
    fields = [
        (settings_mod.ACTIVITY_CLS, "mSurfaceView", "Landroid/view/SurfaceView;"),
        (settings_mod.ACTIVITY_CLS, "mIsSurfaceAdded", "Z"),
        (settings_mod.ACTIVITY_CLS, "mEnrollStatus", settings_mod.ENROLL_STATUS_CLS),
    ]
    methods = [
        (settings_mod.LOG_UTILS_CLS, "d", "V", ["Ljava/lang/String;", "Ljava/lang/String;"]),
        ("Landroid/view/SurfaceHolder;", "addCallback", "V", ["Landroid/view/SurfaceHolder$Callback;"]),
        ("Landroid/view/SurfaceHolder;", "setFixedSize", "V", ["I", "I"]),
        ("Landroid/view/View;", "setScaleY", "V", ["F"]),
        ("Ljava/lang/StringBuilder;", "<init>", "V", []),
        ("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ["Ljava/lang/String;"]),
        ("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ["Ljava/lang/Object;"]),
        ("Ljava/lang/StringBuilder;", "toString", "Ljava/lang/String;", []),
        ("Ljava/lang/Enum;", "ordinal", "I", []),
    ]
    raw_strings = (
        [b"", b"\xc0\x80proto_mutf8_sentinel"]
        + [s.encode("utf-8") for s in types]
        + [
            b"FaceEnrollNewActivity",
            b"addSurfaceView -- setPreviewSurface",
            b"updateView -- from ",
            b" to new status: ",
            b"d",
            b"addCallback",
            b"setFixedSize",
            b"setScaleY",
            b"<init>",
            b"append",
            b"toString",
            b"ordinal",
            b"mSurfaceView",
            b"mIsSurfaceAdded",
            b"mEnrollStatus",
        ]
    )

    dex, sid_map, tid_map, fid_map, mid_map = build_dex_tables(
        raw_strings, types, protos, fields, methods, total_size=8192
    )

    sid_tag = sid_map[b"FaceEnrollNewActivity"]
    sid_add = sid_map[b"addSurfaceView -- setPreviewSurface"]
    sid_from = sid_map[b"updateView -- from "]
    sid_to = sid_map[b" to new status: "]
    mid_logd = mid_map[(settings_mod.LOG_UTILS_CLS, "d", "V", ("Ljava/lang/String;", "Ljava/lang/String;"))]
    mid_addcb = mid_map[("Landroid/view/SurfaceHolder;", "addCallback", "V", ("Landroid/view/SurfaceHolder$Callback;",))]
    mid_setfixed = mid_map[("Landroid/view/SurfaceHolder;", "setFixedSize", "V", ("I", "I"))]
    mid_setscaley = mid_map[("Landroid/view/View;", "setScaleY", "V", ("F",))]
    mid_sb_init = mid_map[("Ljava/lang/StringBuilder;", "<init>", "V", ())]
    mid_sb_app_s = mid_map[("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ("Ljava/lang/String;",))]
    mid_sb_app_o = mid_map[("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ("Ljava/lang/Object;",))]
    mid_sb_tostr = mid_map[("Ljava/lang/StringBuilder;", "toString", "Ljava/lang/String;", ())]
    mid_ord = mid_map[("Ljava/lang/Enum;", "ordinal", "I", ())]
    fid_sv = fid_map[(settings_mod.ACTIVITY_CLS, "mSurfaceView", "Landroid/view/SurfaceView;")]
    fid_added = fid_map[(settings_mod.ACTIVITY_CLS, "mIsSurfaceAdded", "Z")]
    fid_status = fid_map[(settings_mod.ACTIVITY_CLS, "mEnrollStatus", settings_mod.ENROLL_STATUS_CLS)]

    # Place FaceEnrollNewActivity.addSurfaceView at 0x1200 (44 units)
    c_add = 0x1200
    struct.pack_into(
        "<HHHHII", dex, c_add - 16, 4, 1, 3, 0, 0, 45 if corrupt_add_header else 44
    )
    add_pre = settings_mod.insn_invoke_interface_2(mid_addcb, 0, 1)
    add_mid = (
        settings_mod.insn_const_string_auto(0, sid_tag)
        + settings_mod.insn_const_string_auto(1, sid_add)
        + settings_mod.insn_invoke_static_2(mid_logd, 0, 1)
    )
    add_post = settings_mod.insn_iget_bool(0, 3, fid_added)
    dex[c_add + 0x13 * 2:c_add + 0x13 * 2 + len(add_pre + add_mid + add_post)] = add_pre + add_mid + add_post

    # Place FaceEnrollNewActivity.updateView at 0x1600
    c_upd = 0x1600
    upd_pre = settings_mod.insn_iget_obj(0, 6, fid_status) + settings_mod.insn_iput_obj(7, 6, fid_status)
    upd_mid = (
        settings_mod.insn_new_instance(1, tid_map["Ljava/lang/StringBuilder;"])
        + settings_mod.insn_invoke_direct_1(mid_sb_init, 1)
        + settings_mod.insn_const_string_auto(2, sid_from)
        + settings_mod.insn_invoke_virtual_2(mid_sb_app_s, 1, 2)
        + settings_mod.insn_invoke_virtual_2(mid_sb_app_o, 1, 0)
        + settings_mod.insn_const_string_auto(2, sid_to)
        + settings_mod.insn_invoke_virtual_2(mid_sb_app_s, 1, 2)
        + settings_mod.insn_invoke_virtual_2(mid_sb_app_o, 1, 7)
        + settings_mod.insn_invoke_virtual_1(mid_sb_tostr, 1)
        + settings_mod.insn_move_result_obj(1)
        + settings_mod.insn_const_string_auto(2, sid_tag)
        + settings_mod.insn_invoke_static_2(mid_logd, 2, 1)
    )
    upd_post = (
        settings_mod.insn_invoke_virtual_1(mid_ord, 7)
        + settings_mod.insn_move_result(7)
        + settings_mod.insn_const4(1, 0)
    )
    struct.pack_into("<HHHHII", dex, c_upd - 16, 8, 2, 4, 0, 0, 300 + len(upd_mid) // 2)
    dex[c_upd:c_upd + len(upd_pre + upd_mid + upd_post)] = upd_pre + upd_mid + upd_post

    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))

    bio = BytesIO()
    with zipfile.ZipFile(bio, "w") as zf:
        zf.writestr("AndroidManifest.xml", b"manifest", compress_type=zipfile.ZIP_STORED)
        zf.writestr("classes13.dex", bytes(dex), compress_type=compress_type)
    raw_zip = bio.getvalue()

    eocd = len(raw_zip) - 22
    cd_off = struct.unpack_from("<I", raw_zip, eocd + 16)[0]
    sig_block = b"APK Sig Block 42" * 4
    out = bytearray()
    out += raw_zip[:cd_off]
    out += sig_block
    out += raw_zip[cd_off:eocd]
    new_eocd = bytearray(raw_zip[eocd:])
    struct.pack_into("<I", new_eocd, 16, cd_off + len(sig_block))
    out += new_eocd
    meta = {
        "c_add": c_add,
        "c_upd": c_upd,
        "upd_units": len(upd_mid) // 2,
        "mid_setfixed": mid_setfixed,
        "mid_setscaley": mid_setscaley,
        "fid_sv": fid_sv,
    }
    return bytes(out), meta


def build_synthetic_services_jar(
    compress_type: int = zipfile.ZIP_STORED,
    corrupt_header: bool = False,
) -> tuple[bytes, dict]:
    types = [
        "I",
        runtime_mod.EXT_CLS,
        runtime_mod.GUEST_FP_CLS,
        "Landroid/util/Slog;",
        "Ljava/lang/String;",
        "Ljava/lang/StringBuilder;",
        "Ljava/lang/Throwable;",
        "V",
        "Z",
    ]
    protos = [
        ("Z", []),
        ("V", []),
        ("Z", ["I", "I"]),
        ("Ljava/lang/StringBuilder;", ["Ljava/lang/String;"]),
        ("Ljava/lang/StringBuilder;", ["I"]),
        ("Ljava/lang/String;", []),
        ("I", ["Ljava/lang/String;", "Ljava/lang/String;"]),
        ("I", ["Ljava/lang/String;", "Ljava/lang/Throwable;"]),
    ]
    methods = [
        (runtime_mod.GUEST_FP_CLS, "on", "Z", []),
        (runtime_mod.EXT_CLS, "onAcquired", "Z", ["I", "I"]),
        ("Ljava/lang/StringBuilder;", "<init>", "V", []),
        ("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ["Ljava/lang/String;"]),
        ("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ["I"]),
        ("Ljava/lang/StringBuilder;", "toString", "Ljava/lang/String;", []),
        ("Landroid/util/Slog;", "w", "I", ["Ljava/lang/String;", "Ljava/lang/String;"]),
        ("Landroid/util/Slog;", "w", "I", ["Ljava/lang/String;", "Ljava/lang/Throwable;"]),
    ]
    raw_strings = (
        [b"", b"\xc0\x80mutf8_sentinel"]
        + [s.encode("utf-8") for s in types]
        + [
            b"skip enrollment frame return: ",
            b", ",
            b"on",
            b"onAcquired",
            b"<init>",
            b"append",
            b"toString",
            b"w",
        ]
    )
    dex, sid_map, tid_map, _, mid_map = build_dex_tables(
        raw_strings, types, protos, [], methods, total_size=8192
    )

    mid_on = mid_map[(runtime_mod.GUEST_FP_CLS, "on", "Z", ())]
    mid_ext = mid_map[(runtime_mod.EXT_CLS, "onAcquired", "Z", ("I", "I"))]
    mid_sb_init = mid_map[("Ljava/lang/StringBuilder;", "<init>", "V", ())]
    mid_sb_app_s = mid_map[("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ("Ljava/lang/String;",))]
    mid_sb_app_i = mid_map[("Ljava/lang/StringBuilder;", "append", "Ljava/lang/StringBuilder;", ("I",))]
    mid_sb_tostr = mid_map[("Ljava/lang/StringBuilder;", "toString", "Ljava/lang/String;", ())]
    mid_slog_w = mid_map[("Landroid/util/Slog;", "w", "I", ("Ljava/lang/String;", "Ljava/lang/String;"))]
    sid_skip = sid_map[b"skip enrollment frame return: "]
    sid_comma = sid_map[b", "]

    prefix = runtime_mod.insn_invoke_interface_3(mid_ext, 4, 2, 3) + runtime_mod.insn_move_result(4)
    body = (
        runtime_mod.insn_new_instance(4, tid_map["Ljava/lang/StringBuilder;"])
        + runtime_mod.insn_invoke_direct_1(mid_sb_init, 4)
        + runtime_mod.insn_const_string_auto(5, sid_skip)
        + runtime_mod.insn_invoke_virtual_2(mid_sb_app_s, 4, 5)
        + runtime_mod.insn_move_result_obj(4)
        + runtime_mod.insn_invoke_virtual_2(mid_sb_app_i, 4, 2)
        + runtime_mod.insn_move_result_obj(4)
        + runtime_mod.insn_const_string_auto(5, sid_comma)
        + runtime_mod.insn_invoke_virtual_2(mid_sb_app_s, 4, 5)
        + runtime_mod.insn_move_result_obj(4)
        + runtime_mod.insn_invoke_virtual_2(mid_sb_app_i, 4, 3)
        + runtime_mod.insn_move_result_obj(4)
        + runtime_mod.insn_invoke_virtual_1(mid_sb_tostr, 4)
        + runtime_mod.insn_move_result_obj(4)
        + runtime_mod.insn_invoke_static_2(mid_slog_w, 0, 4)
        + runtime_mod.insn_return_void()
    )
    branch_units = 2 + len(body) // 2
    orig_branch = runtime_mod.insn_if_eqz(4, branch_units) + body

    c_lam = 0x1400
    struct.pack_into(
        "<HHHHII",
        dex,
        c_lam - 16,
        8,
        2,
        3,
        0,
        0,
        (41 if corrupt_header else 40) + branch_units,
    )
    dex[c_lam + 0x1C * 2:c_lam + 0x1C * 2 + len(prefix + orig_branch)] = prefix + orig_branch
    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    struct.pack_into("<I", dex, 8, zlib.adler32(dex[12:]))

    bio = BytesIO()
    with zipfile.ZipFile(bio, "w") as zf:
        zf.writestr("classes.dex", bytes(dex), compress_type=compress_type)
    return bio.getvalue(), {"c_lam": c_lam, "mid_on": mid_on, "branch_units": branch_units}


class ColorOSSettingsFacePatchTest(unittest.TestCase):
    def test_patches_synthetic_apk_and_matches_shell_dd_byte_for_byte(self):
        apk, meta = build_synthetic_settings_apk()
        status, dex_name, spans = settings_mod.check(apk)
        self.assertEqual(("unpatched", "classes13.dex"), (status, dex_name))
        self.assertEqual(2, len(spans))

        patched, edits = settings_mod.patch(apk)
        self.assertEqual(len(apk), len(patched))
        self.assertEqual(5, len(edits))
        self.assertIn(b"APK Sig Block 42" * 4, patched)

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex = zf.read("classes13.dex")

        self.assertEqual(dex[12:32], hashlib.sha1(dex[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", dex, 8)[0], zlib.adler32(dex[12:]))

        # Verify Edit 1 (addSurfaceView u=0x16..0x1c): const/16 v1, 640; const/16 v2, 480; invoke-interface {v0,v1,v2}
        add_u = struct.unpack_from("<7H", dex, meta["c_add"] + 0x16 * 2)
        self.assertEqual(
            (0x0113, 640, 0x0213, 480, 0x3072, meta["mid_setfixed"], 0x0210),
            add_u,
        )

        # Verify Edit 2 (updateView u=0x04..0x22): iget-object v1, v6, mSurfaceView; if-eqz v1, +29; const v2, 4/3f; setScaleY
        upd_u = struct.unpack_from("<12H", dex, meta["c_upd"] + 0x04 * 2)
        self.assertEqual(
            (
                0x6154,
                meta["fid_sv"],
                0x0138,
                meta["upd_units"] - 2,
                0x0214,
                0xAAAB,
                0x3FAA,
                0x206E,
                meta["mid_setscaley"],
                0x0021,
                0x0000,
                0x0000,
            ),
            upd_u,
        )

        # Check idempotency detection
        self.assertEqual("patched", settings_mod.check(patched)[0])
        with self.assertRaises(ValueError):
            settings_mod.patch(patched)

        # Verify --shell dd output matches --patch byte-for-byte
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            src_p = t / "Settings.apk"
            out_py = t / "Settings_py.apk"
            out_sh = t / "Settings_sh.apk"
            src_p.write_bytes(apk)

            r_patch = subprocess.run(
                [sys.executable, "-I", str(SETTINGS_PATCH_PATH), "--patch", str(src_p), str(out_py)],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertEqual(patched, out_py.read_bytes())

            r_shell = subprocess.run(
                [sys.executable, "-I", str(SETTINGS_PATCH_PATH), "--shell", str(src_p)],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertNotIn("\r\n", r_shell.stdout)
            sh_bin = shutil.which("sh")
            if sh_bin:
                script = (
                    f"BB=''\n{r_shell.stdout}\n"
                    f'coloros_settings_face_patch "{src_p}" "{out_sh}"\n'
                )
                subprocess.run([sh_bin, "-e", "-c", script], check=True)
                self.assertEqual(patched, out_sh.read_bytes())

    def test_fails_closed_on_compressed_dex_or_drifted_header(self):
        apk_comp, _ = build_synthetic_settings_apk(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaises(ValueError):
            settings_mod.check(apk_comp)
        with self.assertRaises(ValueError):
            settings_mod.patch(apk_comp)

        apk_hdr, _ = build_synthetic_settings_apk(corrupt_add_header=True)
        with self.assertRaises(ValueError):
            settings_mod.patch(apk_hdr)

    def test_fails_closed_on_truncated_or_oob_dex_tables_in_check_and_patch(self):
        marker = b"addSurfaceView -- setPreviewSurface"

        def wrap_apk(dex_bytes: bytes) -> bytes:
            bio = BytesIO()
            with zipfile.ZipFile(bio, "w") as zf:
                zf.writestr("classes13.dex", dex_bytes, compress_type=zipfile.ZIP_STORED)
            return bio.getvalue()

        for length in (0, 50, 111):
            raw_dex = (b"dex\n039\x00" + marker + b"\x00" * 120)[:length]
            apk_bytes = wrap_apk(raw_dex)
            with self.subTest(truncated_len=length):
                with self.assertRaises(ValueError):
                    settings_mod.check(apk_bytes)
                with self.assertRaises(ValueError):
                    settings_mod.patch(apk_bytes)

        def make_oob_dex(hdr_off: int, count: int, off: int, soff: int | None = None) -> bytes:
            dex = bytearray(200)
            dex[:8] = b"dex\n039\x00"
            struct.pack_into("<I", dex, 32, len(dex))
            struct.pack_into("<II", dex, hdr_off, count, off)
            if soff is not None:
                struct.pack_into("<I", dex, off, soff)
            dex[120:120 + len(marker)] = marker
            return bytes(dex)

        oob_cases = [
            ("oob_string_ids", make_oob_dex(56, 1, 9999)),
            ("oob_method_ids", make_oob_dex(88, 1, 9999)),
            ("hdr_overlap_string_ids", make_oob_dex(56, 1, 80)),
            ("oob_string_data_off", make_oob_dex(56, 1, 112, soff=9999)),
        ]
        for label, bad_dex in oob_cases:
            apk_bytes = wrap_apk(bad_dex)
            with self.subTest(case=label):
                with self.assertRaises(ValueError):
                    settings_mod.check(apk_bytes)
                with self.assertRaises(ValueError):
                    settings_mod.patch(apk_bytes)

        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            bad_apk = t / "bad_settings.apk"
            out_apk = t / "out_settings.apk"
            bad_apk.write_bytes(wrap_apk(make_oob_dex(56, 1, 9999)))
            for args in (
                ["--check", str(bad_apk)],
                ["--patch", str(bad_apk), str(out_apk)],
                ["--shell", str(bad_apk)],
            ):
                res = subprocess.run(
                    [sys.executable, "-I", str(SETTINGS_PATCH_PATH), *args],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(1, res.returncode)
                self.assertIn("coloros-settings-face-patch:", res.stderr)
                self.assertNotIn("Traceback", res.stderr)
                self.assertNotIn("struct.error", res.stderr)


class ColorOSFaceEnrollRuntimePatchTest(unittest.TestCase):
    def test_patches_synthetic_services_jar_and_matches_shell_dd_byte_for_byte(self):
        jar, meta = build_synthetic_services_jar()
        status, branch_off, branch_len = runtime_mod.check(jar)
        self.assertEqual("unpatched", status)
        self.assertEqual(meta["c_lam"] + 0x20 * 2, branch_off)
        self.assertEqual(meta["branch_units"] * 2, branch_len)

        patched, edits = runtime_mod.patch(jar)
        self.assertEqual(len(jar), len(patched))
        self.assertEqual(4, len(edits))

        with zipfile.ZipFile(BytesIO(patched)) as zf:
            self.assertIsNone(zf.testzip())
            dex = zf.read("classes.dex")

        self.assertEqual(dex[12:32], hashlib.sha1(dex[32:]).digest())
        self.assertEqual(struct.unpack_from("<I", dex, 8)[0], zlib.adler32(dex[12:]))

        bu = meta["branch_units"]
        guard_u = struct.unpack_from("<17H", dex, meta["c_lam"] + 0x20 * 2)
        self.assertEqual(
            (
                0x0439,
                0x0010,
                0x0071,
                meta["mid_on"],
                0x0000,
                0x040A,
                0x0438,
                bu - 6,
                0x0413,
                22,
                0x4233,
                bu - 10,
                0x0413,
                1000,
                0x4334,
                bu - 14,
                0x000E,
            ),
            guard_u,
        )

        self.assertEqual("patched", runtime_mod.check(patched)[0])
        with self.assertRaises(ValueError):
            runtime_mod.patch(patched)

        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            src_p = t / "services_patched.jar"
            out_py = t / "services_py.jar"
            out_sh = t / "services_sh.jar"
            src_p.write_bytes(jar)

            subprocess.run(
                [sys.executable, "-I", str(RUNTIME_PATCH_PATH), "--patch", str(src_p), str(out_py)],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertEqual(patched, out_py.read_bytes())

            r_shell = subprocess.run(
                [sys.executable, "-I", str(RUNTIME_PATCH_PATH), "--shell", str(src_p)],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertNotIn("\r\n", r_shell.stdout)
            sh_bin = shutil.which("sh")
            if sh_bin:
                script = (
                    f"BB=''\n{r_shell.stdout}\n"
                    f'coloros_face_enroll_patch "{src_p}" "{out_sh}"\n'
                )
                subprocess.run([sh_bin, "-e", "-c", script], check=True)
                self.assertEqual(patched, out_sh.read_bytes())

    def test_fails_closed_on_compressed_dex_or_drifted_header(self):
        jar_comp, _ = build_synthetic_services_jar(compress_type=zipfile.ZIP_DEFLATED)
        with self.assertRaises(ValueError):
            runtime_mod.check(jar_comp)
        with self.assertRaises(ValueError):
            runtime_mod.patch(jar_comp)

        jar_hdr, _ = build_synthetic_services_jar(corrupt_header=True)
        with self.assertRaises(ValueError):
            runtime_mod.patch(jar_hdr)

    def test_check_fails_closed_on_corrupted_dex_header_magic_or_size(self):
        jar, _ = build_synthetic_services_jar()
        with zipfile.ZipFile(BytesIO(jar)) as zf:
            orig_dex = bytearray(zf.read("classes.dex"))

        bad_size_dex = bytearray(orig_dex)
        struct.pack_into("<I", bad_size_dex, 32, len(bad_size_dex) - 16)
        bio_size = BytesIO()
        with zipfile.ZipFile(bio_size, "w") as zf:
            zf.writestr("classes.dex", bytes(bad_size_dex), compress_type=zipfile.ZIP_STORED)
        with self.assertRaises(ValueError):
            runtime_mod.check(bio_size.getvalue())
        with self.assertRaises(ValueError):
            runtime_mod.patch(bio_size.getvalue())

        bad_magic_dex = bytearray(orig_dex)
        bad_magic_dex[:4] = b"bad!"
        bio_magic = BytesIO()
        with zipfile.ZipFile(bio_magic, "w") as zf:
            zf.writestr("classes.dex", bytes(bad_magic_dex), compress_type=zipfile.ZIP_STORED)
        with self.assertRaises(ValueError):
            runtime_mod.check(bio_magic.getvalue())
        with self.assertRaises(ValueError):
            runtime_mod.patch(bio_magic.getvalue())

    def test_fails_closed_on_truncated_or_oob_dex_tables_in_check_and_patch(self):
        def wrap_jar(dex_bytes: bytes) -> bytes:
            bio = BytesIO()
            with zipfile.ZipFile(bio, "w") as zf:
                zf.writestr("classes.dex", dex_bytes, compress_type=zipfile.ZIP_STORED)
            return bio.getvalue()

        for length in (0, 50, 111):
            raw_dex = (b"dex\n039\x00" + b"\x00" * 120)[:length]
            jar_bytes = wrap_jar(raw_dex)
            with self.subTest(truncated_len=length):
                with self.assertRaises(ValueError):
                    runtime_mod.check(jar_bytes)
                with self.assertRaises(ValueError):
                    runtime_mod.patch(jar_bytes)

        def make_oob_dex(total_len: int, hdr_off: int, count: int, off: int, soff: int | None = None) -> bytes:
            dex = bytearray(total_len)
            dex[:8] = b"dex\n039\x00"
            struct.pack_into("<I", dex, 32, total_len)
            struct.pack_into("<II", dex, hdr_off, count, off)
            if soff is not None:
                struct.pack_into("<I", dex, off, soff)
            return bytes(dex)

        oob_cases = [
            ("oob_string_ids_112", make_oob_dex(112, 56, 1, 9999)),
            ("oob_method_ids_112", make_oob_dex(112, 88, 1, 9999)),
            ("hdr_overlap_string_ids", make_oob_dex(200, 56, 1, 80)),
            ("oob_string_data_off", make_oob_dex(200, 56, 1, 112, soff=9999)),
        ]
        for label, bad_dex in oob_cases:
            jar_bytes = wrap_jar(bad_dex)
            with self.subTest(case=label):
                with self.assertRaises(ValueError):
                    runtime_mod.check(jar_bytes)
                with self.assertRaises(ValueError):
                    runtime_mod.patch(jar_bytes)

        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            bad_jar = t / "bad_services.jar"
            out_jar = t / "out_services.jar"
            bad_jar.write_bytes(wrap_jar(make_oob_dex(112, 56, 1, 9999)))
            for args in (
                ["--check", str(bad_jar)],
                ["--patch", str(bad_jar), str(out_jar)],
                ["--shell", str(bad_jar)],
            ):
                res = subprocess.run(
                    [sys.executable, "-I", str(RUNTIME_PATCH_PATH), *args],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(1, res.returncode)
                self.assertIn("coloros-face-enroll-runtime-patch:", res.stderr)
                self.assertNotIn("Traceback", res.stderr)
                self.assertNotIn("struct.error", res.stderr)

    def test_m3_files_have_strict_lf_line_endings(self):
        files = [
            ROOT / "switcher" / "patches" / "guest_face_own.py",
            SETTINGS_PATCH_PATH,
            RUNTIME_PATCH_PATH,
            FACE_ENROLL_PATCH_PATH,
            ROOT / "scripts" / "test-guest-face-own.py",
            Path(__file__).resolve(),
        ]
        for path in files:
            self.assertEqual(0, path.read_bytes().count(b"\r\n"), f"CRLF found in {path}")


    def test_face_enroll_uleb128_overflow_and_settings_jumbo_const_string(self):
        with self.assertRaises(ValueError):
            runtime_mod.read_uleb128(b"\x80\x80\x80\x80\x80\x01", 0)
        with self.assertRaises(ValueError):
            settings_mod.read_uleb128(b"\x80\x80\x80\x80\x80\x01", 0)
        self.assertEqual((1 << 28, 5), settings_mod.read_uleb128(b"\x80\x80\x80\x80\x01", 0))
        jumbo = settings_mod.insn_const_string_auto(4, 0x10005)
        self.assertEqual(6, len(jumbo))
        self.assertEqual((0x041B, 0x10005), struct.unpack("<HI", jumbo))

    def test_corrupt_zip_deflated_dex_cli_fails_without_traceback(self):
        bio = BytesIO()
        with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("classes.dex", b"dex\n039\x00" + b"A" * 512)
        raw = bytearray(bio.getvalue())
        idx = raw.find(b"PK\x03\x04")
        nlen, elen = struct.unpack_from("<HH", raw, idx + 26)
        doff = idx + 30 + nlen + elen
        raw[doff] ^= 0xFF
        raw[doff + 1] ^= 0xFF
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            bad = t / "corrupt_deflate.apk"
            bad.write_bytes(bytes(raw))
            for script_path, prefix, out_name in (
                (SETTINGS_PATCH_PATH, "coloros-settings-face-patch:", "out_sf.apk"),
                (RUNTIME_PATCH_PATH, "coloros-face-enroll-runtime-patch:", "out_fe.jar"),
            ):
                for args in (["--check", str(bad)], ["--patch", str(bad), str(t / out_name)]):
                    res = subprocess.run(
                        [sys.executable, "-I", str(script_path), *args],
                        capture_output=True,
                        text=True,
                    )
                    self.assertEqual(1, res.returncode, res.stdout + res.stderr)
                    self.assertNotIn("Traceback", res.stderr + res.stdout)
                    self.assertIn(prefix, res.stderr)

    def test_patch_coloros_face_enroll_cli_errors_without_traceback(self):
        bio = BytesIO()
        with zipfile.ZipFile(bio, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("classes.dex", b"dex\n039\x00" + b"A" * 512)
        raw = bytearray(bio.getvalue())
        idx = raw.find(b"PK\x03\x04")
        nlen, elen = struct.unpack_from("<HH", raw, idx + 26)
        doff = idx + 30 + nlen + elen
        raw[doff] ^= 0xFF
        raw[doff + 1] ^= 0xFF

        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            corrupt_apk = t / "corrupt_deflate.apk"
            corrupt_apk.write_bytes(bytes(raw))
            nonzip_apk = t / "not_a_zip.apk"
            nonzip_apk.write_bytes(b"NOT_A_ZIP")
            trunc_apk = t / "trunc_dex.apk"
            with zipfile.ZipFile(trunc_apk, "w", compression=zipfile.ZIP_STORED) as zf:
                zf.writestr(
                    "classes.dex",
                    b"dex\n039\x00" + b"Lcom/oplus/settings/feature/face/ScreenLockFaceEnrollController;",
                )
            valid_empty_apk = t / "empty_dex.apk"
            with zipfile.ZipFile(valid_empty_apk, "w", compression=zipfile.ZIP_STORED) as zf:
                zf.writestr("classes.dex", b"dex\n039\x00" + b"\x00" * 104)
            out_apk = t / "out.apk"

            env_with_apktool = os.environ.copy()
            env_with_apktool["APKTOOL"] = str(t / "apktool.jar")
            for apk_in in (corrupt_apk, nonzip_apk, trunc_apk):
                res = subprocess.run(
                    [sys.executable, "-I", str(FACE_ENROLL_PATCH_PATH), str(apk_in), str(out_apk)],
                    capture_output=True,
                    text=True,
                    env=env_with_apktool,
                )
                self.assertEqual(1, res.returncode, res.stdout + res.stderr)
                self.assertNotIn("Traceback", res.stderr + res.stdout)
                self.assertIn("patch-coloros-face-enroll:", res.stderr)

            env_no_apktool = os.environ.copy()
            env_no_apktool.pop("APKTOOL", None)
            res_no_tool = subprocess.run(
                [sys.executable, "-I", str(FACE_ENROLL_PATCH_PATH), str(valid_empty_apk), str(out_apk)],
                capture_output=True,
                text=True,
                env=env_no_apktool,
            )
            self.assertEqual(1, res_no_tool.returncode, res_no_tool.stdout + res_no_tool.stderr)
            self.assertNotIn("Traceback", res_no_tool.stderr + res_no_tool.stdout)
            self.assertIn("patch-coloros-face-enroll:", res_no_tool.stderr)

            for args in ([], [str(valid_empty_apk)]):
                res_args = subprocess.run(
                    [sys.executable, "-I", str(FACE_ENROLL_PATCH_PATH), *args],
                    capture_output=True,
                    text=True,
                    env=env_with_apktool,
                )
                self.assertEqual(1, res_args.returncode, res_args.stdout + res_args.stderr)
                self.assertNotIn("Traceback", res_args.stderr + res_args.stdout)
                self.assertIn("patch-coloros-face-enroll:", res_args.stderr)


    def test_zip_comment_bounds_zip64_and_cli_argparser(self):
        comment = b"face-patch-zip-comment"

        # 1. coloros-settings-face-patch.py
        s_apk, _ = build_synthetic_settings_apk()
        s_eocd = len(s_apk) - 22
        s_buf = bytearray(s_apk)
        struct.pack_into("<H", s_buf, s_eocd + 20, len(comment))
        s_commented = bytes(s_buf) + comment
        s_patched, _ = settings_mod.patch(s_commented)
        self.assertEqual(len(s_commented), len(s_patched))
        self.assertIn(b"APK Sig Block 42" * 4, s_patched)
        with zipfile.ZipFile(BytesIO(s_commented)) as zf_in:
            s_entry = zf_in.getinfo("classes13.dex")
        with zipfile.ZipFile(BytesIO(s_patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)
        with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
            settings_mod.locate_stored_dex_in_apk(s_commented[:10], s_entry)
        s_bad_bounds = bytearray(s_commented)
        struct.pack_into("<I", s_bad_bounds, s_eocd + 12, 0x7FFF0000)
        with self.assertRaisesRegex(ValueError, "central directory bounds"):
            settings_mod.locate_stored_dex_in_apk(bytes(s_bad_bounds), s_entry)
        s_zip64 = bytearray(s_commented)
        struct.pack_into("<H", s_zip64, s_eocd + 10, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
            settings_mod.locate_stored_dex_in_apk(bytes(s_zip64), s_entry)

        # 2. coloros-face-enroll-runtime-patch.py
        r_jar, _ = build_synthetic_services_jar()
        r_eocd = len(r_jar) - 22
        r_buf = bytearray(r_jar)
        struct.pack_into("<H", r_buf, r_eocd + 20, len(comment))
        r_commented = bytes(r_buf) + comment
        r_patched, _ = runtime_mod.patch(r_commented)
        self.assertEqual(len(r_commented), len(r_patched))
        with zipfile.ZipFile(BytesIO(r_commented)) as zf_in:
            r_entry = zf_in.getinfo("classes.dex")
        with zipfile.ZipFile(BytesIO(r_patched)) as zf:
            self.assertIsNone(zf.testzip())
            self.assertEqual(comment, zf.comment)
        with self.assertRaisesRegex(ValueError, "Truncated ZIP archive"):
            runtime_mod.locate_stored_dex_in_zip(r_commented[:10], r_entry)
        r_bad_bounds = bytearray(r_commented)
        struct.pack_into("<I", r_bad_bounds, r_eocd + 12, 0x7FFF0000)
        with self.assertRaisesRegex(ValueError, "central directory bounds"):
            runtime_mod.locate_stored_dex_in_zip(bytes(r_bad_bounds), r_entry)
        r_zip64 = bytearray(r_commented)
        struct.pack_into("<H", r_zip64, r_eocd + 10, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "Multi-disk or ZIP64"):
            runtime_mod.locate_stored_dex_in_zip(bytes(r_zip64), r_entry)

        for script_path, prefix in (
            (SETTINGS_PATCH_PATH, "coloros-settings-face-patch:"),
            (RUNTIME_PATCH_PATH, "coloros-face-enroll-runtime-patch:"),
        ):
            res = subprocess.run([sys.executable, "-I", str(script_path)], capture_output=True, text=True)
            self.assertEqual(1, res.returncode)
            self.assertIn(prefix, res.stderr)
            self.assertNotIn("Traceback", res.stdout + res.stderr)


if __name__ == "__main__":
    unittest.main()
