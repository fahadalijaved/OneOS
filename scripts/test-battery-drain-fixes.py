#!/usr/bin/env python3
"""Verify OneOS battery drain fixes (btaudio watch, CfmsStub/EdmStub, lhbm keeper, logcat watchers, UrccBridge)."""
from pathlib import Path
import glob
import os
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'switcher/assets'
PATCHES = ROOT / 'switcher/patches'

ONEOS_SWITCH = (ASSETS / 'oneos_switch.sh').read_text(encoding='utf-8')
GUEST_START = (ASSETS / 'guest_start.sh').read_text(encoding='utf-8')
EDM_DEX = ASSETS / 'OneOSEdmStub.dex'


def find_sh():
    found = shutil.which('sh')
    if found:
        return found
    for cand in (r'C:\Program Files\Git\bin\sh.exe', r'C:\Program Files\Git\usr\bin\sh.exe'):
        if os.path.isfile(cand):
            return cand
    return None


def find_android_jar():
    sdk = os.environ.get('ANDROID_HOME') or '/opt/android-sdk'
    jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
    if not jars:
        raise unittest.SkipTest(f'no android.jar under {sdk}')
    return jars[-1]


def slice_block(text, start, end):
    assert start in text, f'missing start anchor: {start!r}'
    after = text.split(start, 1)[1]
    assert end in after, f'missing end anchor: {end!r}'
    return start + after.split(end, 1)[0]


def to_posix_path(p):
    return str(p).replace('\\', '/')


class BatteryDrainFixesTest(unittest.TestCase):
    def test_dex_contains_new_symbols(self):
        dex = EDM_DEX.read_bytes()
        for sym in (
            b'computeRecheckDelayMs',
            b'isWatchedChargingKey',
            b'isScreenRecordingVirtualDisplay',
            b'readPowerSaveFlagFile',
            b'/data/oneos_power_save',
            b'/data/oneos_charge_events.fifo',
            b'/data/oneos_charge_watch.ready',
        ):
            self.assertIn(sym, dex, f'missing {sym!r} in OneOSEdmStub.dex')
        urcc_src = (PATCHES / 'OneOSUrccBridge.java').read_text(encoding='utf-8')
        self.assertNotIn('IPowerManager', urcc_src, 'host-namespace OneOSUrccBridge must not call IPowerManager directly')

    def test_java_helpers_and_binder_local_interface(self):
        javac = shutil.which('javac')
        java = shutil.which('java')
        if not javac or not java:
            self.skipTest('javac/java not on PATH')
        aj = find_android_jar()

        binder_shadow = r'''
package android.os;
import java.io.FileDescriptor;
public class Binder implements IBinder {
    public static final int FIRST_CALL_TRANSACTION = 0x00000001;
    public static final int LAST_CALL_TRANSACTION = 0x00ffffff;
    public static final int INTERFACE_TRANSACTION = ('_'<<24)|('N'<<16)|('T'<<8)|'F';
    private IInterface mOwner;
    private String mDescriptor;
    public void attachInterface(IInterface owner, String descriptor) {
        mOwner = owner;
        mDescriptor = descriptor;
    }
    public String getInterfaceDescriptor() { return mDescriptor; }
    public IInterface queryLocalInterface(String descriptor) {
        if (mDescriptor != null && mDescriptor.equals(descriptor)) return mOwner;
        return null;
    }
    public boolean pingBinder() { return true; }
    public boolean isBinderAlive() { return true; }
    public void dump(FileDescriptor fd, String[] args) {}
    public void dumpAsync(FileDescriptor fd, String[] args) {}
    public boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        return onTransact(code, data, reply, flags);
    }
    public void linkToDeath(DeathRecipient recipient, int flags) {}
    public boolean unlinkToDeath(DeathRecipient recipient, int flags) { return true; }
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        return false;
    }
}
'''
        harness = r'''
import android.os.Binder;
import android.os.IInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class TestBatteryFixes {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        // 1. OneOSCfmsStub attaches a non-null local IInterface so allowBlocking() stops warning.
        String desc = OneOSCfmsStub.DESC_PERF;
        Binder b = OneOSCfmsStub.createBinder(desc);
        check(desc.equals(b.getInterfaceDescriptor()), "descriptor mismatch");
        IInterface local = b.queryLocalInterface(desc);
        check(local != null, "queryLocalInterface must be non-null");
        check(local.asBinder() == b, "asBinder must return the stub binder");

        // 2. OneOSEdmStub recheck delay backoff.
        check(OneOSEdmStub.computeRecheckDelayMs(0, true) == 2000L, "tick 0 awake");
        check(OneOSEdmStub.computeRecheckDelayMs(44, false) == 2000L, "tick 44 asleep");
        check(OneOSEdmStub.computeRecheckDelayMs(45, true) == 15000L, "tick 45 awake");
        check(OneOSEdmStub.computeRecheckDelayMs(45, false) == 60000L, "tick 45 asleep");

        // 3. OneOSEdmStub charging settings key matcher.
        check(OneOSEdmStub.isWatchedChargingKey("wireless_reverse_charging_state"), "reverse state");
        check(OneOSEdmStub.isWatchedChargingKey("wireless_reverse_battery_level_threshold"), "reverse thresh");
        check(OneOSEdmStub.isWatchedChargingKey("bypass_charge_state"), "bypass state");
        check(OneOSEdmStub.isWatchedChargingKey("bypass_charge_value"), "bypass val");
        check(OneOSEdmStub.isWatchedChargingKey("low_power_charging_state"), "quiet state");
        check(OneOSEdmStub.isWatchedChargingKey("slient_mode_type_state"), "quiet mode");
        check(OneOSEdmStub.isWatchedChargingKey("Setting_SetTimeBeginHour"), "quiet time");
        check(!OneOSEdmStub.isWatchedChargingKey(null), "null key");
        check(!OneOSEdmStub.isWatchedChargingKey("screen_brightness"), "unrelated key");
        check(!OneOSEdmStub.isWatchedChargingKey("low_power"), "low_power unrelated");

        // 4. OneOSUrccBridge virtual display filter excludes scrcpy/shell only.
        check(!OneOSUrccBridge.isScreenRecordingVirtualDisplay(1, "ScreenRecorder", "com.oplus.screenrecorder"), "non-virtual");
        check(!OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "scrcpy", "com.android.shell"), "scrcpy");
        check(!OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "Scrcpy-display", "other.pkg"), "Scrcpy prefix");
        check(!OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "mirror", "com.android.shell"), "shell owner");
        check(!OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "mirror", "com.genymobile.scrcpy"), "scrcpy owner");
        check(OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "ScreenRecorder", "com.oplus.screenrecorder"), "oplus recorder");
        check(OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, "cast", "com.android.systemui"), "systemui virtual");
        check(OneOSUrccBridge.isScreenRecordingVirtualDisplay(5, null, null), "null metadata still counts");

        // 5. Safe guest->host power-save flag file bridge.
        check(!OneOSUrccBridge.readPowerSaveFlagFile(null), "null flag file");
        File tmpDir = Files.createTempDirectory("oneos_ps_test").toFile();
        File flag = new File(tmpDir, "oneos_power_save");
        File flagTmp = new File(tmpDir, "oneos_power_save.tmp");
        try {
            check(!OneOSUrccBridge.readPowerSaveFlagFile(flag), "missing flag file");
            check(OneOSEdmStub.writePowerSaveFlagTo(flag, true), "write true");
            check(!flagTmp.exists(), "no .tmp after write true");
            check(OneOSUrccBridge.readPowerSaveFlagFile(flag), "read true");
            // Windows File.renameTo() does not overwrite an existing file; Android POSIX rename(2) does.
            if (File.separatorChar == '\\') flag.delete();
            check(OneOSEdmStub.writePowerSaveFlagTo(flag, false), "write false");
            check(!flagTmp.exists(), "no .tmp after write false");
            check(!OneOSUrccBridge.readPowerSaveFlagFile(flag), "read false");
            try (FileOutputStream fos = new FileOutputStream(flag)) {
                fos.write("garbage\n".getBytes(StandardCharsets.UTF_8));
            }
            check(!OneOSUrccBridge.readPowerSaveFlagFile(flag), "garbage flag file");
        } finally {
            flagTmp.delete();
            flag.delete();
            tmpDir.delete();
        }

        System.out.println("BATTERY_FIX_JAVA_OK");
    }
}
'''
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            bdir = d / 'shadow/android/os'
            bdir.mkdir(parents=True)
            (bdir / 'Binder.java').write_text(binder_shadow, encoding='utf-8')
            bcls = d / 'bcls'
            bcls.mkdir()
            subprocess.run(
                [javac, '-nowarn', '--release', '17', '-cp', aj, '-d', str(bcls), str(bdir / 'Binder.java')],
                check=True, capture_output=True, text=True,
            )
            hp = d / 'TestBatteryFixes.java'
            hp.write_text(harness, encoding='utf-8')
            srcs = [
                str(PATCHES / 'OneOSEdmStub.java'),
                str(PATCHES / 'OneOSCfmsStub.java'),
                str(PATCHES / 'OneOSCameraWorker.java'),
                str(PATCHES / 'OneOSSoundFx.java'),
                str(PATCHES / 'OneOSScreenWatch.java'),
                str(PATCHES / 'OneOSAudioParam.java'),
                str(PATCHES / 'OneOSNtColor.java'),
                str(PATCHES / 'OneOSUrccBridge.java'),
                str(PATCHES / 'OneOSAppFeatureSeed.java'),
                str(PATCHES / 'OneOSWifiQrWatch.java'),
                str(PATCHES / 'OneOSAppDataWatch.java'),
                str(PATCHES / 'OneOSTspOpt.java'),
                str(hp),
            ]
            cdir = d / 'cls'
            cdir.mkdir()
            subprocess.run(
                [javac, '-nowarn', '--release', '17', '-cp', aj, '-d', str(cdir)] + srcs,
                check=True, capture_output=True, text=True,
            )
            sep = os.pathsep
            res = subprocess.run(
                [java, '-cp', f'{bcls}{sep}{cdir}{sep}{aj}', 'TestBatteryFixes'],
                check=True, capture_output=True, text=True,
            )
            self.assertIn('BATTERY_FIX_JAVA_OK', res.stdout)

    def test_shell_syntax(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        for name in ('oneos_switch.sh', 'guest_start.sh'):
            res = subprocess.run([sh, '-n', str(ASSETS / name)], capture_output=True, text=True)
            self.assertEqual(0, res.returncode, f'{name} syntax failed: {res.stderr}')

    def test_btaudio_watch_flag_enabled_by_default(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        blk = slice_block(
            ONEOS_SWITCH,
            '            BT_WATCH=""\n',
            '\n            (umask 027; $BB nohup "$STAGE/oneos_btaudio" $BT_WATCH',
        )
        res_def = subprocess.run([sh, '-ec', f'{blk}\necho "W=$BT_WATCH"'], capture_output=True, text=True, check=True)
        self.assertEqual('W=--watch-replacements', res_def.stdout.strip())
        res_off = subprocess.run(
            [sh, '-ec', f'ONEOS_GUEST_BT_AUDIO_WATCH=0\n{blk}\necho "W=$BT_WATCH"'],
            capture_output=True, text=True, check=True,
        )
        self.assertEqual('W=', res_off.stdout.strip())

    def test_lhbm_keeper_dark_skip_and_no_idle_pidof(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        raw = slice_block(
            ONEOS_SWITCH,
            '    : oneos_lhbm_keeper\n',
            '\n    " </dev/null >/dev/null 2>&1 &',
        )
        # Unescape the double-quoted sh -c "..." body just like the host shell does.
        body = raw.replace('\\"', '"').replace('\\$', '$')
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            rp = to_posix_path(r)
            (r / 'data/system').mkdir(parents=True)
            (r / 'guest_mntns').write_text('mnt\n', newline='\n')
            (r / 'lhbm').write_text('0\n', newline='\n')
            (r / 'bl').write_text('0\n', newline='\n')
            (r / 'reads.log').write_text('', newline='\n')
            (r / 'sleeps.log').write_text('', newline='\n')
            (r / 'pidof.log').write_text('', newline='\n')
            (r / 'data/system/oneos_lhbm_state').write_text('', newline='\n')
            script = body.replace('$STAGE', rp).replace(
                'H=/sys/class/lcd/panel/local_hbm', f'H={rp}/lhbm'
            ).replace(
                'echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null', ':'
            )
            # Replace BL discovery and instrument reads/sleeps/pidof.
            bl_old = (
                '    for b in /sys/class/backlight/panel0-backlight/brightness '
                '/sys/class/backlight/panel/brightness /sys/class/backlight/panel0/brightness; do\n'
                '        [ -r "$b" ] && { BL="$b"; break; }\n'
                '    done'
            )
            script = script.replace(bl_old, f'    BL="{rp}/bl"')
            script = script.replace('read -r v < $H 2>/dev/null', f'{{ echo R >> "{rp}/reads.log"; read -r v < $H 2>/dev/null; }}')
            prelude = f'''
ITER=0
pidof() {{ echo P >> "{rp}/pidof.log"; echo 12345; }}
sleep() {{
    echo "$1" >> "{rp}/sleeps.log"
    ITER=$((ITER + 1))
    if [ $ITER -ge 4 ]; then : > "{rp}/data/oneos_rec_stop"; fi
}}
'''
            subprocess.run([sh, '-ec', prelude + script], check=True, capture_output=True, text=True)
            # Pass 1: bl=0, local_hbm=0 -> sets was_dark=1, sleeps 15. Passes 2-4: skipped reading local_hbm, sleeps 15.
            self.assertEqual(['R'], (r / 'reads.log').read_text().splitlines())
            self.assertEqual(['15', '15', '15', '15'], (r / 'sleeps.log').read_text().splitlines())
            self.assertEqual('', (r / 'pidof.log').read_text())

            # Armed (1) with mismatched state -> checks pidof, sleeps 2, resets local_hbm to 0 on pass 2.
            (r / 'data/oneos_rec_stop').unlink()
            (r / 'lhbm').write_text('1\n', newline='\n')
            (r / 'bl').write_text('100\n', newline='\n')
            (r / 'reads.log').write_text('', newline='\n')
            (r / 'sleeps.log').write_text('', newline='\n')
            (r / 'pidof.log').write_text('', newline='\n')
            subprocess.run([sh, '-ec', prelude + script], check=True, capture_output=True, text=True)
            self.assertEqual('0', (r / 'lhbm').read_text().strip())
            self.assertGreaterEqual(len((r / 'pidof.log').read_text().splitlines()), 1)
            self.assertEqual('2', (r / 'sleeps.log').read_text().splitlines()[0])

    def test_a2dp_and_stereo_ahal_pid_single_vs_multi_or_zero(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        # Verify the entire $BB sh -c '...' oneos_a2dp_watch block passes to sh -c intact
        # with zero nested single-quote breakout, and that the inner script passes sh -n.
        watch_blk = slice_block(
            GUEST_START,
            "        $BB sh -c 'bb=$1;",
            " >> /data/oneos_a2dp.log 2>&1 &",
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            cap = r / 'inner.sh'
            rp = to_posix_path(cap)
            mock_bb = (
                'BB_capture() {\n'
                '  [ "$1" = sh ] && [ "$2" = -c ] || return 1\n'
                f'  printf "%s" "$3" > "{rp}"\n'
                '}\n'
                'BB=BB_capture\n_a2dp_sam=1\n_a2dp_aidl=1\n_a2dp_sw=1\n_a2dp_mtk_aidl=0\n'
                + watch_blk.replace('$BB sh -c', 'BB_capture sh -c')
                + '\n'
            )
            subprocess.run([sh, '-ec', mock_bb], check=True, capture_output=True, text=True)
            inner = cap.read_text(encoding='utf-8')
            self.assertIn('exynos_mod_param()', inner)
            self.assertIn('ahal_pid()', inner)
            self.assertIn('run_watch()', inner)
            subprocess.run([sh, '-n', rp], check=True, capture_output=True, text=True)
        a2dp_fn = slice_block(
            GUEST_START,
            '\n            ahal_pid() {\n',
            '\n            run_watch() {',
        )
        stereo_fn = slice_block(
            GUEST_START,
            '\n        ahal_pid() {\n',
            '\n        run_stereo_watch() {',
        )
        for label, fn_raw, bb_var in (('a2dp', a2dp_fn, 'bb'), ('stereo', stereo_fn, 'BB')):
            for ps_out, expected in (
                ('PID ARGS\n9927 /vendor/bin/hw/android.hardware.audio.service\n', '9927'),
                ('PID ARGS\n9927 /vendor/bin/hw/android.hardware.audio.service\n1234 /vendor/bin/hw/vendor.samsung.hardware.audio.effect\n', '9927'),
                ('PID ARGS\n9927 /vendor/bin/hw/android.hardware.audio.service\n9928 /vendor/bin/hw/vendor.samsung.hardware.audio.service\n', ''),
                ('PID ARGS\n100 /system/bin/system_server\n', ''),
            ):
                with self.subTest(watcher=label, expected=expected):
                    harness = (
                        f'{bb_var}=$(command -v awk >/dev/null && echo "" || echo "")\n'
                        f'ps() {{ printf "%s" {subprocess.list2cmdline([ps_out])}; }}\n'
                        + fn_raw.replace(f'${bb_var} awk', 'awk')
                        + '\nahal_pid || true\n'
                    )
                    res = subprocess.run([sh, '-ec', harness], check=True, capture_output=True, text=True)
                    self.assertEqual(expected, res.stdout.strip())

    def test_charging_bridge_fifo_and_logcat_fallback(self):
        sh = find_sh()
        if not sh:
            self.skipTest('sh not available')
        self.assertIn('EV_FIFO=/data/oneos_charge_events.fifo', GUEST_START)
        self.assertIn('CW_READY=/data/oneos_charge_watch.ready', GUEST_START)
        self.assertIn('\nwhile :; do\n    last_on_ts=0', GUEST_START)
        self.assertIn('rm -f /data/oneos_charge_events.fifo /data/oneos_charge_watch.ready', GUEST_START)
        # Verify fallback runs logcat when CW_READY is absent.
        ch_blk = slice_block(
            GUEST_START,
            'handle_line() {\n',
            '\nCHGBR',
        )
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            rp = to_posix_path(r)
            events = r / 'events.log'
            events.write_text('')
            local = (
                ch_blk.replace('/data/oneos_charge_events.fifo', f'{rp}/ev.fifo')
                .replace('/data/oneos_charge_watch.ready', f'{rp}/cw.ready')
                .replace('first_cw_wait=1', 'first_cw_wait=0')
                .replace('sleep 2\ndone', 'exit 0\ndone')
            )
            harness = f'''
WLS_HW=0; RW_EN=0; CB_EN=1
log() {{ :; }}
sync_bypass() {{ echo "BYPASS" >> "{rp}/events.log"; }}
sync_quiet() {{ echo "QUIET" >> "{rp}/events.log"; }}
logcat() {{ echo "bypass_charge_state"; echo "low_power_charging_state"; }}
mkfifo() {{ return 1; }}
{local}
'''
            subprocess.run([sh, '-ec', harness], check=True, capture_output=True, text=True)
            self.assertEqual(['BYPASS', 'QUIET'], events.read_text().splitlines())

    def test_heytap_wakeup_bloat_trim_and_coloros_quiet_logs(self):
        # Verify mcs and pictorial are in ONEOS_GUEST_TRIM_OPLUS_BLOAT (default on), while htms/cloud/accessory stay opt-in.
        bloat_blk = slice_block(
            ONEOS_SWITCH,
            'if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_TRIM_OPLUS_BLOAT:-1}\\" = 1 ]; then',
            '\n            if [ $GUEST_OPLUS = 1 ] && [ \\"${ONEOS_GUEST_TRIM_HEYTAP:-0}\\" = 1 ]; then',
        )
        self.assertIn('com.heytap.mcs', bloat_blk)
        self.assertIn('com.heytap.pictorial', bloat_blk)
        self.assertNotIn('com.heytap.colorfulengine', bloat_blk)
        for keep_opt_in in ('com.heytap.htms', 'com.heytap.cloud', 'com.heytap.accessory'):
            self.assertNotIn(keep_opt_in, bloat_blk)

        # Verify guest_props.sh ColorOS quiet logs block respects $HOST and ONEOS_GUEST_COLOROS_QUIET_LOGS=0.
        props_txt = (ASSETS / 'guest_props.sh').read_text(encoding='utf-8')
        qblk = slice_block(
            props_txt,
            '    # ColorOS logd spam suppression:',
            '\n    # HyperOS\'s libhwui encodes JPEG',
        )
        for expected in (
            'OplusWifiHalService:S',
            'MSP-LOG-SDK-:S',
            'MSP-LOG-SDK-RateLimitManager:S',
            'display:W',
            'incidentd:W',
            'SystemUi--Keyguard:W',
        ):
            self.assertIn(expected, qblk)

        sh = find_sh()
        if not sh:
            return
        with tempfile.TemporaryDirectory() as td:
            r = Path(td)
            rp = to_posix_path(r)
            (r / 'rootfs/system/framework').mkdir(parents=True)
            (r / 'rootfs/system/framework/oplus-services.jar').write_text('jar')
            host = r / 'host'
            new = r / 'new'
            host.write_text('log.tag.display\n')
            new.write_text('log.tag.OplusWifiHalService=V\n')
            env = {**os.environ}
            env.pop('ONEOS_GUEST_COLOROS_QUIET_LOGS', None)
            subprocess.run(
                [sh, '-ec', f'ROOTFS="{rp}/rootfs"\nHOST="{rp}/host"\nNEW="{rp}/new"\n{qblk}\n'],
                env=env, check=True, capture_output=True, text=True,
            )
            out = new.read_text().splitlines()
            self.assertIn('log.tag.OplusWifiHalService=S', out)
            self.assertNotIn('log.tag.OplusWifiHalService=V', out)
            self.assertIn('log.tag.MSP-LOG-SDK-=S', out)
            self.assertIn('log.tag.MSP-LOG-SDK-RateLimitManager=S', out)
            self.assertIn('log.tag.SystemUi--Keyguard=W', out)
            self.assertFalse(any(ln.startswith('log.tag.display=') for ln in out), out)

            new.write_text('')
            env['ONEOS_GUEST_COLOROS_QUIET_LOGS'] = '0'
            subprocess.run(
                [sh, '-ec', f'ROOTFS="{rp}/rootfs"\nHOST="{rp}/host"\nNEW="{rp}/new"\n{qblk}\n'],
                env=env, check=True, capture_output=True, text=True,
            )
            self.assertEqual('', new.read_text())


if __name__ == '__main__':
    unittest.main()
