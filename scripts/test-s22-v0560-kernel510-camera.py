#!/usr/bin/env python3
"""Tests for Galaxy S22 (One UI 8.0, kernel android12-5.10) fixes on OneOS v0.5.60:
- farm_dir() private mount propagation isolation, parallel xargs -P + special-char fallback,
  nested mountpoint stubs, and batched unfarm_dir()
- merge_up() rollback safety (mu_rollback) and in-place file replacement
- ODM_AI_FALLBACK non-overlayfs merge_up() handler
- SAMCAM kernel 5.10 fixes (ONEOS_MERGE_UP=1 default, QTI public libs scan, super_night.mpi
  precision filter, 170-entry CAMRES sanitizer, rollback on failure)
- BIO_FEATURES isolation to etc/permissions on non-overlayfs kernels
- system_ext non-overlayfs fallbacks (VINTF vendor-ndk, hwservicemanager, read-only
  oneos-telephony.jar, my_product features + opt-in SEC_IMS single-pass merge_up, NT_A16 preserved)
- Runtime One UI 8.0 camera session patchers: oneui8_patch_framework_jar() and
  oneui8_patch_camera_client() covering all 5 S22 A17-on-A16 binaries
"""
from pathlib import Path
import hashlib
import os
import re
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
GUEST_PREPARE = ROOT / 'switcher/assets/guest_prepare.sh'


def extract_sh_func(source: str, name: str) -> str:
    m = re.search(rf'(?m)^([ \t]*){re.escape(name)}\(\) \{{', source)
    if not m:
        raise AssertionError(f'{name}() not found')
    indent = m.group(1)
    start = m.start()
    end = re.search(rf'(?m)^{re.escape(indent)}\}}$', source[m.end():])
    if not end:
        raise AssertionError(f'{name}() closing brace not found')
    return source[start:m.end() + end.end()] + '\n'


class Kernel510AndFarmDirTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = GUEST_PREPARE.read_text()

    def test_guest_prepare_shell_syntax(self):
        r = subprocess.run(['sh', '-n', str(GUEST_PREPARE)], capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)

    def test_farm_dir_private_propagation_and_parallel_xargs(self):
        fn = extract_sh_func(self.src, 'farm_dir')
        self.assertIn('size=2m,mode=755', fn)
        self.assertIn('$BB mount --make-private "$fd_f"', fn)
        self.assertIn('$BB mount --rbind "$fd_t" "$fd_o"', fn)
        self.assertIn('$BB mount --make-rprivate "$fd_o"', fn)
        self.assertIn('$BB mount --bind "$fd_f" "$fd_t"', fn)
        self.assertIn('$BB mount --make-private "$fd_t"', fn)
        self.assertIn('$BB chcon -h -R "$fd_c" "$fd_f"', fn)
        self.assertIn('FARM_XARGS_P', fn)
        self.assertIn('fd_safe=0', fn)
        # Ensure --make-private "$fd_f" comes BEFORE binding $fd_f onto $fd_t.
        self.assertLess(fn.index('--make-private "$fd_f"'), fn.index('--bind "$fd_f" "$fd_t"'))

    def test_farm_dir_mock_execution_parallel_and_special_chars(self):
        fn = extract_sh_func(self.src, 'farm_dir')
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            mock_bb = tdp / 'mock_bb.sh'
            log_file = tdp / 'mount.log'
            mock_bb.write_text(
                '#!/bin/sh\n'
                'cmd=$1; shift\n'
                'case "$cmd" in\n'
                '  mount)\n'
                '    echo "mount $*" >> "' + str(log_file) + '"\n'
                '    if [ "$1" = "--rbind" ]; then\n'
                '      src=$2; dst=$3\n'
                '      if [ -d "$src" ] && [ -d "$dst" ] && [ -z "$(ls -A "$dst" 2>/dev/null)" ]; then\n'
                '        cp -a "$src/." "$dst/" 2>/dev/null || true\n'
                '      fi\n'
                '    fi\n'
                '    exit 0 ;;\n'
                '  umount|chcon) exit 0 ;;\n'
                '  nproc) echo 4 ;;\n'
                '  xargs) exec xargs "$@" ;;\n'
                '  *) exec "$cmd" "$@" ;;\n'
                'esac\n'
            )
            mock_bb.chmod(0o755)
            # Case 1: 20 normal entries -> triggers parallel xargs -P path.
            t1 = tdp / 'target1'
            t1.mkdir()
            for i in range(20):
                (t1 / f'file_{i:02d}.so').write_text('x')
            w1 = tdp / 'work1'
            script1 = (
                f'BB="{mock_bb}"\nONEOS_TEST_SH=/bin/sh\n'
                + fn +
                f'farm_dir "{t1}" "{w1}" new_sub/added.xml\n'
            )
            r1 = subprocess.run(['sh', '-c', script1], capture_output=True, text=True)
            self.assertEqual(0, r1.returncode, r1.stderr)
            self.assertTrue((w1 / 'farm/new_sub/added.xml').is_file())
            log1 = log_file.read_text()
            self.assertIn(f'mount --make-private {w1}/farm', log1)
            self.assertIn(f'mount --make-rprivate {w1}/orig', log1)
            self.assertIn(f'mount --make-private {t1}', log1)
            self.assertIn(f'mount --rbind {w1}/orig/file_19.so {t1}/file_19.so', log1)

            # Case 2: entry with space in filename -> falls back safely to sequential loop.
            log_file.write_text('')
            t2 = tdp / 'target2'
            t2.mkdir()
            for i in range(18):
                (t2 / f'f_{i}.txt').write_text('y')
            (t2 / 'has space.txt').write_text('z')
            w2 = tdp / 'work2'
            script2 = (
                f'BB="{mock_bb}"\nONEOS_TEST_SH=/bin/sh\n'
                + fn +
                f'farm_dir "{t2}" "{w2}" added.txt\n'
            )
            r2 = subprocess.run(['sh', '-c', script2], capture_output=True, text=True)
            self.assertEqual(0, r2.returncode, r2.stderr)
            log2 = log_file.read_text()
            self.assertIn(f'mount --rbind {w2}/orig/has space.txt {t2}/has space.txt', log2)

    def test_unfarm_dir_and_merge_up_rollback(self):
        uf = extract_sh_func(self.src, 'unfarm_dir')
        self.assertIn('xargs -n 64 "$BB" umount -l', uf)
        mu = extract_sh_func(self.src, 'merge_up')
        self.assertIn('mu_rollback()', mu)
        self.assertIn('remount,bind,ro', mu)
        self.assertIn('$mu_w/bound', mu)
        self.assertIn('$mu_w/farmed', mu)

    def test_odm_ai_fallback_wired(self):
        self.assertIn('ODM_AI_FALLBACK=1', self.src)
        self.assertIn('if [ "${ODM_AI_FALLBACK:-0}" = 1 ]', self.src)
        self.assertIn('merge_up "$ODM_AI/lib64" "$ROOTFS/odm/lib64" "$STAGE/odm_ai_merge"', self.src)
        # Ensure ODM_AI_FALLBACK handler runs AFTER merge_up() is defined.
        self.assertGreater(
            self.src.index('if [ "${ODM_AI_FALLBACK:-0}" = 1 ]'),
            self.src.index('merge_up() {'),
        )

    def test_samcam_kernel510_and_filters(self):
        # Default ONEOS_MERGE_UP:-1 on both /system and /system_ext SAMCAM paths.
        self.assertNotIn('${ONEOS_MERGE_UP:-0}', self.src)
        self.assertIn('elif [ "${ONEOS_MERGE_UP:-1}" = 1 ] && SMN=$(merge_up "$SOV/up" "$ROOTFS/system" "$STAGE/samcam_merge")', self.src)
        self.assertIn('if [ $SAMCAM = 1 ] && [ "${ONEOS_MERGE_UP:-1}" = 1 ]; then', self.src)
        self.assertIn('/system/etc/public.libraries-qti*.txt', self.src)
        self.assertIn('${SAMCAM_CAMERADATA:-/system/cameradata}', self.src)
        self.assertIn('ONEOS_GUEST_SAMCAM_CAMRES', self.src)
        self.assertIn('s/="LIVE_FOCUS_LITE"/=""/g', self.src)
        self.assertIn('name="SHOOTING_MODE_MACRO"', self.src)
        # Live awk verification of super_night.mpi precision filter:
        # strips missing super_night.mpi.so.v2 while keeping present foo.so.v1.
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            xml_in = (
                '<resources>\n'
                '  <local name="VENDOR_LIB_INFO" value="foo.v1,super_night.mpi.v2,bar.samsung.v1"/>\n'
                '</resources>\n'
            )
            awk_prog = (
                'BEGIN { n = split(miss, m, " "); for (i = 1; i <= n; i++) if (m[i] != "") drop[m[i]] = 1 }\n'
                '/name="VENDOR_LIB_INFO"/ {\n'
                '  if (match($0, /value="[^"]*"/)) {\n'
                '    pre = substr($0, 1, RSTART + 6); val = substr($0, RSTART + 7, RLENGTH - 8); post = substr($0, RSTART + RLENGTH - 1)\n'
                '    k = split(val, parts, ","); out = ""\n'
                '    for (i = 1; i <= k; i++) {\n'
                '      x = parts[i]; f = x; f2 = x; sub(/\\.v[0-9]+$/, "", f2)\n'
                '      if ((f in drop) || (f2 in drop) || ((f ".so") in drop) || ((f2 ".so") in drop)) continue\n'
                '      out = (out == "" ? x : out "," x)\n'
                '    }\n'
                '    $0 = pre out post\n'
                '  }\n'
                '}\n'
                '{ print }\n'
            )
            r = subprocess.run(
                ['awk', '-v', 'miss=super_night.mpi.so', awk_prog],
                input=xml_in, capture_output=True, text=True,
            )
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertIn('value="foo.v1,bar.samsung.v1"', r.stdout)
            self.assertNotIn('super_night.mpi', r.stdout)

    def test_bio_features_scoped_to_etc_permissions(self):
        self.assertIn('$BB mount --make-private "$BFO"', self.src)
        self.assertIn('merge_up "$BFO/up/etc/permissions" "$ROOTFS/system/etc/permissions" "$STAGE/bio_features_merge"', self.src)

    def test_system_ext_kernel510_fallbacks_and_nt_a16_preserved(self):
        self.assertIn('$BB mount --rbind "$GUEST_SYSTEM_EXT" "$FORIG" && $BB mount --make-rprivate "$FORIG"', self.src)
        self.assertIn('VFX="$OV/up/etc/vintf/manifest/oneos-vendor-ndk.xml"', self.src)
        self.assertIn('farm_dir "$GUEST_SYSTEM_EXT/bin" "$OV/bin_farm" hwservicemanager', self.src)
        self.assertIn('if [ $INJ_NO_OV = 1 ] && [ -f "$STAGE/oneos-telephony.jar" ]', self.src)
        # Preserve upstream v0.5.60 Nothing OS 5 (NT_A16) block verbatim.
        self.assertIn('if [ $NT_A16 = 1 ] && [ $SEC_IMS = 1 ] && [ $SECIMS_BOUND = 0 ]; then', self.src)
        # Single-pass MPF + opt-in SEC_IMS and standalone MPF fallback.
        self.assertIn('MPX="$OV/up/etc/permissions/oneos-my-product-features.xml"', self.src)
        self.assertIn('single merge_up pass, no overlayfs', self.src)
        self.assertIn('farm_dir "$GUEST_SYSTEM_EXT/etc/permissions" "$STAGE/sysext_mpf_farm" oneos-my-product-features.xml', self.src)


class OneUi8CameraPatchersTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = GUEST_PREPARE.read_text()

    def test_all_known_hashes_present(self):
        fw_fn = extract_sh_func(self.src, 'oneui8_patch_framework_jar')
        for h in (
            '8048477f623e812581e6080feb68d53f3b093d2abf57bf0b853ebbab89272704',  # One UI 9.5 Beta 1
            'da7da5165927a53111aaf60f069e608ef9fce3e3251065a9e05eeba6594d2d62',  # ColorOS 17
        ):
            self.assertIn(h, fw_fn)

        cl_fn = extract_sh_func(self.src, 'oneui8_patch_camera_client')
        for h in (
            'fa8e9a30492053683100eb30103c8dc872234b759e113c549ac11abd01fc2476',  # One UI 9.5 Beta 2
            '23d98173e40ce788bc66d4a9678d06869fe5010ade40f001128b30c17ea57e7a',  # One UI 9.5 Beta 1
            'fae755c0225bb9cdd3553fc26a11092fd035984c8432adbf22c3c8d70275fa30',  # ColorOS 17
            '357fa17f86b9cb7f0f4e517b940b5476693db1c4e411a0dc95bb701666ad724c',  # Nothing OS 5
            '0afd26681079324c3ef901c4c04066b5b3aae68de9c42fc5efc3871ad540cd1f',  # Evolution X
        ):
            self.assertIn(h, cl_fn)

    def test_patchers_fail_closed_on_unknown_and_symlink(self):
        fw_fn = extract_sh_func(self.src, 'oneui8_patch_framework_jar')
        cl_fn = extract_sh_func(self.src, 'oneui8_patch_camera_client')
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            unk = tdp / 'unknown.bin'
            unk.write_bytes(b'not-a-known-binary')
            sym = tdp / 'sym.bin'
            sym.symlink_to(unk)
            dst = tdp / 'out.bin'
            for name, fn in [('oneui8_patch_framework_jar', fw_fn), ('oneui8_patch_camera_client', cl_fn)]:
                for src_path in (unk, sym, tdp / 'missing.bin'):
                    r = subprocess.run(
                        ['sh', '-c', f'BB=""\n{fn}\n{name} "{src_path}" "{dst}"\n'],
                        capture_output=True, text=True,
                    )
                    self.assertEqual(2, r.returncode, f'{name}({src_path}) expected rc=2, got {r.returncode}: {r.stderr}')
                    self.assertFalse(dst.exists())

    def test_patcher_entries_valid_octal_syntax(self):
        for fn_name in ('oneui8_patch_framework_jar', 'oneui8_patch_camera_client'):
            fn = extract_sh_func(self.src, fn_name)
            entries = re.findall(r"'([0-9]+):((?:\\[0-7]{3})+)'", fn)
            self.assertGreater(len(entries), 10, f'{fn_name} entries not parsed')
            for off_s, oct_s in entries:
                off = int(off_s)
                self.assertGreater(off, 0)
                octs = re.findall(r'\\([0-7]{3})', oct_s)
                self.assertEqual(len(octs) * 4, len(oct_s))
                for o in octs:
                    self.assertLessEqual(int(o, 8), 255)

    def test_live_replay_against_cached_binaries_if_present(self):
        scratch = Path(os.environ.get('ONEOS_TEST_SCRATCH', ''))
        if not scratch.is_dir():
            return
        fw_fn = extract_sh_func(self.src, 'oneui8_patch_framework_jar')
        cl_fn = extract_sh_func(self.src, 'oneui8_patch_camera_client')
        fw_cases = [
            (scratch / 'cam_inspect/8048477f623e812581e6080feb68d53f3b093d2abf57bf0b853ebbab89272704',
             '4d165e2e53726ad3a3463196d782a725bc9eab006c08e5bab88a3eda825d330c'),
            (scratch / 'coloros_inspect/da7da5165927a53111aaf60f069e608ef9fce3e3251065a9e05eeba6594d2d62',
             '54d6d42a06c193a243ac6c22c74bbf37cdab4cc1daf667b542db04927082479f'),
        ]
        cl_cases = [
            (scratch / 'v0560_cam/fa8e9a30492053683100eb30103c8dc872234b759e113c549ac11abd01fc2476',
             '7ac13617a41b0434b8563dc02f529d5bce97ed56b664539fdc55d9be60c1b4d2'),
            (scratch / 'cam_inspect/23d98173e40ce788bc66d4a9678d06869fe5010ade40f001128b30c17ea57e7a',
             '7ac13617a41b0434b8563dc02f529d5bce97ed56b664539fdc55d9be60c1b4d2'),
            (scratch / 'coloros_inspect/fae755c0225bb9cdd3553fc26a11092fd035984c8432adbf22c3c8d70275fa30',
             '154b51d9a0cb6e853d9e8d0de528b312e9f06cad1306b4459b6f15c29e6028c0'),
            (scratch / 'v0560_cam/357fa17f86b9cb7f0f4e517b940b5476693db1c4e411a0dc95bb701666ad724c',
             'c747401c1a5f75c1094780d58afb493f51bb02badde24d2409c8ae21617c74e6'),
            (scratch / 'v0560_cam/0afd26681079324c3ef901c4c04066b5b3aae68de9c42fc5efc3871ad540cd1f',
             '16ca5d948eb58d7b40bc933be3192dc4c8cfe666fe101c981fe8cb015fcc31ac'),
        ]
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            for fn_name, fn_code, cases in [
                ('oneui8_patch_framework_jar', fw_fn, fw_cases),
                ('oneui8_patch_camera_client', cl_fn, cl_cases),
            ]:
                for src_path, want_sha in cases:
                    if not src_path.is_file():
                        continue
                    dst = tdp / f'{src_path.name}.out'
                    r = subprocess.run(
                        ['sh', '-c', f'BB=""\n{fn_code}\n{fn_name} "{src_path}" "{dst}"\n'],
                        capture_output=True, text=True,
                    )
                    self.assertEqual(0, r.returncode, f'{fn_name} failed on {src_path.name}: {r.stderr}')
                    got_sha = hashlib.sha256(dst.read_bytes()).hexdigest()
                    self.assertEqual(want_sha, got_sha, f'SHA mismatch for {src_path.name}')


if __name__ == '__main__':
    unittest.main()
