#!/usr/bin/env python3
"""bind_host_app() binds host system apps recursively (#496).

KernelSU Magic Mount wraps /system/priv-app in a tmpfs of 0-byte placeholders
with the real stock APKs bind-mounted over each file. A non-recursive
mount --bind dropped those child mounts in the guest (0-byte NetworkStackGoogle
APKs, no Wi-Fi/data); the bind must be --rbind followed by --make-rslave.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()

START = 'bind_host_dir() {\n'
END = '\n}\nbind_host_app /system/priv-app/NetworkStackGoogle'
BLOCK = PREPARE[PREPARE.index(START):PREPARE.index(END, PREPARE.index(START)) + 2]


class HostAppBindTest(unittest.TestCase):
    def run_bind(self, stat_size='70000', package='com.google.android.networkstack'):
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            src = td / 'system/priv-app/NetworkStackGoogle'
            dst = td / 'rootfs/system/priv-app/NetworkStack'
            src.mkdir(parents=True)
            dst.mkdir(parents=True)
            (src / 'NetworkStackGoogle.apk').write_bytes(b'PK\x03\x04' + b'\0' * 70000)
            log = td / 'bb.log'
            log.write_text('')
            bb = td / 'bb'
            bb.write_text(
                '#!/bin/sh\n'
                'echo "$*" >> "$BB_LOG"\n'
                'case "$1" in\n'
                '  head) printf PK ;;\n'
                f'  stat) echo {stat_size} ;;\n'
                '  unzip) exit 0 ;;\n'
                '  mount) exit 0 ;;\n'
                '  umount) exit 0 ;;\n'
                'esac\n'
            )
            bb.chmod(0o755)
            script = f'{BLOCK}\nbind_host_app "$SRC" "$DST" "{package}"\n'
            env = dict(os.environ, SRC=str(src), DST=str(dst), BB=str(bb), BB_LOG=str(log))
            run = subprocess.run(['sh', '-c', script], env=env, check=True,
                                 capture_output=True, text=True)
            calls = [ln for ln in log.read_text().splitlines() if ln]
            return calls, run.stdout, src, dst

    def test_readable_host_app_is_recursively_bound_and_made_rslave(self):
        calls, out, src, dst = self.run_bind()
        mounts = [c for c in calls if c.startswith('mount ')]
        self.assertEqual([f'mount --rbind {src} {dst}',
                          f'mount --make-rslave {dst}'], mounts)
        self.assertIn(f'Host NetworkStackGoogle -> {dst}', out)
        self.assertNotIn(f'mount --bind {src} {dst}', calls)

    def test_unreadable_host_app_fallback_also_binds_recursively(self):
        calls, out, src, dst = self.run_bind(stat_size='100')
        mounts = [c for c in calls if c.startswith('mount ')]
        self.assertEqual([f'mount --rbind {src} {dst}',
                          f'mount --make-rslave {dst}'], mounts)
        self.assertIn('is not a readable APK', out)
        self.assertIn(f'Host NetworkStackGoogle -> {dst}', out)


if __name__ == '__main__':
    unittest.main()
