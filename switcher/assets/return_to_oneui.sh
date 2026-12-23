#!/system/bin/sh
# Return to One UI / Safe State Restoration
# If launched by a guest/host app su still in untrusted_app/priv_app while kernel
# SELinux is Permissive (and init's cached /sys/fs/selinux/status still enforces
# property_service), transition to u:r:shell:s0 so init allows ctl.start/ctl.stop.
if [ "${ONEOS_CTX_REEXEC:-0}" != 1 ] && [ "$(cat /sys/fs/selinux/enforce 2>/dev/null)" = 0 ]; then
    case "$(id -Z 2>/dev/null)" in
        u:r:untrusted_app*|u:r:priv_app*)
            if command -v runcon >/dev/null 2>&1; then
                ONEOS_CTX_REEXEC=1 exec runcon u:r:shell:s0 /system/bin/sh "$0" "$@"
            fi
            ;;
    esac
fi

# Every unmount here goes through umnt, never Android's own umount (toybox).
# After unmounting, toybox umount also sends LOOP_CLR_FD to the mount's source
# device unless given -D. For the stage's binds of One UI's /data APEXes (com.
# android.uwb, wifi@<ver>, nfcservices, ...) that device is One UI's dm-verity
# device; dm passes the ioctl down to its loop, which then stops serving reads
# while the APEX stays mounted. That was every failed in-place return: SIGBUS in
# NfcNciApex.apk and framework-ranging.jar, WifiService NPE, RescueParty, and
# "EXT4-fs (device dm-66): panic forced after error" when the next program read
# a module directory (attempts 9-13 and the scratch tests of 2026-10-21; runs
# 28/29 died inside the return). busybox umount detaches a loop only with -d.
# guest_prepare.sh and guest_start.sh only ever use busybox, which is why the
# setup checks always read clean. The reboot return had the same risk before
# restore-persist ran.
BB=""
for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$c" ] && { BB=$c; break; }
done
umnt() {
    if [ -n "$BB" ]; then "$BB" umount "$@" 2>/dev/null; else umount -D "$@" 2>/dev/null; fi
}
S=/data/local/tmp/oneos
# What the in-place return compares against (taken by oneos_switch.sh with
# "return_to_oneui.sh baseline" while One UI still runs, before any change but
# the persist snapshot).
BASE=$S/inplace_base

# One UI's block-backed /apex mounts ("maj:min mount point"), from init's table:
# the modules' own mount points, /apex/<module> and /apex/<module>@<version>. A
# file a root tool binds deeper inside a module is not One UI's APEX: LSPosed
# binds its dex2oat wrapper from /data over /apex/com.android.art/bin/dex2oat64
# and dex2oat32, the session drops those binds, and counting them made every
# return on an LSPosed phone a failsafe reboot (28 reports, 0.4.36 to 0.4.51).
apex_mounts() {
    "$BB" awk '$5 ~ /^\/apex\/[^\/]+$/ && $3 !~ /^0:/ {print $3, $5}' /proc/1/mountinfo | "$BB" sort
}
# Those deeper binds ("mount point, its path on the source filesystem"), only
# logged: the ones gone at the return come back when their tool starts again.
apex_overlays() {
    "$BB" awk '$5 ~ /^\/apex\/[^\/]+\/./ {print $5, $4}' /proc/1/mountinfo | "$BB" sort
}
loop_line() {
    b=/sys/block/$1
    echo "loop $1 dev=$("$BB" cat $b/dev 2>/dev/null) file=$("$BB" cat $b/loop/backing_file 2>/dev/null) offset=$("$BB" cat $b/loop/offset 2>/dev/null) limit=$("$BB" cat $b/loop/sizelimit 2>/dev/null) size=$("$BB" cat $b/size 2>/dev/null)"
}
# Everything about those devices that a broken teardown would change: which
# device backs each module, the dm table's name, uuid and size, the loop under
# it and that loop's backing file. Sysfs only; nothing reads through a module.
apex_state() {
    apex_mounts | while read -r mm mp; do echo "mount $mp $mm"; done
    for mm in $(apex_mounts | "$BB" awk '{print $1}' | "$BB" sort -u); do
        d=$("$BB" readlink /sys/dev/block/$mm 2>/dev/null); d=${d##*/}
        [ -n "$d" ] || { echo "dev $mm missing"; continue; }
        b=/sys/block/$d
        case $d in
            dm-*)
                echo "dev $mm $d name=$("$BB" cat $b/dm/name 2>/dev/null) uuid=$("$BB" cat $b/dm/uuid 2>/dev/null) size=$("$BB" cat $b/size 2>/dev/null) ro=$("$BB" cat $b/ro 2>/dev/null) slaves=$("$BB" ls $b/slaves 2>/dev/null | "$BB" tr '\n' ,)"
                # Only loop slaves have a loop line; a partition under a dm device
                # (sda50 on the Z Fold6) is in slaves= above, and its empty loop
                # line came and went between the switch and the return: a
                # failsafe reboot for nothing (0.4.36 report 8d915c9b).
                for l in $("$BB" ls $b/slaves 2>/dev/null); do case $l in loop*) loop_line "$l" ;; esac; done ;;
            loop*) echo "dev $mm $d"; loop_line "$d" ;;
            *) echo "dev $mm $d size=$("$BB" cat $b/size 2>/dev/null)" ;;
        esac
    done | "$BB" sort -u
}
# The pid servicemanager has for a name, or nothing. Only a line that is all
# digits counts: "Can't find service: ...keystore2..." would otherwise read as 2.
svc_pid() {
    o=$(timeout 5 dumpsys --pid "$1" 2>/dev/null | head -n 1)
    case "$o" in ''|*[!0-9]*) ;; *) echo "$o" ;; esac
}
# servicemanager names the guest must never have taken from One UI. One UI's
# vold cannot be restarted (init.rc: reboot_on_failure), keystore2 is critical.
HOST_NAMES="vold android.system.vold.IVold/default android.system.keystore2.IKeystoreService/default installd android.service.gatekeeper.IGateKeeperService"

if [ "$1" = baseline ]; then
    [ -n "$BB" ] || { echo "In-place baseline: no busybox, not taken (the return will reboot)"; exit 0; }
    rm -rf "$BASE"; mkdir -p "$BASE" || exit 0
    cat /proc/sys/kernel/random/boot_id > "$BASE/boot_id" 2>/dev/null
    ( getprop > "$BASE/props" ) &
    ( getenforce > "$BASE/selinux" 2>&1 ) &
    ( apex_state > "$BASE/apex" ) &
    ( apex_overlays > "$BASE/apex_overlays" ) &
    ( ip rule show > "$BASE/iprule" 2>&1 ) &
    ( for f in /sys/fs/f2fs/*/gc_urgent; do [ -f "$f" ] && echo "$f $(cat "$f" 2>/dev/null)"; done > "$BASE/gc_urgent" ) &
    # One UI's CPU sets and core control, which init writes only at boot; a guest's
    # performance service can write them (vivo QoS: split screen, VCFA).
    ( for f in /dev/cpuset/cpus /dev/cpuset/*/cpus /sys/devices/system/cpu/cpu*/core_ctl/enable; do
        [ -f "$f" ] && echo "$f $(cat "$f" 2>/dev/null)"
    done > "$BASE/cpuset" ) &
    : > "$BASE/svcpid"
    for n in $HOST_NAMES; do ( p=$(svc_pid "$n"); echo "$n ${p:-none}" >> "$BASE/svcpid" ) & done
    ( ls -lZ /dev/watchdog* > "$BASE/watchdog" 2>&1 ) &
    # One UI's linker namespaces (a tmpfs the guest's tree binds), compared at the return.
    ( "$BB" find /linkerconfig -type f -exec "$BB" sha256sum {} + > "$BASE/linkerconfig" 2>/dev/null ) &
    wait
    # The kernel log from here on is scanned for I/O errors on these devices.
    m="oneos-baseline $(date +%s)"
    echo "$m" > /dev/kmsg 2>/dev/null && echo "$m" > "$BASE/kmsg"
    echo "In-place baseline: $(grep -c '^mount ' "$BASE/apex") One UI APEX mounts on $(grep -c '^dev ' "$BASE/apex") devices, vold pid $(awk '$1 == "vold" {print $2}' "$BASE/svcpid"), SELinux $(cat "$BASE/selinux")"
    exit 0
fi
# The return must finish even if the adb session that started it goes away.
trap '' HUP PIPE
# The session runs Permissive (oneos_switch.sh [1/6]). Run 46 found SELinux
# Enforcing again by the return (who flips it is not known yet): root's
# property writes (sys.powerctl, the persist restore), its service lookups and
# its reboot(2) were refused, so the in-place checks failed on a false "vold is
# not registered" and neither reboot happened (5 min black screen until a
# forced restart). The return runs Permissive; the in-place path sets One UI's
# own mode again at [4/4], a reboot resets it.
SE_AT_RETURN=$(getenforce 2>/dev/null)
if [ "$SE_AT_RETURN" != Permissive ]; then
    setenforce 0 2>/dev/null
    echo "SELinux was ${SE_AT_RETURN:-unreadable} at the return: Permissive again for it ($(getenforce 2>/dev/null))"
fi

# Hold the panel awake before its framework is removed, not only once Gate A
# begins. Otherwise autosuspend can blank the retained frame during teardown.
echo oneos_return > /sys/power/wake_lock 2>/dev/null
# HyperOS's whole-screen Privacy Display writes Samsung's screen_mode
# (patches/hyperos_privacy_panel.py). One UI's SurfaceFlinger writes it only on
# a change of its own state, so the guest's value would stay on One UI: One UI's
# own value from the switch (oneos_switch.sh, $S/screen_mode.host), else off.
if [ -w /sys/class/lcd/panel/screen_mode ]; then
    PD_HOST=$(head -c 16 "$S/screen_mode.host" 2>/dev/null | tr -dc '0-9 ')
    case "$PD_HOST" in [01]\ [0-9]) ;; *) PD_HOST="0 0" ;; esac
    if [ "$(cat /sys/class/lcd/panel/screen_mode 2>/dev/null)" != "$PD_HOST" ]; then
        echo "$PD_HOST" > /sys/class/lcd/panel/screen_mode 2>/dev/null &&
            echo "Privacy display: screen_mode back to One UI's \"$PD_HOST\""
    fi
fi
if [ -f "$S/boot_status.sh" ]; then
    . "$S/boot_status.sh"
    oneos_boot_begin return
    oneos_boot_wait_ready 5 || echo "Return splash: live renderer not ready after 5 s"
    # system_server / zygote teardown can blank the outgoing display. Retain
    # the posted return frame while ColorOS still owns a working display.
    oneos_boot_hold_display
fi

# The call keepers' logs (guest_start.sh: call_audio.log, audio_keeper.log;
# HyperOS: hyos_spawner.log; the double-tap keeper: dt2w.log)
# next to the session's logcat capture (oneos_switch.sh), first, before anything
# is stopped and on both return paths. Run 44: both calls came after diag_90 and
# the reboot return leaves no diag_final, so the per-call keeper lines were in
# no capture. Regular files only, a copy (the stage keeps its own); nothing here
# can fail the return.
LOGS=/data/local/tmp/oneos_logs
if [ -d "$LOGS" ] && [ ! -L "$LOGS" ]; then
    for f in call_audio.log audio_keeper.log oneos_a2dp.log hyos_spawner.log dt2w.log oneos_reverse_wireless.log oneos_guest_adbd.log; do
        [ -f "$S/data/$f" ] && [ ! -L "$S/data/$f" ] || continue
        rm -f "$LOGS/$f" 2>/dev/null
        cp "$S/data/$f" "$LOGS/$f" 2>/dev/null
    done
fi

# Bluetooth and audio as the guest has them at the end, also before anything
# is stopped (run 44: the earbuds connected minutes after diag_90 and a reboot
# return writes no diag_final, so no capture showed the bonds, the A2DP codec
# and offload state, HFP and SCO, or which audio module had the A2DP device).
# The guest's own dumpsys, run in the mount namespace of its surfaceflinger
# (or system_server) and only when that process is the guest's: read only, the
# dumps side by side and 8 s at most each, so a hung guest holds the return up
# 8 s at most and nothing here can fail it (whatever still runs is in the
# guest's namespace and killed with it below). Lines that are only base64 (a
# Bluetooth snoop summary can hold link keys) are left out. $S/diag_return:
# oneos_switch.sh clears it at the switch; the app's log collection and
# pull-run-logs.sh take $S/diag_*.
DR=$S/diag_return
GNS=$(cat "$S/guest_mntns" 2>/dev/null)
GRD=$(cat "$S/guest_rootdev" 2>/dev/null)
[ "$GRD" = "$(stat -L -c %d /proc/1/root/ 2>/dev/null)" ] && GRD=""
gp=""
for p in $(pidof surfaceflinger 2>/dev/null) $(pidof system_server 2>/dev/null); do
    if [ -n "$GNS" ] && [ "$(readlink "/proc/$p/ns/mnt" 2>/dev/null)" = "$GNS" ]; then gp=$p; break; fi
    if [ -n "$GRD" ] && [ "$(stat -L -c %d "/proc/$p/root/" 2>/dev/null)" = "$GRD" ]; then gp=$p; break; fi
done
# 0.5.59 (owner: if the screen timed out, the OneOS return screen stayed hidden until One UI was unlocked): a
# screen that is off when the return starts is woken through the guest while its framework still runs, so the
# return splash shows from here on (the wakelock above keeps it on through the teardown).
if [ -n "$gp" ] && [ -n "$BB" ]; then
    lit=0
    for b in /sys/class/backlight/*/brightness; do v=$(cat "$b" 2>/dev/null); case "$v" in ''|0|*[!0-9]*) ;; *) lit=1 ;; esac; done
    if [ $lit = 0 ]; then
        timeout 5 "$BB" nsenter -t "$gp" -m /system/bin/sh /data/oneos_genv.sh /system/bin/input keyevent 224 >/dev/null 2>&1
        echo "Return: the screen was off; woken through the guest for the return splash"
    fi
fi
if [ -n "$BB" ] && [ -n "$gp" ] && [ ! -L "$DR" ] && rm -rf "$DR" 2>/dev/null && mkdir -p "$DR" 2>/dev/null; then
    gd() { timeout 8 "$BB" nsenter -t "$gp" -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys "$@" 2>&1; }
    gd bluetooth_manager | "$BB" awk 'length($0) >= 60 && $0 ~ /^[A-Za-z0-9+\/=]+$/ { n++; next } { print } END { if (n) print "(" n " base64 lines left out)" }' > "$DR/bluetooth_manager.txt" 2>&1 &
    p1=$!
    gd media.audio_policy > "$DR/dumpsys_media.audio_policy.txt" 2>&1 &
    p2=$!
    gd audio > "$DR/dumpsys_audio.txt" 2>&1 &
    p3=$!
    # Location at the end too (S23 Ultra report 3c47928a: the user tried
    # location after diag_90, in the part of the logcat the report no longer
    # had): the providers' allowed state, every app's GPS and network requests
    # and fixes over the session, and its event log. Only on a return with the
    # guest's system_server still up (not after a hard reset, 4da6af47, or a
    # dead guest, 16e735f2).
    gd location > "$DR/location.txt" 2>&1 &
    p4=$!
    # Double tap to wake (Pixel on the Z Fold8 Ultra, 0.4.59 test: none). The
    # guest's input devices (a touchscreen InputReader disables while its
    # display is off) and what the touch ICs themselves logged in low-power
    # mode over the session (their LP dump: the double taps they saw, if any).
    gd input > "$DR/input.txt" 2>&1 &
    p5=$!
    # Hinge (same test: the inner screen came on only fully open, One UI's at
    # half open): the guest's fold state and the hinge angles its sensor
    # service last delivered (its recent-events list).
    gd device_state > "$DR/device_state.txt" 2>&1 &
    p6=$!
    gd sensorservice | "$BB" grep -i -A 12 'hinge' > "$DR/sensor_hinge.txt" 2>&1 &
    p7=$!
    # Screen timeout (0.5.57, A26 Nothing OS/LineageOS: the picker could lower it once, then not change it; two
    # reports had nothing after the taps): the settings history's screen_off_timeout writes (value, package,
    # time) and the power service's timeout state. Only those lines: the full settings dump holds personal values.
    { gd settings | "$BB" grep -iE 'screen_off_timeout|adaptive_sleep'
      echo "== power"
      gd power | "$BB" grep -E 'mScreenOffTimeoutSetting|MaximumScreenOffTimeout|mAttentive|mSleepTimeout|Screen off timeout|mUserActivityTimeoutOverride|mIsSettingEnabled|mMaxExtensionMillis|BatterySaverEnabled|Battery Saver is currently'
    } > "$DR/screen_timeout.txt" 2>&1 &
    p8=$!
    for t in /sys/class/sec/tsp*; do
        [ -r "$t/get_lp_dump" ] || continue
        echo "== $t (support_feature $(cat "$t/support_feature" 2>/dev/null))"
        timeout 3 cat "$t/get_lp_dump" 2>&1
    done > "$DR/tsp_lp_dump.txt" 2>&1
    { for k in bluetooth.sco.managed_by_audio persist.bluetooth.a2dp_offload.disabled ro.bluetooth.a2dp_offload.supported \
               persist.bluetooth.a2dp_offload.cap persist.bluetooth.samsung.a2dp_offload.cap \
               persist.bluetooth.leaudio_offload.disabled ro.bluetooth.leaudio_offload.supported; do
          echo "$k=$(getprop "$k")"
      done
      echo "audio HAL pid: $(timeout 3 dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1)"
    } > "$DR/bt_props.txt" 2>&1
    wait $p1 $p2 $p3 $p4 $p5 $p6 $p7 $p8 2>/dev/null
    echo "$(date +%T) Guest Bluetooth, audio and location at the return (pid $gp's namespace): $(ls "$DR" 2>/dev/null | tr '\n' ' ')in $DR"
else
    why="no guest surfaceflinger or system_server"
    [ -n "$gp" ] && why="no busybox, or $DR not usable"
    echo "$(date +%T) Guest Bluetooth, audio and location at the return: not read ($why)"
fi

# servicemanager logs to the kernel log, not logcat: the guest's system_server
# died on "SELinux denied for service" while adding Oplus services (S22 Ultra
# Exynos OxygenOS 0.4.70 e01601e0, S24 Exynos ColorOS 0.4.68 fbe805b2; the same
# model ran on another phone) and no bundle said why. Its last lines, and the
# catch-all line of One UI's service_contexts that every guest-only service name
# needs even in a permissive session (docs/inplace-return.md). Read only.
if [ -n "$BB" ]; then sm=$("$BB" dmesg 2>/dev/null | "$BB" grep -E 'servicemanager|SELinux: No match' | "$BB" tail -n 6)
else sm=$(dmesg 2>/dev/null | grep -E 'servicemanager|SELinux: No match' | tail -n 6); fi
[ -n "$sm" ] && echo "$sm" | sed 's/^/servicemanager (kernel log): /'
echo "service_contexts catch-all lines in One UI's plat_service_contexts: $(grep -c '^\*' /system/etc/selinux/plat_service_contexts 2>/dev/null)"

echo "=== [1/4] $(date +%T) Terminating Container Supervision & Zygote ==="
# A screen recording (guest_start.sh) is finalised on SIGINT; SIGKILL would
# leave an unplayable segment. Nothing on the host is called screenrecord.
# The flag stops guest_start.sh's segment loop first: in run 31 it started
# segment 6 as soon as segment 5 was finalised, that one was killed with the
# guest (a 30 KB unplayable file) and its retry logged 'Failed to get display
# id' once SurfaceFlinger was gone.
touch /data/local/tmp/oneos/data/oneos_rec_stop 2>/dev/null
# Restore only limits still owned by this session before One UI resumes.
STAGE="$S" BB="$BB" /system/bin/sh "$S/fold8_coloros.sh" performance-restore || echo "Performance limits: restore failed; see performance_handover.log"
# The return-keys readers (oneos_switch.sh) live in the host namespace.
# Only kill a listed PID when it was armed this boot AND is still a
# oneos_switch.sh shell: after a reboot the pids file is stale and the ids
# are recycled (an early return before arming would otherwise signal vold/apexd
# or this script itself). oneos_switch.sh clears return_keys at its own
# preflight, so the file only ever holds this boot's readers.
KS=/data/local/tmp/oneos/return_keys
if [ "$(cat "$KS/boot" 2>/dev/null)" = "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ]; then
    for p in $(cat "$KS/pids" 2>/dev/null); do
        case "$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null)" in
            *oneos_switch.sh*) kill "$p" 2>/dev/null ;;
        esac
    done
    # A reader shell that survives this (it acts on SIGTERM only when its getevent
    # ends) is stopped by the next switch's preflight, from this same list. Never
    # pgrep here (0.4.38, F8U): with the guest's compositor and One UI's composer
    # held for the return splash, reading other processes' /proc entries blocked
    # this script after its first step and the phone needed a forced reboot.
fi
pkill -INT -x screenrecord 2>/dev/null && sleep 2
pkill -9 -f "ctl.stop zygote" 2>/dev/null || true
pkill -9 -f "kill -STOP" 2>/dev/null || true
pkill -9 -f "ui_activator" 2>/dev/null || true
pkill -9 -f "zygote_exec" 2>/dev/null || true
# Stop the adb watchdog started by oneos_switch.sh before One UI's own
# system_server comes back, so it cannot fight init over sys.usb.config.
pkill -9 -f "adb_watchdog.sh" 2>/dev/null || true
pkill -9 -f "ims_watchdog.sh" 2>/dev/null || true
oneos_boot_event "Stopping guest system_server"
pkill -9 -f "system_server" 2>/dev/null || true
pkill -9 -f org.lineageos 2>/dev/null || true
oneos_boot_event "Stopping guest zygote"
pkill -9 -x zygote64 2>/dev/null || true
kill -9 $(pidof surfaceflinger) 2>/dev/null || true
# The heat cap (oneos_switch.sh) is stopped (its loop names system_server, so
# the pkill above may have done it already) before the CPU policies get their
# full clock back, for One UI's SSRM to set its own.
pkill -9 -f "oneos_heat_cap" 2>/dev/null || true
# The ColorOS charging bridge (guest_start.sh): stopped first, then One UI's own values put back, the
# ones guest_start.sh saved before the bridge started (oneos_charge_orig: "<node> <value>"), and only
# where the session changed them. No saved file: the bridge never ran, nothing is written.
pkill -9 -f oneos_charging_bridge.sh 2>/dev/null || true
if [ -f "$S/data/oneos_charge_orig" ]; then
    while read -r node val; do
        case "$node" in
            /sys/class/power_supply/battery/wc_tx_en|/sys/class/power_supply/battery/wc_tx_stop_capacity|\
            /sys/class/power_supply/battery/pass_through|/sys/class/power_supply/battery/batt_hv_wireless_pad_ctrl) ;;
            *) continue ;;
        esac
        case "$val" in ''|*[!0-9]*) continue ;; esac
        [ -w "$node" ] && [ "$(cat "$node" 2>/dev/null)" != "$val" ] && echo "$val" > "$node" 2>/dev/null &&
            echo "Charging: $node back to One UI's $val"
    done < "$S/data/oneos_charge_orig"
    rm -f "$S/data/oneos_charge_orig"
fi
rm -f "$S/data/oneos_qc_last"
gpid=""
[ -f "$S/data/oneos_guest_adbd.pid" ] && gpid=$(cat "$S/data/oneos_guest_adbd.pid" 2>/dev/null)
rm -f "$S/data/oneos_guest_adbd.pid"
pkill -9 -f oneos_guest_adbd.sh 2>/dev/null || true
case "$gpid" in ""|*[!0-9]*) ;; *)
    # Only the guest's own adbd: a reused pid could be One UI's adbd, which also matches '/adbd'.
    if tr '\0' ' ' < "/proc/$gpid/cmdline" 2>/dev/null | grep -q '/adbd' &&
       [ "$(readlink "/proc/$gpid/ns/mnt" 2>/dev/null)" != "$(readlink /proc/1/ns/mnt 2>/dev/null)" ]; then
        kill -9 "$gpid" 2>/dev/null || true
    fi ;;
esac
if [ -f $S/heat_cap.active ]; then
    hc=""
    # Samsung's CPU ceiling vote, if the heat cap released it (power saving was
    # off): -1 again, for One UI's new SSRM to vote afresh. Restoring One UI's
    # last vote kept the phone at 2.2 of 3.5 GHz after the return until power
    # saving went on and off (0.4.34 report bdbb0509).
    CFL=/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit
    OVER=/sys/devices/system/cpu/cpufreq_limit/over_limit
    if [ -f $S/cpufreq_max_limit.released ] && [ -w $CFL ]; then
        echo -1 > $CFL 2>/dev/null
        hc=" cpufreq_max_limit=$(cat $CFL 2>/dev/null) (One UI's was $(cat $S/cpufreq_max_limit.released))"
        rm -f $S/cpufreq_max_limit.released
    fi
    if { [ -f "$S/hyper_reset" ] || [ -n "$hc" ]; } && [ -w "$OVER" ] && [ "$(cat "$OVER" 2>/dev/null)" != -1 ]; then
        ov=$(cat "$OVER" 2>/dev/null)
        echo -1 > "$OVER" 2>/dev/null
        hc="$hc over_limit=${ov}->$(cat "$OVER" 2>/dev/null)"
    fi
    for p in /sys/devices/system/cpu/cpufreq/policy*; do
        hw=$(cat "$p/cpuinfo_max_freq" 2>/dev/null)
        case "$hw" in ''|*[!0-9]*) continue ;; esac
        echo "$hw" > "$p/scaling_max_freq" 2>/dev/null
        hc="$hc ${p##*/}=$(cat "$p/scaling_max_freq" 2>/dev/null)/$hw"
    done
    rm -f $S/heat_cap.active
    echo "Heat cap: stopped, CPU policies at full clock:$hc"
fi
if [ -f "$S/policy0_scaling_min_freq.before" ] && [ ! -L "$S/policy0_scaling_min_freq.before" ]; then
    p0_min_orig=$(cat "$S/policy0_scaling_min_freq.before" 2>/dev/null)
    case "$p0_min_orig" in
        ''|*[!0-9]*) ;;
        *)
            if [ -w /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq ]; then
                echo "$p0_min_orig" > /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null &&
                    echo "Heat cap: restored policy0 scaling_min_freq=$p0_min_orig"
            fi
            ;;
    esac
    rm -f "$S/policy0_scaling_min_freq.before"
fi
if [ -f $S/charge_bridge.active ]; then
    pkill -9 -f oneos_heat_cap 2>/dev/null
    [ -w /sys/class/power_supply/battery/lcd ] && echo 1 > /sys/class/power_supply/battery/lcd 2>/dev/null
    [ -w /sys/class/power_supply/battery/siop_level ] && echo 100 > /sys/class/power_supply/battery/siop_level 2>/dev/null
    rm -f $S/charge_bridge.active
    echo "Charging bridge: restored battery lcd=1 siop_level=100"
fi
if [ -f $S/exynos_perf.before ]; then
    if [ -n "$(cat $S/exynos_perf.boot 2>/dev/null)" ] &&
        [ "$(cat $S/exynos_perf.boot 2>/dev/null)" = "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ]; then
        ep_restored=""
        TAB=$(printf '\t')
        "$BB" awk '{a[NR]=$0} END {for (i=NR; i>=1; i--) print a[i]}' $S/exynos_perf.before > $S/exynos_perf.rev 2>/dev/null || cp -f $S/exynos_perf.before $S/exynos_perf.rev
        while IFS="$TAB" read -r ep_f ep_v; do
            [ -n "$ep_f" ] && [ -n "$ep_v" ] && [ -w "$ep_f" ] || continue
            if echo "$ep_v" > "$ep_f" 2>/dev/null; then
                case "$ep_f" in
                    */reset) ep_restored="$ep_restored reset=$ep_v" ;;
                    *) ep_restored="$ep_restored ${ep_f##*/}=$(cat "$ep_f" 2>/dev/null | head -n 1 | sed 's/[[:space:]]*$//')" ;;
                esac
            fi
        done < $S/exynos_perf.rev
        rm -f $S/exynos_perf.rev
        echo "Exynos perf: restored:$ep_restored"
    else
        echo "Exynos perf: skipped restore (stale boot_id)"
    fi
    rm -f $S/exynos_perf.before $S/exynos_perf.boot $S/qti_gpu_floor
fi

# Every process still in the container's mount namespace (recorded by
# oneos_switch.sh). The host's own namespace is never touched.
GUEST_NS=$(cat /data/local/tmp/oneos/guest_mntns 2>/dev/null)
HOST_NS=$(readlink /proc/1/ns/mnt)
# Apps have mount namespaces of their own (zygote unshares one per app); they
# are found by their root, which is the guest's root filesystem.
GUEST_DEV=$(cat /data/local/tmp/oneos/guest_rootdev 2>/dev/null)
HOST_DEV=$(stat -L -c %d /proc/1/root/ 2>/dev/null)
[ "$GUEST_DEV" = "$HOST_DEV" ] && GUEST_DEV=""
# Speed: apps have private mount namespaces, so a namespace check alone misses
# them. Their "/" mount is the guest root filesystem; its device from mountinfo
# is cheap to read. The old loop ran `timeout 1 stat` on every process's root,
# and a guest app on a hung FUSE mount blocked each check for a second (54 s in
# the 2026-11-08 return).
GUEST_MM=$(awk -v d="$GUEST_DEV" 'BEGIN {
    if (d == "") exit;
    major = int(d / 256) % 4096;
    minor = (d % 256) + (int(d / 4096 / 256) % 4096) * 256;
    printf "%d:%d", major, minor;
}')
if [ -n "$GUEST_NS" ] && [ "$GUEST_NS" != "$HOST_NS" ]; then
    # Repeated: a guest zygote or init-like parent can fork while the first
    # pass runs, and nothing of the guest may outlive the return.
    echo "Kill loop start $(date +%T)"
    seen=""
    pass=1
    while [ $pass -le 5 ]; do
        killed=""
        for p in /proc/[0-9]*; do
            pid=${p#/proc/}
            # Speed: check the seen list before the namespace/mountinfo probe;
            # this is what makes passes 2+ cheap.
            case " $seen " in *" $pid "*) continue ;; esac
            seen="$seen $pid"
            ns=$(readlink "$p/ns/mnt" 2>/dev/null)
            # A process in One UI's namespace is still checked by its root
            # mount below (cheap): something chrooted into the guest's root
            # from the host namespace is the guest's too.
            if [ "$ns" != "$GUEST_NS" ]; then
                # An app's private namespace still has the guest root as "/".
                if [ -n "$GUEST_MM" ]; then
                    # Speed: the first line is almost always the root mount, so
                    # read it instead of parsing the whole mountinfo for every
                    # app. Only a private namespace whose first line is not "/"
                    # needs the full scan.
                    [ -r "$p/mountinfo" ] || continue
                    rootdev=""; rootpoint=""
                    read -r _ _ rootdev _ rootpoint _ 2>/dev/null < "$p/mountinfo" || continue
                    if [ "$rootpoint" = "/" ]; then
                        [ "$rootdev" = "$GUEST_MM" ] || continue
                    else
                        [ "$(awk '$5 == "/" { print $3; exit }' "$p/mountinfo" 2>/dev/null)" = "$GUEST_MM" ] || continue
                    fi
                else
                    # No root device recorded: the slow fallback is the only way.
                    [ -n "$GUEST_DEV" ] && [ "$(timeout 1 stat -L -c %d "$p/root/" 2>/dev/null)" = "$GUEST_DEV" ] || continue
                fi
            fi
            killed="$killed $pid:$(cat "$p/comm" 2>/dev/null)"
            # Speed: do not set a boot-status property for every killed process;
            # with ~100 guest processes that was most of the 34 s phase 1.
            kill -9 "$pid" 2>/dev/null
        done
        if [ $pass = 1 ]; then echo "Killed guest processes $(date +%T):${killed:- none}"
        elif [ -n "$killed" ]; then echo "Killed guest processes (pass $pass) $(date +%T):$killed"; fi
        [ -n "$killed" ] || break
        pass=$((pass + 1)); sleep 0.3
    done
fi
echo "Kill loop finished $(date +%T)"
# net_watch (oneos_switch.sh) rewrote routes until the rootfs was gone, 8 s
# into run 43's return; it has no business in the return.
pkill -9 -f "$S/rootfs/system/build.prop" 2>/dev/null || true
rm -f /data/local/tmp/oneos/guest_mntns
# HyperOS: the spawner's socket (guest_start.sh made it in /dev/socket).
rm -f /dev/socket/hyos_spawner 2>/dev/null

# The guest zygote's sockets were bound onto themselves in init's mount
# namespace (oneos_switch.sh, protect_zygote_sockets), so that init could not
# remove them while One UI's zygote was restarted during the session (LSPosed).
# Off before anything starts One UI's zygote: init makes its own sockets at the
# same paths, and replaces the dead guest's files itself. A bind that stays
# means a reboot return.
in_init_ns() {
    if [ "$(readlink /proc/self/ns/mnt)" = "$(readlink /proc/1/ns/mnt)" ]; then "$@"
    elif [ -n "$BB" ]; then "$BB" nsenter -t 1 -m -- "$@"
    else nsenter -t 1 -m -- "$@"; fi
}
zs_bound() { awk -v m="$1" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; }
zs_left=""
for f in /dev/socket/zygote /dev/socket/usap_pool_primary; do
    n=0
    while [ $n -lt 5 ] && zs_bound "$f"; do
        if [ -n "$BB" ]; then in_init_ns "$BB" umount -l "$f" 2>/dev/null; else in_init_ns umount -D -l "$f" 2>/dev/null; fi
        n=$((n + 1))
    done
    if zs_bound "$f"; then zs_left="$zs_left $f"
    elif [ $n -gt 0 ]; then echo "Took the guest zygote's bind off $f"; fi
done
if [ -n "$zs_left" ]; then
    echo "!!! still bound:$zs_left (One UI's zygote could not make its sockets); rebooting"
    ONEOS_RETURN_MODE=reboot
fi

# The guest's adb keys, bound over One UI's /data/misc/adb by guest_prepare.sh.
if zs_bound /data/misc/adb; then
    if [ -n "$BB" ]; then in_init_ns "$BB" umount -l /data/misc/adb 2>/dev/null; else in_init_ns umount -D -l /data/misc/adb 2>/dev/null; fi
    zs_bound /data/misc/adb || echo "Took the guest's adb keys off /data/misc/adb"
fi

# Remove guest-only cgroup dirs (e.g. foreground_window) created by
# guest_prepare.sh on Android 15 hosts once all guest processes are gone.
if [ -f "$S/guest_cpuset.before" ] || [ -f "$S/guest_cgroups.created" ]; then
    _CUR_BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
    if [ -n "$_CUR_BOOT" ] && [ "$(cat "$S/guest_cgroups.boot" 2>/dev/null)" = "$_CUR_BOOT" ]; then
        if [ -f "$S/guest_cpuset.before" ]; then
            _CG_TAB=$(printf '\t')
            _cg_rest=""
            while IFS="$_CG_TAB" read -r _csf _cs_ug _cs_md _cs_val; do
                [ -n "$_csf" ] && [ -e "$_csf" ] || continue
                [ -n "$_cs_val" ] && echo "$_cs_val" > "$_csf" 2>/dev/null || true
                [ -n "$_cs_ug" ] && chown "$_cs_ug" "$_csf" 2>/dev/null || true
                [ -n "$_cs_md" ] && chmod "$_cs_md" "$_csf" 2>/dev/null || true
                _cg_rest="$_cg_rest $(basename "$(dirname "$_csf")")=$(cat "$_csf" 2>/dev/null | head -n 1)"
            done < "$S/guest_cpuset.before"
            [ -n "$_cg_rest" ] && echo "Guest cgroups: restored:$_cg_rest"
        fi
        if [ -f "$S/guest_cgroups.created" ]; then
            while IFS= read -r _cgd; do
                [ -n "$_cgd" ] && [ -d "$_cgd" ] || continue
                _cg_parent=$(dirname "$_cgd")
                if [ -w "$_cg_parent/cgroup.procs" ] && [ -r "$_cgd/cgroup.procs" ]; then
                    while IFS= read -r _cgp; do
                        [ -n "$_cgp" ] && echo "$_cgp" > "$_cg_parent/cgroup.procs" 2>/dev/null || true
                    done < "$_cgd/cgroup.procs"
                fi
                rmdir "$_cgd" 2>/dev/null || true
            done < "$S/guest_cgroups.created"
        fi
    fi
    rm -f "$S/guest_cpuset.before" "$S/guest_cgroups.created" "$S/guest_cgroups.boot"
fi

# The Bluetooth audio bridge (oneos_switch.sh, Samsung-only HAL phones): stop
# it and take Android's factory out of the device manifest again before One
# UI's framework starts. One UI's Bluetooth asks for Android's factory first
# when it is declared and would wait for it. The touch makes servicemanager
# read the manifests again. A declaration that stays means a reboot return.
pkill -9 -f "$S/oneos_btaudio" 2>/dev/null || true
BT_FRAG=$(cat $S/bt_bridge_vintf 2>/dev/null)
if [ -n "$BT_FRAG" ]; then
    n=0
    while [ $n -lt 5 ] && awk -v m="$BT_FRAG" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; do
        if [ -n "$BB" ]; then in_init_ns "$BB" umount -l "$BT_FRAG" 2>/dev/null; else in_init_ns umount -D -l "$BT_FRAG" 2>/dev/null; fi
        n=$((n + 1))
    done
    in_init_ns touch /apex/apex-info-list.xml
    if awk -v m="$BT_FRAG" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
        echo "!!! Bluetooth audio bridge: $BT_FRAG still bound (One UI's Bluetooth would wait for Android's factory); rebooting"
        ONEOS_RETURN_MODE=reboot
    else
        rm -f $S/bt_bridge_vintf $S/oneos_bt_vintf.xml
        echo "Bluetooth audio bridge: stopped, $BT_FRAG is the vendor's again ($([ -x $S/oneos_btaudio ] && $S/oneos_btaudio --check 2>&1))"
    fi
fi

pkill -9 -f "OneOSUrccBridge" 2>/dev/null || true
rm -f $S/guest_boot_done
URCC_FRAG=$(cat $S/urcc_bridge_vintf 2>/dev/null)
if [ -n "$URCC_FRAG" ]; then
    n=0
    while [ $n -lt 5 ] && awk -v m="$URCC_FRAG" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; do
        if [ -n "$BB" ]; then in_init_ns "$BB" umount -l "$URCC_FRAG" 2>/dev/null; else in_init_ns umount -D -l "$URCC_FRAG" 2>/dev/null; fi
        n=$((n + 1))
    done
    in_init_ns touch /apex/apex-info-list.xml
    if awk -v m="$URCC_FRAG" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
        echo "!!! URCC bridge: $URCC_FRAG still bound; rebooting"
        ONEOS_RETURN_MODE=reboot
    else
        rm -f $S/urcc_bridge_vintf $S/oneos_urcc_vintf.xml
        echo "URCC bridge: stopped, $URCC_FRAG is the vendor's again"
    fi
fi

# One path a line: Exynos's primary GSI config, or (0.5.79) Qualcomm's primary module configs.
EX_A2DP_LEFT=""
for EX_A2DP_XML in $(cat $S/exynos_a2dp_sw_xml 2>/dev/null); do
    n=0
    while [ $n -lt 5 ] && awk -v m="$EX_A2DP_XML" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; do
        if [ -n "$BB" ]; then in_init_ns "$BB" umount -l "$EX_A2DP_XML" 2>/dev/null; else in_init_ns umount -D -l "$EX_A2DP_XML" 2>/dev/null; fi
        n=$((n + 1))
    done
    if awk -v m="$EX_A2DP_XML" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
        echo "!!! Audio policy (A2DP-free copy): $EX_A2DP_XML still bound; rebooting"
        ONEOS_RETURN_MODE=reboot
        EX_A2DP_LEFT=1
    else
        echo "Audio policy (A2DP-free copy): $EX_A2DP_XML is the vendor's again"
    fi
done
[ -n "$EX_A2DP_LEFT" ] || rm -f $S/exynos_a2dp_sw_xml $S/oneos_primary_a2dp_sw.xml $S/oneos_primary_a2dp_sw_*.xml

# 0.5.62: the guest's SoundBoosterPlus on a Qualcomm Galaxy (oneos_switch.sh: the effect configuration bound and
# liboneos_sbaidl.so overlaid into /vendor/lib64/soundfx), taken away before One UI's audio HAL restarts below.
# One UI never asks for it, so one left behind costs nothing: no reboot for it.
QSB_M=$(cat $S/qti_sb_mounts 2>/dev/null)
if [ -n "$QSB_M" ]; then
    qsb_left=""
    for m in $QSB_M; do
        n=0
        while [ $n -lt 5 ] && awk -v m="$m" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; do
            if [ -n "$BB" ]; then in_init_ns "$BB" umount -l "$m" 2>/dev/null; else in_init_ns umount -D -l "$m" 2>/dev/null; fi
            n=$((n + 1))
        done
        awk -v m="$m" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null && qsb_left="$qsb_left $m"
    done
    if [ -z "$qsb_left" ]; then
        rm -rf /dev/oneos_sbfx
        rm -f $S/qti_sb_mounts $S/qti_sb_effects.xml
        echo "Audio effects (Qualcomm): the vendor's effect configuration and soundfx are its own again"
    else
        echo "!!! Audio effects (Qualcomm): still mounted:$qsb_left (One UI does not use it)"
    fi
fi

# Put the host's own /data trees back FIRST: guest_prepare.sh bridges the
# staged app trees (installd/artd write there), and nothing may start One UI
# on top of the guest's copies.
# (Fallback if bridges.sh is gone; keep in step with it.)
BRIDGES="app:app app-staging:app-staging user:user user_de:user_de dalvik-cache:dalvik-cache misc/profiles:misc/profiles data:user/0 media:media misc/user:misc/user misc_ce/0/sdksandbox:misc_ce/0/sdksandbox misc_de/0/sdksandbox:misc_de/0/sdksandbox misc_ce/0/rollback:misc_ce/0/rollback misc_de/0/rollback:misc_de/0/rollback resource-cache:oneos_host_resource_cache"
[ -f /data/local/tmp/oneos/bridges.sh ] && . /data/local/tmp/oneos/bridges.sh
for pair in $BRIDGES; do
    d=${pair%%:*}
    umnt "/data/$d" || umnt -l "/data/$d" || true
done
# The read-only view of One UI's folders for Bring apps (guest_prepare.sh, 0.5.31).
for d in app data user_de; do
    umnt "/mnt/oneos_oneui/$d" 2>/dev/null || umnt -l "/mnt/oneos_oneui/$d" 2>/dev/null || true
done
# HyperOS's status bar threshold (guest_prepare.sh, 0.5.31): only the value OneOS set.
[ "$(getprop debug.layered.strategy.phone)" = 99 ] && setprop debug.layered.strategy.phone "" 2>/dev/null || true
# Never touch One UI's files, or start One UI in place, while a bridge is
# still there: it would act on the guest's staged copy.
still_bridged=""
for pair in $BRIDGES; do
    d=${pair%%:*}
    awk -v p="/data/$d" '$5 == p' /proc/self/mountinfo | grep -q . && still_bridged="$still_bridged /data/$d"
done
if [ -n "$still_bridged" ]; then
    echo "!!! still bridged:$still_bridged; rebooting"
    ONEOS_RETURN_MODE=reboot
fi
# OneOS: One UI Home's databases are no longer copied back here from
# /data/local/tmp/lineage_backups (OneLineage's snapshot): that was the only
# intended write into One UI's app data, and the switch no longer takes it.

# A touchscreen the guest's double-tap keeper (guest_start.sh) left in
# low-power mode (the guest ended with that panel off) comes back on, as the
# keeper does when the panel lights: One UI writes its own display states once
# it runs, but must not find its touchscreen asleep. Fixed names only.
for t in tsp tsp1 tsp2; do
    f=$S/data/oneos_dt2w_armed.$t
    [ -f "$f" ] && [ ! -L "$f" ] || continue
    enum=$(cat "$f")
    # An older keeper could mistake the STM LPM value 1 for a boolean.
    if [ "$enum" = 1 ] && [ "$(getprop ro.product.vendor.model)" = SM-S918B ] &&
       [ "$(readlink -f /sys/class/sec/$t/input/device/driver)" = /sys/bus/spi/drivers/stm_ts_spi ]; then enum=2; fi
    if [ "$enum" = 2 ] && [ ! -w /sys/class/sec/$t/enabled ]; then
        echo "Touchscreen $t: no power node for restore; keeping marker and rebooting"
        ONEOS_RETURN_MODE=reboot
        continue
    fi
    if [ -w /sys/class/sec/$t/enabled ]; then
        if [ "$enum" = 2 ]; then
            # STM open() needs a reader after the guest died; hold it until One UI is up.
            ev=""
            for e in /sys/class/sec/$t/input/event*; do [ -e "$e" ] && ev=/dev/input/${e##*/}; done
            if [ ! -c "$ev" ] || ! { exec 9<&0; } <"$ev"; then
                echo "Touchscreen $t: no reader for restore; rebooting"
                ONEOS_RETURN_MODE=reboot
                continue
            fi
        else
            echo 2,0 > /sys/class/sec/$t/enabled 2>/dev/null
        fi
        echo 2,1 > /sys/class/sec/$t/enabled
        if [ "$enum" = 2 ] && { [ "$(cat /sys/class/sec/$t/enabled)" != 2 ] || [ "$(cat /sys/class/sec/$t/input/enabled)" != 1 ]; }; then
            echo "Touchscreen $t: restore failed; keeping marker and rebooting"
            ONEOS_RETURN_MODE=reboot
            continue
        fi
        echo "Touchscreen $t: back from the guest's double-tap low-power mode (enabled=$(cat /sys/class/sec/$t/enabled 2>/dev/null))"
    fi
    rm -f "$f"
done
for t in tsp tsp1 tsp2; do
    f=$S/data/oneos_himax_aot.$t
    [ -f "$f" ] && [ ! -L "$f" ] || continue
    [ -w /sys/class/sec/$t/cmd ] && echo aot_enable,1 > /sys/class/sec/$t/cmd 2>/dev/null &&
        echo "Touchscreen $t: restored Himax TDDI aot_enable,1 for One UI"
    rm -f "$f"
done
if [ -f "$S/data/oneos_dt2w_legacy_armed" ] || [ "$(cat /sys/class/sec/tsp/input/enabled 2>/dev/null)" = 0 ]; then
    [ -w /sys/class/sec/tsp/input/enabled ] && echo 1 > /sys/class/sec/tsp/input/enabled 2>/dev/null &&
        echo "Touchscreen tsp: restored legacy input/enabled=1 for One UI"
    rm -f "$S/data/oneos_dt2w_legacy_armed"
fi
rm -f /dev/oneos_dt2w_event* 2>/dev/null

# One UI's protected state against the record the switch made (see
# oneos_switch.sh): every guest process is gone by now. Logged only.
host_state() {
    # One UI's FRP partition: the session points ro.frp.pst at the guest's own block (guest_props.sh).
    f=$(cat "$S/host_frp_pst" 2>/dev/null); [ -n "$f" ] || f=$(getprop ro.frp.pst)
    f=$(readlink -f "$f" 2>/dev/null)
    [ -b "$f" ] && echo "frp $(sha256sum "$f" 2>/dev/null | cut -d' ' -f1)"
    for p in /data/misc/gatekeeper /data/apex/active /data/apex/sessions; do
        [ -d "$p" ] && find "$p" -type f -exec stat -c '%n %s %Y' {} + 2>/dev/null | sort
    done
}
if [ -f "$S/host_state.before" ]; then
    host_state > "$S/host_state.after"
    if cmp -s "$S/host_state.before" "$S/host_state.after"; then
        echo "$(date) host state unchanged ($(wc -l < "$S/host_state.after") entries)" >> "$S/host_state.log"
    else
        { echo "$(date) !!! host state changed during the session:"
          diff "$S/host_state.before" "$S/host_state.after"; } >> "$S/host_state.log" 2>&1
    fi
    tail -n 1 "$S/host_state.log" | grep -q "unchanged" && echo "Host state unchanged" || echo "!!! Host state changed: see $S/host_state.log"
fi

echo "=== [2/4] $(date +%T) Unmounting Container Overlays ==="
# OneOS: never unmount through a glob of the rootfs. The guest image's top
# level has absolute symlinks (system_ext -> /system/system_ext, product,
# sdcard, ...), and in the host namespace "umount -l rootfs/*" followed them to
# the HOST's /system_ext and /product partitions: One UI's surfaceflinger then
# failed with "CANNOT LINK ... libdisplayconfig.system.qti.so not found" and the
# phone rebooted. Unmount exactly what /proc/mounts lists under the rootfs,
# deepest first.
# Everything under the stage dir, not just the rootfs: binds that leaked out of
# the rootfs (e.g. $STAGE/data/apex) and the system_ext overlay tmpfs too.
ROOTFS=/data/local/tmp/oneos/rootfs
STAGE_ROOT=/data/local/tmp/oneos
# OneOS: detach the whole stage tree from host propagation first. guest_prepare
# makes each bind rslave/rprivate as it creates it, but an early exit may have
# left one shared; make-rprivate here is a floor, so the umount -l below can
# never propagate to the host's own /mnt, /vendor or APEX mounts.
for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$c" ] && { "$c" mount --make-rprivate "$STAGE_ROOT" 2>/dev/null; break; }
done
n=0
while [ $n -lt 10 ] && grep -q " $STAGE_ROOT/" /proc/mounts; do
    if [ $n -lt 2 ] && [ -n "$BB" ] && echo / | "$BB" xargs -n 1 true 2>/dev/null; then
        # Batches of 64 on the first two passes (much faster than one process per mount); the later passes go one by one.
        awk -v r="$STAGE_ROOT" 'index($2, r "/") == 1 {print $2}' /proc/mounts | sort -r | "$BB" xargs -n 64 "$BB" umount -l 2>/dev/null || true
    else
        awk -v r="$STAGE_ROOT" 'index($2, r "/") == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do
            umnt -l "$m" || true
        done
    fi
    n=$((n + 1))
done
echo "Mounts left under $STAGE_ROOT: $(grep -c " $STAGE_ROOT/" /proc/mounts)"
# The tmpfs behind guest_prepare's system_ext overlay (outside the rootfs).
umnt -l /data/local/tmp/oneos/system_ext_ov || true

# The return reboots unless ONEOS_RETURN_MODE=inplace and everything the
# in-place return relies on is there. In place is only ever attempted with the
# baseline of this very boot and with no stage mount or bridge left; a guest
# shutdown request always takes the reboot path (it powers off).
MODE=${ONEOS_RETURN_MODE:-reboot}
# Samsung's touch booster as One UI had it (oneos_switch.sh turned it on for the session).
v=$(cat $S/host_input_booster 2>/dev/null)
case "$v" in 0|1) echo "$v" > /sys/class/input_booster/enable_event 2>/dev/null && echo "Touch booster: back to One UI's $v" ;; esac
rm -f $S/host_input_booster
if [ "$MODE" = inplace ]; then
    RP=""
    for c in /data/adb/ksu/bin/resetprop /data/adb/ap/bin/resetprop /debug_ramdisk/resetprop /sbin/resetprop; do
        [ -x "$c" ] && { RP=$c; break; }
    done
    why=""
    case "$(getprop oneos.guest.powerctl)" in shutdown*) why="the guest asked to shut down" ;; esac
    [ -n "$BB" ] || why="no busybox"
    [ -n "$RP" ] || why="no resetprop"
    [ -s "$BASE/apex" ] && [ -s "$BASE/props" ] && [ -s "$BASE/svcpid" ] || why="no baseline from the switch"
    [ "$(cat "$BASE/boot_id" 2>/dev/null)" = "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ] || why="the baseline is from another boot"
    grep -q '^vold [0-9]' "$BASE/svcpid" 2>/dev/null || why="One UI's vold was not found at the switch"
    grep -q " $STAGE_ROOT/" /proc/mounts && why="stage mounts left"
    if [ -n "$why" ]; then
        echo "In place not possible ($why): rebooting instead."
        MODE=reboot
    fi
fi

if [ -f /data/local/tmp/oneos/data/oneos_root/enabled ]; then
    if ! STAGE=/data/local/tmp/oneos /system/bin/sh /data/local/tmp/oneos/guest_runtime.sh verify-return; then
        echo "Guest full-stack runtime: return audit failed; reboot fallback"
        MODE=reboot
    fi
fi
# OneOS: return by rebooting unless asked otherwise. Restarting One UI in place
# after a session left one of its decompressed APEXes unreadable every time
# (NFC, uwb, wifi): SIGBUS crash loops, RescueParty, and once an ext4
# errors=panic kernel panic. Temp root does not survive either way. Undo what
# would persist (guest persist.* props; /data binds and mounts are gone above)
# and reboot cleanly. ONEOS_RETURN_MODE=inplace: see below.
# The session's sound watch ends with it (0.5.20): left to its two-hour timeout, which stops while the phone
# sleeps, it read the log in One UI for hours and the next sessions piled up more of them.
for p in $(pgrep -f "^logcat .*/data/local/tmp/oneos/sound_watch.log" 2>/dev/null) $(pgrep -f "timeout 7200 logca[t] .*/data/local/tmp/oneos/sound_watch.log" 2>/dev/null); do
    kill "$p" 2>/dev/null
done
if [ "$MODE" != inplace ]; then
    oneos_boot_release_display
    rm -f /data/local/tmp/oneos/data/guest_audio.flag /data/local/tmp/oneos/host_audio_hal_svcs
    STAGE=/data/local/tmp/oneos /system/bin/sh /data/local/tmp/oneos/guest_props.sh restore-persist
    pkill -9 -f "app_storage_loop.sh" 2>/dev/null || true
    p=$(cat $S/share_holder.pid 2>/dev/null); case "$p" in ""|*[!0-9]*) ;; *) grep -q sleep /proc/$p/cmdline 2>/dev/null && kill "$p" 2>/dev/null ;; esac; rm -f $S/share_holder.pid
    # The session is undone: record a clean return ("<boot_id> <epoch>") for this
    # path too. Without it a guest power-off or a reboot return left the last
    # launch unanswered, and a boot-safety module that reads this file (owner's
    # backdownload) sent every later boot to Download Mode.
    echo "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null) $(date +%s)" > $S/return_inplace.done
    sync
    # oneui8test13 (S22 3d35a984): this shell's /system went away during the return ("/system/bin/setprop: No
    # such file or directory" for setprop, sleep, reboot and sync, then "reboot: applet not found"), and the
    # phone stayed on the return screen until the user forced a restart. Each step then runs in init's mount
    # namespace, with busybox's sleep and sync; the kernel's reboot is the last resort.
    sysrun() { # <tool> <args...>
        if [ -x "/system/bin/$1" ]; then "/system/bin/$@"
        else in_init_ns "/system/bin/$@"; fi
    }
    zz() { if [ -x /system/bin/sleep ]; then sleep "$1"; elif [ -n "$BB" ]; then "$BB" sleep "$1"; fi; }
    # A guest shutdown request (low battery, thermal, power off), recorded by the
    # guarded ShutdownThread, becomes a real host shutdown; anything else reboots.
    req=$(sysrun getprop oneos.guest.powerctl)
    sysrun setprop oneos.guest.powerctl "" 2>/dev/null
    case "$req" in
        shutdown*)
            echo "Guest asked to shut down ($req): powering off."
            sysrun setprop sys.powerctl shutdown,oneos-guest-shutdown ;;
        *)
            echo "Rebooting into One UI (ONEOS_RETURN_MODE=inplace restarts it in place instead)."
            sysrun setprop sys.powerctl reboot,oneos-return ;;
    esac
    zz 30
    sysrun reboot
    # Neither request rebooted (run 46 showed both refused under Enforcing):
    # the kernel's reboot after a sync.
    zz 10
    if [ -x /system/bin/sync ]; then sync; elif [ -n "$BB" ]; then "$BB" sync; fi
    [ -n "$BB" ] && "$BB" reboot -f
    zz 5
    echo "Return: no reboot took; the kernel's reboot (sysrq)"
    echo s > /proc/sysrq-trigger 2>/dev/null; zz 2
    echo b > /proc/sysrq-trigger 2>/dev/null
    exit 0
fi

# === In place: One UI's framework restarts on the same kernel boot ===========
# What Android itself does after a system_server crash (a runtime restart: One
# UI's SystemServer only uses mRuntimeRestart for boot metrics), with the
# session undone first. It relies on One UI's vold having kept its
# servicemanager name all session (the guest vold registers as "gvld", see
# docs/inplace-return.md): vold cannot be restarted, and with its name gone One
# UI's StorageManagerService retries "vold not found" forever. Every step is
# logged to return_inplace.log; any check that fails ends in failsafe(), the
# reboot return. Gates:
#   A  after the unmounts, before any One UI program starts: One UI's APEX
#      devices exactly as at the switch and readable below their filesystems
#      (sysfs, LOOP_GET_STATUS64, an O_DIRECT read of each dm device, the kernel
#      log), only busybox until it passes; then vold & co. still One UI's.
#   B  before One UI's zygote: props and SELinux back, the services the
#      framework waits on registered, nothing of the guest left.
#   C  after: system_server keeps its pid until user 0 is unlocked and 30 s more.
IPLOG=$S/return_inplace.log
: > "$IPLOG"
say() {
    m="$("$BB" date +%T) $*"
    echo "$m"; echo "$m" >> "$IPLOG"
}
failsafe() {
    say "FAILSAFE: $* - rebooting into One UI instead"
    oneos_boot_release_display
    # Permissive for the restore and the reboot requests (run 46: refused under
    # Enforcing, the phone stayed black).
    [ "$(getenforce 2>/dev/null)" = Permissive ] || setenforce 0 2>/dev/null
    STAGE=$S /system/bin/sh $S/guest_props.sh restore-persist >> "$IPLOG" 2>&1
    sync
    setprop sys.powerctl reboot,oneos-inplace-failsafe
    sleep 20
    # init did not reboot: the kernel's reboot, after the sync above; then the
    # kernel's own sysrq reboot as the last resort.
    sync
    "$BB" reboot -f
    sleep 5
    echo 1 > /proc/sys/kernel/sysrq 2>/dev/null
    echo s > /proc/sysrq-trigger 2>/dev/null
    sleep 2
    echo b > /proc/sysrq-trigger 2>/dev/null
    exit 1
}
base_prop() { "$BB" sed -n "s/^\[$1\]: \[\(.*\)\]\$/\1/p" "$BASE/props" | "$BB" head -n 1; }
base_has() { "$BB" grep -q "^\[$1\]: " "$BASE/props"; }
# Put a non-persist prop back to its value at the switch, in memory only
# (resetprop -n: no property triggers), or delete it if One UI had none.
put_back() {
    if base_has "$1"; then "$RP" -n "$1" "$(base_prop "$1")" 2>/dev/null
    else "$RP" -n "$1" "" 2>/dev/null || "$RP" --delete "$1" 2>/dev/null; fi
}
wait_found() { # <name> <seconds>
    w=0
    while [ $w -lt $(($2 * 2)) ]; do
        timeout 3 service check "$1" 2>/dev/null | grep -q ': found' && return 0
        sleep 0.5; w=$((w + 1))
    done
    return 1
}

# The return wakelock was acquired before the outgoing framework was stopped;
# it is released when One UI is up.
say "In-place return (baseline: $(cat "$BASE/kmsg" 2>/dev/null); SELinux at the return: ${SE_AT_RETURN:-unreadable}, now $(getenforce 2>/dev/null))"

echo "=== [3/4] $(date +%T) Checking One UI's modules (in place) ==="
# Leftovers in the host namespace. The suppression loop must be gone before
# anything is started (its last 'ctl.stop' can land after a start); the audio
# flag makes it stop audioserver too.
rm -f $S/data/guest_audio.flag
# app_storage_loop.sh runs net_fix.sh, which would add ip rule 14999 back.
"$BB" pkill -9 -f "app_storage_loop.sh" 2>/dev/null
"$BB" pkill -9 -f "ctl.stop zygote" 2>/dev/null
n=0
while [ $n -lt 10 ] && "$BB" pgrep -f "ctl.stop zygote" >/dev/null 2>&1; do
    "$BB" pkill -9 -f "ctl.stop zygote" 2>/dev/null; sleep 0.2; n=$((n + 1))
done
"$BB" pgrep -f "ctl.stop zygote" >/dev/null 2>&1 && failsafe "the session's stop loop is still running"
# Inbound SMS (0.4.61): the session NOPs Samsung rild's queue branch and
# bind-mounts the vendor library. Remove it before the stage-mount check below,
# which would otherwise see /local/tmp/oneos/ in field 4 and reboot.
# 0.5.79 test 11: the patched libnetd_updatable.so guest_prepare.sh bound over One UI's tethering module for its netd
# (kernel 5.10 to 5.14); only paths under /apex/com.android.tethering, before the stage-mount check below.
if [ -f "$S/netd_k510_host.binds" ]; then
    while IFS= read -r HL; do
        case "$HL" in
            /apex/com.android.tethering/lib64/libnetd_updatable.so|/apex/com.android.tethering@*/lib64/libnetd_updatable.so)
                in_init_ns "$BB" umount -l "$HL" >>"$IPLOG" 2>&1 || true ;;
        esac
    done < "$S/netd_k510_host.binds"
    rm -f "$S/netd_k510_host.binds"
fi
# One UI 9.5 on One UI 8: the ring buffers guest_prepare.sh pinned (one per line; only these paths).
if [ -f "$S/bpf_ringbuf.created" ]; then
    while IFS= read -r RB; do
        case "$RB" in
            /sys/fs/bpf/netd_shared/map_netd_loopback_access_ringbuf|/sys/fs/bpf/netd_shared/map_netd_tcp_metrics_ringbuf)
                "$S/oneos_bpf_ringbuf" remove "$RB" >>"$IPLOG" 2>&1 || rm -f "$RB" ;;
        esac
    done < "$S/bpf_ringbuf.created"
    rm -f "$S/bpf_ringbuf.created"
fi
# oneui8test13: the do-nothing netd socket-ops program guest_prepare.sh pinned (only that one): detached from
# the cgroup root if it is still the program attached there, then its pin removed.
if [ -f "$S/bpf_sockops.created" ]; then
    SOP=$(head -n 1 "$S/bpf_sockops.created")
    case "$SOP" in
        /sys/fs/bpf/netd_shared/prog_netd_sockops_prog) "$S/oneos_bpf_ringbuf" sockops-remove "$SOP" >>"$IPLOG" 2>&1 || rm -f "$SOP" ;;
    esac
    rm -f "$S/bpf_sockops.created"
fi
# 0.5.44: the empty L4S map guest_prepare.sh pinned (only that one).
if [ -f "$S/bpf_l4s.created" ]; then
    L4S=$(head -n 1 "$S/bpf_l4s.created")
    case "$L4S" in
        /sys/fs/bpf/netd_shared/map_netd_l4s_accecn_enabled_map) "$S/oneos_bpf_ringbuf" remove "$L4S" >>"$IPLOG" 2>&1 || rm -f "$L4S" ;;
    esac
    rm -f "$S/bpf_l4s.created"
fi
if [ -f "$S/bpf_local_net.created" ]; then
    while IFS= read -r LN; do
        case "$LN" in
            /sys/fs/bpf/netd_shared/map_netd_local_net_access_map|/sys/fs/bpf/netd_shared/map_netd_local_net_blocked_uid_map|/sys/fs/bpf/netd_shared/map_netd_local_net_uid_host_allowlist_map|/sys/fs/bpf/netd_shared/map_netd_local_net_cache_generation_id_map)
                "$S/oneos_bpf_ringbuf" remove "$LN" >>"$IPLOG" 2>&1 || rm -f "$LN" ;;
        esac
    done < "$S/bpf_local_net.created"
    rm -f "$S/bpf_local_net.created"
fi
/system/bin/sh "$S/libsec-ril-patch.sh" restore >>"$IPLOG" 2>&1 || \
    say "!!! inbound SMS: the vendor RIL patch was not removed; see return_inplace.log"
SENSORS_HAL_RESTORED=0
restore_hover_prox_patch() {
    HPROX_LIB=/vendor/lib64/sensors.inputvirtual.so
    HPROX_SRC=$("$BB" awk -v mp="$HPROX_LIB" '$5 == mp { print $4; exit }' /proc/1/mountinfo 2>/dev/null)
    if [ -n "$HPROX_SRC" ]; then
        case "$HPROX_SRC" in
            *sensors.inputvirtual.session.so)
                "$BB" umount "$HPROX_LIB" 2>/dev/null || "$BB" umount -l "$HPROX_LIB" 2>/dev/null
                if "$BB" grep -Fq " $HPROX_LIB " /proc/1/mountinfo 2>/dev/null; then
                    say "!!! Proximity: $HPROX_LIB is still bind-mounted; leaving for next return"
                    return 1
                fi
                SENSORS_HAL_RESTORED=1
                say "Proximity: removed $HPROX_LIB patch"
                ;;
        esac
    fi
    # The touch panel's ear detection only if this session's proximity patch was in place (it turns it on).
    if [ -f "$S/session/prox_patch.active" ]; then
        [ -w /sys/class/sec/tsp/cmd ] && echo "ear_detect_enable,0" > /sys/class/sec/tsp/cmd 2>/dev/null || true
        [ -w /sys/class/sec/tsp1/cmd ] && echo "ear_detect_enable,0" > /sys/class/sec/tsp1/cmd 2>/dev/null || true
        [ -w /sys/class/sec/tsp/ear_detect_enable ] && echo "0" > /sys/class/sec/tsp/ear_detect_enable 2>/dev/null || true
    fi
    rm -f "$S/session/sensors.inputvirtual.session.so" "$S/session/prox_patch.active"
}
restore_cam_sensors_patch() {
    CS_LIST="$S/session/cam_sensors_patch.list"
    CS_MPS=""
    cs_add_mp() {
        case " $CS_MPS " in *" $1 "*) ;; *) CS_MPS="${CS_MPS:+$CS_MPS }$1" ;; esac
    }
    if [ -f "$CS_LIST" ]; then
        while read -r mp patched || [ -n "$mp" ]; do
            [ -n "$mp" ] && [ "$mp" != "/vendor/lib64/sensors.inputvirtual.so" ] && cs_add_mp "$mp"
        done < "$CS_LIST"
    fi
    for mp in $("$BB" awk '$5 ~ /^\/vendor\/lib64\// && $5 != "/vendor/lib64/sensors.inputvirtual.so" && $4 ~ /\.session\.so$/ { print $5 }' /proc/1/mountinfo 2>/dev/null); do
        [ -n "$mp" ] && cs_add_mp "$mp"
    done
    for mp in $CS_MPS; do
        src=$("$BB" awk -v mp="$mp" '$5 == mp { print $4; exit }' /proc/1/mountinfo 2>/dev/null)
        case "$src" in
            *.session.so)
                "$BB" umount "$mp" 2>/dev/null || "$BB" umount -l "$mp" 2>/dev/null
                if "$BB" grep -Fq " $mp " /proc/1/mountinfo 2>/dev/null; then
                    say "!!! Camera sensors: $mp is still bind-mounted; leaving for next return"
                else
                    SENSORS_HAL_RESTORED=1
                    say "Camera sensors: removed $mp patch"
                fi
                ;;
        esac
    done
    # Only this patch's own copies, and only those nothing has bound any more: a mounted copy deleted here would
    # show as "//deleted" and no longer be recognised; the inbound SMS (libsec-ril.session.so) and proximity
    # (sensors.inputvirtual.session.so) copies are their own restores' business.
    for cf in "$S/session/"*.session.so; do
        [ -f "$cf" ] || continue
        case "${cf##*/}" in libsec-ril.session.so|sensors.inputvirtual.session.so) continue ;; esac
        "$BB" awk -v n="/${cf##*/}" 'substr($4, length($4) - length(n) + 1) == n { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null && continue
        rm -f "$cf"
    done
    rm -f "$CS_LIST"
}
restore_hover_prox_patch >>"$IPLOG" 2>&1 || true
restore_cam_sensors_patch >>"$IPLOG" 2>&1 || true
if [ "$SENSORS_HAL_RESTORED" = 1 ]; then
    SENSORS_SVC=""
    for _ss in vendor.sensors-hal-multihal vendor.sensors-hal-2-1-multihal vendor.sensors-hal-2-0-multihal vendor.sensors-multihal android.hardware.sensors-service.samsung-multihal android.hardware.sensors-service.multihal; do
        [ -n "$(getprop "init.svc.$_ss")" ] && { SENSORS_SVC=$_ss; break; }
    done
    [ -n "$SENSORS_SVC" ] || SENSORS_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'sensors.*multihal')
    [ -n "$SENSORS_SVC" ] || SENSORS_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'sensors-hal|hardware\.sensors')
    if [ -n "$SENSORS_SVC" ]; then
        /system/bin/setprop ctl.restart "$SENSORS_SVC" 2>/dev/null || true
        say "Sensors HAL: $SENSORS_SVC restarted after removing session sensor patches" >>"$IPLOG" 2>&1
    else
        say "!!! Sensors HAL: no running sensors HAL init service found after removing session sensor patches" >>"$IPLOG" 2>&1
    fi
fi
sleep 0.5
# Stage mounts another mount namespace still holds (run 45): Android's bootstrap
# namespace (early vendor daemons, kernel threads) gets its own copy of what the
# session mounts below /data, and the unmounts in init's namespace do not reach
# it: /proc/1000/mountinfo kept $S/rootfs, rootfs/proc and rootfs/sys, and the
# check below rebooted. Unmounted in that namespace, deepest first, only mount
# points below the stage, through one process per namespace. The check below
# still decides.
# Every one of them is made private there FIRST (runs 46 and 47): the copy of
# $S/rootfs/sys is a peer of the phone's own /sys, so unmounting its submounts
# while still shared also unmounted the real /sys/fs/selinux (getenforce
# "Disabled", servicemanager and property checks failing, false "not
# registered" findings, the reboot request refused). init's namespace does the
# same with mount --make-rprivate in [2/4]. And selinuxfs is checked after.
SEFS_BEFORE=0; [ -e /sys/fs/selinux/enforce ] && SEFS_BEFORE=1
I_NS=$(readlink /proc/1/ns/mnt 2>/dev/null)
# The bootstrap namespace (kernel threads, One UI's early vendor daemons): never killed in.
B_NS=$(readlink /proc/2/ns/mnt 2>/dev/null)
SELF_NS=$(readlink /proc/$$/ns/mnt 2>/dev/null)
# 0.5.36 (0.5.35 report 9e91c506, A57 on ColorOS): a guest dex2oat (an app compile, hung for two hours,
# frozen and thawed by ColorOS's HANS) in a mount namespace of its own outlived the kill loop, kept three
# samcam binds from the stage, and the check below rebooted the phone. A namespace other than init's
# and the bootstrap one that holds the stage was made in the session: its processes are killed (thawed
# first: a frozen cgroup holds back the kill) and its stage mounts tried again. The alternative is the
# failsafe reboot.
# 0.5.79 test 15: the pids in a mount namespace from one busybox ls, not a readlink per process: on a busy phone that
# loop took a minute and more per pass (S22 Ultra One UI 9.5, Amir R3879: seven app namespaces, each killed and waited
# for that way, the return hung 6+ minutes until he rebooted; the A36 idle: over 200 s for one pass).
ns_pids() { # <mnt ns>
    "$BB" ls -l /proc/[0-9]*/ns/mnt 2>/dev/null | "$BB" awk -v n="$1" '$NF == n { split($(NF - 2), a, "/"); print a[3] }'
}
kill_ns() { # <mnt ns>: kills every process in it, waits up to 3 s; prints what it killed
    kl=""
    for q in $(ns_pids "$1"); do
        q=/proc/$q
        [ "$(readlink "$q/ns/mnt" 2>/dev/null)" = "$1" ] || continue
        cg=$("$BB" awk -F: '$1 == "0" { print $3; exit }' "$q/cgroup" 2>/dev/null)
        case "$cg" in /*) [ -f "/sys/fs/cgroup$cg/cgroup.freeze" ] && echo 0 > "/sys/fs/cgroup$cg/cgroup.freeze" 2>/dev/null ;; esac
        kl="$kl ${q##*/}:$(cat "$q/comm" 2>/dev/null)"
        kill -9 "${q##*/}" 2>/dev/null
    done
    w=0
    while [ $w -lt 15 ]; do
        [ -n "$(ns_pids "$1")" ] || break
        sleep 0.2; w=$((w + 1))
    done
    echo "${kl# }"
}
# 0.5.79 test 12: busybox as this shell's root sees it. nsenter runs it inside the other namespace, where the
# guest's app namespaces lose /data/adb once their /data binds (sorted before /apex) are unmounted: the S22 Ultra
# One UI 9.5 return (Amir, test 11) unmounted 50 of 54, then "nsenter: can't execute '/data/adb/ksu/bin/busybox'"
# for the /apex binds (tethering, service-bluetooth), and the check below rebooted the phone. /proc/<pid>/root
# resolves in this shell's own namespace from any namespace with /proc.
NSBB="/proc/$$/root$BB"
[ -x "$NSBB" ] || NSBB=$BB
seen=" "
# 0.5.79 test 15: one busybox ls for every process's namespace (see ns_pids), the first pid of each namespace.
for pn in $("$BB" ls -l /proc/[0-9]*/ns/mnt 2>/dev/null | "$BB" awk '{ split($(NF - 2), a, "/"); print a[3] "@" $NF }'); do
    p=/proc/${pn%%@*}; n=${pn#*@}
    [ -d "$p" ] || continue
    [ -n "$n" ] && [ -n "$I_NS" ] && [ "$n" != "$I_NS" ] || continue
    case "$seen" in *" $n "*) continue ;; esac
    seen="$seen$n "
    # And binds from the stage onto One UI's paths, by source like the check below (11-19 report e3a52c49,
    # S25 on ColorOS: "stage still mounted: .../samcam_build/libsimba.heifdec.media.samsung.so on
    # /system/lib64/..." in one process's namespace, a reboot instead of the in-place return).
    mps=$("$BB" awk -v s="$S/" -v r="/local/tmp/oneos/" 'index($5, s) == 1 || index($4, r) == 1 {print $5}' "$p/mountinfo" 2>/dev/null | "$BB" sort -r -u)
    [ -n "$mps" ] || continue
    u=0; t=0; pv=0
    for mp in $mps; do
        t=$((t + 1))
        "$BB" nsenter -t "${p##*/}" -m -- "$NSBB" mount --make-private "$mp" 2>/dev/null && pv=$((pv + 1))
    done
    if [ $pv != $t ]; then
        say "stage mounts in another mount namespace ($n, pid ${p##*/} $(cat "$p/comm" 2>/dev/null)): only $pv of $t could be made private, none unmounted there"
        if [ -n "$B_NS" ] && [ "$n" != "$B_NS" ] && [ "$n" != "$SELF_NS" ]; then
            say "  killed the session's processes in it: $(kill_ns "$n")"
        fi
        continue
    fi
    err=""
    for mp in $mps; do
        e=$("$BB" nsenter -t "${p##*/}" -m -- "$NSBB" umount -l "$mp" 2>&1) && u=$((u + 1)) || err="${err:-$mp: $e}"
    done
    # 0.5.79 test 13: binds stacked on one mount point. The list above is unique by mount point and one umount
    # takes only the top one: the S22 Ultra One UI 9.5 return (Amir, test 12) unmounted 54 of 54 in WhatsApp's
    # namespace and the check below still found the guest's SamsungDeviceHealthManagerService_patched.apk bind
    # under it, and rebooted. That namespace is read again and what is left unmounted, up to three more rounds.
    r=0
    while [ $u = $t ] && [ $r -lt 3 ]; do
        more=$("$BB" awk -v s="$S/" -v r="/local/tmp/oneos/" 'index($5, s) == 1 || index($4, r) == 1 {print $5}' "$p/mountinfo" 2>/dev/null | "$BB" sort -r -u)
        [ -n "$more" ] || break
        r=$((r + 1))
        for mp in $more; do
            t=$((t + 1))
            "$BB" nsenter -t "${p##*/}" -m -- "$NSBB" mount --make-private "$mp" 2>/dev/null
            e=$("$BB" nsenter -t "${p##*/}" -m -- "$NSBB" umount -l "$mp" 2>&1) && u=$((u + 1)) || err="${err:-$mp: $e}"
        done
    done
    [ $r = 0 ] || say "  stacked stage mounts there: $r more round(s)"
    # 0.5.79 test 15: what counts is what is left. Amir R3879: in every app namespace the stacked round's umount of the
    # SDHMS apk bind said "Invalid argument" (the lazy umount before it had already taken it) and nothing of the stage
    # was left there, yet the namespace was counted failed and its app killed.
    if [ $u != $t ] && [ -z "$("$BB" awk -v s="$S/" -v r="/local/tmp/oneos/" 'index($5, s) == 1 || index($4, r) == 1' "$p/mountinfo" 2>/dev/null)" ]; then
        say "  nothing of the stage left there ($((t - u)) umount error(s) on mounts already gone: ${err%%: *})"
        u=$t
    fi
    say "stage mounts in another mount namespace ($n, pid ${p##*/} $(cat "$p/comm" 2>/dev/null)): $t made private, $u of $t unmounted there"
    # 0.4.50: who holds what stays (owner's Fold, 2026-11-04 22:02: a long-lived sh kept rootfs, proc and
    # sys, and the failsafe below rebooted): the namespace's processes by name, parent, uid, and the
    # first unmount error. Read from /proc only (no binder, no ps).
    if [ $u != $t ] && [ -n "$B_NS" ] && [ "$n" != "$B_NS" ] && [ "$n" != "$SELF_NS" ]; then
        say "  first unmount error there: $err"
        say "  killed the session's processes in it: $(kill_ns "$n")"
    elif [ $u != $t ]; then
        say "  first unmount error there: $err"
        for q in /proc/[0-9]*; do
            [ "$(readlink "$q/ns/mnt" 2>/dev/null)" = "$n" ] || continue
            pp=$("$BB" awk '/^PPid:/ {print $2}' "$q/status" 2>/dev/null)
            say "  holder pid ${q##*/} $(cat "$q/comm" 2>/dev/null) uid $("$BB" awk '/^Uid:/ {print $2}' "$q/status" 2>/dev/null) parent ${pp:-?} $(cat "/proc/$pp/comm" 2>/dev/null) user ns $(readlink "$q/ns/user" 2>/dev/null)"
        done
    fi
done
[ $SEFS_BEFORE = 0 ] || [ -e /sys/fs/selinux/enforce ] || failsafe "/sys/fs/selinux is gone after the stage unmounts"
# Nothing of the stage may stay mounted in any process's table (a namespace
# made mid-session keeps its own copy): by mount point or by source (a bind
# from the stage shows its path below /data in field 4).
left=$("$BB" grep -H -F "/local/tmp/oneos/" /proc/[0-9]*/mountinfo 2>/dev/null |
    "$BB" awk -v s="$S/" -v r="/local/tmp/oneos/" 'index($5, s) == 1 || index($4, r) == 1 {print $1 " " $4 " " $5}' | "$BB" head -n 3)
[ -z "$left" ] || failsafe "stage still mounted: $left"
# Nor anything on One UI's own partitions that the session added (mount
# points recorded by guest_prepare.sh before its setup, host_part_mounts). An
# image with system/product as a link to /product put an overlay on One UI's
# /product/etc (2026-10-25), whose source is no stage path.
if [ -f "$S/host_part_mounts.before" ]; then
    "$BB" awk '$5 ~ /^\/(system|system_ext|product|vendor|vendor_dlkm|odm|odm_dlkm|oem|prism|optics|my_[a-z_]+)(\/|$)/ {print $5}' /proc/1/mountinfo |
        "$BB" sort > "$S/host_part_mounts.return"
    extra=$("$BB" awk 'NR == FNR { b[$0] = 1; next } !($0 in b)' "$S/host_part_mounts.before" "$S/host_part_mounts.return" | "$BB" head -n 3)
    [ -z "$extra" ] || failsafe "mounted over One UI's own partitions: $extra"
fi
# Private device nodes from sysfs maj:min for every loop and dm device the
# return touches: guest_prepare.sh re-creates /dev/block/loop50-150 itself, so
# a name there proves nothing.
NODES=/dev/oneos_nodes
"$BB" rm -rf $NODES; "$BB" mkdir -p $NODES || failsafe "no $NODES"
node() { # <sysfs block name>: prints a node for it
    mm=$("$BB" cat /sys/block/$1/dev 2>/dev/null) && [ -n "$mm" ] &&
        { [ -b $NODES/$1 ] || "$BB" mknod $NODES/$1 b ${mm%%:*} ${mm#*:} 2>/dev/null; } && echo $NODES/$1
}
# The stage's own loop devices (system.raw and the APEX payloads,
# guest_prepare.sh), now that nothing has them mounted. Only loops whose
# backing file is in the stage and that nothing holds; never One UI's.
freed=0
for b in /sys/block/loop*; do
    f=$("$BB" cat $b/loop/backing_file 2>/dev/null) || continue
    case "$f" in "$S/"*) ;; *) continue ;; esac
    [ -z "$("$BB" ls $b/holders 2>/dev/null)" ] || continue
    nd=$(node ${b##*/}) && "$BB" losetup -d $nd 2>/dev/null && freed=$((freed + 1))
done
say "stage loop devices detached: $freed"

# Gate A, part 1: One UI's APEX devices, without reading through any module's
# filesystem and with busybox only (every dynamically linked program maps
# bionic from /apex). A device whose loop stopped serving reads fails here,
# not later as SIGBUS or an ext4 errors=panic.
apex_state > "$S/inplace_apex.after"
if ! "$BB" cmp -s "$BASE/apex" "$S/inplace_apex.after"; then
    "$BB" diff "$BASE/apex" "$S/inplace_apex.after" >> "$IPLOG" 2>&1
    failsafe "One UI's APEX devices changed during the session (diff in return_inplace.log)"
fi
apex_overlays > "$S/inplace_apex_overlays.after"
gone=$("$BB" awk 'FILENAME == ARGV[1] { now[$0] = 1; next } !($0 in now) { printf "%s ", $1 }' "$S/inplace_apex_overlays.after" "$BASE/apex_overlays" 2>/dev/null)
[ -z "$gone" ] || say "files a root tool bound into One UI's APEX modules (LSPosed's dex2oat wrapper, for one) are gone since the switch: ${gone}until that tool starts again"
DIRECT=0; "$BB" dd --help 2>&1 | "$BB" grep -q direct && DIRECT=1
read_mb=0
for d in $("$BB" awk '$1 == "dev" {print $3} $1 == "loop" {print $2}' "$BASE/apex" | "$BB" sort -u); do
    nd=$(node $d) || failsafe "$d is gone"
    case $d in
        loop*) "$BB" losetup $nd >/dev/null 2>&1 || failsafe "$d no longer serves its backing file" ;;
        dm-*)
            [ "$("$BB" cat /sys/block/$d/dm/suspended 2>/dev/null)" = 0 ] || failsafe "$d is suspended"
            # Every block through dm-verity and its loop, past the page cache.
            # Never a buffered read instead: that one goes through the cache.
            if [ $DIRECT = 1 ]; then
                "$BB" timeout 60 "$BB" dd if=$nd of=/dev/null bs=1M iflag=direct 2>/dev/null ||
                    failsafe "reading $d failed"
                read_mb=$((read_mb + $("$BB" cat /sys/block/$d/size) / 2048))
            fi ;;
    esac
done
# The kernel log since the switch, for errors on exactly these devices.
# Joined with "|" and no empty entry: a trailing "|" ("loop9|)") made busybox
# grep -E fail with "empty (sub)expression", and the scan then found nothing
# (S25 Ultra and Galaxy S23 returns, 0.4.17: "kernel log clean" unscanned).
devs=$("$BB" awk '$1 == "dev" {print $3; print $2} $1 == "loop" {print $2}' "$BASE/apex" | "$BB" grep -v '^$' | "$BB" sort -u | "$BB" tr '\n' '|' | "$BB" sed 's/|*$//')
mark=$(cat "$BASE/kmsg" 2>/dev/null)
klog=$("$BB" dmesg 2>/dev/null | "$BB" awk -v m="$mark" 'm != "" && index($0, m) {f = 1; next} f || m == ""')
"$BB" dmesg 2>/dev/null | "$BB" grep -qF "$mark" || say "kernel log: the switch's marker rotated out, scanning all of it"
re="(^|[[:space:](,])($devs)([^0-9]|\$)"
if [ -z "$devs" ] || ! echo | "$BB" grep -qE "$re|^$" 2>/dev/null; then
    say "kernel log: not scanned (no device list, or busybox grep refused the pattern)"
    kl="kernel log not scanned"
else
    kl="kernel log clean"
    bad=$(echo "$klog" | "$BB" grep -E "$re" | "$BB" grep -iE 'error|corrupt|verity|capacity change' | "$BB" head -n 3)
    [ -z "$bad" ] || failsafe "kernel log: $bad"
fi
say "Gate A: $(grep -c '^mount ' "$BASE/apex") One UI APEX mounts as at the switch, loops serving, ${read_mb} MB read below the modules (O_DIRECT $DIRECT), $kl"

# Gate A, part 2: the servicemanager names One UI keeps (first dynamically
# linked programs of the return). vold above all.
while read -r name pid; do
    [ "$pid" = none ] && continue
    now=$(svc_pid "$name")
    # One retry, and what dumpsys answered in the failure (run 46: an empty
    # answer under Enforcing read as "not registered").
    [ "$now" = "$pid" ] || { sleep 1; now=$(svc_pid "$name"); }
    [ "$now" = "$pid" ] || failsafe "$name is ${now:-not registered} now, was One UI's $pid at the switch (dumpsys: $(timeout 5 dumpsys --pid "$name" 2>&1 | head -n 1 | cut -c1-80); init.svc_debug_pid.vold $(getprop init.svc_debug_pid.vold); SELinux $(getenforce 2>/dev/null))"
done < "$BASE/svcpid"
[ "$(getprop init.svc_debug_pid.vold)" = "$(base_prop init.svc_debug_pid.vold)" ] || failsafe "One UI's vold restarted"
say "Gate A: vold $(awk '$1 == "vold" {print $2}' "$BASE/svcpid") and the other names are still One UI's"

echo "=== [4/4] $(date +%T) Starting One UI in place ==="
g=0
for p in /proc/[0-9]*; do
    # Speed: this check used to stat /proc/<pid>/root for every process. A
    # guest app's root can sit on a hung FUSE mount, and that stat blocked
    # the return for 37 s (2026-11-08). The kill loop already removed the
    # apps; the namespace readlink is cheap and catches every guest process
    # still sharing the container's mount namespace. Gate B rechecks.
    [ -n "$GUEST_NS" ] && [ "$(readlink "$p/ns/mnt" 2>/dev/null)" = "$GUEST_NS" ] && g=$((g + 1))
done
# 0.5.79 test 13 (Galaxy A24 ColorOS, R3863): one guest process outlived the kill loop and the phone rebooted with no
# name in the log. Who it is (name, state, parent), thawed and killed once more (a frozen cgroup holds back
# SIGKILL), then counted again; the failsafe stays for one that still will not go.
if [ $g != 0 ] && [ -n "$GUEST_NS" ] && [ "$GUEST_NS" != "$I_NS" ] && [ "$GUEST_NS" != "$B_NS" ] && [ "$GUEST_NS" != "$SELF_NS" ]; then
    say "  $g guest process(es) outlived the kill loop: $(kill_ns "$GUEST_NS")"
    for p in $(ns_pids "$GUEST_NS"); do
        p=/proc/$p
        say "  still there: pid ${p##*/} $(cat "$p/comm" 2>/dev/null) $("$BB" awk '/^State:/ {print $2}' "$p/status" 2>/dev/null) wchan $(cat "$p/wchan" 2>/dev/null) parent $("$BB" awk '/^PPid:/ {print $2}' "$p/status" 2>/dev/null)"
    done
    g=$(ns_pids "$GUEST_NS" | "$BB" wc -l)
fi
[ $g = 0 ] || failsafe "$g guest processes still running"
[ "$(getprop init.svc.zygote)" != running ] && ! pidof system_server >/dev/null || failsafe "One UI's zygote or system_server started before the return was ready"
# Props before any One UI daemon reads them: the guest's own (added and
# overridden ones), what the switch set, then persist.* from the snapshot.
STAGE=$S /system/bin/sh $S/guest_props.sh remove >> "$IPLOG" 2>&1
# One UI's boot-loop check (0.4.47): crash recovery counts every system_server start in
# crashrecovery.rescue_boot_count within a 10 minute window (from crashrecovery.rescue_boot_start), and
# after a mitigation (crashrecovery.boot_mitigation_*) a second start within the window is enough. The
# guest's crash recovery writes the same properties, and every switch and in-place return starts a
# system_server without a kernel boot: on the owner's Z Fold8 Ultra (2026-11-04, ColorOS) One UI's
# rollback observer found UNKNOWN_BOOT_LOOP 4 s after the return, rolled back its Google Play system
# update (ART, permission modules; on 11-01 tzdata) and rebooted the phone ("Rollback staged
# install"). persist.sys.disable_rescue stops RescueParty, not the rollback observer. So the window
# and mitigation state go back to the switch's and One UI's start counts as its first.
for k in crashrecovery.rescue_boot_start crashrecovery.boot_mitigation_count crashrecovery.boot_mitigation_start \
         crashrecovery.attempting_reboot crashrecovery.attempting_factory_reset; do
    put_back "$k"
done
"$RP" -n sys.rescue_boot_count 0 2>/dev/null
"$RP" -n crashrecovery.rescue_boot_count 0 2>/dev/null
# qemu.hw.mainkeys: AOSP's DisplayPolicy reads it at start ("1" = no navigation
# bar); vivo's VivoDisplayPolicyImpl.setVivoNavBar(false) sets it to 1 when it
# removes its own bar for gestures, and the seventh OriginOS run's return left
# it at 1 for One UI's system_server. vold.has_adoptable: One UI's vold is not
# restarted and set it once.
for k in ro.control_privapp_permissions \
         audio.offload.disable audio.deep_buffer.media audio.offload.video vendor.audio.offload.track.enable \
         service.bootanim.exit oneos.guest.powerctl oneos.vivo.inner_display qemu.hw.mainkeys vold.has_adoptable \
         sys.shutdown.requested; do
    put_back "$k"
done
# 0.5.56: sys.shutdown.requested is what a guest's ShutdownThread sets before it asks to reboot (the
# guarded rebootOrShutdown ends the session instead). Left in place, One UI's system_server read it at
# its start (SystemServer.performPendingShutdown) and rebooted the phone 1 s after the in-place
# return, temp root and the tunnel lost (A36 Evolution X 11-29 11:29: its Restart SystemUI went
# through the guest's ShutdownThread; last_kmsg "Got shutdown_command 'reboot,'").
[ -z "$(getprop sys.shutdown.requested)" ] || [ "$(getprop sys.shutdown.requested)" = "$(base_prop sys.shutdown.requested)" ] ||
    failsafe "sys.shutdown.requested is still the guest's: One UI's system_server would reboot the phone at its start"
# 0.5.56: the panel's local HBM (the in-display fingerprint spot) off. The guest arms it (1) while its fingerprint
# overlay is up and lights it (2) on a touch (guest_seh_arm.py, OneOSSehTouch); stopped with it armed, One UI came
# back with a bright circle over the sensor that stayed (owner, A36: "the HBM fp icon is stuck there and I don't even
# have fp set up in One UI"). One UI arms it again itself when it shows its own fingerprint icon.
LHBM=/sys/class/lcd/panel/local_hbm
if [ -f "$LHBM" ] && [ ! -L "$LHBM" ]; then
    v=$(cat "$LHBM" 2>/dev/null)
    case "$v" in 1|2) echo 0 > "$LHBM" 2>/dev/null && echo "Return: local HBM was $v (fingerprint spot left on by the guest): off" ;; esac
    # 0.5.73: owner and mode as One UI had them (oneos_switch.sh gave the node to the system user for the guest).
    if [ -s "$S/host_lhbm_owner" ]; then
        read -r lo lm < "$S/host_lhbm_owner"
        chown "$lo" "$LHBM" 2>/dev/null && chmod "$lm" "$LHBM" 2>/dev/null &&
            echo "Return: local HBM owner/mode back to $lo $lm" && rm -f "$S/host_lhbm_owner"
    fi
fi
GREEN=/sys/class/lcd/panel/fp_green_circle
if [ -f "$GREEN" ] && [ ! -L "$GREEN" ]; then
    [ "$(cat "$GREEN" 2>/dev/null)" = 1 ] && echo 0 > "$GREEN" 2>/dev/null && echo "Return: the panel's fingerprint light circle was on: off"
    if [ -s "$S/host_green_owner" ]; then
        read -r go gm < "$S/host_green_owner"
        chown "$go" "$GREEN" 2>/dev/null && chmod "$gm" "$GREEN" 2>/dev/null &&
            echo "Return: light circle owner/mode back to $go $gm" && rm -f "$S/host_green_owner"
    fi
fi
# 0.5.57: the battery driver's screen state back to on (guest_start writes the guest's screen off/on there for the
# charging limits). One UI comes back with its screen on and writes it again only at its next change.
BLCD=/sys/class/power_supply/battery/lcd
if [ -f "$BLCD" ] && [ ! -L "$BLCD" ]; then echo 1 > "$BLCD" 2>/dev/null; fi
[ "$(getprop qemu.hw.mainkeys)" = "$(base_prop qemu.hw.mainkeys)" ] ||
    failsafe "qemu.hw.mainkeys is still the guest's ($(getprop qemu.hw.mainkeys)): One UI would start without its navigation bar"
for k in $(getprop | "$BB" sed -n 's/^\[\(log\.tag\.[^]]*\)\]: .*/\1/p'); do put_back "$k"; done
put_back log.tag
# debug.* (surfaceflinger, hwui, renderengine) the guest set through the shared
# property service: One UI's surfaceflinger reads them at start.
getprop > "$S/inplace_props.mid"
for k in $("$BB" awk -F'\\]: \\[' 'NR == FNR {b[$1] = $2; next} $1 ~ /^\[debug\./ && (!($1 in b) || b[$1] != $2) {sub(/^\[/, "", $1); print $1}' "$BASE/props" "$S/inplace_props.mid"); do
    put_back "$k"
done
STAGE=$S /system/bin/sh $S/guest_props.sh restore-persist >> "$IPLOG" 2>&1 || failsafe "One UI's persist props could not be restored"
# RescueParty stays off until One UI is up (in memory: the stored value is the
# snapshot's again); the guest's system_server starts counted towards it.
"$RP" -n persist.sys.disable_rescue true 2>/dev/null
# Every other difference to the switch's props, by name only (values can be
# personal: SIM, operator), for the log.
getprop > "$S/inplace_props.after"
# Empty names not there at the switch are the guest's, blanked (guest_props.sh remove).
changed=$("$BB" awk -F'\\]: \\[' 'NR == FNR {b[$1] = $2; next} ($1 in b) ? b[$1] != $2 : $2 != "]" {sub(/^\[/, "", $1); print $1}' "$BASE/props" "$S/inplace_props.after" |
    "$BB" grep -vE '^(init\.svc|init\.svc_debug_pid|ro\.boottime|persist\.|sys\.system_server|debug\.|log\.tag|vendor\.debug)' | "$BB" tr '\n' ' ')
say "props: restored; other changes since the switch: ${changed:-none}"
# SELinux back before any One UI process starts (was last, after zygote).
[ "$(cat "$BASE/selinux")" = Enforcing ] && setenforce 1 2>/dev/null
[ "$(getenforce 2>/dev/null)" = "$(cat "$BASE/selinux")" ] || failsafe "SELinux is $(getenforce 2>/dev/null), was $(cat "$BASE/selinux")"

# Session leftovers. One UI's idmap2d is lazy: stopped, it starts again on
# request (the guest's took the "idmap" name). One UI's supplicant: its
# HalDeviceManager starts it. net_fix.sh's rule and table.
setprop ctl.stop idmap2d
SUPP=$(cat $S/host_supplicant_svc 2>/dev/null)
[ -n "$SUPP" ] && setprop ctl.stop "$SUPP"
if ip rule show 2>/dev/null | "$BB" grep -q '^14999:.*lookup 4242'; then
    ip rule del priority 14999 2>/dev/null
    ip route flush table 4242 2>/dev/null
fi
"$BB" grep -q '^14999:' "$BASE/iprule" || ! ip rule show 2>/dev/null | "$BB" grep -q '^14999:' || say "!!! ip rule 14999 still there"
# net_fix.sh's copies of netd's explicit-network and VPN rules, unless One UI had 14998 itself.
if ! "$BB" grep -q '^14998:' "$BASE/iprule"; then
    n=0
    while [ $n -lt 256 ] && ip rule del priority 14998 2>/dev/null; do n=$((n + 1)); done
fi
# guest_prepare.sh re-made /dev/block/loop50-150 and /dev/loop50-150 with mknod:
# their SELinux label is gone (One UI's apexd and vold need loop_device).
restorecon /dev/block/loop* /dev/loop* 2>/dev/null
# A guest vold killed in its idle maintenance leaves f2fs in urgent GC.
[ -f "$BASE/gc_urgent" ] && while read -r f v; do
    [ "$(cat "$f" 2>/dev/null)" = "$v" ] && continue
    say "f2fs $f is $(cat "$f" 2>/dev/null), was $v at the switch"
    case "$v" in 0|GC_NORMAL) echo 0 > "$f" 2>/dev/null ;; esac
done < "$BASE/gc_urgent"
# CPU sets and core control as One UI had them (same boot: the baseline is this session's).
[ -f "$BASE/cpuset" ] && [ "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" = "$(cat "$BASE/boot_id" 2>/dev/null)" ] && while read -r f v; do
    [ -f "$f" ] || continue
    [ "$(cat "$f" 2>/dev/null)" = "$v" ] && continue
    case "$v" in ''|*[!0-9,-]*) continue ;; esac
    echo "$v" > "$f" 2>/dev/null && say "$f put back to $v (the guest had changed it)"
done < "$BASE/cpuset"

# Display: the composer still holds the guest's dead surfaceflinger as its
# client (guest_start.sh restarted it for the guest); its onrestart starts One
# UI's surfaceflinger, which starts the boot animation.
# Snapdragon's composer service, or Samsung's Exynos one, or -- when the phone
# names it something else, as the Galaxy A56 does -- whichever running init
# service calls itself the display composer (guest_start.sh restarts the same
# one). Only then is there nothing to restart and the return cannot finish.
COMPOSER_SVC=""
for c in vendor.qti.hardware.display.composer vendor.hwcomposer-3; do
    [ -n "$(getprop init.svc.$c)" ] && { COMPOSER_SVC=$c; break; }
done
[ -n "$COMPOSER_SVC" ] || COMPOSER_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'hwcomposer|display\.composer|graphics\.composer')
[ -n "$COMPOSER_SVC" ] || failsafe "no display composer service found"
# The Galaxy A36's Qualcomm composer could not start again at the return (0.4.55
# 121e9be4, de8edca2, Infinity-X): "CANNOT LINK EXECUTABLE ... libui.so not found:
# needed by /system/lib64/libnativewindow.so in namespace system", though it had
# linked at boot. The guest's tree binds One UI's /linkerconfig itself; say
# whether its files are still the ones of the switch (logged only, for now).
if [ -s "$BASE/linkerconfig" ]; then
    "$BB" find /linkerconfig -type f -exec "$BB" sha256sum {} + > "$BASE/linkerconfig.now" 2>/dev/null
    LCD=$("$BB" awk 'NR == FNR { a[$2] = $1; next } a[$2] != $1 { print $2 } { delete a[$2] } END { for (f in a) print f " (gone)" }' \
        "$BASE/linkerconfig" "$BASE/linkerconfig.now" | "$BB" tr '\n' ' ')
    if [ -n "$LCD" ]; then say "!!! /linkerconfig changed since the switch: $LCD"; else say "/linkerconfig as at the switch"; fi
fi
oneos_boot_release_display
# The session's copy of the composer's privacy offsets, with its smaller DimmingWidth (oneos_switch.sh's preflight, for HyperOS's
# privacy regions) goes before One UI's composer starts again, so One UI runs with Samsung's own value.
PDO=/vendor/etc/display/privacy_regions_offsets.xml
if "$BB" awk -v m="$PDO" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
    "$BB" nsenter -t 1 -m -- "$BB" umount -l "$PDO" 2>/dev/null
    if "$BB" awk -v m="$PDO" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
        say "Privacy regions: the session's copy is still bound over $PDO (One UI's composer starts with the session's DimmingWidth until a reboot)"
    else
        say "Privacy regions: Samsung's own $PDO back ($("$BB" nsenter -t 1 -m -- grep -o '<DimmingWidth>[0-9]*</DimmingWidth>' "$PDO" 2>/dev/null))"
    fi
fi
rm -f "$S/pd_edge_bound"
setprop ctl.restart "$COMPOSER_SVC"
# The SM8550 phones (Galaxy S23) have only the HIDL composer
# (android.hardware.graphics.composer@2.x): waiting for the AIDL one rebooted
# every return there (1f4f0c7f). The vendor manifest says which one this phone
# serves; lshal, bounded, for the HIDL one.
if "$BB" grep -rqs 'android.hardware.graphics.composer3' /vendor/etc/vintf/; then
    wait_found android.hardware.graphics.composer3.IComposer/default 10 || failsafe "the display composer did not come back"
else
    sleep 1  # past the old instance's registration
    n=0
    while [ $n -lt 20 ] && ! timeout 3 lshal list -i 2>/dev/null | "$BB" grep -q 'android\.hardware\.graphics\.composer@[0-9.]*::IComposer/default'; do
        sleep 0.5; n=$((n + 1))
    done
    [ $n -lt 20 ] || failsafe "the display composer (HIDL) did not come back"
    say "display: the HIDL composer is back after $((n / 2)) s"
fi
wait_found SurfaceFlinger 5 || setprop ctl.start surfaceflinger
wait_found SurfaceFlinger 10 || failsafe "One UI's surfaceflinger did not start"
setprop service.bootanim.exit 0
setprop ctl.start bootanim
say "display: composer, surfaceflinger $(pidof surfaceflinger) and boot animation up"

# Audio: a fresh HAL for One UI (the guest's audioserver drove it), then One
# UI's audioserver. AudioService waits for the policy service with no timeout.
setprop ctl.stop audioserver
AHAL=$(cat $S/host_audio_hal_svcs 2>/dev/null)
for s in $AHAL; do setprop ctl.stop $s; done
[ -n "$AHAL" ] && sleep 1
for s in $AHAL; do setprop ctl.start $s; done
rm -f $S/host_audio_hal_svcs
setprop ctl.start audioserver
# 0.5.63 (A36 ColorOS pr456test5): after an audio HAL restart loop in the session One UI's audioserver did not
# register in 20 s and the failsafe rebooted (temp root lost). Once more from a clean state before that: both
# stopped, the HAL started alone, then the audioserver.
if ! wait_found media.audio_policy 20; then
    say "audio: One UI's audioserver did not register in 20 s (audioserver $(getprop init.svc.audioserver), HAL ${AHAL:-?}); both once more"
    [ -n "$AHAL" ] || AHAL=$(getprop | sed -n 's/^\[init\.svc\.\(vendor\.audio-hal[^]]*\)\]: \[\(running\|restarting\)\]$/\1/p' | tr '\n' ' ')
    setprop ctl.stop audioserver
    for s in $AHAL; do setprop ctl.stop $s; done
    sleep 2
    for s in $AHAL; do setprop ctl.start $s; done
    sleep 1
    setprop ctl.start audioserver
    wait_found media.audio_policy 20 || failsafe "One UI's audioserver did not register (also after a second start)"
    say "audio: One UI's audioserver registered at the second start"
fi
# The camera HALs first (0.4.38): the guest's Samsung Camera drove them for the
# whole session and the camera worker set their fold posture; One UI's camera
# glitched after a return until a reboot (F8U test9), which restarts them too.
# Running ones only (sec-camera-provider, vendor.camera.provider-ext on the F8U).
for svc in $(getprop | sed -n 's/^\[init\.svc\.\([^]]*camera[.-]provider[^]]*\)\]: \[running\]$/\1/p'); do
    setprop ctl.restart "$svc"
done
# zygote's own onrestart list, which ctl.start skips: cameraserver, media,
# wificond (netd follows below). The guest held the GNSS HAL's callbacks.
setprop ctl.restart cameraserver
for svc in media mediaextractor mediametrics; do setprop ctl.start $svc; done
setprop ctl.restart wificond
[ "$(base_prop init.svc.gnss_service)" = running ] && setprop ctl.restart gnss_service
# One UI's init.zygote64.rc also restarts these two (read on the phone, run 44):
# Samsung's perf daemon and, when it runs, the tuner service.
for svc in perfmond media.tuner; do
    [ "$(base_prop init.svc.$svc)" = running ] && setprop ctl.restart $svc
done
# The switch stopped the phone updater; init does not start it again by itself.
[ "$(base_prop init.svc.update_engine)" = running ] && setprop ctl.start update_engine
say "audio, camera, media, Wi-Fi, GNSS, perf and tuner services restarted"

# Gate B: nothing of the guest, everything One UI's framework waits for.
g=0
GUEST_DEV=$(cat $S/guest_rootdev 2>/dev/null)
[ "$GUEST_DEV" = "$HOST_DEV" ] && GUEST_DEV=""
if [ -n "$GUEST_DEV" ]; then
    for p in /proc/[0-9]*; do
        [ "$(stat -L -c %d "$p/root/" 2>/dev/null)" = "$GUEST_DEV" ] && g=$((g + 1))
    done
fi
[ $g = 0 ] || failsafe "$g guest processes still running"
for name in vold SurfaceFlinger media.audio_policy media.audio_flinger installd; do
    wait_found "$name" 5 || failsafe "$name is not registered"
done
for svc in vold keystore2 servicemanager hwservicemanager logd lmkd installd; do
    [ "$(base_prop init.svc.$svc)" = running ] || continue
    [ "$(getprop init.svc.$svc)" = running ] || failsafe "$svc is $(getprop init.svc.$svc), was running"
done
svcs=$(getprop | "$BB" awk -F'\\]: \\[' 'NR == FNR {b[$1] = $2; next} $1 ~ /^\[init\.svc\./ && ($1 in b) && b[$1] != $2 {sub(/^\[init\.svc\./, "", $1); print $1}' "$BASE/props" - | "$BB" tr '\n' ' ')
say "init services not as at the switch: ${svcs:-none}"
say "Gate B: no guest process, One UI's services up, SELinux $(getenforce)"

# One UI's framework. zygote's onrestart actions by hand: abort the FUSE
# connections the old session left. netd's restart re-creates DnsResolver
# (the guest's system_server took its one-time unstable interface) and its
# own onrestart starts zygote; ctl.start covers a netd without one.
timeout 10 vdc volume abort_fuse >/dev/null 2>&1
# One UI's zygote_next (native-only processes, app zygotes) ran through the
# whole session: the switch leaves it alone and the guest may have used it. A
# boot gives One UI a fresh one; so does this, before One UI's zygote is back.
# After in-place returns the owner saw apps hang on their splash screens,
# Chrome stop loading and later soft reboots until a full reboot (owner,
# 31 Oct), the symptoms of process starts waiting on a zygote that does not
# answer. Its children are logged first.
zn=$(pidof zygote_next 2>/dev/null)
if [ -n "$zn" ] && [ "$(base_prop init.svc.zygote_next)" = running ]; then
    kids=$(ps -A -o PPID,PID,NAME 2>/dev/null | "$BB" awk -v p="$zn" 'NR > 1 && $1 == p {printf "%s:%s ", $2, $3}')
    say "One UI's zygote_next $zn at the return, children: ${kids:-none}; restarting it"
    setprop ctl.restart zygote_next
fi
if [ -f "$S/hyper_reset" ]; then
    [ "$(getprop init.svc.vendor.samsung.hardware.hyper-default)" = running ] && setprop ctl.restart vendor.samsung.hardware.hyper-default 2>/dev/null || true
    [ "$(getprop init.svc.vendor.samsung.power-default)" = running ] && setprop ctl.restart vendor.samsung.power-default 2>/dev/null || true
    rm -f "$S/hyper_reset"
    say "Samsung HyPer/Power HAL restarted for One UI return"
fi
if [ -f "$S/perfsdk_stopped" ]; then
    setprop ctl.start perfsdkserver 2>/dev/null || true
    rm -f "$S/perfsdk_stopped"
    say "Samsung perfsdkserver restarted for One UI return"
fi
setprop ctl.restart netd
n=0
while [ $n -lt 20 ] && [ "$(getprop init.svc.zygote)" != running ]; do sleep 0.5; n=$((n + 1)); done
[ "$(getprop init.svc.zygote)" = running ] || setprop ctl.start zygote
say "One UI's zygote started ($(getprop init.svc.zygote))"
# One UI's 32-bit zygote (zygote64_32 phones), stopped by the switch.
if [ "$(base_prop init.svc.zygote_secondary)" = running ] && [ "$(getprop init.svc.zygote_secondary)" != running ]; then
    setprop ctl.start zygote_secondary
    say "One UI's zygote_secondary started"
fi
# One UI's zygote_next if anything stopped it (0.4.25-hyperos's switch did).
if [ "$(base_prop init.svc.zygote_next)" = running ] && [ "$(getprop init.svc.zygote_next)" != running ]; then
    setprop ctl.start zygote_next
    say "One UI's zygote_next started"
fi

# Gate C: system_server must come up and keep its pid until user 0 is
# unlocked and 30 s more. Any death reboots right away: Samsung's bootchecker
# reboots after a few anyway, and RescueParty would reset One UI's settings.
t=0; ss=""
while [ $t -lt 60 ]; do
    # Two pids: a child system_server forked and has not exec'd yet; ask again.
    ss=$(pidof system_server); case "$ss" in *" "*) ss="" ;; esac
    [ -n "$ss" ] && break
    # A zygote still "stopping" at the start above ignored ctl.start and then stayed stopped (E55 1f8f34ac 12-13: the
    # failsafe rebooted the phone 60 s later): started again once init has it stopped.
    case "$(getprop init.svc.zygote)" in
        stopped|"") setprop ctl.start zygote; say "One UI's zygote was stopped after $t s: started again" ;;
    esac
    sleep 1; t=$((t + 1))
done
[ -n "$ss" ] || failsafe "One UI's system_server did not start in 60 s (zygote: $(getprop init.svc.zygote))"
say "One UI's system_server $ss"
t=0; up=0
while :; do
    sleep 2; t=$((t + 2))
    # The pid's own name, not pidof's list: a child system_server forks is named
    # system_server too until it execs, and "now 9787 25148" with 9787 alive was
    # a failsafe reboot for nothing (0.4.51 report e6a54d95, and 0.4.31).
    if [ "$("$BB" cat /proc/$ss/comm 2>/dev/null)" != system_server ]; then
        now=$(pidof system_server)
        failsafe "One UI's system_server $ss died after ${t}s (now ${now:-none})"
    fi
    [ "$(getprop init.svc.zygote)" = running ] || failsafe "zygote is $(getprop init.svc.zygote)"
    if [ $up = 0 ]; then
        st=$(timeout 5 am get-started-user-state 0 2>&1)
        case "$st" in
            *RUNNING_UNLOCKED*) up=$t; say "user 0 unlocked after ${t}s" ;;
            # An am without the command: One UI's home screen process instead.
            *nknown*|*rror*) pidof com.sec.android.app.launcher >/dev/null && { up=$t; say "One UI Home running after ${t}s"; } ;;
        esac
        # 0.5.07: One UI is up, so the "Returning to One UI" layer goes now. It ends
        # itself on One UI's boot events, but twice it stayed over a working One UI
        # (S24 FE HyperOS fbc98ae7, S24 OriginOS f4a3c170: "the Returning to One UI
        # didn't disappear").
        if [ $up -gt 0 ] && type oneos_boot_stop >/dev/null 2>&1; then
            oneos_boot_stop
            say "Return splash: stopped (One UI is up)"
        fi
    fi
    [ $up -gt 0 ] && [ $t -ge $((up + 30)) ] && break
    [ $up = 0 ] && [ $t -ge 180 ] && failsafe "user 0 not unlocked within 180 s"
done

exec 9<&-
ip rule show 2>/dev/null | "$BB" diff "$BASE/iprule" - >> "$IPLOG" 2>&1 || say "!!! ip rules differ from the switch (diff in return_inplace.log)"
# One UI is up. RescueParty back to the stored value, the modules read through
# their filesystems (safe now: Gate A read them below), the session's logcat
# capture and the wakelock end.
v=$("$BB" sed -n 's/^persist\.sys\.disable_rescue=//p' $S/persist_props.snapshot 2>/dev/null | "$BB" head -n 1)
if [ -n "$v" ]; then "$RP" -n persist.sys.disable_rescue "$v" 2>/dev/null; else "$RP" -n persist.sys.disable_rescue "" 2>/dev/null || "$RP" --delete persist.sys.disable_rescue 2>/dev/null; fi
# Speed: log-only; Gate A already read the APEXes before One UI started.
(
    /system/bin/sh $S/check_host_apex.sh after-inplace >> "$IPLOG" 2>&1 || say "!!! a One UI APEX file read failed after the restart (see return_inplace.log)"
) &
# Ten more minutes of the session's logcat capture for anything late (two
# until 0.4.33: the apps hanging after a return came later), then
# this return stops it, unless a session started meanwhile: that one keeps the
# capture as its own (oneos_switch.sh) and deletes $LOGS/logcat.stop, and the
# stop below then leaves it running. S25 Ultra, 28 Oct: the next session
# started 78 s after a return, and this stop ended its capture 40 s into it,
# with no logcat of the session at all.
if [ -d "$LOGS" ] && [ ! -L "$LOGS" ]; then
    # The Play Store and Google sign-in lines of the session (store_watch.log,
    # collected with the stage logs: installs, downloads, sign-in steps, Play
    # Integrity requests; report 9455098f), taken once from this capture three
    # minutes after the return, at the lowest priority, 2 MiB at most. Until
    # test build 6 a logcat -e watch took them live at 65% of a core.
    # Two minutes at most (0.4.74): the regex over up to 24 x 32 MiB, one of
    # them still being written, kept a whole core busy for the next session:
    # S26 2f97ffa9 (0.4.72, return 02:24, grep at 100% CPU in every sampler
    # line of the 02:34-02:55 session, 100%nice; "CPU 85-90 C") and S22 Ultra
    # acd15d4c (0.4.73, return 14:37, grep at 90-103% from 16:57 to the end
    # of the next session). Its waiter's PID in store_watch.pid: a session
    # starting within the three minutes ends it (oneos_switch.sh).
    ONEOS_RE='IQ: Notifying installation update|IV2: (Rejecting|request install failure)|cannot process install request|Unauthenticated delivery|Cannot get valid account|Unauth not supported|No current account found|INSTALL_FAILED|installation completed for package|Commit of session|Download failed|DS: .*(error|fail)|setKeyAttestationCheckFailed|finishCalled for ControlledActivity, resultCode|AccountManager notifies account update|Device is now provisioned|requestExpressIntegrityToken|requestIntegrityToken|Integrity key attestation|no longer exists|account is null|Cached accounts updated|No account for auth token|IV2: Task Failed|Refreshing user settings' ONEOS_L="$LOGS" ONEOS_S="$S" "$BB" sh -c '
        sleep 180
        cd "$ONEOS_L" || exit 0
        nice -n 19 timeout 120 grep -h -E -e "$ONEOS_RE" $(ls -tr boot.log* 2>/dev/null) 2>/dev/null | head -c 2097152 > "$ONEOS_S/store_watch.log"' </dev/null >/dev/null 2>&1 &
    echo $! > "$S/store_watch.pid"
    STOP_TOKEN="$(date +%s).$$"
    echo "$STOP_TOKEN" > "$LOGS/logcat.stop" 2>/dev/null
    "$BB" sh -c "sleep 600; [ \"\$(cat $LOGS/logcat.stop 2>/dev/null)\" = $STOP_TOKEN ] || exit 0; rm -f $LOGS/logcat.stop; pkill -f '^logcat .*/data/local/tmp/oneos_logs/boot.log'" </dev/null >/dev/null 2>&1 &
fi
"$BB" rm -rf $NODES
echo "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null) $(date +%s)" > $S/return_inplace.done
echo oneos_return > /sys/power/wake_unlock 2>/dev/null
say "One UI restored in place ($(getenforce))."
