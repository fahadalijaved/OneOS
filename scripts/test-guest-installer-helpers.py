#!/usr/bin/env python3
"""Exercise the actual customize environment with standard root-module calls."""
import os,shlex,subprocess,tempfile,unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
s=(ROOT/'switcher/assets/guest_runtime.sh').read_text()
CODE=s[s.index('\ncustomize)')+len('\ncustomize)'):s.index('\nlate)')].rsplit(';;',1)[0]
INSTALL_CODE=s[s.index('\ninstall)\n')+len('\ninstall)\n'):s.index('\npre)\n')].rsplit(';;',1)[0]
class InstallerTest(unittest.TestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name);self.module=self.root/'module with spaces';self.module.mkdir();(self.module/'module.prop').write_text('id=test\n');(self.module/'service.sh').write_text('exit 0\n')
  self.prefix='chown() { printf "chown:%s:%s:%s\\n" "$1" "$2" "${3-}" >> "$CALL_LOG"; }\nchcon() { printf "chcon:%s:%s:%s\\n" "$1" "$2" "${3-}" >> "$CALL_LOG"; }\n'
 def tearDown(self):self.tmp.cleanup()
 def run_custom(self,script):
  (self.module/'customize.sh').write_text(script)
  return subprocess.run(['sh','-ec',self.prefix+CODE,'installer-test','customize',str(self.module)],env={**os.environ,'MODPATH':str(self.module),'CALL_LOG':str(self.root/'calls')},capture_output=True,text=True)
 def test_standard_pixelxpert_set_perm_order(self):
  result=self.run_custom('set_perm "$MODPATH/service.sh" 0 0 0755\n')
  self.assertEqual(0,result.returncode,result.stderr);self.assertEqual(0o755,(self.module/'service.sh').stat().st_mode&0o777)
  calls=(self.root/'calls').read_text();self.assertIn('chown:0:0:'+str(self.module/'service.sh'),calls);self.assertIn('chcon:u:object_r:system_file:s0:',calls)
 def test_recursive_modes_and_explicit_context(self):
  tree=self.module/'nested dir';tree.mkdir();(tree/'file name').touch()
  result=self.run_custom('set_perm_recursive "$MODPATH/nested dir" 0 0 0750 0640 u:object_r:system_file:s0\n')
  self.assertEqual(0,result.returncode,result.stderr);self.assertEqual(0o750,tree.stat().st_mode&0o777);self.assertEqual(0o640,(tree/'file name').stat().st_mode&0o777)
 def test_customizers_do_not_inherit_errexit_or_nounset(self):
  result=self.run_custom('false\nprintf "%s" "$UNDEFINED_MODULE_OPTION"\nui_print done\n');self.assertEqual(0,result.returncode,result.stderr);self.assertIn('done',result.stdout)
 def test_explicit_abort_still_fails(self):
  result=self.run_custom('abort "unsupported ROM"\nui_print must-not-run\n');self.assertNotEqual(0,result.returncode);self.assertNotIn('must-not-run',result.stdout)
 def test_trailing_conditional_test_matches_magisk_ksu_semantics(self):
  result=self.run_custom('SKIPMOUNT=true\nfor artifact in libinject.so classes.dex pif.prop; do\n [ -f "$MODPATH/$artifact" ] && rm -f "$MODPATH/$artifact"\ndone\n')
  self.assertEqual(0,result.returncode,result.stderr);self.assertTrue((self.module/'skip_mount').exists())
 def test_explicit_exit_nonzero_still_fails(self):
  result=self.run_custom('SKIPMOUNT=true\nexit 1\n')
  self.assertEqual(1,result.returncode);self.assertFalse((self.module/'skip_mount').exists())
 def test_package_install_can_defer_when_the_guest_framework_is_stopped(self):
  service=self.root/'service';service.write_text('#!/bin/sh\necho "Service package: not found"\n');service.chmod(0o755)
  global CODE
  original=CODE
  try:
   CODE=CODE.replace('/system/bin/service',str(service))
   result=self.run_custom('pm install -r "$MODPATH/test.apk" >/dev/null 2>&1\nif [ $? -ne 0 ]; then touch "$MODPATH/install_needed"; fi\nui_print deferred\n')
   self.assertEqual(0,result.returncode,result.stderr);self.assertTrue((self.module/'install_needed').exists())
  finally:CODE=original

class InstallStageZygiskDiscoveryTest(unittest.TestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
  self.adb=self.root/'adb';self.bin=self.root/'bin';self.bin.mkdir()
  for p in ('modules','modules_update','oneos/bin','oneos/run/zygisk/lib64'): (self.adb/p).mkdir(parents=True)
  (self.adb/'oneos/run/zygisk/lib64/libzygisk.so').write_bytes(b'zygisk-fixture')
  su=self.adb/'oneos/bin/su';su.write_text('#!/bin/sh\nexec sleep 30\n');su.chmod(0o755)
  getprop=self.bin/'getprop';getprop.write_text('#!/bin/sh\necho 37\n');getprop.chmod(0o755)
  self.bb=self.bin/'busybox';self.bb.write_text('#!/bin/sh\nexec "$@"\n');self.bb.chmod(0o755)
  self.runtime=self.root/'guest_runtime.sh';self.runtime.write_text(s)
 def tearDown(self):self.tmp.cleanup()
 def run_install(self):
  script=(INSTALL_CODE
   .replace('A=/data/adb',f'A={shlex.quote(str(self.adb))}')
   .replace('/data/adb/oneos/bin/su',shlex.quote(str(self.adb/'oneos/bin/su')))
   .replace('export PATH=/system/bin:/system/xbin:/data/adb/ksu/bin',':')
   .replace('B=/data/oneos_bin/busybox',f'B={shlex.quote(str(self.bb))}')
   .replace('/data/oneos_runtime.sh',shlex.quote(str(self.runtime))))
  env={**os.environ,'PATH':f'{self.bin}:{os.environ.get("PATH","")}'}
  return subprocess.run(['sh','-ec',script],env=env,capture_output=True,text=True,timeout=15)
 def test_pending_zygisk_module_discovers_builtin_libzygisk(self):
  mod=self.adb/'modules/zygisk_mod';mod.mkdir()
  (mod/'module.prop').write_text('id=zygisk_mod\nname=Zygisk Mod\n')
  (mod/'.oneos-pending').touch();(mod/'.oneos-install.zip').write_bytes(b'zip')
  (mod/'customize.sh').write_text('[ "$ZYGISK_ENABLED" = "1" ] || abort "ZYGISK_ENABLED not set"\nfind "$NVBASE/modules" "$NVBASE/modules_update" -type f -name "libzygisk.so" | grep -q . || abort "Zygisk not found"\n')
  result=self.run_install()
  self.assertEqual(0,result.returncode,result.stdout+result.stderr)
  self.assertFalse((mod/'.oneos-pending').exists());self.assertFalse((mod/'disable').exists());self.assertFalse((mod/'.oneos-disabled-reason').exists())
  self.assertFalse((self.adb/'modules/.oneos-zygisk').exists())
 def test_no_pending_modules_exits_cleanly_without_zygisk_marker(self):
  mod=self.adb/'modules/already_installed';mod.mkdir()
  (mod/'module.prop').write_text('id=already_installed\n')
  result=self.run_install()
  self.assertEqual(0,result.returncode,result.stdout+result.stderr)
  self.assertFalse((self.adb/'modules/.oneos-zygisk').exists())
 def run_logs(self):
  logs_code=s[s.index('\n    logs)\n')+len('\n    logs)\n'):s.index('\n    restart)\n')].rsplit(';;',1)[0]
  script=f'A={shlex.quote(str(self.adb))}\n'+logs_code.replace('/data/oneos_bin/busybox',shlex.quote(str(self.bb)))
  env={**os.environ,'PATH':f'{self.bin}:{os.environ.get("PATH","")}'}
  return subprocess.run(['sh','-ec',script],env=env,capture_output=True,text=True,timeout=15)
 def test_pif_trailing_cleanup_installs_cleanly(self):
  mod=self.adb/'modules/playintegrityfix';mod.mkdir()
  (mod/'module.prop').write_text('id=playintegrityfix\nname=Play Integrity Fix [INJECT]\n')
  (mod/'.oneos-pending').touch();(mod/'.oneos-install.zip').write_bytes(b'zip')
  (mod/'customize.sh').write_text('find "$NVBASE/modules" "$NVBASE/modules_update" -name "libzygisk.so" | grep -q . || abort "Zygisk not found"\nfor artifact in libinject.so classes.dex pif.prop; do\n [ -f "$MODPATH/$artifact" ] && rm -f "$MODPATH/$artifact"\ndone\n')
  result=self.run_install()
  self.assertEqual(0,result.returncode,result.stdout+result.stderr)
  self.assertFalse((mod/'.oneos-pending').exists());self.assertFalse((mod/'disable').exists());self.assertFalse((mod/'.oneos-disabled-reason').exists());self.assertFalse((mod/'.oneos-install.log').exists())
  self.assertIn('=== Installing playintegrityfix ===',(self.adb/'oneos/run/session.log').read_text())
 def test_failed_install_persists_log_for_control_logs(self):
  mod=self.adb/'modules/bad_mod';mod.mkdir()
  (mod/'module.prop').write_text('id=bad_mod\nname=Bad Mod\n')
  (mod/'.oneos-pending').touch();(mod/'.oneos-install.zip').write_bytes(b'zip')
  (mod/'customize.sh').write_text('abort "missing requirement"\n')
  result=self.run_install()
  self.assertEqual(0,result.returncode,result.stdout+result.stderr)
  self.assertTrue((mod/'disable').exists())
  self.assertIn('Its installer failed (exit 1)',(mod/'.oneos-disabled-reason').read_text())
  self.assertIn('missing requirement',(mod/'.oneos-install.log').read_text())
  (self.adb/'oneos/run/session.log').write_text('Guest runtime: running other_mod/service.sh\n')
  logs_res=self.run_logs()
  self.assertEqual(0,logs_res.returncode,logs_res.stdout+logs_res.stderr)
  self.assertIn('Guest runtime: running other_mod/service.sh',logs_res.stdout)
  self.assertIn('--- Failed install: bad_mod ---',logs_res.stdout)
  self.assertIn('missing requirement',logs_res.stdout)

if __name__=='__main__':unittest.main()
