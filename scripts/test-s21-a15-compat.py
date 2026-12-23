#!/usr/bin/env python3
"""Behavior tests for OneOS S21 / One UI 7 / Android 17-on-5.4 compatibility fixes."""
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
PATCHES = os.path.join(ROOT, "switcher", "patches")
ASSETS = os.path.join(ROOT, "switcher", "assets")
SCRIPTS = os.path.join(ROOT, "scripts")


class SecImsA15CompatTest(unittest.TestCase):
    def _build_fixture(self, root):
        files = {
            "smali_classes4/android/telephony/ServiceState.smali": """\
.class public final Landroid/telephony/ServiceState;
.super Ljava/lang/Object;

.method public getDataRegState()I
    .locals 1
    const/4 v0, 0x0
    return v0
.end method
""",
            "smali_classes4/android/telephony/TelephonyManager.smali": """\
.class public Landroid/telephony/TelephonyManager;
.super Ljava/lang/Object;

.method public createForSubscriptionId(I)Landroid/telephony/TelephonyManager;
    .locals 0
    return-object p0
.end method

.method public getAllCellInfo()Ljava/util/List;
    .locals 1
    const/4 v0, 0x0
    return-object v0
.end method

.method public getCurrentPhoneType()I
    .locals 1
    const/4 v0, 0x1
    return v0
.end method
""",
            "smali_classes4/android/telephony/ims/stub/ImsSmsImplBase.smali": """\
.class public Landroid/telephony/ims/stub/ImsSmsImplBase;
.super Ljava/lang/Object;

.method public final onSendSmsResultError(IIIII)V
    .locals 0
    return-void
.end method
""",
            "smali_classes2/android/media/ToneGenerator.smali": """\
.class public Landroid/media/ToneGenerator;
.super Ljava/lang/Object;

.method public release()V
    .locals 0
    return-void
.end method
""",
            "smali_classes3/android/os/UserHandle.smali": """\
.class public Landroid/os/UserHandle;
.super Ljava/lang/Object;

.field public static final whitelist CURRENT:Landroid/os/UserHandle;
.field public static final whitelist ALL:Landroid/os/UserHandle;
.field public static final whitelist OWNER:Landroid/os/UserHandle;

.method static constructor <clinit>()V
    .locals 1
    sput-object v0, Landroid/os/UserHandle;->CURRENT:Landroid/os/UserHandle;
    sput-object v0, Landroid/os/UserHandle;->ALL:Landroid/os/UserHandle;
    sput-object v0, Landroid/os/UserHandle;->OWNER:Landroid/os/UserHandle;
    return-void
.end method
""",
        }
        for rel, body in files.items():
            full = os.path.join(root, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "w", encoding="utf-8") as fh:
                fh.write(body)

    def test_patches_all_six_methods_and_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            self._build_fixture(tmp)
            script = os.path.join(PATCHES, "guest_secims_a15_compat.py")
            r1 = subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            changed1 = set(r1.stdout.strip().splitlines())
            self.assertEqual(changed1, {"smali_classes2", "smali_classes3", "smali_classes4"})

            ss = Path(tmp, "smali_classes4/android/telephony/ServiceState.smali").read_text("utf-8")
            tm = Path(tmp, "smali_classes4/android/telephony/TelephonyManager.smali").read_text("utf-8")
            sms = Path(tmp, "smali_classes4/android/telephony/ims/stub/ImsSmsImplBase.smali").read_text("utf-8")
            tg = Path(tmp, "smali_classes2/android/media/ToneGenerator.smali").read_text("utf-8")
            uh = Path(tmp, "smali_classes3/android/os/UserHandle.smali").read_text("utf-8")

            self.assertIn(".method public getMobileDataRegState()I", ss)
            self.assertIn("Landroid/telephony/ServiceState;->getDataRegState()I", ss)
            self.assertIn(".method public getAllCellInfoBySubId(I)Ljava/util/List;", tm)
            self.assertIn(".method public getCurrentPhoneTypeForSlot(I)I", tm)
            self.assertIn(".method public semGetNrMode()I", tm)
            self.assertIn(".method public final onSendSmsResultIncludeErrClass(IIIIII)V", sms)
            self.assertIn("->onSendSmsResultError(IIIII)V", sms)
            self.assertIn(".method public semSetVolume(F)V", tg)
            for alias in ("SEM_CURRENT", "SEM_ALL", "SEM_OWNER"):
                self.assertIn(f".field public static final {alias}:Landroid/os/UserHandle;", uh)
                self.assertIn(f"sput-object v0, Landroid/os/UserHandle;->{alias}:Landroid/os/UserHandle;", uh)

            r2 = subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            self.assertEqual(r2.stdout.strip(), "")

    def test_skips_methods_already_present(self):
        with tempfile.TemporaryDirectory() as tmp:
            self._build_fixture(tmp)
            ss_path = os.path.join(tmp, "smali_classes4/android/telephony/ServiceState.smali")
            with open(ss_path, "a", encoding="utf-8") as fh:
                fh.write("\n.method public getMobileDataRegState()I\n    .locals 1\n    const/4 v0, 0x1\n    return v0\n.end method\n")
            script = os.path.join(PATCHES, "guest_secims_a15_compat.py")
            subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            ss = Path(ss_path).read_text("utf-8")
            self.assertEqual(ss.count(".method public getMobileDataRegState()I"), 1)


class SamsungExtendedBacklightPatchTest(unittest.TestCase):
    def test_hooks_lights_service_and_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel = "smali_classes2/com/android/server/lights/LightsService$LightImpl.smali"
            full = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "w", encoding="utf-8") as fh:
                fh.write("""\
.class final Lcom/android/server/lights/LightsService$LightImpl;
.super Ljava/lang/Object;

.field private mHwLight:Landroid/hardware/light/HwLight;

.method public setBrightness(FI)V
    .locals 3
    monitor-enter p0
    :try_start_0
    invoke-static {p1}, Lcom/android/internal/display/BrightnessSynchronizer;->brightnessFloatToInt(F)I
    move-result v2
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0
    monitor-exit p0
    return-void
    :catchall_0
    move-exception v0
    monitor-exit p0
    throw v0
.end method
""")
            script = os.path.join(PATCHES, "guest_samsung_extended_brightness.py")
            r1 = subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            self.assertEqual(r1.stdout.strip().splitlines(), ["smali_classes2"])
            helper = os.path.join(tmp, "smali_classes2/com/android/server/lights/OneOSSamsungBacklight.smali")
            self.assertTrue(os.path.isfile(helper))
            patched = Path(full).read_text("utf-8")
            self.assertIn("OneOSSamsungBacklight;->trySet(IF)Z", patched)
            self.assertLess(
                patched.index("OneOSSamsungBacklight;->trySet(IF)Z"),
                patched.index("brightnessFloatToInt(F)I"),
            )
            r2 = subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            self.assertEqual(r2.stdout.strip(), "")

    def test_soft_skips_oem_lights_service_without_writing_helper(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel = "smali_classes2/com/android/server/lights/LightsService$LightImpl.smali"
            full = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            oem_body = """\
.class final Lcom/android/server/lights/LightsService$LightImpl;
.super Ljava/lang/Object;

.method public setBrightness(FI)V
    .locals 1
    invoke-direct {p0, p1, p2}, Lcom/oem/lights/OemLights;->apply(FI)V
    return-void
.end method
"""
            Path(full).write_text(oem_body, encoding="utf-8")
            script = os.path.join(PATCHES, "guest_samsung_extended_brightness.py")
            r = subprocess.run([sys.executable, script, tmp], capture_output=True, text=True, check=True)
            self.assertEqual(r.stdout.strip(), "")
            self.assertIn("skipping", r.stderr)
            self.assertEqual(Path(full).read_text("utf-8"), oem_body)
            helper = os.path.join(tmp, "smali_classes2/com/android/server/lights/OneOSSamsungBacklight.smali")
            self.assertFalse(os.path.exists(helper))


class ContextReexecGuardTest(unittest.TestCase):
    def _extract_reexec_block(self, script_name):
        text = Path(ASSETS, script_name).read_text("utf-8")
        m = re.search(r'(if \[ "\$\{ONEOS_CTX_REEXEC:-0\}" != 1 \].*?^fi)', text, re.M | re.S)
        self.assertIsNotNone(m, f"Missing ONEOS_CTX_REEXEC block in {script_name}")
        return m.group(1)

    def _run_reexec_snippet(self, snippet, fake_ctx, enforce_val, already_reexec=False):
        with tempfile.TemporaryDirectory() as tmp:
            bindir = os.path.join(tmp, "bin")
            os.makedirs(bindir)
            log = os.path.join(tmp, "runcon.log")
            enf = os.path.join(tmp, "enforce")
            with open(enf, "w") as fh:
                fh.write(enforce_val)

            for name, body in {
                "id": f"#!/bin/sh\necho '{fake_ctx}'\n",
                "runcon": f"#!/bin/sh\nprintf 'CTX=%s ARGS=%s\\n' \"$1\" \"$*\" > '{log}'\nexit 0\n",
            }.items():
                p = os.path.join(bindir, name)
                with open(p, "w") as fh:
                    fh.write(body)
                os.chmod(p, 0o755)

            harness = os.path.join(tmp, "harness.sh")
            rewritten = snippet.replace("/sys/fs/selinux/enforce", enf)
            with open(harness, "w") as fh:
                fh.write(f"#!/bin/sh\n{rewritten}\necho FELL_THROUGH\n")
            os.chmod(harness, 0o755)

            env = dict(os.environ)
            env["PATH"] = f"{bindir}:{env['PATH']}"
            if already_reexec:
                env["ONEOS_CTX_REEXEC"] = "1"
            else:
                env.pop("ONEOS_CTX_REEXEC", None)
            r = subprocess.run(["/bin/sh", harness, "arg1"], env=env, capture_output=True, text=True, check=True)
            logged = Path(log).read_text("utf-8").strip() if os.path.exists(log) else ""
            return r.stdout.strip(), logged

    def test_reexecs_untrusted_app_when_permissive_and_prevents_loop(self):
        for script_name in ("oneos_switch.sh", "return_to_oneui.sh"):
            snip = self._extract_reexec_block(script_name)
            out, logged = self._run_reexec_snippet(snip, "u:r:untrusted_app:s0:c50,c257", "0")
            self.assertEqual(out, "", script_name)
            self.assertTrue(logged.startswith("CTX=u:r:shell:s0 "), f"{script_name}: {logged}")
            self.assertIn("arg1", logged)

            # No loop when ONEOS_CTX_REEXEC=1
            out2, logged2 = self._run_reexec_snippet(snip, "u:r:untrusted_app:s0:c50,c257", "0", already_reexec=True)
            self.assertEqual(out2, "FELL_THROUGH", script_name)
            self.assertEqual(logged2, "", script_name)

            # No re-exec when already u:r:shell:s0 or when enforcing
            out3, logged3 = self._run_reexec_snippet(snip, "u:r:shell:s0", "0")
            self.assertEqual(out3, "FELL_THROUGH", script_name)
            self.assertEqual(logged3, "", script_name)
            out4, logged4 = self._run_reexec_snippet(snip, "u:r:untrusted_app:s0:c50", "1")
            self.assertEqual(out4, "FELL_THROUGH", script_name)
            self.assertEqual(logged4, "", script_name)


class Kernel54AndA17SwitchHooksTest(unittest.TestCase):
    def test_rw_overlayfs_skipped_on_5_4_and_allowed_on_6_6(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        m = re.search(r'(OVL_RW_OK=1\s*\n\s*case "\$\(uname -r[^"]*\)" in.*?esac)', gp, re.S)
        self.assertIsNotNone(m, "Missing OVL_RW_OK kernel 5.4 guard in guest_prepare.sh")
        block = m.group(1)
        for kver, expected in (("5.4.274-qgki-30957850", "0"), ("6.6.30-android15-8", "1")):
            with tempfile.TemporaryDirectory() as tmp:
                u = os.path.join(tmp, "uname")
                with open(u, "w") as fh:
                    fh.write(f"#!/bin/sh\necho '{kver}'\n")
                os.chmod(u, 0o755)
                env = dict(os.environ, PATH=f"{tmp}:{os.environ['PATH']}")
                r = subprocess.run(["/bin/sh", "-c", f"{block}\necho $OVL_RW_OK"], env=env, capture_output=True, text=True, check=True)
                self.assertEqual(r.stdout.strip(), expected, kver)

    def test_cgroup_v2_a17_fixes_procs_even_when_dirs_exist(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        self.assertNotIn('if [ ! -d "/sys/fs/cgroup/$_cgd" ]', gp)
        self.assertIn('for _cgf in cgroup.procs cgroup.freeze cgroup.threads; do', gp)

    def test_tethering_3735_bpf_maps_and_cleanup_match(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        ret = Path(ASSETS, "return_to_oneui.sh").read_text("utf-8")
        for mname in (
            "map_netd_local_net_uid_host_allowlist_map",
            "map_netd_local_net_cache_generation_id_map",
        ):
            self.assertIn(mname, gp)
            self.assertIn(mname, ret)
        self.assertIn("patch-sc", gp)
        self.assertIn("patch-bpfjni", gp)

    def test_softreboot_cross_sdk_netd_guard(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        sw = Path(ASSETS, "oneos_switch.sh").read_text("utf-8")
        start = gp.index('cat > "$STAGE/tmp/guest_softreboot.sh"')
        end = gp.index("GUESTSOFTREBOOT", start + 50)
        block = gp[start:end]
        self.assertIn("guest_props.overridden", block)
        self.assertIn("setprop ctl.restart netd", block)
        self.assertIn("data/netd_restarted", block)
        self.assertIn('"$RP" -n ro.build.version.sdk "$_sr_gsdk"', block)
        self.assertIn('"${_sr_gsdk:-0}" -ge 36', block)
        self.assertIn('"${_sw_gsdk:-0}" -ge 36', sw)

    def test_a15_camera_replays_d8_const_in_fmq_else_branch(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp, "smali_classes2/android/hardware/camera2/impl/CameraDeviceImpl.smali")
            p.parent.mkdir(parents=True)
            p.write_text(
                ".class public Landroid/hardware/camera2/impl/CameraDeviceImpl;\n"
                ".method public setRemoteDevice(Landroid/hardware/camera2/ICameraDeviceUser;)V\n"
                "    invoke-virtual {v2}, Landroid/hardware/camera2/impl/ICameraDeviceUserWrapper;->getCaptureResultMetadataQueue()Landroid/hardware/common/fmq/MQDescriptor;\n"
                "    move-result-object v2\n"
                "    const/4 v3, 0x1\n"
                "    invoke-virtual {v2, v1, v3}, Landroid/hardware/common/fmq/MQDescriptor;->writeToParcel(Landroid/os/Parcel;I)V\n"
                "    invoke-static {v1}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->nativeCreateFMQReader(Landroid/os/Parcel;)J\n"
                "    move-result-wide v4\n"
                "    iput-wide v4, p0, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n"
                "    iput-boolean v3, p0, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mRemoteDeviceInit:Z\n"
                ".end method\n"
                ".method public close()V\n"
                "    iget-wide v0, p0, Landroid/hardware/camera2/impl/CameraDeviceImpl;->mFMQReader:J\n"
                "    invoke-static {v0, v1}, Landroid/hardware/camera2/impl/CameraDeviceImpl;->nativeClose(J)V\n"
                ".end method\n",
                encoding="utf-8",
            )
            import importlib.util
            spec = importlib.util.spec_from_file_location("a15_camera", Path(PATCHES, "a15_camera.py"))
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)
            self.assertEqual(mod.patch_camera_device_impl(tmp), "smali_classes2")
            out = p.read_text("utf-8")
            else_part = out.split("\n    :cond_oneos_no_fmq\n", 1)[1].split(":goto_oneos_fmq_done", 1)[0]
            self.assertIn("const/4 v3, 0x1", else_part)
            self.assertIn("const-wide/16 v4, 0x0", else_part)

    def test_a15_camera_bridge_maps_self_uid_and_pid_to_calling_sentinel(self):
        smali = Path(PATCHES, "a15_camera_smali/OneOSCameraA15Bridge.smali").read_text("utf-8")
        self.assertIn("Landroid/os/Process;->myUid()I", smali)
        self.assertIn("Landroid/os/Process;->myPid()I", smali)
        secims = Path(PATCHES, "guest_secims_a15_compat.py").read_text("utf-8")
        self.assertIn("getGroupIdLevel2(I)Ljava/lang/String;", secims)
        self.assertIn("isPsOnlyReg()Z", secims)
        self.assertIn("SEM_INT:I = 0x0", secims)
        mk = Path(SCRIPTS, "make-a16-set.sh").read_text("utf-8")
        self.assertIn("patches/guest_fp_own.py patches/guest_fp_own_hidl.py patches/guest_udfps_hidl_location.py", mk)

    def test_make_a16_set_wires_oneui7_secims_and_fp_hidl_marker(self):
        mk = Path(SCRIPTS, "make-a16-set.sh").read_text("utf-8")
        self.assertIn("$P/guest_fp_own_hidl.py", mk)
        self.assertIn('ONEUI7_CHAIN="$P/a15_camera.py $P/guest_secims_members.py $P/guest_secims_a15_compat.py"', mk)
        self.assertIn('[ -n "$ONEUI7_MOVE" ] && ONEUI7_CHAIN="$ONEUI7_CHAIN $ROOT/scripts/a16-dex-move.py"', mk)
        self.assertIn("# ONEOS_GUEST_FP_CHAIN: patches/guest_fp_own.py patches/guest_fp_own_hidl.py patches/guest_udfps_hidl_location.py", mk)

    def test_guest_prepare_binds_libo_disk_backed_ro(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        self.assertIn('farm_dir "$SEXT_L64" "$STAGE/ap3a_sext_lib64" libo.so', gp)
        self.assertIn('$BB mount --bind "$STAGE/libo_arm64.so" "$SEXT_L64/libo.so"', gp)
        self.assertIn('$BB mount -o remount,bind,ro "$SEXT_L64/libo.so"', gp)
        self.assertNotIn('cp "$STAGE/libo_arm64.so" "$L64_T/libo.so"', gp)
        self.assertGreater(
            gp.index('farm_dir "$SEXT_L64" "$STAGE/ap3a_sext_lib64" libo.so'),
            gp.index('system_ext without overlayfs:'),
            "AP3A libo.so bind must run after system_ext without overlayfs so top-level rebind cannot drop it",
        )
        self.assertIn('{ [ $NT_A16 = 1 ] || [ "$OVL_RW_OK" = 0 ]; } && [ $SEC_IMS = 1 ]', gp)

    def test_guest_cgroups_setup_and_return_restore(self):
        gp = Path(ASSETS, "guest_prepare.sh").read_text("utf-8")
        rt = Path(ASSETS, "return_to_oneui.sh").read_text("utf-8")
        self.assertIn('_cg_ensure_cpuset foreground_window', gp)
        self.assertIn('_cg_ensure_cpuctl foreground_window', gp)
        self.assertIn('guest_cgroups.created', gp)
        self.assertIn('guest_cgroups.created', rt)

    def test_guest_props_raises_short_touch_timer_and_fixes_colliding_sf_phase_offsets(self):
        props = Path(ASSETS, "guest_props.sh").read_text("utf-8")
        # Both hooks must exist and run before the phase_offset=-1 neutralization block.
        self.assertIn("TT=ro.surface_flinger.set_touch_timer_ms; TTM=${ONEOS_GUEST_TOUCH_TIMER_MIN:-1000}", props)
        self.assertIn('ONEOS_GUEST_SF_PHASE_FIX:-1', props)
        self.assertLess(
            props.index('SurfaceFlinger dual-rate PhaseOffsets fix'),
            props.index('if [ "$(getprop debug.sf.use_phase_offsets_as_durations)" = 1 ]; then'),
            "SF phase fix must run before the phase_offset=-1 duration-mode cleanup block",
        )
        # Execute the extracted touch-timer + phase-fix + phase-cleanup blocks with mocked getprop/resetprop.
        touch_blk = props.split(
            "TT=ro.surface_flinger.set_touch_timer_ms;", 1
        )[1].split("UCL=${ONEOS_GUEST_SF_UCLAMP:-384}", 1)[0]
        touch_blk = "TT=ro.surface_flinger.set_touch_timer_ms;" + touch_blk
        sf_blk = props.split(
            'if [ "${ONEOS_GUEST_SF_LOW_LATENCY:-1}" = 1 ] && [ "${ONEOS_GUEST_SF_PHASE_FIX:-1}" = 1 ]', 1
        )[1].split(
            'if [ "${ONEOS_GUEST_SYSTEMSERVER_SPEED:-1}" = 1 ]; then', 1
        )[0]
        sf_blk = 'if [ "${ONEOS_GUEST_SF_LOW_LATENCY:-1}" = 1 ] && [ "${ONEOS_GUEST_SF_PHASE_FIX:-1}" = 1 ]' + sf_blk
        with tempfile.TemporaryDirectory() as td:
            tdp = Path(td)
            stage = tdp / "stage"
            (stage / "data").mkdir(parents=True)
            (stage / "data/oneos_adaptive").write_text("")
            (stage / "display_host.txt").write_text("supportedModes [{id=0, fps=120.0}, {id=3, fps=48.0}]\n")
            db = tdp / "props.db"
            db.write_text(
                "ro.surface_flinger.set_touch_timer_ms=300\n"
                "ro.surface_flinger.vsync_event_phase_offset_ns=-1\n"
                "ro.surface_flinger.vsync_sf_event_phase_offset_ns=-1\n"
                "debug.sf.early_app_phase_offset_ns=100000\n"
                "debug.sf.early_phase_offset_ns=100000\n"
                "debug.sf.high_fps_late_app_phase_offset_ns=100000\n"
                "debug.sf.high_fps_late_sf_phase_offset_ns=100000\n"
                "debug.sf.high_fps_early_app_phase_offset_ns=\n"
            )
            bin_dir = tdp / "bin"
            bin_dir.mkdir()
            (bin_dir / "getprop").write_text(
                f"#!/bin/sh\n"
                f"if [ $# -eq 0 ]; then\n"
                f"  while IFS='=' read -r k v; do printf '[%s]: [%s]\\n' \"$k\" \"$v\"; done < {db}\n"
                f"else\n"
                f"  awk -F= -v k=\"$1\" '$1==k {{sub(/^[^=]*=/, \"\"); print; exit}}' {db}\n"
                f"fi\n"
            )
            (bin_dir / "resetprop").write_text(
                f"#!/bin/sh\n"
                f"[ \"$1\" = -n ] && shift\n"
                f"k=\"$1\"; v=\"$2\"\n"
                f"grep -v \"^$k=\" {db} > {db}.tmp 2>/dev/null || true\n"
                f"printf '%s=%s\\n' \"$k\" \"$v\" >> {db}.tmp\n"
                f"mv {db}.tmp {db}\n"
            )
            os.chmod(bin_dir / "getprop", 0o755)
            os.chmod(bin_dir / "resetprop", 0o755)
            ovr = tdp / "ovr"
            added = tdp / "added"
            ovr.write_text("")
            added.write_text("")
            script = (
                f"STAGE={stage}\nRP={bin_dir}/resetprop\nOVR={ovr}\nADDED={added}\n"
                f"ROOTFS={tdp}/rootfs\n"
                + touch_blk + "\n" + sf_blk
            )
            env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}")
            run = subprocess.run(["sh", "-c", script], env=env, capture_output=True, text=True, check=True)
            final = dict(line.split("=", 1) for line in db.read_text().splitlines() if "=" in line)
            self.assertEqual(final["ro.surface_flinger.set_touch_timer_ms"], "1000")
            self.assertNotEqual(final.get("debug.sf.use_phase_offsets_as_durations"), "1")
            self.assertEqual(final["ro.surface_flinger.vsync_event_phase_offset_ns"], "2000000")
            self.assertEqual(final["ro.surface_flinger.vsync_sf_event_phase_offset_ns"], "6000000")
            self.assertEqual(final["debug.sf.early_app_phase_offset_ns"], "2000000")
            self.assertEqual(final["debug.sf.early_phase_offset_ns"], "6000000")
            self.assertEqual(final["debug.sf.early_gl_app_phase_offset_ns"], "2000000")
            self.assertEqual(final["debug.sf.early_gl_phase_offset_ns"], "4000000")
            self.assertEqual(final["debug.sf.high_fps_late_app_phase_offset_ns"], "100000")
            self.assertEqual(final["debug.sf.high_fps_late_sf_phase_offset_ns"], "1333333")
            self.assertEqual(final["debug.sf.high_fps_early_app_phase_offset_ns"], "100000")
            self.assertEqual(final["debug.sf.high_fps_early_phase_offset_ns"], "1333333")
            self.assertEqual(final["debug.sf.high_fps_early_gl_app_phase_offset_ns"], "100000")
            self.assertEqual(final["debug.sf.high_fps_early_gl_phase_offset_ns"], "333333")
            self.assertEqual(final["debug.sf.hwc.min.duration"], "0")
            self.assertEqual(final["debug.sf.enable_adpf_cpu_hint"], "false")
            self.assertIn("ro.surface_flinger.set_touch_timer_ms=300", ovr.read_text())
            self.assertIn("ro.surface_flinger.vsync_sf_event_phase_offset_ns=-1", ovr.read_text())
            self.assertIn("debug.sf.high_fps_late_sf_phase_offset_ns=100000", ovr.read_text())
            self.assertIn("debug.sf.high_fps_early_app_phase_offset_ns", added.read_text())
            self.assertIn("debug.sf.hwc.min.duration", added.read_text())
            self.assertIn("dual-rate PhaseOffsets fix", run.stdout)

    def test_a15_camera_allows_aux_for_allowlisted_camera_apps_only(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("a15_camera", os.path.join(PATCHES, "a15_camera.py"))
        a15_cam = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(a15_cam)
        smali = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private blacklist connectCameraServiceLocked()V
    invoke-static {v0}, Landroid/hardware/ICameraService$Stub;->asInterface(Landroid/os/IBinder;)Landroid/hardware/ICameraService;
    return-void
.end method

.method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 9

    :try_start_0
    new-instance v0, Ljava/util/ArrayList;

    invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V

    .line 2517
    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z

    const/4 v1, 0x1

    .line 2518
    const/4 v2, 0x0

    move v3, v2

    :goto_0
    iget-object v4, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v4}, Landroid/util/ArrayMap;->size()I

    move-result v4

    if-ge v3, v4, :cond_4

    .line 2519
    const/4 v4, 0x2

    if-nez v1, :cond_0

    if-ne v3, v4, :cond_0

    goto :goto_2

    .line 2520
    :cond_0
    iget-object v5, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v5, v3}, Landroid/util/ArrayMap;->valueAt(I)Ljava/lang/Object;

    move-result-object v5

    check-cast v5, Ljava/lang/Integer;

    invoke-virtual {v5}, Ljava/lang/Integer;->intValue()I

    move-result v5

    iget-object v6, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v6, v3}, Landroid/util/ArrayMap;->keyAt(I)Ljava/lang/Object;

    move-result-object v6

    check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;

    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v7

    const-string v8, "0"

    invoke-virtual {v8, v7}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v8

    if-nez v8, :cond_1

    const-string v8, "1"

    invoke-virtual {v8, v7}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v8

    if-eqz v8, :cond_3

    :cond_1
    if-eqz v5, :cond_3

    if-eq v5, v4, :cond_3

    invoke-interface {v0, v7}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :cond_3
    :goto_1
    add-int/lit8 v3, v3, 0x1

    goto :goto_0

    :cond_4
    :goto_2
    new-array p1, v2, [Ljava/lang/String;

    invoke-interface {v0, p1}, Ljava/util/List;->toArray([Ljava/lang/Object;)[Ljava/lang/Object;

    move-result-object p1

    check-cast p1, [Ljava/lang/String;
    :try_end_0
    .catch Ljava/lang/ArrayIndexOutOfBoundsException; {:try_start_0 .. :try_end_0} :catch_0

    return-object p1

    :catch_0
    move-exception p1

    throw p1
.end method
"""
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "smali_classes2/android/hardware/camera2/CameraManager$CameraManagerGlobal.smali"
            p.parent.mkdir(parents=True)
            p.write_text(smali, encoding="utf-8")
            self.assertEqual(a15_cam.patch_camera_manager(td), "smali_classes2")
            out = p.read_text(encoding="utf-8")
            self.assertIn("OneOSCameraA15Bridge;->wrap(", out)
            self.assertIn('const-string v3, "com.android.systemui"', out)
            self.assertIn('const-string v2, "vendor.camera.aux.packagelist"', out)
            self.assertIn("invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z\n\n    move-result v1", out)
            self.assertIn("if-nez v1, :cond_1", out)
            self.assertNotIn("if-ne v3, v4, :cond_0", out)
            self.assertIn("const/4 v4, 0x2", out)
            # Idempotent on second run.
            self.assertIsNone(a15_cam.patch_camera_manager(td))

    def test_displayconfig_product_etc_bind_farm_and_rollback(self):
        script = (Path(ASSETS) / "guest_prepare.sh").read_text(encoding="utf-8")
        start = script.index("ddc_bind_farm_petc() {")
        end = script.index("ddc_bind_farm_petc; }; then", start)
        fn_src = script[start:end]

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            stage = root / "stage"
            petc = root / "rootfs/system/product/etc"
            dov = stage / "product_etc_ov"
            (dov / "up/displayconfig").mkdir(parents=True)
            (dov / "up/displayconfig/display_port_130.xml").write_text(
                "<displayConfiguration><proxSensor/></displayConfiguration>\n",
                encoding="utf-8",
            )
            (petc / "permissions").mkdir(parents=True)
            (petc / "permissions/a.xml").write_text("<permissions/>\n", encoding="utf-8")
            (petc / "build.prop").write_text("ro.product=test\n", encoding="utf-8")
            os.symlink("permissions", petc / "link_dir")

            log = root / "bb.log"
            mock_bb = root / "mock_bb.sh"
            mock_bb.write_text(
                f"""#!/bin/sh
echo "$*" >> "{log}"
if [ "$1" = mount ] && [ "$2" = --bind ]; then
    if [ -n "$FAIL_BIND" ] && [ "$4" = "$FAIL_BIND" ]; then
        exit 1
    fi
    if [ "$3" = "{petc}" ]; then
        cp -a "$3/." "$4/"
    fi
elif [ "$1" = umount ]; then
    t="$2"
    [ "$t" = "-l" ] && t="$3"
    if [ "$t" = "{stage}/product_etc_orig" ]; then
        rm -rf "$t"/*
    fi
fi
exit 0
""",
                encoding="utf-8",
            )
            mock_bb.chmod(0o755)

            harness = f"""set -u
STAGE="{stage}"
PETC="{petc}"
DOV="{dov}"
BB="{mock_bb}"
{fn_src}
ddc_bind_farm_petc
"""
            res = subprocess.run(["sh", "-c", harness], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)
            calls = log.read_text(encoding="utf-8").splitlines()
            self.assertIn(f"mount --bind {petc} {stage}/product_etc_orig", calls)
            self.assertIn(f"mount --bind {stage}/product_etc_farm {petc}", calls)
            self.assertIn(f"mount --bind {stage}/product_etc_orig/permissions {petc}/permissions", calls)
            self.assertIn(f"mount --bind {stage}/product_etc_orig/build.prop {petc}/build.prop", calls)
            self.assertNotIn(f"mount --bind {stage}/product_etc_orig/link_dir {petc}/link_dir", calls)
            self.assertIn(f"mount --bind {stage}/product_etc_ddc {petc}/displayconfig", calls)
            self.assertIn(f"mount -o remount,bind,ro {petc}/displayconfig", calls)
            self.assertIn(f"mount -o remount,bind,ro {petc}", calls)
            self.assertIn(f"umount {stage}/product_etc_orig", calls)
            self.assertIn(f"umount {dov}", calls)
            self.assertEqual(os.readlink(stage / "product_etc_farm/link_dir"), "permissions")
            self.assertTrue((stage / "product_etc_ddc/display_port_130.xml").is_file())
            self.assertFalse((stage / "product_etc_orig").exists())

            # Rollback path: fail mid-loop on build.prop bind.
            log.write_text("", encoding="utf-8")
            env = dict(os.environ, FAIL_BIND=f"{petc}/build.prop")
            res2 = subprocess.run(["sh", "-c", harness], capture_output=True, text=True, env=env)
            self.assertNotEqual(res2.returncode, 0)
            rb_calls = log.read_text(encoding="utf-8").splitlines()
            self.assertIn(f"umount {petc}/permissions", rb_calls)
            self.assertIn(f"umount {petc}", rb_calls)
            self.assertIn(f"umount {stage}/product_etc_orig", rb_calls)
            self.assertFalse((stage / "product_etc_farm").exists())
            self.assertFalse((stage / "product_etc_ddc").exists())
            self.assertFalse((stage / "product_etc_orig").exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
