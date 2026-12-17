#!/usr/bin/env python3
"""bind_host_app() handles per-file submounts under KSU Magic Mount tmpfs (Issue #496).

When a KernelSU module injects into /system/priv-app (or /system/app), Magic Mount
replaces the parent directory with a tmpfs containing 0-byte placeholders and mounts
each real erofs APK on top. A non-recursive directory bind drops those child mounts
and exposes 0-byte APKs to the guest, breaking NetworkStack / Wi-Fi / mobile data.
"""
import os
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()


def extract_bind_host_app():
    body = 'bind_host_app() {\n' + PREPARE.split('bind_host_app() {\n', 1)[1].split('\n}\n', 1)[0] + '\n}\n'
    body = body.replace('/proc/self/mountinfo', '$FAKE_MOUNTINFO')
    body = body.replace('/data/app/', '$FAKE_DATA_APP/')
    return body


FAKE_BB = r'''#!/usr/bin/env python3
import os, shutil, subprocess, sys, zipfile

cmd = sys.argv[1]
args = sys.argv[2:]
log_path = os.environ['FAKE_BB_LOG']


def log_call():
    with open(log_path, 'a') as f:
        f.write(' '.join([cmd] + args) + '\n')


if cmd == 'head':
    # head -c 2 <file>
    assert args[0] == '-c'
    n = int(args[1])
    with open(args[2], 'rb') as f:
        sys.stdout.buffer.write(f.read(n))
elif cmd == 'stat':
    # stat -c %s <file>
    assert args[0] == '-c' and args[1] == '%s'
    print(os.path.getsize(args[2]))
elif cmd == 'unzip':
    # unzip -l <file> AndroidManifest.xml
    assert args[0] == '-l'
    zf = args[1]
    want = args[2]
    try:
        with zipfile.ZipFile(zf) as z:
            sys.exit(0 if want in z.namelist() else 1)
    except Exception:
        sys.exit(1)
elif cmd == 'awk':
    sys.exit(subprocess.call(['awk'] + args))
elif cmd == 'chcon':
    log_call()
elif cmd == 'umount':
    log_call()
elif cmd == 'mount':
    log_call()
    if args[:1] == ['--bind'] and len(args) == 3:
        src, dst = args[1], args[2]
        if os.path.isfile(src):
            fail_src = os.environ.get('FAKE_BIND_FAIL_SRC', '')
            if fail_src and src.endswith(fail_src):
                sys.exit(1)
            shutil.copyfile(src, dst)
else:
    sys.exit(subprocess.call([cmd] + args))
'''


def make_apk(path, extra_bytes=70000):
    with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_STORED) as z:
        z.writestr('AndroidManifest.xml', b'A' * extra_bytes)


class BindHostAppTest(unittest.TestCase):
    def run_bind(self, mountinfo_text, with_update_apk=False, extra_env=None):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            src = d / 'host/system/priv-app/NetworkStackGoogle'
            dst = d / 'rootfs/system/priv-app/NetworkStack'
            data_app = d / 'data/app'
            src.mkdir(parents=True)
            dst.mkdir(parents=True)
            data_app.mkdir(parents=True)

            make_apk(src / 'NetworkStackGoogle.apk', 80000)
            make_apk(src / 'NetworkStackGoogle-arm64_v8a.apk', 1024)

            if with_update_apk:
                upd_dir = data_app / '~~rand/com.google.android.networkstack-abc'
                upd_dir.mkdir(parents=True)
                make_apk(upd_dir / 'base.apk', 80000)

            mountinfo = d / 'mountinfo'
            mountinfo.write_text(mountinfo_text.format(src=str(src)))

            bb = d / 'busybox'
            bb.write_text(FAKE_BB)
            bb.chmod(0o755)
            log = d / 'bb.log'

            script = (
                extract_bind_host_app()
                + f'\nbind_host_app "{src}" "{dst}" com.google.android.networkstack\n'
            )
            env = {
                **os.environ,
                'BB': str(bb),
                'FAKE_BB_LOG': str(log),
                'FAKE_MOUNTINFO': str(mountinfo),
                'FAKE_DATA_APP': str(data_app),
                **(extra_env or {}),
            }
            res = subprocess.run(['/bin/sh', '-c', script], capture_output=True, text=True, timeout=30, env=env)
            self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
            self.assertEqual(res.stderr, '')
            calls = log.read_text().splitlines() if log.exists() else []
            return calls, res.stdout, src, dst

    def test_no_submounts_keeps_direct_directory_bind(self):
        mountinfo = (
            '42 1 254:8 / / ro,relatime - erofs /dev/block/dm-8 ro\n'
        )
        calls, out, src, dst = self.run_bind(mountinfo)
        self.assertEqual(calls, [f'mount --bind {src} {dst}'])
        self.assertIn(f'Host NetworkStackGoogle -> {dst}', out)

    def test_ksu_file_submounts_bind_each_apk_into_private_tmpfs(self):
        mountinfo = (
            '794 42 0:54 /system/priv-app /system/priv-app ro,relatime - tmpfs KSU rw,seclabel\n'
            '1152 794 254:8 /a {src}/NetworkStackGoogle-arm64_v8a.apk ro,relatime - erofs /dev/block/dm-8 ro\n'
            '1153 794 254:8 /b {src}/NetworkStackGoogle.apk ro,relatime - erofs /dev/block/dm-8 ro\n'
        )
        calls, out, src, dst = self.run_bind(mountinfo)
        self.assertEqual(calls, [
            f'mount -t tmpfs -o size=64k,mode=755 tmpfs {dst}',
            f'mount --make-private {dst}',
            f'chcon u:object_r:system_file:s0 {dst}',
            f'mount --bind {src}/NetworkStackGoogle-arm64_v8a.apk {dst}/NetworkStackGoogle-arm64_v8a.apk',
            f'mount --make-private {dst}/NetworkStackGoogle-arm64_v8a.apk',
            f'mount --bind {src}/NetworkStackGoogle.apk {dst}/NetworkStackGoogle.apk',
            f'mount --make-private {dst}/NetworkStackGoogle.apk',
            f'mount -o remount,ro {dst}',
        ])
        self.assertIn('per-file bind over submounts', out)

    def test_sibling_prefix_submount_does_not_false_trigger(self):
        mountinfo = (
            '1153 794 254:8 /x {src}Extra/Other.apk ro,relatime - erofs /dev/block/dm-8 ro\n'
        )
        calls, out, src, dst = self.run_bind(mountinfo)
        self.assertEqual(calls, [f'mount --bind {src} {dst}'])
        self.assertNotIn('per-file bind over submounts', out)

    def test_per_file_bind_failure_cleans_up_and_falls_back_to_data_app(self):
        mountinfo = (
            '1153 794 254:8 /b {src}/NetworkStackGoogle.apk ro,relatime - erofs /dev/block/dm-8 ro\n'
        )
        calls, out, src, dst = self.run_bind(
            mountinfo,
            with_update_apk=True,
            extra_env={'FAKE_BIND_FAIL_SRC': '/NetworkStackGoogle/NetworkStackGoogle.apk'},
        )
        self.assertIn(f'umount -l {dst}/NetworkStackGoogle-arm64_v8a.apk', calls)
        self.assertIn(f'umount -l {dst}', calls)
        self.assertIn('per-file bind for NetworkStackGoogle failed; falling back', out)
        self.assertIn('Host com.google.android.networkstack from One UI\'s update', out)


if __name__ == '__main__':
    unittest.main()
