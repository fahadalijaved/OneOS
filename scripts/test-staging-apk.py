#!/usr/bin/env python3
"""Regression checks using a real built APK's compiled BuildConfig (any series).

Usage: scripts/test-staging-apk.py [unittest flags] <OneOS.apk>
"""
import importlib.util
import pathlib
import io
import re
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location('staging', pathlib.Path(__file__).with_name('check-staging-apk.py'))
staging = importlib.util.module_from_spec(spec)
spec.loader.exec_module(staging)
APK = next((a for a in sys.argv[1:] if a.endswith('.apk')), None) or sys.exit(__doc__)
sys.argv.remove(APK)
PAYLOAD = re.compile(r'assets/oneos/files/[0-9a-f]{64}')


class IntegrityTest(unittest.TestCase):
    def rewrite(self, change):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'test.apk'
            with zipfile.ZipFile(APK) as source, zipfile.ZipFile(path, 'w') as target:
                for entry in source.infolist():
                    data = source.read(entry)
                    target.writestr(entry.filename, change(entry.filename, data))
            return staging.verify(path)

    def test_valid_apk(self):
        staging.verify(APK)

    def test_stale_scripts_pin(self):
        with self.assertRaisesRegex(ValueError, 'manifest differs from compiled'):
            self.rewrite(lambda name, data: data + b'# changed\n' if name == 'assets/oneos/sets/scripts.sha256' else data)

    def test_stale_package_pin(self):
        with self.assertRaisesRegex(ValueError, 'manifest differs from compiled'):
            self.rewrite(lambda name, data: data + b'# changed\n' if name.startswith('assets/oneos/sets/') and not name.endswith('/scripts.sha256') else data)

    def test_changed_root(self):
        with self.assertRaisesRegex(ValueError, 'root script differs'):
            self.rewrite(lambda name, data: data + b'\n' if name == 'assets/root/oneos_root.sh' else data)

    def test_corrupted_payload(self):
        # Only the packed files themselves (index.txt and remote.txt stay as built).
        with self.assertRaisesRegex(ValueError, 'payload hash mismatch'):
            self.rewrite(lambda name, data: bytes([data[0] ^ 1]) + data[1:] if PAYLOAD.fullmatch(name) and data else data)

    def test_download_missing_from_the_list(self):
        def drop_first(name, data):
            if name != 'assets/oneos/files/remote.txt':
                return data
            lines = [l for l in data.decode().splitlines(True) if l.strip() and not l.startswith('#')]
            if not lines:
                self.skipTest('a packed APK (no downloads)')
            return data.decode().replace(lines[0], '', 1).encode()
        with self.assertRaisesRegex(ValueError, 'neither packed nor on the download list'):
            self.rewrite(drop_first)


    def test_truncated_dex_in_apk_rejected(self):
        with self.assertRaises(ValueError):
            self.rewrite(lambda name, data: data[:30] if name == 'classes.dex' else data)

    def test_corrupt_zip_deflated_dex_cli_fails_without_traceback(self):
        bio = io.BytesIO()
        with zipfile.ZipFile(bio, 'w', compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr('classes.dex', b'dex\n039\x00' + b'A' * 512)
        raw = bytearray(bio.getvalue())
        idx = raw.find(b'PK\x03\x04')
        nlen, elen = struct.unpack_from('<HH', raw, idx + 26)
        doff = idx + 30 + nlen + elen
        raw[doff] ^= 0xFF
        raw[doff + 1] ^= 0xFF
        with tempfile.TemporaryDirectory() as td:
            apk = pathlib.Path(td) / 'corrupt_deflate.apk'
            apk.write_bytes(bytes(raw))
            res = subprocess.run(
                [sys.executable, str(pathlib.Path(__file__).with_name('check-staging-apk.py')), str(apk)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(1, res.returncode)
            self.assertNotIn('Traceback', res.stderr + res.stdout)
            self.assertIn('Staging integrity FAILED:', res.stderr)



    def test_build_config_static_values_off_zero_handled_cleanly(self):
        def uleb(v):
            out = bytearray()
            while True:
                b = v & 0x7F
                v >>= 7
                if v:
                    out.append(b | 0x80)
                else:
                    out.append(b)
                    return bytes(out)

        strs = [b"Lcom/fahadali/oneos/BuildConfig;", b"Ljava/lang/Object;", b"ROOT_SCRIPT_SHA256", b"Ljava/lang/String;"]
        dex = bytearray(1024)
        dex[:8] = b"dex\n039\x00"
        cur = 128
        s_offs = []
        for s in strs:
            s_offs.append(cur)
            u = uleb(len(s))
            dex[cur:cur + len(u) + len(s) + 1] = u + s + b"\x00"
            cur += len(u) + len(s) + 1
        sid_off = (cur + 3) & ~3
        for i, off in enumerate(s_offs):
            struct.pack_into("<I", dex, sid_off + i * 4, off)
        tid_off = sid_off + len(strs) * 4
        for i in range(len(strs)):
            struct.pack_into("<I", dex, tid_off + i * 4, i)
        fid_off = tid_off + len(strs) * 4
        # field 0: BuildConfig.ROOT_SCRIPT_SHA256 : String
        struct.pack_into("<HHI", dex, fid_off, 0, 3, 2)
        cd_off = fid_off + 8
        # class_data: 1 static field (delta=0, access=0x19), 0 instance, 0 direct, 0 virtual
        cdata = uleb(1) + uleb(0) + uleb(0) + uleb(0) + uleb(0) + uleb(0x19)
        dex[cd_off:cd_off + len(cdata)] = cdata
        cdefs_off = (cd_off + len(cdata) + 3) & ~3
        # class_def_item with static_values_off == 0!
        struct.pack_into("<IIIIIIII", dex, cdefs_off, 0, 1, 1, 0, 0xFFFFFFFF, 0, cd_off, 0)

        struct.pack_into("<I", dex, 32, len(dex))
        struct.pack_into("<II", dex, 56, len(strs), sid_off)
        struct.pack_into("<II", dex, 64, len(strs), tid_off)
        struct.pack_into("<II", dex, 80, 1, fid_off)
        struct.pack_into("<II", dex, 96, 1, cdefs_off)

        self.assertEqual({}, staging.build_config(bytes(dex)))

        with tempfile.TemporaryDirectory() as td:
            apk = pathlib.Path(td) / "static_zero.apk"
            with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_STORED) as zf:
                zf.writestr("classes.dex", bytes(dex))
            with self.assertRaisesRegex(ValueError, "no BuildConfig in the APK dex files"):
                staging.verify(apk)
            res = subprocess.run(
                [sys.executable, str(pathlib.Path(__file__).with_name("check-staging-apk.py")), str(apk)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(1, res.returncode)
            self.assertNotIn("Traceback", res.stderr + res.stdout)
            self.assertNotIn("unsupported BuildConfig value type", res.stderr + res.stdout)
            self.assertIn("Staging integrity FAILED:", res.stderr)


unittest.main()
